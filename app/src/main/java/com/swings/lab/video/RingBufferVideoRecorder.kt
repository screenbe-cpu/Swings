package com.swings.lab.video

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import com.swings.lab.camera.CaptureMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue

data class SavedClipResult(
    val fileName: String,
    val prefix: String,
    val packetCount: Int,
    val durationSec: Double,
    val slowFactor: Double
)

class RingBufferVideoRecorder(
    private val context: Context,
    private val onClipSaved: (SavedClipResult) -> Unit,
    private val onSaveError: (String) -> Unit
) {
    companion object {
        private const val TAG = "RingBufferRecorder"
        private const val DEQUEUE_TIMEOUT_US = 5_000L
        private const val MIN_BUFFER_FOR_SAVE_SEC = 0.8
        private const val TARGET_GOP_FRAMES = 15
        private val MANUAL_END_SENTINEL = EncodedPacket(ByteArray(0), -1L, false)
    }

    private data class PendingSave(
        val prefix: String,
        val fileName: String,
        val startTargetUs: Long,
        val endTargetUs: Long,
        val slowFactor: Double
    )

    private val ringBuffer = CircularEncoderBuffer(
        maxDurationUs = 12_000_000L,
        maxBytes = 64L * 1024L * 1024L
    )
    private val pendingLock = Any()
    private val pendingSaves = mutableListOf<PendingSave>()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var drainThread: Thread? = null

    @Volatile
    private var outputFormat: MediaFormat? = null

    @Volatile
    private var isRunning: Boolean = false

    @Volatile
    var activeCodecLabel: String = "AVC"
        private set

    @Volatile
    var isManualRecording: Boolean = false
        private set

    @Volatile
    private var manualStartWallMs: Long = 0L

    @Volatile
    private var manualQueue: LinkedBlockingQueue<EncodedPacket>? = null
    private var manualWriterJob: Job? = null

    private var activeMode: CaptureMode? = null
    private var orientationDegrees: Int = 90

    fun bufferDurationSec(): Double = ringBuffer.bufferDurationSec()

    fun manualRecordingDurationSec(): Double {
        if (!isManualRecording) return 0.0
        return ((System.currentTimeMillis() - manualStartWallMs) / 1000.0).coerceAtLeast(0.0)
    }

    fun start(mode: CaptureMode, sensorOrientation: Int): Surface {
        stop()
        this.activeMode = mode
        this.orientationDegrees = sensorOrientation
        this.outputFormat = null
        ringBuffer.clear()

        val bitrate = when {
            mode.width >= 1920 && mode.targetFps >= 200 -> 24_000_000
            mode.width >= 1920 && mode.targetFps >= 120 -> 18_000_000
            mode.width >= 1920 && mode.targetFps >= 60 -> 14_000_000
            mode.targetFps >= 200 -> 16_000_000
            mode.targetFps >= 120 -> 12_000_000
            else -> 9_000_000
        }

        val (encoder, codecTag) = selectBestMimeAndConfigure(mode, bitrate)
        activeCodecLabel = codecTag

        val surface = encoder.createInputSurface()
        encoder.start()

        this.codec = encoder
        this.inputSurface = surface
        this.isRunning = true

        drainThread = Thread({ drainLoop(encoder) }, "CodecDrainThread").apply { start() }
        return surface
    }

    fun startManualRecording(slowMoEnabled: Boolean): Boolean {
        val mode = activeMode ?: return false
        val format = outputFormat
        val latestPts = ringBuffer.latestPtsUs()
        if (!isRunning || isManualRecording || format == null || latestPts <= 0L) {
            onSaveError("카메라 준비 중입니다. 잠시 후 다시 시도하세요.")
            return false
        }

        val slowFactor = if (slowMoEnabled && mode.targetFps > 30) {
            mode.targetFps / 30.0
        } else {
            1.0
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val speedTag = if (slowFactor > 1.1) "${mode.targetFps}fps_slow" else "${mode.targetFps}fps"
        val fileName = "MANUAL_${timestamp}_${speedTag}.mp4"

        val preRoll = ringBuffer.extractClip((latestPts - 400_000L).coerceAtLeast(0L), latestPts)
        val queue = LinkedBlockingQueue<EncodedPacket>(4096)
        manualQueue = queue
        isManualRecording = true
        manualStartWallMs = System.currentTimeMillis()

        manualWriterJob = ioScope.launch {
            streamManualClipToGallery(
                format = format,
                preRoll = preRoll,
                queue = queue,
                fileName = fileName,
                slowFactor = slowFactor
            )
        }
        return true
    }

    fun stopManualRecording() {
        if (!isManualRecording) return
        isManualRecording = false
        val q = manualQueue ?: return
        if (!q.offer(MANUAL_END_SENTINEL)) {
            q.clear()
            q.offer(MANUAL_END_SENTINEL)
        }
    }

    fun requestSave(
        prefix: String,
        slowMoEnabled: Boolean,
        preSeconds: Double = 3.0,
        postSeconds: Double = 2.0
    ): String? {
        val mode = activeMode ?: return null
        val triggerPts = ringBuffer.latestPtsUs()
        if (triggerPts <= 0L || ringBuffer.bufferDurationSec() < MIN_BUFFER_FOR_SAVE_SEC) {
            onSaveError("버퍼 준비 중입니다. 잠시 후 다시 시도하세요.")
            return null
        }

        val preUs = (preSeconds * 1_000_000.0).toLong()
        val postUs = (postSeconds * 1_000_000.0).toLong()
        val slowFactor = if (slowMoEnabled && mode.targetFps > 30) {
            mode.targetFps / 30.0
        } else {
            1.0
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val speedTag = if (slowFactor > 1.1) "${mode.targetFps}fps_slow" else "${mode.targetFps}fps"
        val fileName = "${prefix}_${timestamp}_${speedTag}.mp4"

        synchronized(pendingLock) {
            pendingSaves.add(
                PendingSave(
                    prefix = prefix,
                    fileName = fileName,
                    startTargetUs = (triggerPts - preUs).coerceAtLeast(0L),
                    endTargetUs = triggerPts + postUs,
                    slowFactor = slowFactor
                )
            )
        }
        return fileName
    }

    fun stop() {
        stopManualRecording()
        isRunning = false
        synchronized(pendingLock) {
            pendingSaves.clear()
        }
        try {
            codec?.signalEndOfInputStream()
        } catch (_: Exception) {
        }
        try {
            drainThread?.join(600)
        } catch (_: InterruptedException) {
        }
        drainThread = null

        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null

        try {
            inputSurface?.release()
        } catch (_: Exception) {
        }
        inputSurface = null
        outputFormat = null
        ringBuffer.clear()
    }

    fun release() {
        stop()
        ioScope.cancel()
    }

    private fun streamManualClipToGallery(
        format: MediaFormat,
        preRoll: List<EncodedPacket>,
        queue: LinkedBlockingQueue<EncodedPacket>,
        fileName: String,
        slowFactor: Double
    ) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/SwingsTest")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = resolver.insert(collection, values)
        if (itemUri == null) {
            manualQueue = null
            onSaveError("갤러리 파일 생성 실패")
            return
        }

        var writtenCount = 0
        var lastScaledPts = 0L
        var baseOrigPts = -1L
        var lastOrigPts = Long.MIN_VALUE

        try {
            resolver.openFileDescriptor(itemUri, "rw")?.use { pfd ->
                var muxer: MediaMuxer? = null
                var muxerStarted = false
                try {
                    val localMuxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply {
                        setOrientationHint(orientationDegrees)
                    }
                    muxer = localMuxer
                    val trackIndex = localMuxer.addTrack(format)
                    localMuxer.start()
                    muxerStarted = true

                    val bufferInfo = MediaCodec.BufferInfo()
                    fun writePacket(pkt: EncodedPacket) {
                        if (pkt.ptsUs <= lastOrigPts) return
                        if (writtenCount == 0) {
                            if (!pkt.isKeyFrame) return
                            baseOrigPts = pkt.ptsUs
                        }
                        val rawDelta = (pkt.ptsUs - baseOrigPts).coerceAtLeast(0L)
                        val scaled = (rawDelta * slowFactor).toLong()
                        val monoPts = if (writtenCount == 0) 0L else maxOf(scaled, lastScaledPts + 1L)

                        val buf = ByteBuffer.wrap(pkt.data)
                        bufferInfo.set(
                            0,
                            pkt.data.size,
                            monoPts,
                            if (pkt.isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        )
                        localMuxer.writeSampleData(trackIndex, buf, bufferInfo)
                        lastOrigPts = pkt.ptsUs
                        lastScaledPts = monoPts
                        writtenCount++
                    }

                    for (pkt in preRoll) {
                        writePacket(pkt)
                    }

                    while (true) {
                        val pkt = queue.take()
                        if (pkt.ptsUs < 0L) break
                        writePacket(pkt)
                    }
                } finally {
                    if (muxerStarted) {
                        runCatching { muxer?.stop() }
                    }
                    runCatching { muxer?.release() }
                }
            } ?: throw IllegalStateException("ParcelFileDescriptor open failed")

            if (writtenCount > 0) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                resolver.update(itemUri, doneValues, null, null)
                onClipSaved(
                    SavedClipResult(
                        fileName = fileName,
                        prefix = "MANUAL",
                        packetCount = writtenCount,
                        durationSec = lastScaledPts / 1_000_000.0,
                        slowFactor = slowFactor
                    )
                )
            } else {
                runCatching { resolver.delete(itemUri, null, null) }
                onSaveError("수동 녹화 프레임이 부족합니다.")
            }
        } catch (t: Throwable) {
            runCatching { resolver.delete(itemUri, null, null) }
            Log.e(TAG, "Manual recording failed", t)
            onSaveError("수동 녹화 저장 오류: ${t.message}")
        } finally {
            isManualRecording = false
            manualQueue = null
        }
    }

    private fun selectBestMimeAndConfigure(mode: CaptureMode, bitrate: Int): Pair<MediaCodec, String> {
        val mimePriority = if (mode.targetFps >= 120) {
            listOf(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaFormat.MIMETYPE_VIDEO_AVC)
        } else {
            listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC)
        }

        val regularCodecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        for (mime in mimePriority) {
            val hwEncoder = regularCodecs.firstOrNull { info ->
                if (!info.isEncoder || info.isAlias || !info.isHardwareAccelerated) return@firstOrNull false
                if (!info.supportedTypes.any { it.equals(mime, ignoreCase = true) }) return@firstOrNull false
                val caps = runCatching { info.getCapabilitiesForType(mime).videoCapabilities }.getOrNull()
                caps?.areSizeAndRateSupported(mode.width, mode.height, mode.targetFps.toDouble()) == true
            }
            if (hwEncoder != null) {
                try {
                    val encoder = MediaCodec.createByCodecName(hwEncoder.name)
                    configureEncoder(encoder, mime, mode, bitrate)
                    val tag = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) "HEVC" else "AVC"
                    Log.i(TAG, "Using hardware encoder ${hwEncoder.name} ($tag) for ${mode.width}x${mode.height}@${mode.targetFps}")
                    return encoder to tag
                } catch (e: Exception) {
                    Log.w(TAG, "Hardware encoder ${hwEncoder.name} failed config, trying fallback", e)
                }
            }
        }

        val fallback = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        configureEncoder(fallback, MediaFormat.MIMETYPE_VIDEO_AVC, mode, bitrate)
        return fallback to "AVC"
    }

    private fun configureEncoder(encoder: MediaCodec, mime: String, mode: CaptureMode, bitrate: Int) {
        val format = MediaFormat.createVideoFormat(mime, mode.width, mode.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, mode.targetFps)
            setInteger(MediaFormat.KEY_OPERATING_RATE, mode.targetFps)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            Log.w(TAG, "Encoder rejected fps=${mode.targetFps}, retrying without high frame-rate hint", e)
            format.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
    }

    private fun drainLoop(encoder: MediaCodec) {
        val bufferInfo = MediaCodec.BufferInfo()
        val syncBundle = Bundle().apply {
            putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
        }
        var framesSinceKey = 0
        while (isRunning) {
            val outIndex = try {
                encoder.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
            } catch (e: Exception) {
                if (isRunning) Log.e(TAG, "dequeueOutputBuffer failed", e)
                break
            }

            when {
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    outputFormat = encoder.outputFormat
                }

                outIndex >= 0 -> {
                    try {
                        val isCodecConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (!isCodecConfig && bufferInfo.size > 0) {
                            val outBuf = encoder.getOutputBuffer(outIndex)
                            if (outBuf != null) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val bytes = ByteArray(bufferInfo.size)
                                outBuf.get(bytes)

                                val isKey = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                                if (isKey) {
                                    framesSinceKey = 0
                                } else {
                                    framesSinceKey++
                                    if (framesSinceKey >= TARGET_GOP_FRAMES) {
                                        framesSinceKey = 0
                                        runCatching { encoder.setParameters(syncBundle) }
                                    }
                                }
                                val pkt = EncodedPacket(
                                    data = bytes,
                                    ptsUs = bufferInfo.presentationTimeUs,
                                    isKeyFrame = isKey
                                )
                                ringBuffer.push(pkt)
                                if (isManualRecording) {
                                    manualQueue?.offer(pkt)
                                }
                                processReadyPendingSaves(bufferInfo.presentationTimeUs)
                            }
                        }
                    } finally {
                        try {
                            encoder.releaseOutputBuffer(outIndex, false)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    private fun processReadyPendingSaves(latestPtsUs: Long) {
        val format = outputFormat ?: return
        val ready = mutableListOf<PendingSave>()
        synchronized(pendingLock) {
            val iter = pendingSaves.iterator()
            while (iter.hasNext()) {
                val item = iter.next()
                if (latestPtsUs >= item.endTargetUs) {
                    ready.add(item)
                    iter.remove()
                }
            }
        }

        for (save in ready) {
            val packets = ringBuffer.extractClip(save.startTargetUs, save.endTargetUs)
            if (packets.isEmpty()) {
                onSaveError("클립 저장 실패: 키프레임 버퍼 부족")
                continue
            }

            ioScope.launch {
                try {
                    val scaledPts = CircularEncoderBuffer.computeScaledPtsUs(packets, save.slowFactor)
                    val durationSec = if (scaledPts.size >= 2) {
                        (scaledPts.last() - scaledPts.first()) / 1_000_000.0
                    } else {
                        0.0
                    }
                    GalleryMediaStoreSaver.saveMp4(
                        context = context,
                        outputFormat = format,
                        packets = packets,
                        scaledPtsUs = scaledPts,
                        fileName = save.fileName,
                        orientationDegrees = orientationDegrees
                    )
                    onClipSaved(
                        SavedClipResult(
                            fileName = save.fileName,
                            prefix = save.prefix,
                            packetCount = packets.size,
                            durationSec = durationSec,
                            slowFactor = save.slowFactor
                        )
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Failed saving MP4", e)
                    onSaveError("갤러리 저장 오류: ${e.message}")
                }
            }
        }
    }
}
