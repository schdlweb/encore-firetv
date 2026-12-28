package app.encore.tv.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.encore.tv.addon.Meta
import app.encore.tv.store.AppState
import app.encore.tv.store.Screen
import app.encore.tv.store.formatRemaining
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Fades the bottom of a layer to transparent, so the ambient art shows through (Mac: the hero's mask). */
fun Modifier.fadeBottom(from: Float = 0.55f) = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(Brush.verticalGradient(from to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
    }

/** The page runs this far past the bottom of the screen, so the next row is ready before it's seen. */
private val BELOW = 260.dp
private const val ALL = Int.MAX_VALUE

private fun Modifier.tallerBy(extra: androidx.compose.ui.unit.Dp) = layout { m, c ->
    val p = m.measure(c.copy(minHeight = c.maxHeight + extra.roundToPx(), maxHeight = c.maxHeight + extra.roundToPx()))
    layout(p.width, c.maxHeight) { p.place(0, 0) }
}

/** Where the focused row sits: two whole rows fit on the screen. */
val HOME_PIN = 26.dp

/** Home (Mac: HomeView): the hero carousel, Continue Watching, and every catalog as a row. */
@Composable
fun HomeScreen(state: AppState) {
    val continuing = state.watch.continueRow
    val inProgress = remember(continuing) { continuing.filter { !it.isUpNext }.map { it.title.id }.toSet() }
    val heroFocus = remember { FocusRequester() }
    val restoreFocus = remember { FocusRequester() }
    val listState = state.homeList
    val scope = rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    // Keeps the focused row in one place near the top; a held ▲/▼ glides.
    val glide = remember(listState, density) {
        with(density) { RowGlide(listState, HOME_PIN.roundToPx(), GLIDE_DP_PER_SECOND.dp.toPx(), scope) }
    }
    // Failed or empty rows stay out of the way. Rows that finish loading while the page moves are
    // put in once it stops: building their posters mid-scroll is what made it stutter.
    fun shownRows() = state.rows.filter { it.loading || it.items.isNotEmpty() }
    var rows by remember { mutableStateOf(shownRows()) }
    LaunchedEffect(glide) {
        androidx.compose.runtime.snapshotFlow { if (glide.moving) null else shownRows() }.collect { if (it != null) rows = it }
    }
    RowLoader(state, glide, listState, rows)
    PosterPrefetch(glide, listState, rows)
    // The card to put focus back on when Home comes back (it's recomposed from scratch).
    val restoreKey = remember { state.homeFocusKey }
    fun Modifier.restoreIf(key: String) = if (key == restoreKey) focusRequester(restoreFocus) else this
    var menu by remember { mutableStateOf<Menu?>(null) }
    /** The row whose placeholder has focus: when its posters arrive, focus moves onto the first one. */
    var placeholderRow by remember { mutableStateOf<String?>(null) }
    fun toTop() { state.homeFocusKey = null; scope.launch { glide.still(); listState.animateScrollToItem(0); runCatching { heroFocus.requestFocus() } } }

    WithSideNav(state, onRight = { glide.returnFocus() }, onHome = { toTop() }, active = menu == null) {
        PinnedList { row -> LazyColumn(Modifier.fillMaxSize().then(glide.keys).tallerBy(BELOW), state = listState, contentPadding = PaddingValues(bottom = 40.dp + BELOW), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            item("hero", contentType = "hero") {
                // Pinning the hero keeps Home at the very top, as it's the first thing on the page.
                if (state.heroes.isNotEmpty()) Box(glide.row("hero", 0)) {
                    HeroCarousel(state, state.heroes, heroFocus) { state.homeFocusKey = null }
                }
                else Spacer(Modifier.height(HOME_PIN))
            }
            if (continuing.isNotEmpty()) item("continue", contentType = "continue") {
                Box(glide.row("continue", 1).padding(start = SIDE_NAV)) { row {
                    ShelfRow(null, continuing, key = { it.title.id }, header = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            GlassLabel("Continue Watching")
                            Text("Hold OK for more", color = Theme.textTertiary, fontSize = 11.sp, modifier = Modifier.padding(start = 10.dp))
                        }
                    }, spacing = 18.dp,
                        state = state.rowList("continue")) { _, e ->
                        val k = "continue|${e.title.id}"
                        ContinueCard(
                            image = e.episodeThumbnail ?: e.title.background ?: e.title.poster,
                            title = e.title.name,
                            subtitle = e.episodeTitle ?: e.title.releaseInfo?.take(4),
                            label = listOfNotNull(e.episodeLabel, when { e.isNew -> "New episode"; e.isUpNext -> "Next up"; else -> formatRemaining(e.remaining) }).joinToString(" · "),
                            progress = e.progress,
                            // Straight back into the episode, as streaming apps do; hold OK for more.
                            onClick = { state.homeFocusKey = k; state.resume(e) },
                            onLongClick = {
                                state.homeFocusKey = k
                                menu = Menu(listOfNotNull(e.title.name, e.episodeLabel).joinToString(" · "), listOf(
                                    if (e.isUpNext) MenuEntry("Play") { state.resume(e) } else MenuEntry("Resume", "${formatRemaining(e.remaining)} left") { state.resume(e) },
                                    MenuEntry(if (e.title.type == "movie") "Go to Movie" else "Go to Show") { state.open(Screen.Detail(e.title.toMeta())) },
                                    MenuEntry("Mark as Watched") { state.markWatched(e) },
                                    MenuEntry("Remove from Continue Watching") { state.removeFromContinue(e) },
                                ))
                            },
                            onFocus = { state.homeFocusKey = k; placeholderRow = null; state.focusArt(e.title.background); state.prewarm(e) },
                            modifier = Modifier.restoreIf(k),
                        )
                    }
                } }
            }
            // My List (the + on a title's page), where the Library tab used to be.
            val myList = state.watch.favorites
            if (myList.isNotEmpty()) item("mylist", contentType = "posters") {
                Box(glide.row("mylist", 1 + (if (continuing.isNotEmpty()) 1 else 0)).padding(start = SIDE_NAV)) { row {
                    ShelfRow("My List", remember(myList) { myList.map { it.toMeta() } }, key = { it.id }, state = state.rowList("mylist")) { _, m ->
                        val k = "mylist|${m.id}"
                        PosterCard(m, onClick = { state.homeFocusKey = k; state.open(Screen.Detail(m)) },
                            onFocus = { state.homeFocusKey = k; placeholderRow = null; state.focusArt(m.background ?: m.poster) },
                            badge = badgeFor(m, inProgress), modifier = Modifier.restoreIf(k))
                    }
                } }
            }
            itemsIndexed(rows, key = { _, it -> it.catalog.key }, contentType = { _, _ -> "posters" }) { rowIndex, r ->
                val n = r.catalog.name.lowercase()
                val ranked = "top 10" in n || "trending" in n || "popular" in n
                // A placeholder row still takes focus, so ▼ can always move on; when its posters
                // arrive, focus moves from the placeholder to the first one.
                val key = r.catalog.key
                val firstPoster = remember { FocusRequester() }
                val glideIndex = rowIndex + 1 + (if (continuing.isNotEmpty()) 1 else 0) + (if (myList.isNotEmpty()) 1 else 0)
                Box(glide.row(r.catalog.key, glideIndex).padding(start = SIDE_NAV)) { row {
                    if (r.items.isEmpty() || placeholderRow == key) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SectionHeader(r.catalog.name)
                            Row(Modifier.padding(horizontal = Theme.gutter, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                LiftCard({}, Modifier.size(Theme.posterWidth, Theme.posterHeight)
                                    .onFocusChanged { if (!it.hasFocus && placeholderRow == key) placeholderRow = null }, onFocus = { placeholderRow = key }) {}
                                repeat(6) { Box(Modifier.size(Theme.posterWidth, Theme.posterHeight).background(Color.White.copy(0.06f), RoundedCornerShape(12.dp))) }
                            }
                            // As tall as a finished row, so nothing shifts when the posters arrive.
                            Column { Spacer(Modifier.height(1.dp)); PosterCaption(" ", " ") }
                        }
                    }
                    if (r.items.isNotEmpty()) {
                        val shelf = state.rowList(key)
                        val landing = remember { shelf.firstVisibleItemIndex }
                        // A row that turns up while the page moves starts as a picture of itself. If focus
                        // lands on it, its first card is built at once; the rest wait until the page is
                        // still, then come one a frame, so nothing is built while anything moves.
                        var built by remember { mutableIntStateOf(if (androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { glide.moving }) 0 else ALL) }
                        /** Focus is on this row's stand-in, waiting for a real card. */
                        var wanted by remember { mutableStateOf(androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { placeholderRow == key }) }
                        if (built < ALL) LaunchedEffect(Unit) {
                            androidx.compose.runtime.snapshotFlow { glide.moving && !wanted }.first { !it }
                            // A row that was scrolled along comes back in one go, at the place it was.
                            if (shelf.firstVisibleItemIndex > 0) { built = ALL; return@LaunchedEffect }
                            if (wanted) built = 1
                            while (built < 8) {
                                androidx.compose.runtime.snapshotFlow { glide.moving }.first { !it }
                                if (built <= 1) { delay(120L * glide.distance(glideIndex)); if (glide.moving) continue }
                                built = maxOf(built, 1) + 1
                                androidx.compose.runtime.withFrameNanos { }
                            }
                            built = ALL
                        }
                        LaunchedEffect(built > 0 && wanted) {
                            if (built > 0 && wanted) for (attempt in 1..15) {
                                if (!wanted || !glide.isLast(key)) break // you've moved on: leave focus alone
                                if (runCatching { firstPoster.requestFocus() }.getOrDefault(false)) break
                                androidx.compose.runtime.withFrameNanos { }
                            }
                            if (built > 0) wanted = false
                        }
                        val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
                        // ▶ before the next card exists: finish the row, then go.
                        Box(Modifier.onPreviewKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionLeft) wanted = false // off to the sidebar
                            if (built == ALL || e.type != KeyEventType.KeyDown || e.key != Key.DirectionRight) return@onPreviewKeyEvent false
                            built = ALL
                            scope.launch { repeat(2) { androidx.compose.runtime.withFrameNanos { } }; focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Right) }
                            true
                        }) {
                        if (built < ALL || (wanted && placeholderRow != key)) PosterStrip(r.catalog.name, remember(r.items) { r.items.drop(landing).take(7) },
                            waiting = built == 0, holdsFocus = (built == 0 || wanted) && placeholderRow != key) { wanted = it }
                        if (built > 0) ShelfRow(r.catalog.name, remember(r.items, built) { r.items.take(minOf(built, 40)) }, key = { it.id }, state = shelf) { i, m ->
                            val k = "${r.catalog.key}|${m.id}"
                            PosterCard(
                                m, onClick = { state.homeFocusKey = k; state.open(Screen.Detail(m)) },
                                onFocus = { state.homeFocusKey = k; placeholderRow = null; state.focusArt(m.background ?: m.poster) },
                                badge = badgeFor(m, inProgress),
                                rank = if (ranked && i < 10) i + 1 else null,
                                modifier = Modifier.restoreIf(k).then(if (i == minOf(landing, r.items.lastIndex)) Modifier.focusRequester(firstPoster) else Modifier),
                            )
                        }
                        }
                    }
                } }
            }
            val broken = state.brokenRows
            if (broken.isNotEmpty()) item("broken", contentType = "broken") {
                Box(glide.row("broken", rows.size + 1 + (if (continuing.isNotEmpty()) 1 else 0) + (if (myList.isNotEmpty()) 1 else 0)).padding(start = SIDE_NAV)) {
                    BrokenRowsNote(broken) { state.retryBrokenRows() }
                }
            }
            if (rows.isEmpty() && continuing.isEmpty() && state.heroes.isEmpty()) item {
                Text("Loading your addon's catalogs…", color = Theme.textSecondary, modifier = Modifier.padding(start = SIDE_NAV).padding(Theme.gutter))
            }
        } }
    }
    menu?.let { m -> ActionMenu(m) { menu = null } }
    // Back on Home: the card you left; first time in: the hero.
    LaunchedEffect(state.heroes.isNotEmpty()) {
        // Not if you've already moved: a hero that loads late doesn't pull you back up to it.
        if (!glide.untouched) return@LaunchedEffect
        if (restoreKey != null) {
            if (restoreFocus.focusWhenReady()) return@LaunchedEffect
        }
        if (state.heroes.isNotEmpty() && glide.untouched) heroFocus.focusWhenReady()
    }
}

/**
 * Loads catalogs, only while Home is still: the rows on screen and the next two at once, then the
 * two dozen after those one at a time, so a held ▼ glides over rows that are already there.
 */
@Composable
private fun RowLoader(state: AppState, glide: RowGlide, list: androidx.compose.foundation.lazy.LazyListState, rows: List<app.encore.tv.store.Row>) {
    val latest by androidx.compose.runtime.rememberUpdatedState(rows)
    LaunchedEffect(list) {
        androidx.compose.runtime.snapshotFlow {
            val shown = list.layoutInfo.visibleItemsInfo.mapTo(HashSet()) { it.key }
            val keys = latest.map { it.catalog.key }
            val from = keys.indexOfFirst { it in shown }.coerceAtLeast(0)
            val last = keys.indexOfLast { it in shown }.coerceAtLeast(from)
            Triple(glide.moving, keys.subList(from, minOf(keys.size, last + 3)), keys.drop(last + 3).take(24))
        }.collectLatest { (moving, near, ahead) ->
            if (moving) return@collectLatest
            delay(200)
            near.map { state.ensureRow(it) }.forEach { waitFor(it) }
            ahead.forEach { waitFor(state.ensureRow(it)) }
        }
    }
}

/** A slow or failing catalog doesn't hold up the ones after it (it carries on by itself). */
private suspend fun waitFor(row: kotlinx.coroutines.Deferred<Unit>?) {
    if (row != null) kotlinx.coroutines.withTimeoutOrNull(4_000) { row.join() }
}

/**
 * Loads posters before they're needed, but only while Home is still: the rows on screen and the
 * next few below, a row at a time, then small copies for the rows beyond (and the few just above),
 * which is what a glide shows. Moving on stops it, so it never competes with scrolling.
 */
@Composable
private fun PosterPrefetch(glide: RowGlide, list: androidx.compose.foundation.lazy.LazyListState, rows: List<app.encore.tv.store.Row>) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val latest by androidx.compose.runtime.rememberUpdatedState(rows)
    val done = remember { HashSet<String>() }
    val small = remember { HashSet<String>() }
    LaunchedEffect(list) {
        androidx.compose.runtime.snapshotFlow {
            val shown = list.layoutInfo.visibleItemsInfo.mapTo(HashSet()) { it.key }
            Triple(glide.moving, shown, latest)
        }.collectLatest { (moving, shown, all) ->
            if (moving) return@collectLatest
            delay(250)
            val from = all.indexOfFirst { it.catalog.key in shown }.coerceAtLeast(0)
            all.drop(from).take(5).forEach { r ->
                if (r.items.isEmpty() || r.catalog.key in done) return@forEach
                prefetchImages(ctx, r.items.take(8).mapNotNull { it.poster }, POSTER_PX)
                done += r.catalog.key
            }
            all.drop((from - 2).coerceAtLeast(0)).take(14).forEach { r ->
                if (r.items.isEmpty() || r.catalog.key in small || r.catalog.key in done) return@forEach
                prefetchThumbs(ctx, r.items.take(7).mapNotNull { it.poster })
                small += r.catalog.key
            }
        }
    }
}

private fun badgeFor(m: Meta, inProgress: Set<String>): String? {
    if (m.id in inProgress) return "In Progress"
    val r = m.released ?: return null
    return if (r <= Instant.now() && ChronoUnit.DAYS.between(r, Instant.now()) < 60) "New" else null
}

@Composable
private fun HeroCarousel(state: AppState, items: List<Meta>, focus: FocusRequester, onFocused: () -> Unit) {
    var index by remember { mutableIntStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    val meta = items[index.coerceIn(0, items.lastIndex)]
    // How far ▶ has gone: ◀ goes back that far, and from there it opens the sidebar as everywhere else.
    var ahead by remember { mutableIntStateOf(0) }
    fun step(d: Int) { index = (index + d + items.size) % items.size }
    // Advance every 9 s, but not while the remote is on the carousel.
    LaunchedEffect(index, items.size) {
        if (items.size < 2) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow { focused }.collectLatest { if (!it) { delay(9_000); step(1) } }
    }
    LaunchedEffect(meta.id) { meta.background?.let { state.ambientImage = it } }

    Box(Modifier.fillMaxWidth().height(372.dp)) {
        AnimatedContent(meta, transitionSpec = { fadeIn(tween(600)) togetherWith fadeOut(tween(600)) }, label = "hero-art") { m ->
            Box(Modifier.fillMaxSize().fadeBottom(0.55f)) {
                RemoteImage(m.background, Modifier.fillMaxSize(), widthPx = 1280, alignment = Alignment.TopCenter)
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black.copy(0.7f), 0.6f to Color.Transparent)))
            }
        }
        Column(
            Modifier.align(Alignment.BottomStart).padding(start = SIDE_NAV + Theme.gutter, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (meta.logo != null) {
                RemoteImage(meta.logo, Modifier.width(300.dp).height(96.dp), widthPx = 700,
                    contentScale = ContentScale.Fit, alignment = Alignment.BottomStart)
            } else {
                Text(meta.name, color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Black, maxLines = 2,
                    lineHeight = 42.sp, modifier = Modifier.widthIn(max = 520.dp))
            }
            HeroMetaLine(meta)
            meta.description?.let {
                Text(it, color = Color.White.copy(0.88f), fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 460.dp))
            }
            if (meta.cast.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    meta.cast.take(3).forEachIndexed { i, c ->
                        Box(Modifier.offset(x = (-8 * i).dp).size(26.dp).clip(CircleShape).background(Color.White.copy(0.15f))
                            .border(1.5.dp, Color.Black.copy(0.4f), CircleShape), contentAlignment = Alignment.Center) {
                            Text(c.name.take(1), color = Color.White.copy(0.7f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            RemoteImage(c.photo, Modifier.fillMaxSize(), widthPx = 80)
                        }
                    }
                    Text(meta.cast.take(3).joinToString(", ") { it.name }, color = Color.White.copy(0.85f), fontSize = 12.sp, maxLines = 1,
                        modifier = Modifier.offset(x = (8 - 8 * minOf(3, meta.cast.size)).dp).padding(start = 8.dp))
                }
            }
            Pill(
                if (meta.type == "movie") "Go to Movie" else "Go to Show",
                { state.open(Screen.Detail(meta)) },
                Modifier.padding(top = 4.dp).focusProperties { up = FocusRequester.Cancel }.focusRequester(focus)
                    .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() else ahead = 0 }
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) false
                        else when (e.key) {
                            Key.DirectionLeft -> if (ahead > 0) { ahead--; step(-1); true } else e.nativeKeyEvent.repeatCount > 0
                            Key.DirectionRight -> { ahead++; step(1); true }
                            else -> false
                        }
                    },
                PillKind.ACCENT,
            )
        }
        if (items.size > 1) {
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                items.indices.forEach { i ->
                    val w by animateDpAsState(if (i == index) 18.dp else 6.dp, label = "dot")
                    Box(Modifier.size(width = w, height = 6.dp).clip(CircleShape).background(Color.White.copy(if (i == index) 0.95f else 0.35f)))
                }
            }
        }
    }
}

@Composable
private fun HeroMetaLine(meta: Meta) {
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        meta.imdbRating?.let { Text(it, color = Theme.rating, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
        listOfNotNull(meta.year, meta.genres.firstOrNull(), meta.runtime).forEachIndexed { i, p ->
            if (i > 0 || meta.imdbRating != null) Dot()
            Text(p, color = Color.White.copy(0.85f), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/** Rating, year, runtime, certification and genres (Mac detail header: IMDb badge + facts). */
@Composable
fun MetaLine(meta: Meta, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        meta.imdbRating?.let {
            Text("IMDb", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Black,
                modifier = Modifier.background(Color(0xFFF5C518), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
            Text(it, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        listOfNotNull(meta.releaseInfo, meta.runtime, meta.certification, meta.genres.take(3).joinToString(", ").ifEmpty { null })
            .forEachIndexed { i, p ->
                if (i > 0 || meta.imdbRating != null) Dot()
                Text(p, color = Color.White.copy(0.88f), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
    }
}

/** Rows that couldn't be loaded, and why, with Retry (Mac: BrokenCatalogsNote). */
@Composable
private fun BrokenRowsNote(rows: List<app.encore.tv.store.Row>, onRetry: () -> Unit) {
    Column(
        Modifier.padding(horizontal = Theme.gutter).fillMaxWidth().glass(RoundedCornerShape(16.dp), Color.Black.copy(0.3f)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("⚠", color = Color(0xFFFF9F0A), fontSize = 15.sp, modifier = Modifier.padding(end = 8.dp))
            Text(if (rows.size == 1) "1 catalog couldn't be loaded" else "${rows.size} catalogs couldn't be loaded",
                color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Pill("Retry", onRetry, small = true)
        }
        Text(rows.joinToString(" · ") { r -> "${r.catalog.name} (${r.error?.let(::shortReason) ?: "came back empty"})" },
            color = Theme.textSecondary, fontSize = 12.sp)
    }
}

/** "Anime Catalogs didn't respond: 504 - Gateway Timeout" → "Anime Catalogs: 504 Gateway Timeout". */
private fun shortReason(why: String) = why.replace(" didn't respond:", ":").replace(" - ", " ").take(80)
