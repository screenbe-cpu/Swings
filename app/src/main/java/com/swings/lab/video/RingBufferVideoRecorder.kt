package com.swings.lab.video

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import com.swings.lab.camera.CaptureMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
        private const val DEQUEUE_TIMEOUT_US = 10_000L
    }

    private data class PendingSave(
        val prefix: String,
        val fileName: String,
        val startTargetUs: Long,
        val endTargetUs: Long,
        val slowFactor: Double
    )

    private val ringBuffer = CircularEncoderBuffer(maxDurationUs = 7_500_000L)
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

    private var activeMode: CaptureMode? = null
    private var orientationDegrees: Int = 90

    fun start(mode: CaptureMode, sensorOrientation: Int): Surface {
        stop()
        this.activeMode = mode
        this.orientationDegrees = sensorOrientation
        this.outputFormat = null
        ringBuffer.clear()

        val bitrate = when {
            mode.width >= 1920 && mode.targetFps >= 120 -> 18_000_000
            mode.width >= 1920 && mode.targetFps >= 60 -> 14_000_000
            mode.targetFps >= 120 -> 12_000_000
            else -> 9_000_000
        }

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        configureEncoder(encoder, mode, bitrate)

        val surface = encoder.createInputSurface()
        encoder.start()

        this.codec = encoder
        this.inputSurface = surface
        this.isRunning = true

        drainThread = Thread({ drainLoop(encoder) }, "CodecDrainThread").apply { start() }
        return surface
    }

    fun requestSave(
        prefix: String,
        slowMoEnabled: Boolean,
        preSeconds: Double = 3.0,
        postSeconds: Double = 2.0
    ): String? {
        val mode = activeMode ?: return null
        val triggerPts = ringBuffer.latestPtsUs()
        if (triggerPts <= 0L) {
            onSaveError("버퍼가 아직 준비되지 않았습니다. 1초 후 다시 시도하세요.")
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

    private fun configureEncoder(encoder: MediaCodec, mode: CaptureMode, bitrate: Int) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, mode.width, mode.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, mode.targetFps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            // Some HALs reject high KEY_FRAME_RATE in MediaFormat even when surface encodes fine
            Log.w(TAG, "Encoder rejected fps=${mode.targetFps}, retrying with 30fps metadata", e)
            format.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
    }

    private fun drainLoop(encoder: MediaCodec) {
        val bufferInfo = MediaCodec.BufferInfo()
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
                                ringBuffer.push(
                                    EncodedPacket(
                                        data = bytes,
                                        ptsUs = bufferInfo.presentationTimeUs,
                                        isKeyFrame = isKey
                                    )
                                )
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
            val scaledPts = CircularEncoderBuffer.computeScaledPtsUs(packets, save.slowFactor)
            val durationSec = if (scaledPts.size >= 2) {
                (scaledPts.last() - scaledPts.first()) / 1_000_000.0
            } else {
                0.0
            }

            ioScope.launch {
                try {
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
