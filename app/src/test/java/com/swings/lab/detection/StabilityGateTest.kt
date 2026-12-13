package com.swings.lab.detection

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StabilityGateTest {

    @Test
    fun `requires continuous stillness before marking stable and locks immediately on shake`() {
        val gate = StabilityGate(
            stableThresholdRadPerSec = 0.22f,
            shakeSpikeThresholdRadPerSec = 0.45f,
            requiredStillMs = 900L
        )

        // Handheld shaking keeps gate unstable
        assertFalse(gate.update(0.60f, 0L).isStable)
        assertFalse(gate.update(0.35f, 300L).isStable)

        // Placed on bag / tripod: calm for < 900ms stays unstable, >= 900ms becomes stable
        assertFalse(gate.update(0.05f, 500L).isStable)
        assertFalse(gate.update(0.08f, 1200L).isStable)
        val settled = gate.update(0.04f, 1450L)
        assertTrue(settled.isStable)

        // Picking up phone immediately locks out auto-detect
        val pickedUp = gate.update(0.85f, 2000L)
        assertFalse(pickedUp.isStable)
    }
}
