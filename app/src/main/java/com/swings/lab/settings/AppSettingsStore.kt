package com.swings.lab.settings

import android.content.Context
import com.swings.lab.camera.CaptureMode
import com.swings.lab.camera.IsoPreset
import com.swings.lab.camera.ShutterPreset
import com.swings.lab.ui.ScreenWakeMode

data class AppSettings(
    val cameraId: String? = null,
    val modeKey: String? = null,
    val shutterName: String = ShutterPreset.AUTO.name,
    val isoName: String = IsoPreset.AUTO_MATCH.name,
    val slowMoEnabled: Boolean = true,
    val wakeModeName: String = ScreenWakeMode.MIN_10.name,
    val speedSliderProgress: Int = 13,
    val audioThreshold: Int = 35
)

object AppSettingsStore {

    private const val PREFS_NAME = "swings_settings"
    private const val KEY_CAMERA_ID = "camera_id"
    private const val KEY_MODE_KEY = "mode_key"
    private const val KEY_SHUTTER = "shutter_name"
    private const val KEY_ISO = "iso_name"
    private const val KEY_SLOW_MO = "slow_mo_enabled"
    private const val KEY_WAKE_MODE = "wake_mode_name"
    private const val KEY_SPEED_SLIDER = "speed_slider_progress"
    private const val KEY_AUDIO_THRESHOLD = "audio_threshold"

    fun sanitize(raw: AppSettings): AppSettings {
        val validShutter = ShutterPreset.entries.firstOrNull { it.name == raw.shutterName }?.name
            ?: ShutterPreset.AUTO.name
        val validIso = IsoPreset.entries.firstOrNull { it.name == raw.isoName }?.name
            ?: IsoPreset.AUTO_MATCH.name
        val validWake = ScreenWakeMode.entries.firstOrNull { it.name == raw.wakeModeName }?.name
            ?: ScreenWakeMode.MIN_10.name
        return raw.copy(
            shutterName = validShutter,
            isoName = validIso,
            wakeModeName = validWake,
            speedSliderProgress = raw.speedSliderProgress.coerceIn(8, 60),
            audioThreshold = raw.audioThreshold.coerceIn(10, 95)
        )
    }

    fun modeStorageKey(mode: CaptureMode): String {
        return "${mode.width}x${mode.height}_${mode.targetFps}_${mode.isHighSpeed}"
    }

    fun load(context: Context): AppSettings {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sanitize(
            AppSettings(
                cameraId = prefs.getString(KEY_CAMERA_ID, null),
                modeKey = prefs.getString(KEY_MODE_KEY, null),
                shutterName = prefs.getString(KEY_SHUTTER, ShutterPreset.AUTO.name) ?: ShutterPreset.AUTO.name,
                isoName = prefs.getString(KEY_ISO, IsoPreset.AUTO_MATCH.name) ?: IsoPreset.AUTO_MATCH.name,
                slowMoEnabled = prefs.getBoolean(KEY_SLOW_MO, true),
                wakeModeName = prefs.getString(KEY_WAKE_MODE, ScreenWakeMode.MIN_10.name) ?: ScreenWakeMode.MIN_10.name,
                speedSliderProgress = prefs.getInt(KEY_SPEED_SLIDER, 13),
                audioThreshold = prefs.getInt(KEY_AUDIO_THRESHOLD, 35)
            )
        )
    }

    fun save(context: Context, settings: AppSettings) {
        val clean = sanitize(settings)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_CAMERA_ID, clean.cameraId)
            .putString(KEY_MODE_KEY, clean.modeKey)
            .putString(KEY_SHUTTER, clean.shutterName)
            .putString(KEY_ISO, clean.isoName)
            .putBoolean(KEY_SLOW_MO, clean.slowMoEnabled)
            .putString(KEY_WAKE_MODE, clean.wakeModeName)
            .putInt(KEY_SPEED_SLIDER, clean.speedSliderProgress)
            .putInt(KEY_AUDIO_THRESHOLD, clean.audioThreshold)
            .apply()
    }
}
