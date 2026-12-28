package app.encore.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.encore.tv.addon.Meta
import app.encore.tv.addon.Video
import app.encore.tv.store.AppState
import app.encore.tv.store.Screen
import java.time.Instant
import kotlinx.coroutines.launch
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val dateFormat = DateTimeFormatter.ofPattern("MMM d, yyyy").withZone(ZoneOffset.UTC) // release dates are calendar days


/** A title's page (Mac: DetailView). */
@Composable
fun DetailScreen(state: AppState, preview: Meta) {
    var meta by remember(preview.id) { mutableStateOf(preview) }
    var loading by remember(preview.id) { mutableStateOf(true) }
    LaunchedEffect(preview.id) {
        (preview.background ?: preview.poster)?.let { state.ambientImage = it }
        // Details from earlier show at once; a refresh replaces them when it arrives.
        state.knownMeta(preview.type, preview.id)?.let { meta = preview.mergedWith(it) }
        state.fullMeta(preview.type, preview.id, mustBeFresh = true)?.let { meta = preview.mergedWith(it) }
        loading = false
    }
    // The addon's answer shows while missing anime seasons are still being looked up.
    val known = state.knownMeta(preview.type, preview.id)
    LaunchedEffect(known) { if (loading && known != null) meta = preview.mergedWith(known) }
    // A movie's streams don't depend on its details, so they're asked for right away.
    LaunchedEffect(preview.id) { if (preview.type == "movie") state.prewarm(preview, null, afterMs = 0) }
    val (target, playLabel) = state.resumeTarget(meta)
    LaunchedEffect(meta.id, target?.id, loading) { if (!loading) state.prewarm(meta, target, afterMs = 200) } // Play is often the next press

    val seasons = meta.seasons
    // The season picked here stays picked when more seasons arrive.
    var pickedSeason by remember(preview.id) { mutableStateOf<Int?>(null) }
    val defaultSeason = remember(meta.id, seasons) {
        val lastEpisode = state.detailFocus[preview.id]?.takeIf { it.startsWith("ep|") }?.removePrefix("ep|")
        meta.videos.firstOrNull { it.id == lastEpisode }?.season ?: target?.season ?: seasons.firstOrNull()
    }
    val season = pickedSeason ?: defaultSeason
    var menu by remember { mutableStateOf<Menu?>(null) }
    val playFocus = remember { FocusRequester() }
    val episodeFocus = remember { FocusRequester() }
    // Coming back (from the player, or Streams) lands on what you left: the episode you played, or Play.
    val restore = remember { state.detailFocus[preview.id] }
    LaunchedEffect(Unit) {
        if (restore?.startsWith("ep|") == true) {
            repeat(20) { if (runCatching { episodeFocus.requestFocus() }.isSuccess) return@LaunchedEffect; kotlinx.coroutines.delay(50) }
        }
        runCatching { playFocus.requestFocus() }
    }
    val listState = state.detailList(preview.id)
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    fun episodeMenu(v: Video) = Menu(
        listOfNotNull(v.label, v.title.ifEmpty { null }).joinToString(" · "),
        listOf(
            MenuEntry("Play") { state.requestPlay(meta, v) },
            MenuEntry("Choose Stream…") { state.open(Screen.Streams(meta, v)) },
        ) + buildList {
            val watched = state.watch.isWatched(v.id)
            val started = state.watch.progress(v.id) > 0.0
            if (!watched) add(MenuEntry("Mark as Watched") { state.setWatched(meta, listOf(v), true) })
            // Also for an episode you've only started: clears its progress so it starts from the beginning.
            if (watched || started) add(MenuEntry("Mark as Unwatched", if (watched) null else "Clears your progress") {
                state.setWatched(meta, listOf(v), false)
            })
            add(MenuEntry("Mark Watched Up to Here", "This and every earlier episode") { state.markWatchedUpTo(meta, v) })
        },
    )

    fun moreMenu() = Menu(meta.name, buildList {
        if (meta.isSeriesLike && meta.videos.isNotEmpty()) {
            val aired = meta.videos.filter { (it.season ?: 1) > 0 && meta.isOut(it) }
            add(MenuEntry("Mark Show as Watched") { state.setWatched(meta, aired, true) })
            add(MenuEntry("Mark Show as Unwatched") { state.setWatched(meta, meta.videos, false) })
            season?.let { s ->
                val sv = meta.videos.filter { (it.season ?: 1) == s }
                // Only what's out: an episode marked before it airs would never come up as the next one.
                val out = sv.filter { meta.isOut(it) }
                val all = out.isNotEmpty() && out.all { state.watch.isWatched(it.id) }
                val name = if (s == 0) "Specials" else "Season $s"
                add(MenuEntry(if (all) "Mark $name as Unwatched" else "Mark $name as Watched") { state.setWatched(meta, if (all) sv else out, !all) })
            }
        } else if (state.watch.isWatched(meta.id)) add(MenuEntry("Mark as Unwatched") { state.setWatched(meta, emptyList(), false) })
        else add(MenuEntry("Mark as Watched") { state.setWatched(meta, emptyList(), true) })
    })

    Box(Modifier.fillMaxSize().background(Theme.base.copy(alpha = 0.35f))) {
        PinnedList { row -> LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(26.dp)) {
            item("header") { Header(state, meta, target, playLabel, playFocus, loading, onTop = { scope.launch { listState.animateScrollToItem(0) } }) { menu = moreMenu() } }

            if (meta.isSeriesLike && seasons.isNotEmpty()) item("episodes") {
                // Entering the episodes brings the whole section to the top, as on Apple TV, so the
                // titles and summaries under the stills are on screen.
                var inside by remember { mutableStateOf(false) }
                Column(Modifier.padding(top = 14.dp).onFocusChanged {
                    if (it.hasFocus && !inside) scope.launch { listState.animateScrollToItem(1) }
                    inside = it.hasFocus
                }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    row { LazyRow(contentPadding = PaddingValues(horizontal = Theme.gutter, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(seasons) { s ->
                            SeasonCapsule(if (s == 0) (if (meta.isAnimeLike) "Specials & OVAs" else "Specials") else "Season $s", s == season) { pickedSeason = s }
                        }
                    } }
                    val episodes = remember(meta.videos, season) { meta.videos.filter { it.season == season }.sortedBy { it.episode ?: 0 } }
                    if (episodes.isEmpty()) {
                        Text("No episodes are listed for this season yet.", color = Theme.textTertiary, fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = Theme.gutter, vertical = 24.dp))
                    }
                    // A fresh row per season, starting at the episode you're up to.
                    androidx.compose.runtime.key(season) {
                    val start = episodes.indexOfFirst { it.id == restore?.removePrefix("ep|") || it.id == target?.id }.coerceAtLeast(0)
                    val epList = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = start)
                    row { LazyRow(Modifier.pacedLeftRight(), state = epList, contentPadding = PaddingValues(horizontal = Theme.gutter, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        items(episodes, key = { it.id }, contentType = { "episode" }) { v ->
                            EpisodeCard(
                                image = v.thumbnail ?: meta.background,
                                fallbackImage = meta.background ?: meta.poster,
                                kicker = if (v.season == 0) "SPECIAL ${v.episode ?: ""}".trim() else "EPISODE ${v.episode ?: ""}".trim(),
                                title = v.title.ifEmpty { "Episode ${v.episode ?: ""}" },
                                facts = v.released?.let { dateFormat.format(it) },
                                summary = v.overview,
                                progress = state.watch.progress(v.id),
                                watched = state.watch.isWatched(v.id),
                                onClick = { state.detailFocus[meta.id] = "ep|${v.id}"; state.requestPlay(meta, v) },
                                onLongClick = { state.detailFocus[meta.id] = "ep|${v.id}"; menu = episodeMenu(v) },
                                // Fetch and check its stream while you look at it, so Play starts faster.
                                onFocus = { state.detailFocus[meta.id] = "ep|${v.id}"; state.prewarm(meta, v) },
                                modifier = if (restore == "ep|${v.id}") Modifier.focusRequester(episodeFocus) else Modifier,
                            )
                        }
                    } }
                    }
                    Text("Hold OK on an episode for more", color = Theme.textTertiary, fontSize = 11.sp, modifier = Modifier.padding(start = Theme.gutter))
                }
            }

            if (meta.cast.isNotEmpty()) item("cast") {
                val index = if (meta.isSeriesLike && seasons.isNotEmpty()) 2 else 1
                Box(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { listState.animateScrollToItem(index) } }.padding(top = 16.dp)) { row {
                    ShelfRow("Cast & Crew", meta.cast.take(20), key = { it.name + (it.character ?: "") }, spacing = 10.dp) { _, c ->
                        CastBubble(c.name, c.character, c.photo)
                    }
                } }
            }

            item("about") { About(meta) }
        } }
        menu?.let { m -> ActionMenu(m) { menu = null } }
    }
}

@Composable
private fun Header(state: AppState, meta: Meta, target: Video?, playLabel: String, playFocus: FocusRequester, loading: Boolean,
                   onTop: () -> Unit = {}, onMore: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(432.dp)) {
        Box(Modifier.fillMaxSize().fadeBottom(0.6f)) {
            RemoteImage(meta.background ?: if (!loading) meta.poster else null, Modifier.fillMaxSize(), widthPx = 1280, alignment = Alignment.TopCenter)
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black.copy(0.8f), 0.5f to Color.Black.copy(0.2f), 1f to Color.Transparent)))
        }
        Column(Modifier.align(Alignment.BottomStart).padding(start = Theme.gutter, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (meta.logo != null) {
                RemoteImage(meta.logo, Modifier.width(330.dp).height(112.dp), widthPx = 760, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart)
            } else {
                Text(meta.name, color = Color.White, fontSize = 42.sp, fontWeight = FontWeight.Black, maxLines = 2, lineHeight = 44.sp,
                    modifier = Modifier.widthIn(max = 560.dp))
            }
            MetaLine(meta)
            meta.description?.let {
                Text(it, color = Color.White.copy(0.88f), fontSize = 14.sp, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 500.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                val starting = state.isStarting(target?.id ?: meta.id)
                Pill(if (starting) "Starting…" else playLabel, { state.requestPlay(meta, target) }, Modifier.focusRequester(playFocus).onFocusChanged { if (it.isFocused) { state.detailFocus[meta.id] = "play"; onTop() } },
                    PillKind.PRIMARY, icon = Icons.Filled.PlayArrow)
                Pill("Streams", { state.open(Screen.Streams(meta, target)) }, icon = Icons.Filled.List)
                Pill(null, { state.watch.toggleFavorite(meta) }, icon = if (state.watch.isFavorite(meta.id)) Icons.Filled.Check else Icons.Filled.Add)
                Pill(null, onMore, icon = Icons.Filled.MoreVert)
            }
        }
    }
}

@Composable
private fun SeasonCapsule(label: String, selected: Boolean, onSelect: () -> Unit) {
    val shape = CircleShape
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused && !selected) { kotlinx.coroutines.delay(350); onSelect() } }
    Surface(
        onClick = onSelect,
        // Rest on a season for a moment to switch to it (moving across them doesn't reload the row each step).
        modifier = Modifier.onFocusChanged { focused = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Color.White else Color.White.copy(alpha = 0.08f),
            contentColor = if (selected) Color.Black else Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Theme.accent), shape = shape)),
    ) {
        Text(label, Modifier.padding(horizontal = 14.dp, vertical = 7.dp), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Facts under everything else (Mac: the About section). */
@Composable
private fun About(meta: Meta) {
    val facts = listOfNotNull(
        meta.imdbRating?.let { "Rating" to "$it / 10" },
        meta.status?.let { "Status" to it },
        meta.released?.let { "Released" to dateFormat.format(it) } ?: meta.releaseInfo?.let { "Released" to it },
        meta.runtime?.let { "Runtime" to it },
        meta.country?.let { "Country" to it },
        meta.directors.takeIf { it.isNotEmpty() }?.let { "Directors" to it.joinToString(", ") },
        meta.writers.takeIf { it.isNotEmpty() }?.let { "Writers" to it.take(4).joinToString(", ") },
        meta.genres.takeIf { it.isNotEmpty() }?.let { "Genres" to it.joinToString(", ") },
    )
    if (facts.isEmpty()) return
    Column(Modifier.padding(horizontal = Theme.gutter), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("About", color = Theme.textSecondary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(16.dp), Color.Black.copy(0.25f)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            meta.description?.let { Text(it, color = Color.White.copy(0.85f), fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp)) }
            facts.forEach { (k, v) ->
                Row {
                    Text(k, color = Theme.textTertiary, fontSize = 12.sp, modifier = Modifier.width(110.dp))
                    Text(v, color = Color.White.copy(0.9f), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
