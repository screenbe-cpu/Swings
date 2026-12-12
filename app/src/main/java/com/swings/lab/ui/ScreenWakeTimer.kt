package com.swings.lab.ui

enum class ScreenWakeMode(val timeoutMs: Long) {
    MIN_10(10 * 60_000L),
    MIN_30(30 * 60_000L),
    ALWAYS(Long.MAX_VALUE),
    SYSTEM(0L);

    fun next(): ScreenWakeMode {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

object ScreenWakeTimer {

    fun shouldKeepScreenOn(
        mode: ScreenWakeMode,
        lastActivityMs: Long,
        nowMs: Long
    ): Boolean {
        return when (mode) {
            ScreenWakeMode.SYSTEM -> false
            ScreenWakeMode.ALWAYS -> true
            ScreenWakeMode.MIN_10, ScreenWakeMode.MIN_30 -> {
                val elapsed = (nowMs - lastActivityMs).coerceAtLeast(0L)
                elapsed < mode.timeoutMs
            }
        }
    }
}
