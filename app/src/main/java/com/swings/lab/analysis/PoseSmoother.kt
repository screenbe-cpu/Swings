package com.swings.lab.analysis

import com.swings.lab.detection.PosePoint
import kotlin.math.hypot

object PoseSmoother {

    private const val LEG_MIN_CONFIDENCE = 0.55f
    private const val LEG_SPIKE_THRESHOLD = 0.085f
    private const val TORSO_SPIKE_THRESHOLD = 0.11f
    private const val ARM_SPIKE_THRESHOLD = 0.16f
    private const val NEIGHBOR_SPAN_MAX = 0.09f
    private const val ARM_NEIGHBOR_SPAN_MAX = 0.10f
    private const val MAX_FILL_INDEX_GAP = 4
    private const val MAX_FILL_TIME_GAP_MS = 400L

    /**
     * Cleans occluded joint glitches (confidence drops & 1-2 frame spikes) and applies
     * a Zero-Phase Bidirectional One-Euro Filter across legs, torso, and arms so the
     * rendered skeleton feels locked onto the golfer with zero phase lag during fast swings.
     */
    fun smoothSequence(frames: List<TimedPoseFrame>): List<TimedPoseFrame> {
        if (frames.size < 3) return frames

        val times = LongArray(frames.size) { frames[it].videoTimeMs }

        val leftKnee = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.leftKnee },
            times = times,
            minConfidence = LEG_MIN_CONFIDENCE,
            spikeThreshold = LEG_SPIKE_THRESHOLD,
            neighborSpanMax = NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = true,
            minCutoff = 0.85f,
            beta = 0.08f
        )
        val rightKnee = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.rightKnee },
            times = times,
            minConfidence = LEG_MIN_CONFIDENCE,
            spikeThreshold = LEG_SPIKE_THRESHOLD,
            neighborSpanMax = NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = true,
            minCutoff = 0.85f,
            beta = 0.08f
        )
        val leftAnkle = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.leftAnkle },
            times = times,
            minConfidence = LEG_MIN_CONFIDENCE,
            spikeThreshold = LEG_SPIKE_THRESHOLD,
            neighborSpanMax = NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = true,
            minCutoff = 0.80f,
            beta = 0.06f
        )
        val rightAnkle = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.rightAnkle },
            times = times,
            minConfidence = LEG_MIN_CONFIDENCE,
            spikeThreshold = LEG_SPIKE_THRESHOLD,
            neighborSpanMax = NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = true,
            minCutoff = 0.80f,
            beta = 0.06f
        )

        val leftShoulder = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.leftShoulder },
            times = times,
            minConfidence = 0.30f,
            spikeThreshold = TORSO_SPIKE_THRESHOLD,
            neighborSpanMax = NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = false,
            minCutoff = 1.1f,
            beta = 0.12f
        )
        val rightShoulder = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.rightShoulder },
            times = times,
            minConfidence = 0.30f,
            spikeThreshold = TORSO_SPIKE_THRESHOLD,
            neighborSpanMax = NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = false,
            minCutoff = 1.1f,
            beta = 0.12f
        )
        val leftHip = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.leftHip },
            times = times,
            minConfidence = 0.30f,
            spikeThreshold = TORSO_SPIKE_THRESHOLD,
            neighborSpanMax = NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = false,
            minCutoff = 1.0f,
            beta = 0.10f
        )
        val rightHip = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.rightHip },
            times = times,
            minConfidence = 0.30f,
            spikeThreshold = TORSO_SPIKE_THRESHOLD,
            neighborSpanMax = NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = false,
            minCutoff = 1.0f,
            beta = 0.10f
        )

        val leftElbow = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.leftElbow },
            times = times,
            minConfidence = 0.28f,
            spikeThreshold = ARM_SPIKE_THRESHOLD,
            neighborSpanMax = ARM_NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = false,
            minCutoff = 1.6f,
            beta = 0.38f
        )
        val rightElbow = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.rightElbow },
            times = times,
            minConfidence = 0.28f,
            spikeThreshold = ARM_SPIKE_THRESHOLD,
            neighborSpanMax = ARM_NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = false,
            minCutoff = 1.6f,
            beta = 0.38f
        )
        val leftWrist = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.leftWrist },
            times = times,
            minConfidence = 0.28f,
            spikeThreshold = ARM_SPIKE_THRESHOLD,
            neighborSpanMax = ARM_NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = false,
            minCutoff = 1.8f,
            beta = 0.45f
        )
        val rightWrist = cleanTrack(
            raw = Array(frames.size) { frames[it].frame.rightWrist },
            times = times,
            minConfidence = 0.28f,
            spikeThreshold = ARM_SPIKE_THRESHOLD,
            neighborSpanMax = ARM_NEIGHBOR_SPAN_MAX,
            rejectDoubleSpikes = false,
            minCutoff = 1.8f,
            beta = 0.45f
        )

        return frames.mapIndexed { i, item ->
            item.copy(
                frame = item.frame.copy(
                    leftShoulder = leftShoulder[i],
                    rightShoulder = rightShoulder[i],
                    leftHip = leftHip[i],
                    rightHip = rightHip[i],
                    leftElbow = leftElbow[i],
                    rightElbow = rightElbow[i],
                    leftWrist = leftWrist[i],
                    rightWrist = rightWrist[i],
                    leftKnee = leftKnee[i],
                    rightKnee = rightKnee[i],
                    leftAnkle = leftAnkle[i],
                    rightAnkle = rightAnkle[i]
                )
            )
        }
    }

    private fun cleanTrack(
        raw: Array<PosePoint?>,
        times: LongArray,
        minConfidence: Float,
        spikeThreshold: Float,
        neighborSpanMax: Float,
        rejectDoubleSpikes: Boolean,
        minCutoff: Float,
        beta: Float
    ): Array<PosePoint?> {
        val n = raw.size
        // Pass 1: confidence gate
        val track = Array<PosePoint?>(n) { idx ->
            raw[idx]?.takeIf { it.confidence >= minConfidence }
        }

        // Pass 2a: 1-frame spike rejection
        val singleSpikes = BooleanArray(n)
        for (i in 1 until n - 1) {
            val cur = track[i] ?: continue
            val prev = findNearest(track, i, -1, 2) ?: continue
            val next = findNearest(track, i, 1, 2) ?: continue
            val dPrev = dist(cur, prev)
            val dNext = dist(cur, next)
            val dSpan = dist(prev, next)
            if (dPrev > spikeThreshold &&
                dNext > spikeThreshold &&
                dSpan < neighborSpanMax
            ) {
                singleSpikes[i] = true
            }
        }
        for (i in 0 until n) {
            if (singleSpikes[i]) track[i] = null
        }

        // Pass 2b: 2-frame consecutive spike rejection (legs)
        if (rejectDoubleSpikes) {
            val doubleSpikes = BooleanArray(n)
            for (i in 1 until n - 2) {
                val before = track[i - 1] ?: continue
                val p1 = track[i] ?: continue
                val p2 = track[i + 1] ?: continue
                val after = track[i + 2] ?: continue
                if (dist(before, after) < neighborSpanMax &&
                    dist(p1, before) > spikeThreshold &&
                    dist(p1, after) > spikeThreshold &&
                    dist(p2, before) > spikeThreshold &&
                    dist(p2, after) > spikeThreshold
                ) {
                    doubleSpikes[i] = true
                    doubleSpikes[i + 1] = true
                }
            }
            for (i in 0 until n) {
                if (doubleSpikes[i]) track[i] = null
            }
        }

        // Pass 3: short gap fill from reliable neighbors
        val filled = track.copyOf()
        for (i in 0 until n) {
            if (track[i] != null) continue
            val p = findNearestIndex(track, i, -1)
            val q = findNearestIndex(track, i, 1)
            if (p >= 0 && q >= 0 &&
                (q - p) <= MAX_FILL_INDEX_GAP &&
                (times[q] - times[p]) <= MAX_FILL_TIME_GAP_MS
            ) {
                val prevPt = track[p]!!
                val nextPt = track[q]!!
                val spanMs = (times[q] - times[p]).coerceAtLeast(1L).toFloat()
                val alpha = ((times[i] - times[p]).toFloat() / spanMs).coerceIn(0f, 1f)
                filled[i] = PosePoint(
                    x = prevPt.x + (nextPt.x - prevPt.x) * alpha,
                    y = prevPt.y + (nextPt.y - prevPt.y) * alpha,
                    confidence = prevPt.confidence + (nextPt.confidence - prevPt.confidence) * alpha
                )
            }
        }

        // Pass 4: Zero-Phase Bidirectional One-Euro Filter (eliminates shimmer with 0 phase lag)
        return smoothTrackZeroPhaseOneEuro(filled, times, minCutoff, beta)
    }

    private fun smoothTrackZeroPhaseOneEuro(
        track: Array<PosePoint?>,
        times: LongArray,
        minCutoff: Float,
        beta: Float
    ): Array<PosePoint?> {
        val n = track.size
        val fwdX = FloatArray(n)
        val fwdY = FloatArray(n)
        val bwdX = FloatArray(n)
        val bwdY = FloatArray(n)

        val fwdFilter = OneEuroFilter2D(minCutoff = minCutoff, beta = beta)
        for (i in 0 until n) {
            val pt = track[i]
            if (pt == null) {
                fwdFilter.reset()
            } else {
                val (fx, fy) = fwdFilter.filter(pt.x, pt.y, times[i])
                fwdX[i] = fx
                fwdY[i] = fy
            }
        }

        val bwdFilter = OneEuroFilter2D(minCutoff = minCutoff, beta = beta)
        val maxTime = times[n - 1]
        for (i in n - 1 downTo 0) {
            val pt = track[i]
            if (pt == null) {
                bwdFilter.reset()
            } else {
                val revTime = (maxTime - times[i]).coerceAtLeast(0L)
                val (bx, by) = bwdFilter.filter(pt.x, pt.y, revTime)
                bwdX[i] = bx
                bwdY[i] = by
            }
        }

        return Array(n) { i ->
            val pt = track[i] ?: return@Array null
            PosePoint(
                x = 0.5f * (fwdX[i] + bwdX[i]),
                y = 0.5f * (fwdY[i] + bwdY[i]),
                confidence = pt.confidence
            )
        }
    }

    private fun findNearest(track: Array<PosePoint?>, index: Int, step: Int, maxSteps: Int): PosePoint? {
        for (s in 1..maxSteps) {
            val idx = index + step * s
            if (idx !in track.indices) return null
            val pt = track[idx]
            if (pt != null) return pt
        }
        return null
    }

    private fun findNearestIndex(track: Array<PosePoint?>, index: Int, step: Int): Int {
        var idx = index + step
        while (idx in track.indices) {
            if (track[idx] != null) return idx
            idx += step
        }
        return -1
    }

    private fun dist(a: PosePoint, b: PosePoint): Float {
        return hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()
    }
}
