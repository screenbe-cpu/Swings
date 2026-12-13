package com.swings.lab.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateVersionCheckerTest {

    @Test
    fun `parses valid version json with Korean notes and escaped quotes`() {
        val json = """
            {
              "versionCode": 12,
              "versionName": "0.3.12",
              "commit": "a1b2c3d",
              "builtAt": "2026-12-12T13:00:00Z",
              "apkUrl": "https://github.com/screenbe-cpu/Swings/releases/latest/download/SwingsLab-debug.apk",
              "apkSizeBytes": 32505856,
              "notes": "프리징 수정 및 \"인앱 업데이트\" 추가"
            }
        """.trimIndent()

        val info = UpdateVersionChecker.parseVersionJson(json)
        assertNotNull(info)
        assertEquals(12, info!!.versionCode)
        assertEquals("0.3.12", info.versionName)
        assertEquals("a1b2c3d", info.commit)
        assertEquals(32505856L, info.apkSizeBytes)
        assertEquals("프리징 수정 및 \"인앱 업데이트\" 추가", info.notes)
        assertTrue(info.apkUrl.endsWith("SwingsLab-debug.apk"))
    }

    @Test
    fun `respects 6 hour auto check cooldown and dismissed version policy`() {
        val t0 = 1_000_000_000L
        assertTrue(UpdateVersionChecker.shouldRunAutoCheck(0L, t0))
        assertFalse(UpdateVersionChecker.shouldRunAutoCheck(t0, t0 + 3_600_000L))
        assertTrue(UpdateVersionChecker.shouldRunAutoCheck(t0, t0 + UpdateVersionChecker.AUTO_CHECK_COOLDOWN_MS))

        assertFalse(UpdateVersionChecker.shouldPromptAutoUpdate(remoteVersionCode = 12, dismissedVersionCode = 12))
        assertTrue(UpdateVersionChecker.shouldPromptAutoUpdate(remoteVersionCode = 13, dismissedVersionCode = 12))
    }

    @Test
    fun `detects newer versionCode or newer commit on same versionCode`() {
        val remote = RemoteVersionInfo(
            versionCode = 10,
            versionName = "0.2.10",
            commit = "deadbee",
            builtAt = "2026-12-12T13:00:00Z",
            apkUrl = "https://example.com/app.apk",
            notes = "test"
        )

        assertTrue(UpdateVersionChecker.isUpdateAvailable(9, "1111111", remote))
        assertTrue(UpdateVersionChecker.isUpdateAvailable(10, "1111111", remote))
        assertFalse(UpdateVersionChecker.isUpdateAvailable(10, "deadbee", remote))
        assertFalse(UpdateVersionChecker.isUpdateAvailable(11, "1111111", remote))
    }

    @Test
    fun `returns null on malformed or incomplete json`() {
        assertNull(UpdateVersionChecker.parseVersionJson("not json"))
        assertNull(UpdateVersionChecker.parseVersionJson("{\"versionCode\": 5}"))
    }
}
