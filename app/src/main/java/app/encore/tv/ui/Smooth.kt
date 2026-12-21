// The held ▲/▼ glide is adapted from NuvioTV's DpadVerticalFastScroll (https://github.com/NuvioMedia/NuvioTV,
// commit db97ed1), GPL-3.0. See THIRD_PARTY.md. Encore's changes: the landing row is picked by position and
// pinned near the top, always further along the way you were going; and single steps share one motion.
package app.encore.tv.ui

import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp

/** How fast a held ▲/▼ moves the page. */
const val GLIDE_DP_PER_SECOND = 3200f
/** How firmly the page heads for the focused row: it eases off, and is there in about 0.4 s. */
private const val PULL = 13f

/**
 * Keeps a page's focused row in one place near the top, and turns a held ▲/▼ into a glide: the page
 * moves at a steady speed while focus stays put, and the row it stops at gets focus on release.
 * (Stepping focus row by row while held restarted the scroll animation, and redrew two rows' cards,
 * at every repeat.)
 */
class RowGlide(
    private val list: LazyListState,
    private val pinPx: Int,
    private val pxPerSecond: Float,
    private val scope: CoroutineScope,
) {
    private val glidingState = mutableStateOf(false)
    val gliding: State<Boolean> get() = glidingState
    /** Gliding, or settling after a press. */
    val moving: Boolean get() = glidingState.value || list.isScrollInProgress

    private val rows = HashMap<Any, FocusRequester>()
    /** The row with focus now, and the last one that had it. */
    private var focusedKey: Any? = null
    private var lastKey: Any? = null
    private var lastIndex = 0

    private var job: Job? = null
    private var watchdog: Job? = null
    private var sign = 0
    private var glidedThisHold = false

    /** The motion towards the focused row, kept going from press to press. */
    private var follow: Job? = null
    private var arrived = true
    private var velocity = 0f
    private var targetKey: Any? = null
    private var targetIndex = 0

    /** For each row's outermost box. */
    fun row(key: Any, index: Int): Modifier = Modifier
        .focusRequester(rows.getOrPut(key) { FocusRequester() })
        .onFocusChanged {
            if (it.hasFocus) {
                focusedKey = key; lastKey = key; lastIndex = index
                if (!glidingState.value) pin(key, index)
            } else if (focusedKey == key) focusedKey = null
        }
        .focusGroup()

    /**
     * Moves the page until the row is in its place. A press that comes while the page is still moving
     * only changes where it's heading, so quick presses run together into one motion like the held
     * glide's, instead of stopping and starting at every row.
     */
    private fun pin(key: Any, index: Int) {
        targetKey = key; targetIndex = index
        if (!arrived && follow?.isActive == true) return
        arrived = false
        follow = scope.launch {
            var lost = false
            // At this priority, the (zero-length) scroll Compose starts whenever focus moves can't cut it short.
            list.scroll(MutatePriority.UserInput) {
                var last = 0L
                while (true) {
                    val now = withFrameNanos { it }
                    // After a long frame it carries on smoothly rather than leaping to catch up.
                    val dt = if (last == 0L) 1 / 60f else ((now - last) / 1e9f).coerceIn(0f, 0.034f)
                    last = now
                    val shown = list.layoutInfo.visibleItemsInfo
                    val row = shown.firstOrNull { it.key == targetKey }
                    val left = if (row != null) (row.offset - pinPx).toFloat() else {
                        // Not laid out yet: about where it must be, until it turns up.
                        if (shown.size < 2) { lost = true; break }
                        val a = shown.first(); val b = shown.last()
                        a.offset + (targetIndex - a.index) * (b.offset - a.offset).toFloat() / (b.index - a.index) - pinPx
                    }
                    if (abs(left) < 1f) break
                    // Never faster than it can ease off from, so it can't run past the row and come back.
                    velocity = if (velocity * left < 0) 0f else velocity.coerceIn(-PULL * abs(left), PULL * abs(left))
                    val c = velocity - PULL * left
                    val ease = exp(-PULL * dt)
                    val step = left + (c * dt - left) * ease
                    velocity = (velocity - PULL * c * dt) * ease
                    val nearly = abs(left - step) < 1f
                    val moved = scrollBy(if (nearly) left else step)
                    if (nearly || (abs(step) >= 1f && moved == 0f)) break // there, or the page ends here
                }
                velocity = 0f
                arrived = true
            }
            if (lost) list.animateScrollToItem(targetIndex, -pinPx)
        }
    }

    /** Ends any motion, so something else can scroll the page. */
    suspend fun still() { follow?.cancelAndJoin(); arrived = true; velocity = 0f }

    /** The row focus is on, or was on last. */
    fun isLast(key: Any) = lastKey == key
    /** Nothing has had focus yet. */
    val untouched get() = lastKey == null

    /** Back to the row that last had focus (from the sidebar), or the nearest one if that's gone. */
    fun returnFocus() {
        val nearest = list.layoutInfo.visibleItemsInfo.filter { it.key in rows }.sortedBy { abs(it.offset - pinPx) }.map { it.key }
        // A row that's no longer on screen would drag the page back to it.
        for (key in (listOfNotNull(lastKey?.takeIf { it in nearest }) + nearest).distinct()) {
            if (runCatching { rows[key]?.requestFocus() }.getOrNull() == true) return
        }
    }

    /** How many rows away from the focused one, so nearer rows are finished first after a glide. */
    fun distance(index: Int): Int = abs(index - lastIndex)

    /** For the LazyColumn. */
    val keys: Modifier = Modifier.onPreviewKeyEvent { handle(it.nativeKeyEvent) }

    private fun handle(e: AndroidKeyEvent): Boolean {
        val direction = when (e.keyCode) {
            AndroidKeyEvent.KEYCODE_DPAD_UP -> -1
            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> 1
            else -> { if (glidingState.value && e.action == AndroidKeyEvent.ACTION_DOWN) stop(); return false }
        }
        if (e.action == AndroidKeyEvent.ACTION_UP) { stop(); return false }
        if (e.action != AndroidKeyEvent.ACTION_DOWN) return false
        // The first press moves focus one row, as always.
        if (e.repeatCount == 0) { stop(); glidedThisHold = false; return false }

        if (!glidingState.value || sign != direction || job?.isActive != true) {
            val atEdge = if (direction > 0) !list.canScrollForward else !list.canScrollBackward
            if (atEdge) {
                stop()
                // Nothing left to glide over: ▼ may still step down to the last row, but a held ▲
                // rests at the top.
                return direction < 0 || glidedThisHold
            }
            start(direction)
        }
        // If the release never arrives (focus or the window went elsewhere), land anyway.
        watchdog?.cancel()
        watchdog = scope.launch { delay(350); stop() }
        return true
    }

    private fun start(direction: Int) {
        job?.cancel()
        follow?.cancel(); arrived = true
        sign = direction; glidedThisHold = true; glidingState.value = true
        job = scope.launch {
            list.scroll(MutatePriority.UserInput) {
                var last = withFrameNanos { it }
                while (true) {
                    val now = withFrameNanos { it }
                    // A long frame doesn't make the page leap on the next one.
                    val dt = ((now - last) / 1e9f).coerceAtMost(0.048f)
                    last = now
                    val step = direction * pxPerSecond * dt
                    if (step != 0f && scrollBy(step) == 0f) break
                }
            }
            stop() // reached the end of the page
        }
    }

    private fun stop() {
        if (!glidingState.value) return
        glidingState.value = false
        val running = job; job = null
        watchdog?.cancel(); watchdog = null
        land()
        running?.cancel()
    }

    private fun land() {
        val visible = list.layoutInfo.visibleItemsInfo.filter { it.key in rows }
        // The next row along the way you were going: the page must never turn back when you let go.
        val ahead = { r: androidx.compose.foundation.lazy.LazyListItemInfo -> if (sign > 0) r.offset >= pinPx - 1 else r.offset <= pinPx + 1 }
        val nearest = visible.sortedWith(compareBy({ !ahead(it) }, { abs(it.offset - pinPx) }))
        // At the very bottom the last row can't reach the pinned place, so it's picked directly.
        val order = if (sign > 0 && !list.canScrollForward) visible.reversed() else nearest
        velocity = sign * pxPerSecond // carried on into the landing
        for (r in order) {
            if (r.key == focusedKey) { pin(r.key, r.index); return }
            if (runCatching { rows.getValue(r.key).requestFocus() }.getOrDefault(false)) return
        }
        lastKey?.let { pin(it, lastIndex) } // never leave focus on a row that's off screen
    }
}

/** Focuses something that may not be on screen for another frame or two. False if it never turned up. */
suspend fun FocusRequester.focusWhenReady(): Boolean {
    repeat(12) { if (runCatching { requestFocus() }.getOrDefault(false)) return true; delay(40) }
    return false
}

/** Paces a held ◀/▶ to about ten cards a second, so each step can finish drawing. */
@Composable
fun Modifier.pacedLeftRight(gapMs: Long = 80): Modifier {
    val last = remember { longArrayOf(0) }
    return onPreviewKeyEvent { event ->
        val e = event.nativeKeyEvent
        val sideways = e.keyCode == AndroidKeyEvent.KEYCODE_DPAD_LEFT || e.keyCode == AndroidKeyEvent.KEYCODE_DPAD_RIGHT
        if (!sideways || e.action != AndroidKeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
        val now = SystemClock.uptimeMillis()
        if (e.repeatCount > 0 && now - last[0] < gapMs) return@onPreviewKeyEvent true
        last[0] = now
        false
    }
}
