package com.swings.lab.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenWakeTimerTest {

    @Test
    fun `respects 10m and 30m inactivity timeouts`() {
        val t0 = 1_000_000L
        assertTrue(ScreenWakeTimer.shouldKeepScreenOn(ScreenWakeMode.MIN_10, t0, t0 + 599_999L))
        assertFalse(ScreenWakeTimer.shouldKeepScreenOn(ScreenWakeMode.MIN_10, t0, t0 + 600_000L))

        assertTrue(ScreenWakeTimer.shouldKeepScreenOn(ScreenWakeMode.MIN_30, t0, t0 + 1_799_999L))
        assertFalse(ScreenWakeTimer.shouldKeepScreenOn(ScreenWakeMode.MIN_30, t0, t0 + 1_800_000L))
    }

    @Test
    fun `always and system modes ignore elapsed time`() {
        val t0 = 1_000L
        assertTrue(ScreenWakeTimer.shouldKeepScreenOn(ScreenWakeMode.ALWAYS, t0, t0 + 10_000_000L))
        assertFalse(ScreenWakeTimer.shouldKeepScreenOn(ScreenWakeMode.SYSTEM, t0, t0))
    }
}
