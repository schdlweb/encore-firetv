package io.github.peerless2012.ass.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderBudgetChecks {
    private val step = 1000.0 / 24
    private fun RenderBudget.run(ms: Double, late: Boolean, times: Int = 12) = repeat(times) { note(ms, late, step) }

    @Test fun `a picture for every video frame unless they come late`() {
        val b = RenderBudget(4)
        b.run(100.0, late = false, times = 48); assertEquals(1, b.stride)
        b.run(300.0, late = false); assertEquals("slow, but still in time", 1, b.stride)
        b.run(20.0, late = true); assertEquals("late for another reason (a seek)", 1, b.stride)
    }

    @Test fun `a heavy song is drawn less often, and dialogue after it at once at the full rate`() {
        val b = RenderBudget(4)
        b.run(250.0, late = true); assertEquals(2, b.stride)
        b.run(2000.0, late = true); assertEquals("never fewer than every third", 3, b.stride)
        b.run(2000.0, late = true); assertEquals(3, b.stride)
        b.run(3.0, late = false); assertEquals(1, b.stride)
    }

    @Test fun `doesn't flicker between rates`() {
        val b = RenderBudget(4)
        b.run(180.0, late = true); assertEquals(2, b.stride)
        repeat(10) { b.run(150.0, late = false); assertEquals(2, b.stride) }
        b.run(110.0, late = false); assertEquals(1, b.stride)
    }

    @Test fun `only where there's something on the picture`() {
        val song = List(20) { Box(300 + it * 50, 60, 345 + it * 50, 130) }
        val line = Box(500, 950, 1400, 1020)
        val bands = bandsOf(song + line, 1920, 1080)
        assertEquals(2, bands.size)
        for (b in song + line) assertTrue("$b", bands.any { it.left <= b.left && it.top <= b.top && it.right >= b.right && it.bottom >= b.bottom })
        assertTrue(bands.sumOf { it.width * it.height } < 1920 * 1080 / 5)
        assertFalse("bands don't overlap", bands[0].bottom > bands[1].top)
    }

    @Test fun `stays inside the picture`() {
        val bands = bandsOf(listOf(Box(-40, -10, 2000, 30), Box(1900, 1070, 1990, 1100), Box(5, 5, 5, 9), Box(-90, 500, -10, 540)), 1920, 1080)
        for (b in bands) assertTrue("$b", b.left >= 0 && b.top >= 0 && b.right <= 1920 && b.bottom <= 1080 && b.width > 0 && b.height > 0)
        assertEquals(emptyList<Box>(), bandsOf(emptyList(), 1920, 1080))
    }
}
