package com.swings.lab.analysis

import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import com.swings.lab.detection.PoseSwingAnalyzer
import com.swings.lab.detection.PoseSwingEvent

enum class TrailPhase {
    ADDRESS,
    BACKSWING,
    DOWNSWING,
    FOLLOW_THROUGH
}

data class TimedPoseFrame(
    val videoTimeMs: Long,
    val frame: PoseFrame
)

data class WristTrailPoint(
    val videoTimeMs: Long,
    val x: Float,
    val y: Float,
    val phase: TrailPhase
)

data class AnalyzedSwingSegment(
    val videoStartMs: Long,
    val videoTopMs: Long,
    val videoImpactMs: Long,
    val videoEndMs: Long,
    val backswingSec: Double,
    val downswingSec: Double,
    val tempoRatio: Double,
    val trimStartMs: Long,
    val trimEndMs: Long
)

data class ClipAnalysisResult(
    val durationMs: Long,
    val slowFactor: Double,
    val frames: List<TimedPoseFrame>,
    val trail: List<WristTrailPoint>,
    val swings: List<AnalyzedSwingSegment>
)

object SwingTrajectoryAnalyzer {

    fun inferSlowFactorFromName(displayName: String): Double {
        return when {
            displayName.contains("_240fps_slow") -> 8.0
            displayName.contains("_120fps_slow") -> 4.0
            displayName.contains("_60fps_slow") -> 2.0
            else -> 1.0
        }
    }

    fun analyze(
        frames: List<TimedPoseFrame>,
        durationMs: Long,
        slowFactor: Double = 1.0,
        triggerSpeed: Float = 2.6f
    ): ClipAnalysisResult {
        if (frames.isEmpty()) {
            return ClipAnalysisResult(durationMs, slowFactor, emptyList(), emptyList(), emptyList())
        }

        val factor = if (slowFactor <= 0.0) 1.0 else slowFactor
        val analyzer = PoseSwingAnalyzer(swingTriggerSpeed = triggerSpeed)
        val rawEvents = mutableListOf<PoseSwingEvent>()

        var lastRealMs = -1L
        for (item in frames) {
            val scaledRealMs = (item.videoTimeMs / factor).toLong().coerceAtLeast(lastRealMs + 1L)
            lastRealMs = scaledRealMs
            val realFrame = item.frame.copy(timestampMs = scaledRealMs)
            val upd = analyzer.update(realFrame)
            if (upd.completedSwing != null) {
                rawEvents.add(upd.completedSwing)
            }
        }

        val segments = rawEvents.map { ev ->
            buildSegment(ev, frames, durationMs, factor)
        }

        val trail = frames.mapNotNull { item ->
            val wrist = midpointWrist(item.frame) ?: return@mapNotNull null
            val seg = segments.firstOrNull { item.videoTimeMs in it.videoStartMs..it.videoEndMs }
            val phase = when {
                seg == null -> TrailPhase.ADDRESS
                item.videoTimeMs <= seg.videoTopMs -> TrailPhase.BACKSWING
                item.videoTimeMs <= seg.videoImpactMs -> TrailPhase.DOWNSWING
                else -> TrailPhase.FOLLOW_THROUGH
            }
            WristTrailPoint(
                videoTimeMs = item.videoTimeMs,
                x = wrist.first,
                y = wrist.second,
                phase = phase
            )
        }

        val smoothedFrames = PoseSmoother.smoothSequence(frames)

        return ClipAnalysisResult(
            durationMs = durationMs,
            slowFactor = factor,
            frames = smoothedFrames,
            trail = trail,
            swings = segments
        )
    }

    private fun buildSegment(
        event: PoseSwingEvent,
        frames: List<TimedPoseFrame>,
        durationMs: Long,
        factor: Double
    ): AnalyzedSwingSegment {
        val vStart = (event.startMs * factor).toLong().coerceIn(0L, durationMs)
        val vEnd = (event.endMs * factor).toLong().coerceIn(vStart, durationMs)
        val rawImpact = (event.peakMs * factor).toLong().coerceIn(vStart, vEnd)

        val windowFrames = frames.filter { it.videoTimeMs in vStart..vEnd }
        val topFrame = windowFrames
            .filter { it.videoTimeMs <= rawImpact || rawImpact == vStart }
            .minByOrNull { midpointWrist(it.frame)?.second ?: Float.MAX_VALUE }
        val vTop = (topFrame?.videoTimeMs ?: ((vStart + rawImpact) / 2L)).coerceIn(vStart, vEnd)
        val vImpact = rawImpact.coerceIn(vTop, vEnd)

        val backswingSec = ((vTop - vStart) / factor / 1000.0).coerceAtLeast(0.15)
        val downswingSec = ((vImpact - vTop) / factor / 1000.0).coerceAtLeast(0.08)
        val tempoRatio = (backswingSec / downswingSec).coerceIn(0.5, 10.0)

        val trimPreMs = (1000.0 * factor).toLong()
        val trimPostMs = (1200.0 * factor).toLong()
        val trimStart = (vStart - trimPreMs).coerceAtLeast(0L)
        val trimEnd = (vEnd + trimPostMs).coerceAtMost(durationMs)

        return AnalyzedSwingSegment(
            videoStartMs = vStart,
            videoTopMs = vTop,
            videoImpactMs = vImpact,
            videoEndMs = vEnd,
            backswingSec = backswingSec,
            downswingSec = downswingSec,
            tempoRatio = tempoRatio,
            trimStartMs = trimStart,
            trimEndMs = trimEnd
        )
    }

    private fun midpointWrist(frame: PoseFrame): Pair<Float, Float>? {
        val l: PosePoint? = frame.leftWrist?.takeIf { it.confidence >= 0.30f }
        val r: PosePoint? = frame.rightWrist?.takeIf { it.confidence >= 0.30f }
        return when {
            l != null && r != null -> ((l.x + r.x) * 0.5f) to ((l.y + r.y) * 0.5f)
            l != null -> l.x to l.y
            r != null -> r.x to r.y
            else -> null
        }
    }
}
