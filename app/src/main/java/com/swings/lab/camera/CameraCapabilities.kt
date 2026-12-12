package com.swings.lab.camera

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.StreamConfigurationMap
import android.os.Build
import android.util.Range
import android.util.Size

data class CaptureMode(
    val width: Int,
    val height: Int,
    val targetFps: Int,
    val fpsRange: Range<Int>,
    val isHighSpeed: Boolean
) {
    val label: String
        get() = displayLabel("HS")

    fun displayLabel(highSpeedTag: String): String {
        val resTag = when {
            width == 3840 && height == 2160 -> "4K"
            width == 1920 && height == 1080 -> "1080p"
            width == 1280 && height == 720 -> "720p"
            else -> "${width}x${height}"
        }
        val hsTag = if (isHighSpeed) " ($highSpeedTag)" else ""
        return "$resTag ${targetFps}fps$hsTag"
    }
}

enum class ShutterPreset(val label: String, val exposureNs: Long?) {
    AUTO("Auto", null),
    S_1_500("1/500", 2_000_000L),
    S_1_1000("1/1000", 1_000_000L),
    S_1_2000("1/2000", 500_000L),
    S_1_4000("1/4000", 250_000L)
}

enum class IsoPreset(val label: String, val isoValue: Int?) {
    AUTO_MATCH("Auto-Match", null),
    ISO_200("200", 200),
    ISO_400("400", 400),
    ISO_800("800", 800),
    ISO_1600("1600", 1600),
    ISO_3200("3200", 3200);

    fun next(): IsoPreset {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

data class HighSpeedEntry(
    val size: Size,
    val fpsRanges: List<Range<Int>>
)

data class BackCameraDiagnostic(
    val cameraId: String,
    val hardwareLevel: String,
    val supportsHighSpeedCapability: Boolean,
    val supportsManualSensor: Boolean,
    val sensorOrientation: Int,
    val exposureRangeNs: Range<Long>?,
    val isoRange: Range<Int>?,
    val standardFpsRanges: List<Range<Int>>,
    val highSpeedEntries: List<HighSpeedEntry>,
    val selectableModes: List<CaptureMode>
)

data class CameraReport(
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val sdkInt: Int,
    val backCameras: List<BackCameraDiagnostic>,
    val primaryCamera: BackCameraDiagnostic?
)

object CameraProbe {

    fun probeBackCameras(context: Context): CameraReport {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val backDiagnostics = mutableListOf<BackCameraDiagnostic>()

        for (cameraId in manager.cameraIdList) {
            val chars = manager.getCameraCharacteristics(cameraId)
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            if (facing != CameraCharacteristics.LENS_FACING_BACK) continue

            val level = hardwareLevelName(chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL))
            val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
            val supportsHs = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO)
            val supportsManual = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
            val orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val stdFpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val hsEntries = extractHighSpeedEntries(map)
            val modes = buildSelectableModes(map, hsEntries, stdFpsRanges)

            backDiagnostics.add(
                BackCameraDiagnostic(
                    cameraId = cameraId,
                    hardwareLevel = level,
                    supportsHighSpeedCapability = supportsHs,
                    supportsManualSensor = supportsManual,
                    sensorOrientation = orientation,
                    exposureRangeNs = expRange,
                    isoRange = isoRange,
                    standardFpsRanges = stdFpsRanges,
                    highSpeedEntries = hsEntries,
                    selectableModes = modes
                )
            )
        }

        val primary = backDiagnostics.maxByOrNull { diag ->
            val maxHsFps = diag.selectableModes.filter { it.isHighSpeed }.maxOfOrNull { it.targetFps } ?: 0
            val maxStdFps = diag.selectableModes.maxOfOrNull { it.targetFps } ?: 0
            maxHsFps * 100 + maxStdFps
        } ?: backDiagnostics.firstOrNull()

        return CameraReport(
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            androidVersion = Build.VERSION.RELEASE ?: "unknown",
            sdkInt = Build.VERSION.SDK_INT,
            backCameras = backDiagnostics,
            primaryCamera = primary
        )
    }

    private fun extractHighSpeedEntries(map: StreamConfigurationMap?): List<HighSpeedEntry> {
        if (map == null) return emptyList()
        val sizes = runCatching { map.highSpeedVideoSizes }.getOrNull() ?: return emptyList()
        return sizes.mapNotNull { size ->
            val ranges = runCatching { map.getHighSpeedVideoFpsRangesFor(size) }.getOrNull()?.toList().orEmpty()
            if (ranges.isEmpty()) null else HighSpeedEntry(size, ranges)
        }.sortedByDescending { it.size.width * it.size.height }
    }

    private fun buildSelectableModes(
        map: StreamConfigurationMap?,
        hsEntries: List<HighSpeedEntry>,
        stdFpsRanges: List<Range<Int>>
    ): List<CaptureMode> {
        val result = mutableListOf<CaptureMode>()
        val seenKeys = mutableSetOf<String>()

        // 1. High-speed modes (prefer standard 16:9 1080p/720p when available; fixed-rate ranges first)
        val hasStandard16x9Hs = hsEntries.any {
            (it.size.width == 1920 && it.size.height == 1080) ||
                (it.size.width == 1280 && it.size.height == 720)
        }
        for (entry in hsEntries) {
            val w = entry.size.width
            val h = entry.size.height
            if (w < 1280 || h < 720) continue
            val isStandard16x9 = (w == 1920 && h == 1080) || (w == 1280 && h == 720)
            if (hasStandard16x9Hs && !isStandard16x9) continue
            val sortedRanges = entry.fpsRanges.sortedWith(
                compareByDescending<Range<Int>> { it.lower == it.upper }
                    .thenByDescending { it.upper }
            )
            for (range in sortedRanges) {
                if (range.upper < 60) continue
                // Prefer constant fps ranges for predictable MediaCodec timestamps, fallback to variable if none
                if (range.lower != range.upper && sortedRanges.any { it.lower == it.upper && it.upper == range.upper }) {
                    continue
                }
                val key = "HS_${w}x${h}_${range.upper}"
                if (seenKeys.add(key)) {
                    result.add(
                        CaptureMode(
                            width = w,
                            height = h,
                            targetFps = range.upper,
                            fpsRange = range,
                            isHighSpeed = true
                        )
                    )
                }
            }
        }

        // 2. Standard 60fps / 30fps modes
        val outputSizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        val preferredSizes = listOf(Size(1920, 1080), Size(1280, 720)).filter { target ->
            outputSizes.any { it.width == target.width && it.height == target.height }
        }.ifEmpty {
            outputSizes.filter { it.width in 640..1920 && it.height in 480..1080 }
                .sortedByDescending { it.width * it.height }
                .take(1)
        }

        val candidateStdFps = listOf(60, 30)
        for (size in preferredSizes) {
            for (fps in candidateStdFps) {
                val exact = stdFpsRanges.firstOrNull { it.lower == fps && it.upper == fps }
                    ?: stdFpsRanges.firstOrNull { it.upper == fps }
                if (exact != null) {
                    val key = "STD_${size.width}x${size.height}_${fps}"
                    if (seenKeys.add(key)) {
                        result.add(
                            CaptureMode(
                                width = size.width,
                                height = size.height,
                                targetFps = fps,
                                fpsRange = exact,
                                isHighSpeed = false
                            )
                        )
                    }
                }
            }
        }

        // Prioritize stable 1080p@120fps HS first, then 720p@240fps, 1080p@240fps, 720p@120fps, then 60/30fps
        val sorted = result.sortedWith(
            compareBy<CaptureMode> { modePriority(it) }
                .thenByDescending { it.targetFps }
                .thenByDescending { it.width * it.height }
        )

        if (sorted.isNotEmpty()) return sorted

        // Safe absolute fallback
        val fallbackRange = stdFpsRanges.firstOrNull() ?: Range(30, 30)
        return listOf(
            CaptureMode(
                width = 1280,
                height = 720,
                targetFps = fallbackRange.upper,
                fpsRange = fallbackRange,
                isHighSpeed = false
            )
        )
    }

    private fun modePriority(mode: CaptureMode): Int {
        if (!mode.isHighSpeed) return 100 - mode.targetFps
        return when {
            mode.width == 1920 && mode.height == 1080 && mode.targetFps == 120 -> 0
            mode.width == 1280 && mode.height == 720 && mode.targetFps == 240 -> 1
            mode.width == 1920 && mode.height == 1080 && mode.targetFps == 240 -> 2
            mode.width == 1280 && mode.height == 720 && mode.targetFps == 120 -> 3
            else -> 10
        }
    }

    private fun hardwareLevelName(level: Int?): String = when (level) {
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "UNKNOWN($level)"
    }
}
