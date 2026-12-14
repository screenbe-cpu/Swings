package com.swings.lab.settings

import com.swings.lab.camera.IsoPreset
import com.swings.lab.camera.ShutterPreset
import com.swings.lab.ui.ScreenWakeMode
import org.junit.Assert.assertEquals
import org.junit.Test

class AppSettingsStoreTest {

    @Test
    fun `sanitize clamps slider bounds and falls back invalid enum names`() {
        val dirty = AppSettings(
            cameraId = "2",
            modeKey = "1920x1080_120_true",
            shutterName = "INVALID_SHUTTER",
            isoName = "INVALID_ISO",
            slowMoEnabled = false,
            wakeModeName = "INVALID_WAKE",
            speedSliderProgress = 999,
            audioThreshold = -5
        )
        val clean = AppSettingsStore.sanitize(dirty)
        assertEquals(ShutterPreset.AUTO.name, clean.shutterName)
        assertEquals(IsoPreset.AUTO_MATCH.name, clean.isoName)
        assertEquals(ScreenWakeMode.MIN_10.name, clean.wakeModeName)
        assertEquals(60, clean.speedSliderProgress)
        assertEquals(10, clean.audioThreshold)
        assertEquals("2", clean.cameraId)
    }
}
