package app.encore.tv

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.encore.tv.addon.Meta
import app.encore.tv.ui.EncoreTheme
import app.encore.tv.ui.PinnedList
import app.encore.tv.ui.PosterCard
import app.encore.tv.ui.RowGlide
import app.encore.tv.ui.ShelfRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real key presses on the same rows, cards and glide Home uses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w960dp-h540dp-land-xhdpi", application = android.app.Application::class)
class ScrollingChecks {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val list = LazyListState()
    private val first = FocusRequester()
    private var focused = ""
    private val clicks = mutableListOf<String>()
    private val holds = mutableListOf<String>()
    private lateinit var glide: RowGlide

    private fun show(rows: Int = 20) {
        compose.setContent {
            EncoreTheme {
                val scope = rememberCoroutineScope()
                glide = remember { RowGlide(list, 116, 6400f, scope) }
                run {
                    PinnedList { row ->
                        LazyColumn(Modifier.fillMaxSize().then(glide.keys), state = list, contentPadding = PaddingValues(bottom = 40.dp),
                            verticalArrangement = Arrangement.spacedBy(22.dp)) {
                            items(rows, key = { "r$it" }) { r ->
                                Box(glide.row("r$r", r)) { row {
                                    ShelfRow("Row $r", List(15) { Meta(id = "$r-$it", type = "movie", name = "T $r-$it") }, key = { it.id }) { i, m ->
                                        PosterCard(m, onClick = { clicks += m.id }, onFocus = { focused = m.id }, onLongClick = { holds += m.id },
                                            modifier = if (r == 0 && i == 0) Modifier.focusRequester(first) else Modifier)
                                    }
                                } }
                            }
                        }
                    }
                }
            }
        }
        compose.runOnIdle { first.requestFocus() }
        compose.waitForIdle()
    }

    private fun send(code: Int, action: Int, repeat: Int = 0) {
        compose.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis()
            compose.activity.dispatchKeyEvent(KeyEvent(t, t, action, code, repeat))
        }
    }
    private fun press(code: Int) { send(code, KeyEvent.ACTION_DOWN); send(code, KeyEvent.ACTION_UP); compose.waitForIdle() }

    /** Holds a button as the remote does: a press, then a repeat every 50 ms. */
    private fun hold(code: Int, repeats: Int, release: Boolean = true) {
        compose.mainClock.autoAdvance = false
        send(code, KeyEvent.ACTION_DOWN)
        compose.mainClock.advanceTimeBy(400)
        for (i in 1..repeats) { send(code, KeyEvent.ACTION_DOWN, i); compose.mainClock.advanceTimeBy(50)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50)) }
        if (release) send(code, KeyEvent.ACTION_UP)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private val row get() = focused.substringBefore("-").toInt()
    private fun assertPinned() {
        val item = list.layoutInfo.visibleItemsInfo.first { it.key == "r$row" }
        assertTrue("row $row sits at ${item.offset}", item.offset == 116 || !list.canScrollForward || !list.canScrollBackward)
    }

    @Test fun `one press moves one row and pins it`() {
        show(); press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("2-0", focused); assertPinned()
        press(KeyEvent.KEYCODE_DPAD_UP); assertEquals("1-0", focused); assertPinned()
    }

    @Test fun `holding down glides, then lands on a pinned row`() {
        show(); hold(KeyEvent.KEYCODE_DPAD_DOWN, 10)
        assertTrue("landed on row $row", row in 3..10); assertPinned(); assertEquals(false, glide.gliding.value)
        val landed = row
        press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals(landed + 1, row); assertPinned()
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals("${landed + 1}-1", focused)
    }

    @Test fun `holding past the end lands on the last row, and back on the first`() {
        show(); hold(KeyEvent.KEYCODE_DPAD_DOWN, 80); assertEquals(19, row)
        hold(KeyEvent.KEYCODE_DPAD_UP, 80); assertEquals(0, row); assertEquals(0, list.firstVisibleItemIndex)
        assertEquals(0, list.firstVisibleItemScrollOffset)
    }

    @Test fun `a lost release still lands`() {
        show(); hold(KeyEvent.KEYCODE_DPAD_DOWN, 8, release = false)
        compose.mainClock.advanceTimeBy(1000); compose.waitForIdle()
        assertEquals(false, glide.gliding.value); assertTrue(row >= 3); assertPinned()
    }

    @Test fun `a tiny hold lands back on a visible row`() {
        show(); hold(KeyEvent.KEYCODE_DPAD_DOWN, 1); assertTrue(row in 1..2); assertPinned()
    }

    @Test fun `a page too short to scroll still steps`() {
        show(2); press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals(1, row)
        hold(KeyEvent.KEYCODE_DPAD_UP, 5); assertEquals(0, row)
    }

    @Test fun `OK clicks, holding OK opens the menu only`() {
        show(); press(KeyEvent.KEYCODE_DPAD_CENTER); assertEquals(listOf("0-0"), clicks)
        hold(KeyEvent.KEYCODE_DPAD_CENTER, 6); assertEquals(listOf("0-0"), holds); assertEquals(1, clicks.size)
        send(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.ACTION_UP); compose.waitForIdle(); assertEquals(1, clicks.size)
    }

    @Test fun `holding right moves at a steady pace and stays in the row`() {
        show(); hold(KeyEvent.KEYCODE_DPAD_RIGHT, 10)
        val card = focused.substringAfter("-").toInt()
        assertEquals(0, row); assertTrue("reached card $card", card in 3..7) // ten repeats, half of them let through
    }

    @Test fun `changing direction mid-hold lands once and carries on`() {
        show(); hold(KeyEvent.KEYCODE_DPAD_DOWN, 10, release = false)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(false, glide.gliding.value); assertPinned(); assertTrue(row >= 3)
    }

    /** A picture of the cards, to look at: app/build.nosync/cards.png. */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `cards draw`() {
        val later = FocusRequester()
        compose.setContent {
            EncoreTheme {
                androidx.compose.foundation.layout.Row(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF30405A)).padding(30.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val m = Meta(id = "a", type = "movie", name = "A Film With No Poster", imdbRating = "8.1", genres = listOf("Drama"), releaseInfo = "2024")
                    PosterCard(m, {}, badge = "New", rank = 1)
                    PosterCard(m.copy(poster = "file:///missing"), {}, badge = "In Progress", modifier = Modifier.focusRequester(later))
                    app.encore.tv.ui.ContinueCard(null, "A Show", "The Episode", "S1 E2 · 20m", 0.4, {})
                    app.encore.tv.ui.EpisodeCard(null, "EPISODE 3", "Title", "Jan 1, 2024", "A summary that runs on for a while so that it wraps over lines.", 0.5, true, {})
                }
            }
        }
        compose.runOnIdle { later.requestFocus() }; compose.waitForIdle()
        compose.runOnUiThread {
            val v = compose.activity.window.decorView
            val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(b))
            java.io.File("build.nosync/cards.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    // The real Home screen, with made-up rows.
    private lateinit var state: app.encore.tv.store.AppState
    private fun <T> AppState_set(name: String, value: T) {
        val f = app.encore.tv.store.AppState::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(state) as androidx.compose.runtime.MutableState<T>).value = value
    }
    private fun homeRow(i: Int, loaded: Boolean) = app.encore.tv.store.Row(
        app.encore.tv.addon.CatalogDef("movie", "c$i", "Catalog $i", emptyList()),
        if (loaded) List(15) { Meta(id = "$i-$it", type = "movie", name = "T $i-$it", background = "file:///b$i-$it") } else emptyList(), loading = !loaded)

    private fun home(backTo: String? = null, reorder: Boolean = false, loaded: (Int) -> Boolean) {
        state = app.encore.tv.store.AppState(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        AppState_set("rows", List(16) { homeRow(it, loaded(it)) }.let { if (reorder) listOf(it[1], it[0]) + it.drop(2) else it })
        AppState_set("heroes", List(3) { Meta(id = "h$it", type = "movie", name = "Hero $it") })
        state.homeFocusKey = backTo
        compose.setContent { EncoreTheme { app.encore.tv.ui.HomeScreen(state) } }
        compose.mainClock.advanceTimeBy(300); compose.waitForIdle()
        compose.onNode(androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Focused, true)).assertExists()
    }
    private val homeRowIndex get() = state.homeFocusKey?.substringAfter("movie|c")?.substringBefore("|")?.toInt()
    private fun homePinned() {
        val key = "movie|c$homeRowIndex"
        val item = state.homeList.layoutInfo.visibleItemsInfo.first { it.key == key }
        assertTrue("row $homeRowIndex sits at ${item.offset}", item.offset == 52 || !state.homeList.canScrollForward)
    }

    @Test fun `Home glides down from the hero and back up to it`() {
        home { true }
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 10)
        assertTrue("row $homeRowIndex", homeRowIndex!! >= 2); homePinned()
        press(KeyEvent.KEYCODE_DPAD_DOWN); homePinned()
        hold(KeyEvent.KEYCODE_DPAD_UP, 60)
        assertEquals(null, state.homeFocusKey)
        assertEquals(0, state.homeList.firstVisibleItemIndex); assertEquals(0, state.homeList.firstVisibleItemScrollOffset)
        press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals(0, homeRowIndex) // the hero really had focus
    }

    @Test fun `holding left and right on the hero stays on the hero`() {
        home { true }; hold(KeyEvent.KEYCODE_DPAD_RIGHT, 6); hold(KeyEvent.KEYCODE_DPAD_LEFT, 6)
        assertEquals(null, state.homeFocusKey); press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals(0, homeRowIndex)
    }

    @Test fun `landing on a row that's still loading moves onto its posters when they arrive`() {
        home { it < 2 }
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 10)
        assertTrue(state.homeList.firstVisibleItemIndex >= 2)
        AppState_set("rows", List(16) { homeRow(it, true) }); compose.waitForIdle()
        assertTrue("row $homeRowIndex", homeRowIndex!! >= 2); homePinned()
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertTrue(state.homeFocusKey!!.endsWith("-1"))
    }

    @Test fun `posters arriving during a glide don't lose focus`() {
        home { it < 1 }
        press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_DOWN) // onto a loading row
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 6, release = false)
        AppState_set("rows", List(16) { homeRow(it, true) })
        compose.mainClock.advanceTimeBy(1500); compose.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue("focus on ${state.homeFocusKey}", homeRowIndex!! >= 2); homePinned()
    }

    @Test fun `coming back to Home lands on the card you left`() {
        home(backTo = "movie|c0|0-2") { true }
        assertEquals("movie|c0|0-2", state.homeFocusKey); homePinned()
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals("movie|c0|0-3", state.homeFocusKey)
    }

    @Test fun `queued library writes finish in order before reopening`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main)
        val library = app.encore.tv.store.WatchStore(context, scope, "queue")
        val movie = Meta("id", "movie", "Film")
        repeat(5) {
            library.record(movie, null, 100.0 + it, 500.0)
            library.flushNow()
        }
        val reopened = kotlinx.coroutines.runBlocking(app.encore.tv.store.WatchStore.storage) {
            app.encore.tv.store.WatchStore(context, scope, "queue")
        }
        assertEquals(104.0, reopened.continueWatching.single().position, 0.0)
    }

    @Test fun `a failed row recovering above focus keeps the same title`() {
        home(backTo = "movie|c1|1-0") { true }
        AppState_set("rows", List(16) { if (it == 0) homeRow(it, false).copy(loading = false, error = "Offline") else homeRow(it, true) })
        compose.waitForIdle()
        AppState_set("rows", List(16) { homeRow(it, true) })
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("movie|c1|1-1", state.homeFocusKey)
    }

    @Test fun `left from the first poster opens navigation and right returns`() {
        home(backTo = "movie|c0|0-0") { true }
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertTrue(onScreen("Home"))
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("movie|c0|0-1", state.homeFocusKey)
    }

    /** Row 0 with title 0-9 sent again straight after itself, and 0-1 again near the end. */
    private fun repeatedRow() = homeRow(0, true).let { r -> r.copy(items = r.items.take(10) + r.items[9] + r.items.drop(10) + r.items[1]) }

    @Test fun `a title an addon sends twice in a row shows once and never crashes`() {
        home { true }
        AppState_set("rows", listOf(repeatedRow()) + List(15) { homeRow(it + 1, true) }); compose.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        for (i in 1..14) { press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals("movie|c0|0-$i", state.homeFocusKey) }
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals("movie|c0|0-14", state.homeFocusKey) // no second 0-1
    }

    @Test fun `coming back to a title sent twice lands on it`() {
        state = app.encore.tv.store.AppState(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        AppState_set("rows", listOf(repeatedRow()) + List(15) { homeRow(it + 1, true) })
        state.homeFocusKey = "movie|c0|0-1"
        compose.setContent { EncoreTheme { app.encore.tv.ui.HomeScreen(state) } }
        compose.mainClock.advanceTimeBy(300); compose.waitForIdle()
        assertEquals("movie|c0|0-1", state.homeFocusKey)
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals("movie|c0|0-2", state.homeFocusKey)
    }

    @Test fun `search results with a repeated title show it once`() {
        state = app.encore.tv.store.AppState(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val film = Meta(id = "tt1", type = "movie", name = "Twice")
        state.searchResults = listOf(app.encore.tv.addon.SearchService.Section("Movies", listOf(film, film, film.copy(id = "tt2", name = "Other"))))
        state.searchQuery = "twice"; state.searchedFor = "twice"
        compose.setContent { EncoreTheme { app.encore.tv.ui.SearchScreen(state) } }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodes(androidx.compose.ui.test.hasText("Twice"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertTrue(onScreen("Other"))
    }

    @Test fun `a reordered catalog restores the title by ID`() {
        home(backTo = "movie|c0|0-2", reorder = true) { true }
        assertEquals("movie|c0|0-2", state.homeFocusKey)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("movie|c0|0-3", state.homeFocusKey)
    }

    @Test fun `single presses walk down Home`() {
        home { true }
        repeat(4) { press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals(it, homeRowIndex); homePinned() }
    }

    private fun onScreen(text: String) = compose.onAllNodes(androidx.compose.ui.test.hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun `holding OK in Continue Watching opens the menu and never plays`() {
        val files = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>().filesDir
        java.io.File(files, "library-none.json").writeText(
            """{"entries":{"tt1":{"title":{"id":"tt1","type":"movie","name":"Half Seen"},"videoId":"tt1","position":600.0,"duration":6000.0,"updatedAt":1}}}""")
        home(backTo = "continue|tt1") { true }
        assertEquals("continue|tt1", state.homeFocusKey)
        hold(KeyEvent.KEYCODE_DPAD_CENTER, 6)
        assertTrue("menu", onScreen("Remove from Continue Watching"))
        assertEquals(null, state.playStatus); assertEquals(1, state.stack.size)
        press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_CENTER) // "Go to Movie"
        assertTrue(state.screen is app.encore.tv.store.Screen.Detail); assertEquals(null, state.playStatus)
    }

    @Test fun `rows that load during a glide wait until it stops`() {
        home { it < 1 }
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 6, release = false) // still held: no waiting for idle happens below
        compose.mainClock.autoAdvance = false
        for (i in 7..10) { send(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_DOWN, i); compose.mainClock.advanceTimeBy(50) }
        AppState_set("rows", List(16) { homeRow(it, true) })
        for (i in 11..13) { send(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_DOWN, i); compose.mainClock.advanceTimeBy(50) }
        assertTrue("a loaded row showed up mid-glide", (3..15).none { onScreen("T $it-0") })
        send(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_UP)
        compose.mainClock.autoAdvance = true; compose.waitForIdle(); compose.mainClock.advanceTimeBy(500); compose.waitForIdle()
        assertTrue("posters arrived after landing", onScreen("T $homeRowIndex-0")); homePinned()
    }

    // The sidebar.
    private fun inSidebar() = compose.onAllNodes(androidx.compose.ui.test.hasText("Settings")).fetchSemanticsNodes().isNotEmpty() // names show only when open

    @Test fun `left from the first card opens the sidebar, right goes back to the card`() {
        home { true }
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("movie|c2|2-0", state.homeFocusKey); assertEquals(false, inSidebar())
        press(KeyEvent.KEYCODE_DPAD_LEFT); assertTrue(inSidebar())
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals(false, inSidebar())
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals("movie|c2|2-1", state.homeFocusKey); homePinned()
    }

    @Test fun `holding left stops at the first card`() {
        home { true }
        press(KeyEvent.KEYCODE_DPAD_DOWN); repeat(3) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        hold(KeyEvent.KEYCODE_DPAD_LEFT, 20)
        assertEquals("movie|c0|0-0", state.homeFocusKey); assertEquals(false, inSidebar())
        press(KeyEvent.KEYCODE_DPAD_LEFT); assertTrue(inSidebar())
    }

    @Test fun `the hero steps back, then left opens the sidebar, and up goes nowhere`() {
        home { true }
        press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_LEFT); assertEquals(false, inSidebar())
        press(KeyEvent.KEYCODE_DPAD_UP); assertEquals(false, inSidebar())
        press(KeyEvent.KEYCODE_DPAD_LEFT); assertTrue(inSidebar())
        press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals(0, homeRowIndex)
    }

    @Test fun `the sidebar opens Settings and Search, and Home from Home goes to the top`() {
        home { true }
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_DOWN) }; press(KeyEvent.KEYCODE_DPAD_LEFT); press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(0, state.homeList.firstVisibleItemIndex); assertEquals(false, inSidebar())
        press(KeyEvent.KEYCODE_DPAD_LEFT); press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(app.encore.tv.store.Screen.Settings, state.screen)
        // Only Home is drawn in this test, so the sidebar still has focus, on Settings: Search is two up.
        press(KeyEvent.KEYCODE_DPAD_UP); press(KeyEvent.KEYCODE_DPAD_UP); press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(app.encore.tv.store.Screen.Search, state.screen)
    }

    private fun focusedNode() = compose.onNode(androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Focused, true))
        .fetchSemanticsNode().id
    private fun tabScreen(screen: @androidx.compose.runtime.Composable (app.encore.tv.store.AppState) -> Unit) {
        state = app.encore.tv.store.AppState(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        compose.setContent { EncoreTheme { screen(state) } }
        compose.mainClock.advanceTimeBy(600); compose.waitForIdle()
    }

    @Test fun `Settings opens focused, and the sidebar returns to the same setting`() {
        tabScreen { app.encore.tv.ui.SettingsScreen(it) }
        val address = focusedNode() // a text box: sideways must still leave it
        press(KeyEvent.KEYCODE_DPAD_LEFT); assertTrue(inSidebar() && focusedNode() != address)
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals(address, focusedNode())
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertTrue(focusedNode() != address); press(KeyEvent.KEYCODE_DPAD_LEFT); assertEquals(address, focusedNode())
        repeat(5) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        val was = focusedNode()
        press(KeyEvent.KEYCODE_DPAD_LEFT); repeat(3) { if (!inSidebar()) press(KeyEvent.KEYCODE_DPAD_LEFT) }
        assertTrue(focusedNode() != was)
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals(was, focusedNode())
    }

    @Test fun `Search reaches the sidebar from the keyboard and comes back`() {
        tabScreen { app.encore.tv.ui.SearchScreen(it) }
        val key = focusedNode()
        press(KeyEvent.KEYCODE_DPAD_LEFT); assertTrue(inSidebar())
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals(key, focusedNode())
    }

    @Test fun `rows are only pictures during a glide, then become cards`() {
        home { true }
        compose.mainClock.autoAdvance = false
        send(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_DOWN); compose.mainClock.advanceTimeBy(400)
        for (i in 1..14) { send(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_DOWN, i); compose.mainClock.advanceTimeBy(50) }
        assertTrue("gliding", state.homeList.firstVisibleItemIndex > 4)
        assertTrue("real cards were built mid-glide", (6..15).none { onScreen("T $it-0") })
        send(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_UP)
        compose.mainClock.autoAdvance = true; compose.waitForIdle(); compose.mainClock.advanceTimeBy(1500); compose.waitForIdle()
        assertTrue(onScreen("T $homeRowIndex-0")); homePinned()
        state.homeList.layoutInfo.visibleItemsInfo.mapNotNull { (it.key as? String)?.substringAfter("movie|c", "")?.toIntOrNull() }
            .forEach { assertTrue("row $it finished", onScreen("T $it-0")) }
        val at = homeRowIndex!!
        press(KeyEvent.KEYCODE_DPAD_UP); assertEquals(at - 1, homeRowIndex); homePinned()
    }

    @Test fun `lost focus comes back by itself`() {
        home { true }
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        val gone = state.homeFocusKey!!
        // The focused card disappears.
        AppState_set("rows", List(16) { i -> homeRow(i, true).let { r -> if (i == 2) r.copy(items = r.items.drop(1)) else r } })
        repeat(4) { compose.mainClock.advanceTimeBy(400); compose.waitForIdle() }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue("on ${state.homeFocusKey}", state.homeFocusKey != gone); homePinned()
        // The whole row disappears.
        AppState_set("rows", List(16) { homeRow(it, true) }.filterIndexed { i, _ -> i != homeRowIndex })
        repeat(4) { compose.mainClock.advanceTimeBy(400); compose.waitForIdle() }
        val before = homeRowIndex
        focusedNode() // something has focus again, without a press
        press(KeyEvent.KEYCODE_DPAD_DOWN); assertTrue(homeRowIndex != before); homePinned()
    }

    @Test fun `quick presses walk row by row`() {
        home { true }
        compose.mainClock.autoAdvance = false
        repeat(8) { send(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_DOWN); compose.mainClock.advanceTimeBy(60)
            send(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_UP); compose.mainClock.advanceTimeBy(140) }
        compose.mainClock.autoAdvance = true; compose.waitForIdle()
        assertEquals(7, homeRowIndex); homePinned()
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals("movie|c7|7-1", state.homeFocusKey)
    }

    @Test fun `right straight after down still moves right`() {
        home { true }
        compose.mainClock.autoAdvance = false
        repeat(6) { send(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_DOWN); compose.mainClock.advanceTimeBy(60)
            send(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_UP); compose.mainClock.advanceTimeBy(100) }
        send(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_DOWN); compose.mainClock.advanceTimeBy(50); send(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_UP)
        compose.mainClock.autoAdvance = true; compose.waitForIdle()
        assertEquals("movie|c5|5-1", state.homeFocusKey); homePinned()
    }

    /** Where the page is: row, then pixels into it. */
    private fun pageAt() = state.homeList.let { it.firstVisibleItemIndex * 100_000L + it.firstVisibleItemScrollOffset }

    /** Runs the clock a frame at a time, failing if the page ever moves back down. */
    private fun onlyUp(what: String, ms: Int = 2_000) {
        var last = pageAt(); var row = homeRowIndex ?: 0
        repeat(ms / 16) {
            compose.mainClock.advanceTimeBy(16)
            val now = pageAt(); val r = homeRowIndex ?: 0
            assertTrue("$what: page went back down, $last to $now", now <= last + 2)
            assertTrue("$what: focus went back down, $row to $r", r <= row)
            last = now; row = r
        }
    }

    @Test fun `letting go of up never scrolls back down`() {
        for (repeats in listOf(3, 4, 5, 6, 7, 8, 9)) {
            if (repeats == 3) home { true } else repeat(12) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
            if (repeats == 3) repeat(12) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
            compose.mainClock.autoAdvance = false
            send(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_DOWN); compose.mainClock.advanceTimeBy(400)
            repeat(repeats) { send(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_DOWN, it + 1); compose.mainClock.advanceTimeBy(48) }
            send(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_UP)
            onlyUp("held for $repeats")
            compose.mainClock.autoAdvance = true; compose.waitForIdle(); homePinned()
        }
    }

    @Test fun `quick ups never scroll back down`() {
        home { true }
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 25)
        compose.mainClock.autoAdvance = false
        repeat(5) { send(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_DOWN); compose.mainClock.advanceTimeBy(50)
            send(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_UP); onlyUp("press $it", 80) }
        onlyUp("after")
        compose.mainClock.autoAdvance = true; compose.waitForIdle(); homePinned()
    }

    @Test fun `posters arriving on a row you passed don't pull you back to it`() {
        home { it < 4 }
        repeat(6) { press(KeyEvent.KEYCODE_DPAD_DOWN) } // resting on a row that's still loading
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_UP) }
        val at = homeRowIndex
        AppState_set("rows", List(16) { homeRow(it, true) })
        repeat(4) { compose.mainClock.advanceTimeBy(400); compose.waitForIdle() }
        assertEquals(at, homeRowIndex); homePinned()
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals(at, homeRowIndex)
    }

    @Test fun `loading rows are as tall as finished ones`() {
        home { it % 2 == 0 }
        press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_DOWN)
        val sizes = state.homeList.layoutInfo.visibleItemsInfo.filter { it.key != "hero" }.map { it.size }
        assertTrue("$sizes", sizes.size > 1 && sizes.toSet().size == 1)
    }

    /** A picture of the loading screen, to look at: app/build.nosync/starting.png. */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `the loading screen draws`() {
        compose.mainClock.autoAdvance = false
        compose.setContent { EncoreTheme { app.encore.tv.ui.StartingScreen(Meta(id = "a", type = "movie", name = "A Film", description = "What it is about."), null, "RESUMING", "Checking stream 1 of 8…") } }
        compose.mainClock.advanceTimeBy(700)
        compose.runOnUiThread {
            val v = compose.activity.window.decorView
            val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(b))
            java.io.File("build.nosync/starting.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun jellyfin(status: app.encore.tv.store.JellyfinSync.Status) {
        val f = app.encore.tv.store.JellyfinSync::class.java.getDeclaredField("status\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(state.jellyfin) as androidx.compose.runtime.MutableState<Any>).value = status
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(500); compose.waitForIdle()
    }
    private fun focusedText() = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Focused, true))
        .fetchSemanticsNodes().joinToString { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.joinToString(" ") ?: "field" }

    @Test fun `languages are picked by name, and Back returns to that setting`() {
        state = app.encore.tv.store.AppState(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        state.settings.preferredAudioLanguages = "ja"; state.settings.subtitleLanguage = "eng"
        state.open(app.encore.tv.store.Screen.Settings)
        compose.setContent { EncoreTheme { when (val s = state.screen) {
            is app.encore.tv.store.Screen.LanguagePick -> app.encore.tv.ui.LanguagePickScreen(state, s.audio)
            else -> app.encore.tv.ui.SettingsScreen(state)
        } } }
        fun settle() { compose.mainClock.advanceTimeBy(600); compose.waitForIdle() }
        fun downTo(text: String) { var n = 0; while (text !in focusedText() && n++ < 40) press(KeyEvent.KEYCODE_DPAD_DOWN); assertTrue(focusedText(), text in focusedText()) }
        settle()
        downTo("Tried in order"); assertTrue(focusedText(), "Japanese" in focusedText())
        press(KeyEvent.KEYCODE_DPAD_CENTER); settle(); assertTrue(focusedText(), "Japanese" in focusedText())
        downTo("Korean"); press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("ja,kor", state.settings.preferredAudioLanguages)
        compose.runOnUiThread { state.back() }; settle()
        assertTrue(focusedText(), "Japanese, Korean" in focusedText())
        downTo("Language"); press(KeyEvent.KEYCODE_DPAD_CENTER); settle()
        assertTrue(focusedText(), "English" in focusedText())
        downTo("Spanish"); press(KeyEvent.KEYCODE_DPAD_CENTER); settle()
        assertEquals("spa", state.settings.subtitleLanguage)
        assertTrue(focusedText(), "Spanish" in focusedText() && state.screen == app.encore.tv.store.Screen.Settings)
    }

    @Test fun `signing in and out far down Settings keeps the highlight there`() {
        state = app.encore.tv.store.AppState(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        state.settings.manifestUrl = "https://example.test/stremio/id/secret/manifest.json"
        state.settings.jellyfinSync = true
        compose.setContent { EncoreTheme { app.encore.tv.ui.SettingsScreen(state) } }
        compose.mainClock.advanceTimeBy(500); compose.waitForIdle()
        jellyfin(app.encore.tv.store.JellyfinSync.Status.SignedOut)
        var tries = 0
        while ("AIOStreams Profile" !in focusedText() && tries++ < 40) press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_DOWN); tries = 0
        while (focusedText() != "Sign In" && tries++ < 4) press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Sign In", focusedText())
        jellyfin(app.encore.tv.store.JellyfinSync.Status.SignedIn("me"))
        assertTrue("after signing in: ${focusedText()}", "Signed in as me" in focusedText())
        jellyfin(app.encore.tv.store.JellyfinSync.Status.SignedOut)
        assertEquals("Sign In", focusedText())
    }
}
