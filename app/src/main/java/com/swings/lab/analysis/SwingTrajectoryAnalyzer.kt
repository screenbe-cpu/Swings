package com.swings.lab.analysis

import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import com.swings.lab.detection.PoseSwingAnalyzer
import com.swings.lab.detection.PoseSwingEvent
import kotlin.math.hypot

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
    val swings: List<AnalyzedSwingSegment>,
    val validHandFrames: Int = 0,
    val peakHandSpeed: Float = 0f,
    val peakExcursion: Float = 0f,
    val peakVerticalLift: Float = 0f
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
        val analyzer = PoseSwingAnalyzer(
            swingTriggerSpeed = (triggerSpeed * 0.75f).coerceAtLeast(1.65f),
            addressSpeedLimit = 1.75f,
            addressHoldMs = 200L,
            finishHoldMs = 300L,
            minExcursionTorso = 0.48f,
            allowLooseFallback = true
        )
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
        if (lastRealMs >= 0L) {
            analyzer.flush(lastRealMs)?.let { rawEvents.add(it) }
        }

        val samples = extractNormalizedSamples(frames, factor)
        if (rawEvents.isEmpty()) {
            detectOfflineArcFallback(samples)?.let { rawEvents.add(it) }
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
        val diagPeakSpeed = samples.maxOfOrNull { it.speed } ?: 0f
        var diagPeakExc = 0f
        var diagPeakLift = 0f
        if (samples.isNotEmpty()) {
            val step = (samples.size / 25).coerceAtLeast(1)
            for (idx in samples.indices step step) {
                val stats = computeWindowArcStats(samples, samples[idx].realMs)
                if (stats.maxExcursion > diagPeakExc) diagPeakExc = stats.maxExcursion
                if (stats.verticalLift > diagPeakLift) diagPeakLift = stats.verticalLift
            }
            val peakSpeedSample = samples.maxByOrNull { it.speed }
            if (peakSpeedSample != null) {
                val stats = computeWindowArcStats(samples, peakSpeedSample.realMs)
                if (stats.maxExcursion > diagPeakExc) diagPeakExc = stats.maxExcursion
                if (stats.verticalLift > diagPeakLift) diagPeakLift = stats.verticalLift
            }
        }

        return ClipAnalysisResult(
            durationMs = durationMs,
            slowFactor = factor,
            frames = smoothedFrames,
            trail = trail,
            swings = segments,
            validHandFrames = samples.size,
            peakHandSpeed = diagPeakSpeed,
            peakExcursion = diagPeakExc,
            peakVerticalLift = diagPeakLift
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

    private data class NormalizedSample(
        val realMs: Long,
        val x: Float,
        val y: Float,
        val speed: Float
    )

    private data class WindowArcStats(
        val localAddrX: Float,
        val localAddrY: Float,
        val maxExcursion: Float,
        val verticalLift: Float
    )

    private fun extractNormalizedSamples(
        frames: List<TimedPoseFrame>,
        factor: Double
    ): List<NormalizedSample> {
        val samples = mutableListOf<NormalizedSample>()
        var prevRawMs = -1L
        var hasPrev = false
        var smoothX = 0f
        var smoothY = 0f
        var prevSampleMs = 0L

        for (item in frames) {
            val scaledRealMs = (item.videoTimeMs / factor).toLong().coerceAtLeast(prevRawMs + 1L)
            prevRawMs = scaledRealMs
            val hand = PoseSwingAnalyzer.extractNormalizedHands(item.frame, allowLooseFallback = true) ?: continue
            if (!hasPrev) {
                hasPrev = true
                smoothX = hand.first
                smoothY = hand.second
                prevSampleMs = scaledRealMs
                samples.add(NormalizedSample(scaledRealMs, smoothX, smoothY, 0f))
            } else {
                val dtSec = ((scaledRealMs - prevSampleMs) / 1000f).coerceIn(0.02f, 0.5f)
                val nx = 0.65f * hand.first + 0.35f * smoothX
                val ny = 0.65f * hand.second + 0.35f * smoothY
                val speed = hypot(nx - smoothX, ny - smoothY) / dtSec
                smoothX = nx
                smoothY = ny
                prevSampleMs = scaledRealMs
                samples.add(NormalizedSample(scaledRealMs, smoothX, smoothY, speed))
            }
        }
        return samples
    }

    private fun computeWindowArcStats(
        samples: List<NormalizedSample>,
        centerTimeMs: Long
    ): WindowArcStats {
        val window = samples.filter { it.realMs in (centerTimeMs - 3500L)..(centerTimeMs + 2500L) }
        if (window.isEmpty()) {
            return WindowArcStats(0f, 0f, 0f, 0f)
        }
        val baselineSamples = window.filter { it.realMs <= centerTimeMs + 1000L }.ifEmpty { window }
        val sortedBaseY = baselineSamples.map { it.y }.sorted()
        val p85Idx = ((sortedBaseY.size - 1) * 0.85).toInt().coerceIn(0, sortedBaseY.lastIndex)
        val localAddrY = sortedBaseY[p85Idx]
        val addrXCandidates = baselineSamples.filter { it.y >= localAddrY - 0.18f }.map { it.x }.sorted()
        val localAddrX = if (addrXCandidates.isNotEmpty()) {
            addrXCandidates[addrXCandidates.size / 2]
        } else {
            baselineSamples.first().x
        }

        var windowMaxExc = 0f
        var windowMinY = Float.MAX_VALUE
        for (s in window) {
            val exc = hypot(s.x - localAddrX, s.y - localAddrY)
            if (exc > windowMaxExc) windowMaxExc = exc
            if (s.y < windowMinY) windowMinY = s.y
        }
        val verticalLift = (localAddrY - windowMinY).coerceAtLeast(0f)
        return WindowArcStats(
            localAddrX = localAddrX,
            localAddrY = localAddrY,
            maxExcursion = windowMaxExc,
            verticalLift = verticalLift
        )
    }

    /**
     * Fallback offline detector for clipped/post-zoom videos, pure-DTL compact arcs,
     * or unlabeled KakaoTalk slow-motion videos whose apparent hand speed falls below live thresholds.
     */
    private fun detectOfflineArcFallback(samples: List<NormalizedSample>): PoseSwingEvent? {
        if (samples.size < 6) return null

        var bestIdx = -1
        var bestSpeed = 0f
        var bestStats: WindowArcStats? = null

        for (i in samples.indices) {
            val spd = samples[i].speed
            if (spd < 0.90f) continue

            val stats = computeWindowArcStats(samples, samples[i].realMs)
            if (stats.maxExcursion >= 0.48f && stats.verticalLift >= 0.22f) {
                val prevBestExc = bestStats?.maxExcursion ?: 0f
                val better = spd > bestSpeed || (spd == bestSpeed && stats.maxExcursion > prevBestExc)
                if (better) {
                    bestSpeed = spd
                    bestIdx = i
                    bestStats = stats
                }
            }
        }
        val chosenStats = bestStats ?: return null
        if (bestIdx < 0) return null

        val localAddrY = chosenStats.localAddrY
        val tPeak = samples[bestIdx].realMs
        var topIdx = bestIdx
        var minYBeforePeak = Float.MAX_VALUE
        for (i in 0..bestIdx) {
            if (samples[i].realMs >= tPeak - 2500L && samples[i].y < minYBeforePeak) {
                minYBeforePeak = samples[i].y
                topIdx = i
            }
        }

        val tTop = samples[topIdx].realMs
        var foundStart = -1
        var fallbackStart = topIdx
        for (i in topIdx downTo 0) {
            val dtBeforeTop = tTop - samples[i].realMs
            if (dtBeforeTop > 2200L) break
            if (dtBeforeTop <= 1500L) {
                fallbackStart = i
            }
            if (samples[i].y >= localAddrY - 0.20f && samples[i].speed < 0.75f) {
                foundStart = i
                break
            }
        }
        val startIdx = if (foundStart >= 0) foundStart else fallbackStart

        var foundEnd = -1
        var fallbackEnd = bestIdx
        for (i in bestIdx until samples.size) {
            val dtAfterPeak = samples[i].realMs - tPeak
            if (dtAfterPeak > 2200L) break
            if (dtAfterPeak <= 1500L) {
                fallbackEnd = i
            }
            if (dtAfterPeak >= 250L && samples[i].speed < 0.75f) {
                foundEnd = i
                break
            }
        }
        val endIdx = if (foundEnd >= 0) foundEnd else fallbackEnd

        val startMs = samples[startIdx].realMs
        val endMs = samples[endIdx].realMs
        if ((endMs - startMs) < 300L) return null

        return PoseSwingEvent(
            startMs = startMs,
            peakMs = tPeak,
            endMs = endMs,
            peakHandSpeed = bestSpeed,
            maxExcursion = chosenStats.maxExcursion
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
