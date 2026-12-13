package com.swings.lab.simulation

import com.swings.lab.detection.AudioImpactEvent
import com.swings.lab.detection.ImpactAudioProcessor
import com.swings.lab.detection.MotionAnalyzer
import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import com.swings.lab.detection.PoseSwingAnalyzer
import com.swings.lab.detection.PoseSwingState
import com.swings.lab.detection.StabilityGate
import com.swings.lab.detection.SwingClassifier
import com.swings.lab.detection.SwingMotionEvent
import com.swings.lab.detection.SwingMotionState
import com.swings.lab.detection.SwingType
import com.swings.lab.video.CircularEncoderBuffer
import com.swings.lab.video.EncodedPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EndToEndSwingSimulationTest {

    @Test
    fun `startup shake and walking noise never falsely triggers swing`() {
        val analyzer = MotionAnalyzer()
        for (step in 0..20) {
            val t = step * 125L
            val update = analyzer.update(energy = 26f, timestampMs = t)
            assertEquals(SwingMotionState.IDLE, update.state)
            assertNull(update.completedSwing)
        }
    }

    @Test
    fun `practice swing classifies as PRACTICE_SWING and extracts 4x slow-mo clip`() {
        val analyzer = MotionAnalyzer()
        val audio = ImpactAudioProcessor()
        val impacts = mutableListOf<AudioImpactEvent>()
        val ringBuffer = CircularEncoderBuffer(maxDurationUs = 8_000_000L)

        // Feed 6 seconds of simulated 120fps H.264/HEVC packets (keyframe every 120 frames = 1s)
        for (frame in 0 until 720) {
            val ptsUs = frame * 8_333L
            ringBuffer.push(EncodedPacket(ByteArray(2048), ptsUs, isKeyFrame = (frame % 120 == 0)))
        }

        // 1. Hold still for 1s -> READY
        var t = 0L
        repeat(10) {
            analyzer.update(2.0f, t)
            audio.processChunk(ShortArray(1024) { 25 }, 1024, t).event?.let { impacts.add(it) }
            t += 125L
        }
        assertEquals(SwingMotionState.READY, analyzer.state)

        // 2. Practice swing motion (450ms) + soft whoosh (< 35f audio threshold)
        var completed = analyzer.update(32f, t).completedSwing
        t += 125L
        val whoosh = ShortArray(1024) { 25 }.apply {
            this[300] = 2200
            this[301] = 100
        }
        audio.processChunk(whoosh, whoosh.size, t).event?.let { impacts.add(it) }
        analyzer.update(44f, t)
        t += 125L
        analyzer.update(25f, t)
        t += 125L
        analyzer.update(5f, t)
        t += 125L
        completed = analyzer.update(3f, t).completedSwing
        t += 125L
        if (completed == null) {
            completed = analyzer.update(2.5f, t).completedSwing
        }

        assertNotNull(completed)
        val classified = SwingClassifier.classify(completed!!, impacts, audioThreshold = 35f)
        assertEquals(SwingType.PRACTICE_SWING, classified.type)

        // Extract 3.0s pre + 1.8s post around t=4.0s and scale 4x (120fps -> 30fps)
        val clip = ringBuffer.extractClip(startTargetUs = 1_000_000L, endTargetUs = 5_800_000L)
        assertTrue(clip.isNotEmpty())
        assertTrue(clip.first().isKeyFrame)
        val scaledPts = CircularEncoderBuffer.computeScaledPtsUs(clip, slowFactor = 4.0)
        val slowSec = (scaledPts.last() - scaledPts.first()) / 1_000_000.0
        assertTrue("Expected ~19s slow-mo clip, got $slowSec", slowSec > 15.0)
    }

    @Test
    fun `real shot with crisp impact sound classifies as REAL_SHOT`() {
        val analyzer = MotionAnalyzer()
        val audio = ImpactAudioProcessor()
        val impacts = mutableListOf<AudioImpactEvent>()

        var t = 0L
        repeat(10) {
            analyzer.update(2.0f, t)
            audio.processChunk(ShortArray(1024) { 20 }, 1024, t).event?.let { impacts.add(it) }
            t += 125L
        }
        assertEquals(SwingMotionState.READY, analyzer.state)

        analyzer.update(28f, t)
        t += 125L
        // Impact crack at swing peak
        val crack = ShortArray(1024) { 20 }.apply {
            this[512] = 22_000
            this[513] = -18_000
        }
        audio.processChunk(crack, crack.size, t).event?.let { impacts.add(it) }
        analyzer.update(55f, t)
        t += 125L
        analyzer.update(18f, t)
        t += 125L
        analyzer.update(4f, t)
        t += 250L
        val completed = analyzer.update(3f, t).completedSwing

        assertNotNull(completed)
        val classified = SwingClassifier.classify(completed!!, impacts, audioThreshold = 35f)
        assertEquals(SwingType.REAL_SHOT, classified.type)
        assertNotNull(classified.matchedImpact)
    }

    @Test
    fun `neighbor range stall impact outside swing window does not misclassify practice swing`() {
        val analyzer = MotionAnalyzer()
        val audio = ImpactAudioProcessor()
        val impacts = mutableListOf<AudioImpactEvent>()

        // Neighbor hits ball at t = 250ms while golfer is still standing
        val neighborCrack = ShortArray(1024) { 20 }.apply {
            this[200] = 24_000
            this[201] = -20_000
        }
        audio.processChunk(neighborCrack, neighborCrack.size, 250L).event?.let { impacts.add(it) }

        // Golfer stands still from t=1000ms to t=2200ms, then swings at t=2375..2875ms
        var t = 1000L
        repeat(10) {
            analyzer.update(2.0f, t)
            t += 125L
        }
        assertEquals(SwingMotionState.READY, analyzer.state)

        analyzer.update(30f, t)
        t += 125L
        analyzer.update(45f, t)
        t += 125L
        analyzer.update(4f, t)
        t += 250L
        val completed = analyzer.update(3f, t).completedSwing

        assertNotNull(completed)
        val classified = SwingClassifier.classify(completed!!, impacts, audioThreshold = 35f)
        assertEquals(SwingType.PRACTICE_SWING, classified.type)
    }

    @Test
    fun `cooldown suppresses follow-through re-triggering`() {
        val analyzer = MotionAnalyzer(cooldownMs = 3000L)
        var t = 0L
        repeat(10) {
            analyzer.update(2.0f, t)
            t += 125L
        }
        analyzer.update(30f, t)
        t += 125L
        analyzer.update(42f, t)
        t += 125L
        analyzer.update(4f, t)
        t += 250L
        val first = analyzer.update(3f, t).completedSwing
        assertNotNull(first)
        assertEquals(SwingMotionState.COOLDOWN, analyzer.state)

        // Club twirl / walking back during cooldown must not emit another swing
        for (i in 1..15) {
            t += 125L
            val duringCooldown = analyzer.update(35f, t)
            assertNull(duringCooldown.completedSwing)
        }
    }

    @Test
    fun `v03 pipeline rejects handheld pickup and classifies stable pose real shot with smart trim`() {
        val gate = StabilityGate()
        val poseAnalyzer = PoseSwingAnalyzer()
        val audio = ImpactAudioProcessor()
        val impacts = mutableListOf<AudioImpactEvent>()

        // 1. User walks with phone in hand -> gate blocks auto-detection
        assertFalse(gate.update(0.75f, 0L).isStable)
        assertFalse(gate.update(0.55f, 400L).isStable)

        // 2. User rests phone on golf bag -> settles after 900ms
        assertFalse(gate.update(0.05f, 1000L).isStable)
        assertTrue(gate.update(0.04f, 1950L).isStable)

        // 3. Golfer takes address 3.5m away (torso = 0.16)
        fun frame(t: Long, rx: Float, ry: Float): PoseFrame {
            val sx = 0.50f
            val sy = 0.35f
            val torso = 0.16f
            return PoseFrame(
                timestampMs = t,
                leftShoulder = PosePoint(sx - 0.04f, sy, 0.95f),
                rightShoulder = PosePoint(sx + 0.04f, sy, 0.95f),
                leftHip = PosePoint(sx - 0.03f, sy + torso, 0.95f),
                rightHip = PosePoint(sx + 0.03f, sy + torso, 0.95f),
                leftWrist = PosePoint(sx + rx * torso, sy + ry * torso, 0.95f),
                rightWrist = PosePoint(sx + rx * torso, sy + ry * torso, 0.95f)
            )
        }

        var t = 2000L
        repeat(8) {
            poseAnalyzer.update(frame(t, 0f, 0.90f))
            audio.processChunk(ShortArray(1024) { 20 }, 1024, t).event?.let { impacts.add(it) }
            t += 100L
        }
        assertEquals(PoseSwingState.ADDRESS_READY, poseAnalyzer.state)

        // 4. Full swing + ball impact crack
        val path = listOf(
            -0.4f to 0.5f,
            -0.8f to -0.35f,
            -0.3f to 0.4f,
            0.2f to 0.85f,
            0.8f to -0.25f
        )
        var detectedSwing = poseAnalyzer.update(frame(t, 0f, 0.90f)).completedSwing
        for ((idx, pt) in path.withIndex()) {
            t += 80L
            if (idx == 3) {
                val crack = ShortArray(1024) { 20 }.apply {
                    this[400] = 22_000
                    this[401] = -18_000
                }
                audio.processChunk(crack, crack.size, t).event?.let { impacts.add(it) }
            }
            poseAnalyzer.update(frame(t, pt.first, pt.second)).completedSwing?.let { detectedSwing = it }
        }
        repeat(4) {
            t += 100L
            poseAnalyzer.update(frame(t, 0.8f, -0.25f)).completedSwing?.let { detectedSwing = it }
        }

        assertNotNull(detectedSwing)
        val classified = SwingClassifier.classify(
            motion = SwingMotionEvent(
                startMs = detectedSwing!!.startMs,
                peakMs = detectedSwing!!.peakMs,
                endMs = detectedSwing!!.endMs,
                peakEnergy = detectedSwing!!.peakHandSpeed * 12f
            ),
            recentImpacts = impacts,
            audioThreshold = 35f
        )
        assertEquals(SwingType.REAL_SHOT, classified.type)

        val smartPreSec = ((t - detectedSwing!!.startMs) / 1000.0 + 0.8).coerceIn(1.8, 4.2)
        assertTrue("Smart pre-roll should fit swing (~1.8-2.5s), got $smartPreSec", smartPreSec in 1.8..2.6)
    }
}
