package com.swings.lab.analysis

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.swings.lab.detection.MlKitPoseEstimator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

object OfflineVideoPoseRunner {

    private const val TAG = "OfflineVideoPoseRunner"

    suspend fun analyzeVideo(
        context: Context,
        uri: Uri,
        displayName: String,
        poseEstimator: MlKitPoseEstimator,
        triggerSpeed: Float = 2.6f,
        onProgress: (Int) -> Unit
    ): ClipAnalysisResult = withContext(Dispatchers.IO) {
        val meta = readVideoMetadata(context, uri)
        val durationMs = meta.first
        val rotationDegrees = meta.second

        val fastFrames = runCatching {
            analyzeWithMediaCodec(
                context = context,
                uri = uri,
                initialDurationMs = durationMs,
                rotationDegrees = rotationDegrees,
                poseEstimator = poseEstimator,
                onProgress = onProgress
            )
        }.onFailure { e ->
            Log.w(TAG, "Fast MediaCodec decode failed, falling back to MediaMetadataRetriever", e)
        }.getOrNull()

        val timedFrames = if (fastFrames != null && fastFrames.first.isNotEmpty()) {
            fastFrames.first
        } else {
            analyzeWithRetriever(
                context = context,
                uri = uri,
                durationMs = durationMs,
                poseEstimator = poseEstimator,
                onProgress = onProgress
            )
        }

        val finalDuration = fastFrames?.second?.takeIf { it > 0L } ?: durationMs
        val slowFactor = SwingTrajectoryAnalyzer.inferSlowFactorFromName(displayName)
        SwingTrajectoryAnalyzer.analyze(
            frames = timedFrames,
            durationMs = finalDuration,
            slowFactor = slowFactor,
            triggerSpeed = triggerSpeed
        )
    }

    private fun computeStepMs(durationMs: Long): Long {
        val baseStepMs = when {
            durationMs <= 25_000L -> 33L
            durationMs <= 60_000L -> 50L
            durationMs <= 120_000L -> 85L
            else -> 130L
        }
        val maxSamples = 650L
        return maxOf(baseStepMs, (durationMs / maxSamples).coerceAtLeast(33L))
    }

    private suspend fun analyzeWithMediaCodec(
        context: Context,
        uri: Uri,
        initialDurationMs: Long,
        rotationDegrees: Int,
        poseEstimator: MlKitPoseEstimator,
        onProgress: (Int) -> Unit
    ): Pair<List<TimedPoseFrame>, Long> {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val frames = mutableListOf<TimedPoseFrame>()
        var durationMs = initialDurationMs
        var maxDecodedPtsMs = 0L

        try {
            extractor.setDataSource(context, uri, null)
            var videoTrackIndex = -1
            var videoFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    videoTrackIndex = i
                    videoFormat = fmt
                    break
                }
            }
            if (videoTrackIndex < 0 || videoFormat == null) {
                throw IllegalStateException("No video track found")
            }

            if (videoFormat.containsKey(MediaFormat.KEY_DURATION)) {
                val trackDurMs = videoFormat.getLong(MediaFormat.KEY_DURATION) / 1000L
                if (trackDurMs > 0L) {
                    durationMs = trackDurMs
                }
            }
            if (durationMs <= 0L) {
                return emptyList<TimedPoseFrame>() to 0L
            }

            val stepMs = computeStepMs(durationMs)
            extractor.selectTrack(videoTrackIndex)

            val mime = videoFormat.getString(MediaFormat.KEY_MIME)!!
            videoFormat.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(videoFormat, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var nextSampleMs = 0L
            var lastProgressMs = 0L
            var lastPct = -1

            while (!outputDone && coroutineContext.isActive) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(5_000L)
                    if (inIndex >= 0) {
                        val inputBuf = codec.getInputBuffer(inIndex)
                        if (inputBuf != null) {
                            val sampleSize = extractor.readSampleData(inputBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(
                                    inIndex,
                                    0,
                                    sampleSize,
                                    extractor.sampleTime,
                                    0
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(bufferInfo, 5_000L)
                if (outIndex >= 0) {
                    val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val ptsMs = (bufferInfo.presentationTimeUs / 1000L).coerceAtLeast(0L)
                    if (bufferInfo.size > 0 && ptsMs > maxDecodedPtsMs) {
                        maxDecodedPtsMs = ptsMs
                    }
                    val shouldSample = bufferInfo.size > 0 && ptsMs >= nextSampleMs

                    if (shouldSample) {
                        val image = runCatching { codec.getOutputImage(outIndex) }.getOrNull()
                        try {
                            if (image != null) {
                                val pose = poseEstimator.estimateFromMediaImage(
                                    mediaImage = image,
                                    rotationDegrees = rotationDegrees,
                                    timestampMs = ptsMs
                                )
                                if (pose != null) {
                                    frames.add(TimedPoseFrame(videoTimeMs = ptsMs, frame = pose))
                                }
                            }
                        } finally {
                            runCatching { image?.close() }
                            codec.releaseOutputBuffer(outIndex, false)
                        }
                        nextSampleMs = ptsMs + stepMs
                    } else {
                        codec.releaseOutputBuffer(outIndex, false)
                    }

                    val nowMs = System.currentTimeMillis()
                    val pct = ((ptsMs * 100L) / durationMs).toInt().coerceIn(0, 100)
                    if (pct != lastPct && (nowMs - lastProgressMs >= 100L || pct == 100)) {
                        lastPct = pct
                        lastProgressMs = nowMs
                        withContext(Dispatchers.Main) { onProgress(pct) }
                    }

                    if (isEos) {
                        outputDone = true
                    }
                }
            }
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
        return frames to (if (maxDecodedPtsMs > 0L) maxDecodedPtsMs else durationMs)
    }

    private suspend fun analyzeWithRetriever(
        context: Context,
        uri: Uri,
        durationMs: Long,
        poseEstimator: MlKitPoseEstimator,
        onProgress: (Int) -> Unit
    ): List<TimedPoseFrame> {
        if (durationMs <= 0L) return emptyList()
        val retriever = MediaMetadataRetriever()
        val timedFrames = mutableListOf<TimedPoseFrame>()

        try {
            retriever.setDataSource(context, uri)
            val stepMs = computeStepMs(durationMs)
            val totalSteps = ((durationMs / stepMs) + 1L).coerceAtLeast(1L)

            var tMs = 0L
            var stepIdx = 0L
            while (tMs <= durationMs && coroutineContext.isActive) {
                val bmp = retriever.getScaledFrameAtTime(
                    tMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    320,
                    320
                )
                if (bmp != null) {
                    val pose = try {
                        poseEstimator.estimate(bmp, tMs)
                    } finally {
                        bmp.recycle()
                    }
                    if (pose != null) {
                        timedFrames.add(TimedPoseFrame(videoTimeMs = tMs, frame = pose))
                    }
                }
                stepIdx++
                val pct = ((stepIdx * 100L) / totalSteps).toInt().coerceIn(0, 100)
                withContext(Dispatchers.Main) { onProgress(pct) }
                tMs += stepMs
            }
        } finally {
            runCatching { retriever.release() }
        }
        return timedFrames
    }

    private fun readVideoMetadata(context: Context, uri: Uri): Pair<Long, Int> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            dur to rot
        } catch (_: Exception) {
            0L to 0
        } finally {
            runCatching { retriever.release() }
        }
    }
}
