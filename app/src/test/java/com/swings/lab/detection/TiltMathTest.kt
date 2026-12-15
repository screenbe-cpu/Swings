package com.swings.lab.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TiltMathTest {

    @Test
    fun `upright phone within tolerance is marked level`() {
        val tilt = TiltMath.computeTilt(gx = 0.2f, gy = 9.8f, gz = 0.5f)
        assertTrue(tilt.isLevel)
        assertEquals(1.17f, tilt.rollDeg, 0.2f)
    }

    @Test
    fun `tilted phone beyond 2_5 degrees is not level`() {
        val tilt = TiltMath.computeTilt(gx = 1.5f, gy = 9.6f, gz = 0f)
        assertFalse(tilt.isLevel)
        assertTrue(tilt.rollDeg > 8f)
    }

    @Test
    fun `flat phone on table is not considered upright level`() {
        val tilt = TiltMath.computeTilt(gx = 0.1f, gy = 0.1f, gz = 9.8f)
        assertFalse(tilt.isLevel)
    }

    @Test
    fun `clockwise portrait tilt produces negative rollDeg so direct canvas rotate keeps horizon flat`() {
        // Tilting phone clockwise ~15 deg in portrait yields gx < 0, gy > 0
        val tilt = TiltMath.computeTilt(gx = -2.54f, gy = 9.47f, gz = 0f)
        assertFalse(tilt.isLevel)
        assertEquals(-15.0f, tilt.rollDeg, 0.3f)
    }
}
