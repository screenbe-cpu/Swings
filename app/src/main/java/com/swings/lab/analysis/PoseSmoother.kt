package com.swings.lab.analysis

import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import kotlin.math.hypot

object PoseSmoother {

    private const val LEG_MIN_CONFIDENCE = 0.55f
    private const val SPIKE_DEVIATION_THRESHOLD = 0.085f
    private const val NEIGHBOR_SPAN_MAX = 0.09f
    private const val MAX_FILL_INDEX_GAP = 4
    private const val MAX_FILL_TIME_GAP_MS = 400L
    private const val MAX_SMOOTH_WINDOW_MS = 600L

    /**
     * Cleans occluded lower-body joint glitches (confidence drops and 1-2 frame leg spikes)
     * and applies gentle 3-point temporal smoothing to torso and leg landmarks while keeping
     * wrists and elbows untouched for crisp swing speed and tempo detection.
     */
    fun smoothSequence(frames: List<TimedPoseFrame>): List<TimedPoseFrame> {
        if (frames.size < 3) return frames

        val times = LongArray(frames.size) { frames[it].videoTimeMs }

        val leftKnee = cleanLegTrack(Array(frames.size) { frames[it].frame.leftKnee }, times)
        val rightKnee = cleanLegTrack(Array(frames.size) { frames[it].frame.rightKnee }, times)
        val leftAnkle = cleanLegTrack(Array(frames.size) { frames[it].frame.leftAnkle }, times)
        val rightAnkle = cleanLegTrack(Array(frames.size) { frames[it].frame.rightAnkle }, times)

        val leftShoulder = smoothTrack3Point(Array(frames.size) { frames[it].frame.leftShoulder }, times)
        val rightShoulder = smoothTrack3Point(Array(frames.size) { frames[it].frame.rightShoulder }, times)
        val leftHip = smoothTrack3Point(Array(frames.size) { frames[it].frame.leftHip }, times)
        val rightHip = smoothTrack3Point(Array(frames.size) { frames[it].frame.rightHip }, times)

        return frames.mapIndexed { i, item ->
            item.copy(
                frame = item.frame.copy(
                    leftShoulder = leftShoulder[i],
                    rightShoulder = rightShoulder[i],
                    leftHip = leftHip[i],
                    rightHip = rightHip[i],
                    leftKnee = leftKnee[i],
                    rightKnee = rightKnee[i],
                    leftAnkle = leftAnkle[i],
                    rightAnkle = rightAnkle[i]
                )
            )
        }
    }

    private fun cleanLegTrack(raw: Array<PosePoint?>, times: LongArray): Array<PosePoint?> {
        val n = raw.size
        // Pass 1: lower-body confidence gate
        val track = Array<PosePoint?>(n) { idx ->
            raw[idx]?.takeIf { it.confidence >= LEG_MIN_CONFIDENCE }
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
            if (dPrev > SPIKE_DEVIATION_THRESHOLD &&
                dNext > SPIKE_DEVIATION_THRESHOLD &&
                dSpan < NEIGHBOR_SPAN_MAX
            ) {
                singleSpikes[i] = true
            }
        }
        for (i in 0 until n) {
            if (singleSpikes[i]) track[i] = null
        }

        // Pass 2b: 2-frame consecutive spike rejection
        val doubleSpikes = BooleanArray(n)
        for (i in 1 until n - 2) {
            val before = track[i - 1] ?: continue
            val p1 = track[i] ?: continue
            val p2 = track[i + 1] ?: continue
            val after = track[i + 2] ?: continue
            if (dist(before, after) < NEIGHBOR_SPAN_MAX &&
                dist(p1, before) > SPIKE_DEVIATION_THRESHOLD &&
                dist(p1, after) > SPIKE_DEVIATION_THRESHOLD &&
                dist(p2, before) > SPIKE_DEVIATION_THRESHOLD &&
                dist(p2, after) > SPIKE_DEVIATION_THRESHOLD
            ) {
                doubleSpikes[i] = true
                doubleSpikes[i + 1] = true
            }
        }
        for (i in 0 until n) {
            if (doubleSpikes[i]) track[i] = null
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

        // Pass 4: 3-point weighted temporal smoothing (0.25 / 0.50 / 0.25)
        return smoothTrack3Point(filled, times)
    }

    private fun smoothTrack3Point(track: Array<PosePoint?>, times: LongArray): Array<PosePoint?> {
        val n = track.size
        val out = track.copyOf()
        for (i in 1 until n - 1) {
            val prev = track[i - 1] ?: continue
            val cur = track[i] ?: continue
            val next = track[i + 1] ?: continue
            if ((times[i + 1] - times[i - 1]) <= MAX_SMOOTH_WINDOW_MS) {
                out[i] = PosePoint(
                    x = 0.25f * prev.x + 0.50f * cur.x + 0.25f * next.x,
                    y = 0.25f * prev.y + 0.50f * cur.y + 0.25f * next.y,
                    confidence = cur.confidence
                )
            }
        }
        return out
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
