package io.github.peerless2012.ass.media

/**
 * (Encore) How large to draw subtitles. Dialogue stands still, so it's drawn at the screen's full 1080p.
 * Karaoke and moving signs are a new picture every frame: they get 720p, or 540p if even that can't keep up.
 */
internal class RenderBudget(private val workers: Int) {
    private val ms = DoubleArray(WINDOW)
    private val moved = BooleanArray(WINDOW)
    private var n = 0
    private var calmSince: Long? = null
    private var animated = false
    private var slow = false

    val maxPixels get() = if (slow) 960 * 540 else if (animated) 1280 * 720 else 1920 * 1080
    /** Frames drawn ahead: heavy passages need the lead, and full-size frames take 8 MB each. */
    val ahead get() = if (maxPixels > 1280 * 720) 4 else 12

    /** One frame drawn in [took] ms; [changed] = not the same picture as before. True when the size should change. */
    fun note(took: Double, changed: Boolean, stepMs: Double, now: Long): Boolean {
        ms[n % WINDOW] = took; moved[n % WINDOW] = changed; n++
        if (n < WINDOW) return false
        val before = maxPixels
        val moving = moved.count { it }
        val behind = ms.average() / workers > stepMs * 0.9
        if (!animated) {
            if (moving > MOVING || behind) { animated = true; calmSince = null }
        } else {
            if (behind) slow = true
            calmSince = if (moving > CALM) null else calmSince ?: now
            // Not back up right away: a song has pauses between its lines.
            if (!slow && calmSince?.let { now - it > CALM_MS } == true) animated = false
        }
        if (maxPixels == before) return false
        n = 0
        return true
    }

    fun reset() { n = 0; calmSince = null; animated = false; slow = false }

    private companion object {
        const val WINDOW = 24
        // A new line of dialogue counts once per worker, so up to 8 in a second of quick talk.
        const val MOVING = 14
        const val CALM = 8
        const val CALM_MS = 8_000L
    }
}
