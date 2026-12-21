package io.github.peerless2012.ass.media

import org.junit.Assert.assertEquals
import org.junit.Test

class RenderBudgetChecks {
    private val full = 1920 * 1080; private val hd = 1280 * 720; private val low = 960 * 540
    private var now = 0L
    /** [seconds] at 24 fps, with [changed] of every 24 frames a new picture. */
    private fun RenderBudget.run(seconds: Int, changed: Int, ms: Double = 5.0) =
        repeat(seconds * 24) { now += 42; note(ms, it % 24 < changed, 41.7, now) }

    @Test fun dialogueStaysSharp() {
        val b = RenderBudget(4)
        b.run(60, changed = 8)
        assertEquals(full, b.maxPixels); assertEquals(4, b.ahead)
    }

    @Test fun karaokeGivesWayAndComesBack() {
        val b = RenderBudget(4)
        b.run(2, changed = 24, ms = 60.0)
        assertEquals(hd, b.maxPixels); assertEquals(12, b.ahead)
        b.run(3, changed = 0); b.run(2, changed = 24) // a pause between lines
        assertEquals(hd, b.maxPixels)
        b.run(12, changed = 4)
        assertEquals(full, b.maxPixels)
    }

    @Test fun tooSlowEvenAt720() {
        val b = RenderBudget(4)
        b.run(4, changed = 24, ms = 200.0)
        assertEquals(low, b.maxPixels)
        b.run(20, changed = 0)
        assertEquals("it stays there for this video", low, b.maxPixels)
        b.reset(); assertEquals(full, b.maxPixels)
    }
}
