package io.github.peerless2012.ass.media

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import io.github.peerless2012.ass.Ass
import io.github.peerless2012.ass.AssFrame
import io.github.peerless2012.ass.AssRender
import io.github.peerless2012.ass.AssTexType
import io.github.peerless2012.ass.AssTrack
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.floor

/**
 * (Encore) Renders ASS subtitle frames ahead of playback on several cores.
 *
 * libass draws on one thread, and on a Fire TV stick's Cortex-A55 cores an effects-heavy karaoke
 * frame takes 70–140 ms against a 42 ms budget at 24 fps, so the overlay could only update ~9 times
 * a second. Subtitles at a given time are deterministic, so [workers] independent libass instances
 * (each with its own copy of the tracks and fonts) draw upcoming frames in parallel, and the overlay
 * shows whichever one matches the video's clock.
 */
class ParallelAssPool(private val workers: Int = 4, private val cacheMb: Int = 16) {

    /**
     * One subtitle frame, already merged into a single premultiplied ARGB image of the render size
     * ([bitmap] null = nothing on screen). The GL thread uploads it with one call instead of one
     * texture per glyph/blur/sprite (karaoke frames had ~300 of those, 50–90 ms of uploads).
     */
    class Composite(val bitmap: android.graphics.Bitmap?)

    private class Worker(index: Int) {
        // Normal priority: the GL overlay, the UI and the player's own threads come first.
        val thread = HandlerThread("AssPool-$index", Process.THREAD_PRIORITY_DEFAULT).apply { start() }
        val handler = Handler(thread.looper)
        /** Made on this worker's own thread: loading libass four times over held up the screen. */
        private val assDelegate = lazy { Ass() }
        val ass by assDelegate
        fun releaseAss() { if (assDelegate.isInitialized()) ass.release() }
        val tracks = HashMap<String, AssTrack>()
        var render: AssRender? = null
        val canvas = android.graphics.Canvas()
        /** This worker's last result: libass returns no images when a frame is unchanged from it. */
        @Volatile var last: Composite? = null
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    }

    /** Started when a file turns out to have styled subtitles (most plays don't need them). */
    @Volatile private var pool: List<Worker> = emptyList()
    private var released = false

    @Synchronized private fun start() {
        if (pool.isEmpty() && !released) pool = List(workers) { Worker(it) }
    }
    private val frames = ConcurrentHashMap<Long, Composite>()

    // Merged frames are recycled: allocating a 2–4 MB bitmap per frame churned the GC.
    private val lock = Any()
    private val spare = ArrayDeque<android.graphics.Bitmap>()
    @Volatile private var displayed: Composite? = null

    private fun obtain(w: Int, h: Int): android.graphics.Bitmap = synchronized(lock) {
        while (spare.isNotEmpty()) {
            val b = spare.removeFirst()
            if (b.width == w && b.height == h && !b.isRecycled) return b
            b.recycle()
        }
        null
    } ?: android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)

    private fun recycle(c: Composite?) {
        val b = c?.bitmap ?: return
        synchronized(lock) {
            if (c === displayed || frames.values.any { it === c } || pool.any { it.last === c }) return
            if (spare.size < budget.ahead / 2) spare.addLast(b) else b.recycle()
        }
    }

    /** The GL thread switched to [c]; the previous frame can be reused once nothing else holds it. */
    fun markDisplayed(c: Composite?) {
        val old = displayed
        displayed = c
        if (old !== c) recycle(old)
    }

    private fun evict(predicate: (Long) -> Boolean) {
        val removed = ArrayList<Composite>()
        synchronized(lock) {
            val it = frames.entries.iterator()
            while (it.hasNext()) { val e = it.next(); if (predicate(e.key)) { removed += e.value; it.remove() } }
        }
        removed.forEach { recycle(it) }
    }

    /** Merges libass's alpha images into one bitmap on this worker (Skia tints ALPHA_8 with the paint colour). */
    private fun Worker.compose(frame: AssFrame?): Composite {
        val images = frame?.images
        if (images.isNullOrEmpty() || frameW <= 0) return EMPTY
        val out = obtain(frameW, frameH)
        out.eraseColor(0)
        canvas.setBitmap(out)
        for (img in images) {
            val bmp = img.bitmap ?: continue
            val c = img.color
            paint.color = android.graphics.Color.argb(255 - (c and 0xFF), c ushr 24 and 0xFF, c ushr 16 and 0xFF, c ushr 8 and 0xFF)
            canvas.drawBitmap(bmp, img.x.toFloat(), img.y.toFloat(), paint)
            bmp.recycle() // free the native pixels now rather than at the next GC
        }
        canvas.setBitmap(null)
        return Composite(out)
    }
    private val scheduled = ConcurrentHashMap.newKeySet<Long>()
    private val generation = AtomicInteger()
    private var next = 0

    @Volatile private var selected: String? = null
    @Volatile private var storageW = 0
    @Volatile private var storageH = 0
    @Volatile private var frameW = 0
    @Volatile private var frameH = 0
    /** The overlay's own size, which the render size is fitted to. */
    @Volatile private var surfaceW = 0
    @Volatile private var surfaceH = 0
    private val budget = RenderBudget(workers)
    @Volatile private var stepMs = 1000.0 / 24
    @Volatile private var lastSlot = Long.MIN_VALUE

    // (Encore) Once-a-second stats in logcat (tag EncoreSubs), to see where time goes on a device.
    private val statRequests = AtomicInteger()
    private val statHits = AtomicInteger()
    private val statStale = AtomicInteger()
    private val statRendered = AtomicInteger()
    @Volatile private var statRenderNs = 0L
    @Volatile private var statImages = 0L
    @Volatile private var statPixels = 0L
    @Volatile var statDraws = 0
    @Volatile var statDrawNs = 0L
    @Volatile var statUploadNs = 0L
    @Volatile private var statSince = System.currentTimeMillis()

    private fun maybeLogStats() {
        val now = System.currentTimeMillis()
        if (now - statSince < 1000) return
        val secs = (now - statSince) / 1000.0
        val rendered = statRendered.getAndSet(0)
        val draws = statDraws
        Log.i("EncoreSubs", "req %d/s hit %d stale %d | rendered %.0f/s avg %.0f ms, %.0f imgs %.2f Mpx/frame | GL draws %.0f/s avg %.1f ms (upload %.1f) | %dx%d step %.1f".format(
            (statRequests.getAndSet(0) / secs).toInt(), statHits.getAndSet(0), statStale.getAndSet(0),
            rendered / secs, if (rendered > 0) statRenderNs / 1e6 / rendered else 0.0,
            if (rendered > 0) statImages.toDouble() / rendered else 0.0, if (rendered > 0) statPixels / 1e6 / rendered else 0.0,
            draws / secs, if (draws > 0) statDrawNs / 1e6 / draws else 0.0, if (draws > 0) statUploadNs / 1e6 / draws else 0.0,
            frameW, frameH, stepMs))
        val w0 = pool.firstOrNull() ?: return
        Log.i("EncoreSubs", "selected=$selected tracks=${w0.tracks.keys} events=${selected?.let { w0.tracks[it]?.getEvents()?.size }} render=${w0.render != null} storage=${storageW}x$storageH")
        statRenderNs = 0; statImages = 0; statPixels = 0; statDraws = 0; statDrawNs = 0; statUploadNs = 0
        statSince = now
    }

    private fun all(block: Worker.() -> Unit) = pool.forEach { w -> w.handler.post { runCatching { w.block() } } }

    private fun started(block: Worker.() -> Unit) { start(); all(block) }

    // MARK: Track data (mirrors what AssHandler's own libass instance gets)

    fun addFont(name: String, data: ByteArray) = started { ass.addFont(name, data) }

    fun createTrack(id: String, header: ByteArray?) = started {
        tracks[id] = ass.createTrack().also { t -> if (header != null && header.isNotEmpty()) t.readBuffer(header) }
        if (id == selected) attach()
    }

    fun readChunk(id: String?, start: Long, duration: Long, data: ByteArray, offset: Int, length: Int) {
        id ?: return
        val copy = data.copyOfRange(offset, offset + length)
        all { tracks[id]?.readChunk(start, duration, copy) }
        // A line arriving after its frames were drawn: draw those again.
        if (id == selected) invalidateFrom(start)
    }

    /** A whole subtitle file (external .ass), read into the track at once. */
    fun readBuffer(id: String?, data: ByteArray, offset: Int, length: Int) {
        id ?: return
        val copy = data.copyOfRange(offset, offset + length)
        all { tracks[id]?.readBuffer(copy) }
        if (id == selected) clear()
    }

    fun select(id: String?) {
        selected = id
        all { attach() }
        clear()
    }

    fun setStorageSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || (w == storageW && h == storageH)) return
        storageW = w; storageH = h
        all { render?.setStorageSize(w, h) }
        clear()
    }

    fun setSurfaceSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        surfaceW = w; surfaceH = h
        resize()
    }

    private fun resize() {
        if (surfaceW <= 0) return
        val (fw, fh) = fit(surfaceW, surfaceH)
        if (fw == frameW && fh == frameH) return
        frameW = fw; frameH = fh
        // The last picture is the old size, so "unchanged" mustn't bring it back.
        all { render?.setFrameSize(fw, fh); last = null }
        clear()
    }

    /** The video's frame rate, so frames are drawn for the times the video actually shows. */
    fun setFrameRate(fps: Float) { if (fps in 10f..120f) stepMs = 1000.0 / fps }

    val renderWidth get() = frameW
    val renderHeight get() = frameH

    private fun fit(w: Int, h: Int): Pair<Int, Int> {
        val px = w.toLong() * h
        val maxPixels = budget.maxPixels
        if (px <= maxPixels) return w to h
        val s = Math.sqrt(maxPixels.toDouble() / px)
        return (w * s).toInt() to (h * s).toInt()
    }

    private fun Worker.attach() {
        val id = selected
        val track = id?.let { tracks[it] }
        if (track == null) { render?.setTrack(null); return }
        val r = render ?: ass.createRender().also { render = it; it.setCacheLimit(1000, cacheMb) }
        if (storageW > 0) r.setStorageSize(storageW, storageH)
        if (frameW > 0) r.setFrameSize(frameW, frameH)
        r.setTrack(track)
    }

    // MARK: Frames

    private fun slotOf(timeMs: Long) = floor(timeMs / stepMs).toLong()

    /**
     * The frame to show at [timeMs] (video clock), or null for "nothing new to show yet". Schedules
     * the next few frames on the workers.
     */
    fun frameFor(timeMs: Long): Composite? {
        if (selected == null || frameW <= 0) return null
        val slot = slotOf(timeMs)
        // A seek (or a jump back): drop everything queued for the old position.
        if (lastSlot != Long.MIN_VALUE && (slot < lastSlot - 1 || slot > lastSlot + 24)) clear()
        lastSlot = slot
        statRequests.incrementAndGet()
        maybeLogStats()
        // Up to ~0.5 s ahead: light passages build a lead that heavy ones (2–3× slower) use up.
        val ahead = budget.ahead
        for (k in slot..slot + ahead) schedule(k)
        evict { it < slot - 2 }
        scheduled.removeAll { it < slot - 2 }
        frames[slot]?.let { statHits.incrementAndGet(); return it }
        statStale.incrementAndGet()
        // Not drawn yet: the newest earlier frame, so the overlay never blanks while it catches up.
        return frames.keys.filter { it < slot }.maxOrNull()?.let { frames[it] }
    }

    private fun schedule(slot: Long) {
        val pool = pool
        if (pool.isEmpty() || !scheduled.add(slot)) return
        val gen = generation.get()
        val w = pool[next]
        next = (next + 1) % workers
        w.handler.post {
            if (gen != generation.get() || slot < lastSlot - 1) { scheduled.remove(slot); return@post }
            val r = w.render ?: run { scheduled.remove(slot); return@post }
            val t0 = System.nanoTime()
            val frame = runCatching { r.renderFrame((slot * stepMs).toLong(), AssTexType.BITMAP_ALPHA) }.getOrNull()
            val imgCount = frame?.images?.size ?: 0
            val px = frame?.images?.sumOf { it.w.toLong() * it.h } ?: 0L
            // "Unchanged since this worker's previous frame": same picture as its last result.
            val unchanged = frame != null && frame.changed == 0 && w.last != null
            val composite = if (unchanged) w.last!! else runCatching { w.compose(frame) }.getOrDefault(EMPTY)
            val previous = w.last
            w.last = composite
            if (previous !== composite) recycle(previous)
            val ns = System.nanoTime() - t0
            noteRendered(ns / 1e6, changed = !unchanged && imgCount > 0)
            statRendered.incrementAndGet(); statRenderNs += ns
            statImages += imgCount; statPixels += px
            if (gen == generation.get()) frames.put(slot, composite)?.let { recycle(it) } else recycle(composite)
        }
    }

    @Synchronized private fun noteRendered(ms: Double, changed: Boolean) {
        if (!budget.note(ms, changed, stepMs, System.currentTimeMillis())) return
        Log.i("ParallelAssPool", "Render size now ≤ ${budget.maxPixels} px")
        resize()
    }

    private fun invalidateFrom(startMs: Long) {
        val from = slotOf(startMs)
        evict { it >= from }
        scheduled.removeAll { it >= from }
    }

    fun clear() {
        generation.incrementAndGet()
        evict { true }
        scheduled.clear()
        lastSlot = Long.MIN_VALUE
    }

    /** New media: forget tracks and fonts. */
    fun reset() {
        selected = null
        clear()
        all {
            render?.setTrack(null)
            tracks.values.forEach { it.release() }
            tracks.clear()
            ass.clearFont()
        }
        budget.reset()
        resize()
    }

    fun release() {
        clear()
        synchronized(lock) { spare.forEach { it.recycle() }; spare.clear() }
        val stopping = synchronized(this) { released = true; pool.also { pool = emptyList() } }
        stopping.forEach { w ->
            w.handler.post {
                runCatching {
                    w.render?.release(); w.tracks.values.forEach { it.release() }; w.releaseAss()
                }
                w.thread.quitSafely()
            }
        }
    }

    companion object {
        /** "Nothing on screen at this time" (distinct from "not drawn yet"). */
        val EMPTY = Composite(null)
    }
}
