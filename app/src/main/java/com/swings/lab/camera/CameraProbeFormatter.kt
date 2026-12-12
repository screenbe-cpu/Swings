package com.swings.lab.camera

object CameraProbeFormatter {

    fun format(report: CameraReport): String {
        val sb = StringBuilder()
        sb.appendLine("=== Swings Lab Camera2 진단 리포트 ===")
        sb.appendLine("기기: ${report.manufacturer} ${report.model}")
        sb.appendLine("안드로이드: ${report.androidVersion} (SDK ${report.sdkInt})")
        sb.appendLine("후면 카메라 수: ${report.backCameras.size}")
        sb.appendLine()

        for (cam in report.backCameras) {
            val isPrimary = report.primaryCamera?.cameraId == cam.cameraId
            sb.appendLine("--- 카메라 ID: ${cam.cameraId}${if (isPrimary) " [선택됨]" else ""} ---")
            sb.appendLine("하드웨어 레벨 (Hardware Level): ${cam.hardwareLevel}")
            sb.appendLine("고속 촬영 지원 (CONSTRAINED_HIGH_SPEED_VIDEO): ${yesNo(cam.supportsHighSpeedCapability)}")
            sb.appendLine("수동 센서 제어 (MANUAL_SENSOR): ${yesNo(cam.supportsManualSensor)}")
            sb.appendLine("센서 회전 각도 (Sensor Orientation): ${cam.sensorOrientation}°")
            sb.appendLine(
                "셔터 노출 범위 (Exposure): " + (cam.exposureRangeNs?.let {
                    "${formatShutter(it.lower)} ~ ${formatShutter(it.upper)} (${it.lower}..${it.upper} ns)"
                } ?: "지원 안 함")
            )
            sb.appendLine(
                "ISO 범위: " + (cam.isoRange?.let { "${it.lower} ~ ${it.upper}" } ?: "지원 안 함")
            )
            sb.appendLine("일반 FPS 범위: ${cam.standardFpsRanges.joinToString(", ") { "[${it.lower}-${it.upper}]" }}")

            if (cam.highSpeedEntries.isEmpty()) {
                sb.appendLine("고속 촬영 해상도: 없음 (서드파티 Camera2 고속 촬영 미개방)")
            } else {
                sb.appendLine("고속 촬영 지원 해상도 (High-Speed):")
                for (entry in cam.highSpeedEntries) {
                    val rangesText = entry.fpsRanges.joinToString(", ") { "[${it.lower}-${it.upper}]" }
                    sb.appendLine("  - ${entry.size.width}x${entry.size.height}: $rangesText")
                }
            }
            sb.appendLine("선택 가능 모드 (${cam.selectableModes.size}): ${cam.selectableModes.joinToString(" | ") { it.displayLabel("고속") }}")
            sb.appendLine()
        }

        return sb.toString().trimEnd()
    }

    fun formatShutter(exposureNs: Long): String {
        if (exposureNs <= 0L) return "--"
        val denom = (1_000_000_000.0 / exposureNs).toInt()
        return if (denom >= 2) "1/${denom}s" else String.format("%.2fs", exposureNs / 1_000_000_000.0)
    }

    private fun yesNo(value: Boolean): String = if (value) "지원 (true)" else "미지원 (false)"
}
