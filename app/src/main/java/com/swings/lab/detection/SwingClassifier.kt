package com.swings.lab.detection

enum class SwingType {
    REAL_SHOT,
    PRACTICE_SWING
}

data class ClassifiedSwing(
    val type: SwingType,
    val motion: SwingMotionEvent,
    val matchedImpact: AudioImpactEvent?
)

object SwingClassifier {

    fun classify(
        motion: SwingMotionEvent,
        recentImpacts: List<AudioImpactEvent>,
        audioThreshold: Float,
        preWindowMs: Long = 100L,
        postWindowMs: Long = 200L
    ): ClassifiedSwing {
        val windowStart = motion.startMs - preWindowMs
        val windowEnd = motion.endMs + postWindowMs

        val bestMatch = recentImpacts
            .filter { it.timestampMs in windowStart..windowEnd && it.score >= audioThreshold }
            .maxByOrNull { it.score }

        val type = if (bestMatch != null) SwingType.REAL_SHOT else SwingType.PRACTICE_SWING
        return ClassifiedSwing(
            type = type,
            motion = motion,
            matchedImpact = bestMatch
        )
    }
}
