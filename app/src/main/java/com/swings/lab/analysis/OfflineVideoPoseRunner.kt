package com.swings.lab.analysis

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.swings.lab.detection.MlKitPoseEstimator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

object OfflineVideoPoseRunner {

    suspend fun analyzeVideo(
        context: Context,
        uri: Uri,
        displayName: String,
        poseEstimator: MlKitPoseEstimator,
        triggerSpeed: Float = 2.6f,
        onProgress: (Int) -> Unit
    ): ClipAnalysisResult = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        val timedFrames = mutableListOf<TimedPoseFrame>()
        var durationMs = 0L

        try {
            retriever.setDataSource(context, uri)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L

            if (durationMs <= 0L) {
                return@withContext ClipAnalysisResult(0L, 1.0, emptyList(), emptyList(), emptyList())
            }

            val baseStepMs = when {
                durationMs <= 20_000L -> 80L
                durationMs <= 60_000L -> 120L
                else -> 160L
            }
            val maxSamples = 280L
            val stepMs = maxOf(baseStepMs, (durationMs / maxSamples).coerceAtLeast(80L))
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

        val slowFactor = SwingTrajectoryAnalyzer.inferSlowFactorFromName(displayName)
        SwingTrajectoryAnalyzer.analyze(
            frames = timedFrames,
            durationMs = durationMs,
            slowFactor = slowFactor,
            triggerSpeed = triggerSpeed
        )
    }
}
