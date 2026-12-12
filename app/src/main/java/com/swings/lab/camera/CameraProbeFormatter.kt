package com.swings.lab.camera

object CameraProbeFormatter {

    fun format(report: CameraReport): String {
        val sb = StringBuilder()
        sb.appendLine("=== Swings Lab Camera2 Report ===")
        sb.appendLine("Device: ${report.manufacturer} ${report.model}")
        sb.appendLine("Android: ${report.androidVersion} (SDK ${report.sdkInt})")
        sb.appendLine("Back Cameras Found: ${report.backCameras.size}")
        sb.appendLine()

        for (cam in report.backCameras) {
            val isPrimary = report.primaryCamera?.cameraId == cam.cameraId
            sb.appendLine("--- Camera ID: ${cam.cameraId}${if (isPrimary) " [SELECTED]" else ""} ---")
            sb.appendLine("Hardware Level: ${cam.hardwareLevel}")
            sb.appendLine("CONSTRAINED_HIGH_SPEED_VIDEO: ${cam.supportsHighSpeedCapability}")
            sb.appendLine("MANUAL_SENSOR: ${cam.supportsManualSensor}")
            sb.appendLine("Sensor Orientation: ${cam.sensorOrientation} deg")
            sb.appendLine(
                "Exposure Range: " + (cam.exposureRangeNs?.let {
                    "${formatShutter(it.lower)} ~ ${formatShutter(it.upper)} (${it.lower}..${it.upper} ns)"
                } ?: "N/A")
            )
            sb.appendLine(
                "ISO Range: " + (cam.isoRange?.let { "${it.lower} ~ ${it.upper}" } ?: "N/A")
            )
            sb.appendLine("Standard FPS Ranges: ${cam.standardFpsRanges.joinToString(", ") { "[${it.lower}-${it.upper}]" }}")

            if (cam.highSpeedEntries.isEmpty()) {
                sb.appendLine("High-Speed Video Sizes: NONE (3rd-party Camera2 restricted)")
            } else {
                sb.appendLine("High-Speed Video Sizes:")
                for (entry in cam.highSpeedEntries) {
                    val rangesText = entry.fpsRanges.joinToString(", ") { "[${it.lower}-${it.upper}]" }
                    sb.appendLine("  - ${entry.size.width}x${entry.size.height}: $rangesText")
                }
            }
            sb.appendLine("Selectable Modes (${cam.selectableModes.size}): ${cam.selectableModes.joinToString(" | ") { it.label }}")
            sb.appendLine()
        }

        return sb.toString().trimEnd()
    }

    fun formatShutter(exposureNs: Long): String {
        if (exposureNs <= 0L) return "--"
        val denom = (1_000_000_000.0 / exposureNs).toInt()
        return if (denom >= 2) "1/${denom}s" else String.format("%.2fs", exposureNs / 1_000_000_000.0)
    }
}
