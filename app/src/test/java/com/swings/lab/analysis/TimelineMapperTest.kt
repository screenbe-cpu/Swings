package com.swings.lab.analysis

import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineMapperTest {

    @Test
    fun `passes through timestamps directly when durations match within 5 percent`() {
        assertEquals(2500L, TimelineMapper.mapPlayerToAnalysisMs(2500L, 10_200L, 10_000L))
        assertEquals(9900L, TimelineMapper.mapPlayerToAnalysisMs(9900L, 9_800L, 10_000L))
    }

    @Test
    fun `linearly scales timestamps when 4x slow-mo container duration differs from decoded pts`() {
        assertEquals(
            2000L,
            TimelineMapper.mapPlayerToAnalysisMs(
                playerPosMs = 8000L,
                playerDurationMs = 16_000L,
                analysisDurationMs = 4000L
            )
        )
        assertEquals(
            1000L,
            TimelineMapper.mapPlayerToAnalysisMs(
                playerPosMs = 4000L,
                playerDurationMs = 16_000L,
                analysisDurationMs = 4000L
            )
        )
    }

    @Test
    fun `linearly scales reverse mismatch and clamps out-of-range or zero durations`() {
        assertEquals(
            8000L,
            TimelineMapper.mapPlayerToAnalysisMs(
                playerPosMs = 2000L,
                playerDurationMs = 4000L,
                analysisDurationMs = 16_000L
            )
        )
        assertEquals(0L, TimelineMapper.mapPlayerToAnalysisMs(-250L, 16_000L, 4000L))
        assertEquals(4000L, TimelineMapper.mapPlayerToAnalysisMs(20_000L, 16_000L, 4000L))
        assertEquals(1234L, TimelineMapper.mapPlayerToAnalysisMs(1234L, 0L, 4000L))
        assertEquals(1234L, TimelineMapper.mapPlayerToAnalysisMs(1234L, 4000L, 0L))
    }
}
