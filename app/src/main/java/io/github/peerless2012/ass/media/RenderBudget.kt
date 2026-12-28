package io.github.peerless2012.ass.media

import kotlin.math.ceil

/**
 * (Encore) How often to draw subtitles when a passage is too heavy for the TV. The size never changes:
 * text is always drawn at the screen's full 1080p. Songs with a lot of effects get a new picture every
 * second or third video frame instead, only while they last.
 */
internal class RenderBudget(private val workers: Int) {
    private val ms = DoubleArray(WINDOW)
    private var n = 0
    private var late = 0

    /** A picture for every [stride]th video frame. */
    @Volatile var stride = 1; private set

    /** One picture drawn in [took] ms; [wasLate] = the video had already got there. True when [stride] changed. */
    @Synchronized fun note(took: Double, wasLate: Boolean, stepMs: Double): Boolean {
        ms[n++] = took
        if (wasLate) late++
        if (n < WINDOW) return false
        // Video frames that go by while one picture is drawn, shared between the workers.
        val load = ms.average() / workers / stepMs
        val before = stride
        if (stride < MAX && late > WINDOW / 3 && load > stride * 0.9) stride = ceil(load).toInt().coerceIn(stride + 1, MAX)
        else while (stride > 1 && load < (stride - 1) * 0.75) stride--
        n = 0; late = 0
        return stride != before
    }

    @Synchronized fun reset() { n = 0; late = 0; stride = 1 }

    private companion object { const val WINDOW = 12; const val MAX = 3 }
}

/** (Encore) A box on the picture, edges in pixels ([right] and [bottom] just outside it). */
internal data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

/**
 * (Encore) The parts of a [w]x[h] picture that have something on them: bands one above the other (a song
 * at the top, dialogue at the bottom), each a little larger than what's in it. Everything else is left out.
 */
internal fun bandsOf(images: List<Box>, w: Int, h: Int): List<Box> {
    val out = ArrayList<Box>()
    for (b in images.sortedBy { it.top }) {
        if (b.width <= 0 || b.height <= 0) continue
        val last = out.lastOrNull()
        if (last != null && b.top <= last.bottom + GAP) out[out.lastIndex] =
            Box(minOf(last.left, b.left), last.top, maxOf(last.right, b.right), maxOf(last.bottom, b.bottom))
        else out += b
    }
    // Sizes in steps, so a line that grows a little can reuse the last picture's memory.
    return out.mapNotNull { b ->
        val l = (b.left - 2).coerceIn(0, w); val t = (b.top - 2).coerceIn(0, h)
        val r = minOf(w, l + (b.right + 2 - l + STEP - 1) / STEP * STEP); val e = minOf(h, t + (b.bottom + 2 - t + STEP - 1) / STEP * STEP)
        Box(l, t, r, e).takeIf { it.width > 0 && it.height > 0 }
    }
}
private const val GAP = 48
private const val STEP = 64
