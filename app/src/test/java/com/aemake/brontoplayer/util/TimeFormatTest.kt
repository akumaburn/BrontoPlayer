package com.aemake.brontoplayer.util

import org.junit.Assert.assertEquals
import org.junit.Test

class TimeFormatTest {

    @Test
    fun `durations show hours only when needed`() {
        assertEquals("0:00", formatDuration(-5L))
        assertEquals("1:05", formatDuration(65_000L))
        assertEquals("2:03:04", formatDuration(7_384_000L))
    }

    @Test
    fun `remaining time is compact`() {
        assertEquals("0s", formatRemaining(0L))
        assertEquals("45s", formatRemaining(45_000L))
        assertEquals("12m", formatRemaining(720_000L))
        assertEquals("1h 5m", formatRemaining(3_900_000L))
    }

    @Test
    fun `speeds drop trailing zeros`() {
        assertEquals("1x", formatSpeed(1f))
        assertEquals("1.25x", formatSpeed(1.25f))
        assertEquals("1.5x", formatSpeed(1.5f))
    }
}
