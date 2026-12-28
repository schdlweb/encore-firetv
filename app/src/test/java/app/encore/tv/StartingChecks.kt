package app.encore.tv

import app.encore.tv.addon.AddonClient
import app.encore.tv.addon.LenientJson
import app.encore.tv.addon.Manifest
import app.encore.tv.addon.Meta
import app.encore.tv.store.AppState
import app.encore.tv.store.Handoff
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import java.util.concurrent.atomic.AtomicInteger

/** How long Play waits, against a small addon on this machine that answers as slowly as it's told to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class StartingChecks {
    private lateinit var server: ServerSocket
    private lateinit var state: AppState
    private val delays = HashMap<String, Long>()
    private val broken = java.util.concurrent.CopyOnWriteArraySet<String>()
    private val asked = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()

    @Before fun start() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val base = "http://127.0.0.1:${server.localPort}"
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { socket.use { c ->
                    val lines = c.getInputStream().bufferedReader()
                    val path = lines.readLine().split(" ")[1]
                    val kind = if (path.startsWith("/catalog/")) path.substringAfterLast('/').substringBefore('.') else path.split("/")[1]
                    while (lines.readLine().isNotEmpty()) Unit
                    asked.getOrPut(kind) { AtomicInteger() }.incrementAndGet()
                    Thread.sleep(delays[kind] ?: 0)
                    val body = if (kind in broken) "{}" else when (kind) {
                        "early", "late" -> """{"metas":[{"id":"$kind","type":"movie","name":"$kind","background":"https://example.test/$kind"}]}"""
                        "stream" -> """{"streams":[{"name":"One","url":"$base/one/film.mkv"},{"name":"Two","url":"$base/two/film.mkv"},{"name":"Three","url":"$base/three/film.mkv"}]}"""
                        "subtitles" -> """{"subtitles":[{"id":"1","lang":"eng","url":"$base/a.srt"}]}"""
                        "slow", "quick" -> """{"id":"t","name":"$kind","version":"1","resources":["stream"],"types":["movie"],"catalogs":[]}"""
                        "gone" -> "{}"
                        else -> "video"
                    }
                    val type = if (body == "video") "video/x-matroska" else "application/json"
                    c.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${if (body == "video") 9_000_000_000L else body.length.toLong()}\r\nConnection: close\r\n\r\n$body".toByteArray()); flush()
                    }
                } } }
            }
        }
        state = AppState(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        set("client", AddonClient(base))
        set("manifest", Manifest.parse(LenientJson.parseToJsonElement("""{"id":"t","name":"T","version":"1","resources":["stream","subtitles"],"types":["movie"],"catalogs":[]}""") as JsonObject))
    }
    @After fun stop() = server.close()

    private fun set(name: String, value: Any) {
        val f = AppState::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(state) as androidx.compose.runtime.MutableState<Any?>).value = value
    }

    /** Milliseconds until the player opens. The test's clock and the real one move together. */
    private fun play(limit: Long = 20_000): Long {
        val t0 = System.currentTimeMillis()
        state.requestPlay(Meta(id = "film", type = "movie", name = "Film"), null)
        while (state.playback == null && System.currentTimeMillis() - t0 < limit) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(20)
        }
        assertNotNull("never started: ${state.playStatus}", state.playback)
        return System.currentTimeMillis() - t0
    }

    @Test fun `subtitles load alongside the stream, not after its check`() {
        delays += mapOf("stream" to 1000L, "one" to 1000L, "subtitles" to 2000L)
        val took = play()
        assertEquals("One", state.playback!!.stream.name)
        assertEquals(1, state.playback!!.subtitles.size)
        assertTrue("took $took ms", took < 3000) // one after another: 4000
    }

    @Test fun `a stuck first stream gives way to the next`() {
        delays += mapOf("one" to 15_000L)
        val took = play()
        assertEquals("Two", state.playback!!.stream.name)
        assertTrue("took $took ms", took in 900..2500) // the next is ready at once, and waits a second for it
    }

    @Test fun `a merely slow first stream still wins`() {
        delays += mapOf("one" to 700L)
        play()
        assertEquals("One", state.playback!!.stream.name)
    }

    @Test fun `a failed stream is replaced at once while the best is still stuck`() {
        broken += "two"
        delays += mapOf("one" to 15_000L)
        val took = play()
        assertEquals("Three", state.playback!!.stream.name)
        assertTrue("took $took ms", took < 2500)
    }

    private fun lastTime(kind: String, trusted: Boolean = true) = state.watch.rememberStream(
        app.encore.tv.addon.StreamItem(null, null, null, "http://127.0.0.1:${server.localPort}/$kind/film.mkv", null, null, null, null, "film.mkv", null, emptyMap()),
        "film", "film", trusted)

    @Test fun `resuming starts on last time's stream before the list is in`() {
        delays += mapOf("stream" to 2500L)
        lastTime("two")
        val took = play()
        assertTrue("took $took ms", took < 2000)
        val req = state.playback!!
        assertTrue(req.url.contains("/two/")); assertEquals(1, req.alternatives.size)
        turn(3500)
        assertTrue("same player", state.playback === req)
        assertEquals(setOf("One", "Two", "Three"), req.alternatives.map { it.name }.toSet())
        assertEquals("the link was asked twice", 1, asked["two"]!!.get())
    }

    @Test fun `a dead or unsure link from last time waits for the list`() {
        delays += mapOf("stream" to 700L)
        lastTime("gone")
        play(); assertEquals("One", state.playback!!.stream.name)
        assertEquals(null, state.streamFailure(state.playback!!.stream))
        state.endPlayback()
        lastTime("two", trusted = false)
        play(); assertEquals("Two", state.playback!!.stream.name) // named: it came from the list
    }

    @Test fun `when nothing works, trying again asks the addon again`() {
        broken += setOf("one", "two", "three")
        state.requestPlay(Meta(id = "film", type = "movie", name = "Film"), null)
        turn(1500)
        assertTrue("${state.playStatus}", state.playStatus!!.failed)
        assertEquals(3, state.playStatus!!.failures.size)
        broken.clear()
        play()
        assertEquals(2, asked["stream"]!!.get())
    }

    @Test fun `pressing Play while the title's check is running doesn't ask twice`() {
        delays += mapOf("one" to 1500L)
        state.prewarm(Meta(id = "film", type = "movie", name = "Film"), null)
        val until = System.currentTimeMillis() + 1200
        while (System.currentTimeMillis() < until) { shadowOf(android.os.Looper.getMainLooper()).idleFor(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(20) }
        play()
        assertEquals(1, asked["one"]!!.get())
    }

    @Test fun `switch keeps current player until ready and preserves exact early position`() {
        play()
        val initial = state.playback!!
        val other = initial.alternatives.first { it.name == "Three" }
        delays["three"] = 300
        var clock = 2000L
        var paused = false
        state.switchStream(initial, other) { Handoff(clock, paused, 1.25f) }
        assertTrue(state.playback === initial)
        assertEquals(null, state.playStatus)
        clock = 4750; paused = true // paused while the link was being checked
        turn(750)
        val next = state.playback!!
        assertEquals(other, next.stream)
        assertEquals(4.75, next.startAt!!, 0.001)
        assertTrue(next.paused && next.speed == 1.25f && next.replacing)
        assertTrue(initial.session != next.session)
        assertEquals(null, state.switching)
    }

    @Test fun `late recovery cannot reopen a closed player`() {
        play()
        val initial = state.playback!!
        delays["one"] = 350
        state.recoverFromCutoff(initial, 55.0)
        state.endPlayback()
        turn(700)
        assertEquals(null, state.playback)
        assertEquals(null, state.playerNotice)
        assertEquals(null, state.playerProblem)
    }

    @Test fun `the latest stream choice wins over a pending check`() {
        play()
        val initial = state.playback!!
        delays["three"] = 450
        state.switchStream(initial, initial.alternatives.first { it.name == "Three" }) {
            error("Cancelled choice read a disposed player")
        }
        val chosen = initial.alternatives.first { it.name == "Two" }
        state.switchStream(initial, chosen) { Handoff(98000, false, 1f) }
        turn(850)
        assertEquals(chosen, state.playback!!.stream)
        assertEquals(null, state.playerNotice)
    }

    @Test fun `audio retry is bounded and never marks a stream failed`() {
        play()
        val initial = state.playback!!
        assertTrue(state.retryAudio(initial, 12345, false, 1.5f))
        val next = state.playback!!
        assertTrue(next.stereoRetry && next.session != initial.session)
        assertEquals(12.345, next.startAt!!, 0.001)
        assertTrue(!state.retryAudio(next, 12345, false, 1.5f))
        assertEquals(null, state.streamFailure(initial.stream))
        state.reopenAudio(next, 12345, 1.5f)
        val manual = state.playback!!
        assertTrue(!manual.stereoRetry && !manual.paused && manual.replacing)
        assertEquals(12.345, manual.startAt!!, 0.001)
        assertTrue(!state.retryAudio(initial, 0, false, 1f))
    }

    @Test fun `a stream that dies during a failed switch is still recovered`() {
        play()
        val initial = state.playback!!
        val gone = initial.alternatives.first { it.name == "Three" }.copy(url = "http://127.0.0.1:${server.localPort}/gone/film.mkv")
        delays["gone"] = 300
        state.switchStream(initial, gone) { Handoff(55_000, false, 1f) }
        state.recoverFromCutoff(initial, 55.0) // the one playing ends too soon, while the new link is checked
        assertTrue(state.playback === initial)
        turn(1500)
        assertTrue("left on a dead player", state.playback !== initial || state.playerProblem != null)
        assertEquals(55.0, state.playback!!.startAt!!, 0.001)
    }

    @Test fun `backing out of a switch recovers a stream that died meanwhile`() {
        play()
        val initial = state.playback!!
        delays["three"] = 5000
        state.switchStream(initial, initial.alternatives.first { it.name == "Three" }) { Handoff(55_000, false, 1f) }
        state.recoverFromCutoff(initial, 55.0, 1.5f)
        state.cancelSwitch()
        turn(1000)
        assertTrue(state.playback !== initial)
        assertEquals("One", state.playback!!.stream.name); assertEquals(1.5f, state.playback!!.speed)
    }

    @Test fun `switching still waits for the original language`() {
        state.lookUpLanguage = { _, _ -> kotlinx.coroutines.delay(1500); "ko" }
        val initial = playFilm("tt0000077")
        assertNotNull(initial.languageLookup)
        state.switchStream(initial, initial.alternatives.first { it.name == "Two" }) { Handoff(5000, false, 1f) }
        turn(600)
        assertTrue(state.playback !== initial)
        assertNotNull("the lookup was dropped", state.playback!!.languageLookup)
    }

    // MARK: Original language

    private fun film(id: String) = Meta(id = id, type = "movie", name = "Film", country = "France")
    private fun turn(ms: Long) {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) { shadowOf(android.os.Looper.getMainLooper()).idleFor(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(20) }
    }
    private fun playFilm(id: String): app.encore.tv.store.PlaybackRequest {
        state.endPlayback(); state.requestPlay(film(id), null)
        val t0 = System.currentTimeMillis()
        while (state.playback == null && System.currentTimeMillis() - t0 < 10_000) turn(20)
        return state.playback!!
    }

    @Test fun `the player opens on a guess while the language is looked up, and the answer is kept`() {
        val asked = AtomicInteger(); val answer = kotlinx.coroutines.CompletableDeferred<String?>()
        state.lookUpLanguage = { _, guess -> assertEquals("fre", guess); asked.incrementAndGet(); answer.await() }
        val first = playFilm("tt0000001")
        assertTrue("${first.audioLanguages}", "fr" in first.audioLanguages)
        assertNotNull(first.languageLookup)
        playFilm("tt0000001")
        assertEquals("a lookup under way is shared", 1, asked.get())
        answer.complete("kor"); turn(100)
        val later = playFilm("tt0000001")
        assertEquals(null, later.languageLookup)
        assertTrue("${later.audioLanguages}", "ko" in later.audioLanguages && "fr" !in later.audioLanguages)
        assertEquals(1, asked.get())
        // Also after the app is opened again.
        val again = AppState(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        assertTrue("ko" in again.audioLanguages(film("tt0000001")))
    }

    @Test fun `a failed lookup is tried again, and a title without an IMDb id isn't looked up`() {
        val asked = AtomicInteger()
        state.lookUpLanguage = { _, _ -> asked.incrementAndGet(); null }
        playFilm("tt0000002"); turn(100); playFilm("tt0000002")
        assertEquals(2, asked.get())
        assertEquals(null, playFilm("film").languageLookup)
        assertEquals(2, asked.get())
    }

    @Test fun `disconnect ignores an in-flight manifest`() {
        delays["slow"] = 300
        state.connect("http://127.0.0.1:${server.localPort}/slow/manifest.json")
        state.disconnect()
        turn(600)
        assertEquals(null, state.client)
        assertTrue(!state.connecting && state.settings.manifestUrl.isEmpty())
    }

    @Test fun `hero appears before the slowest row and stays first`() {
        delays["late"] = 1200
        set("manifest", Manifest.parse(LenientJson.parseToJsonElement(
            """{"id":"t","name":"T","version":"1","resources":["catalog"],"types":["movie"],"catalogs":[{"id":"late","type":"movie","name":"A"},{"id":"early","type":"movie","name":"B"}]}"""
        ) as JsonObject))
        state.loadRows()
        turn(600)
        assertEquals(listOf("early"), state.heroes.map { it.id })
        turn(1100)
        assertEquals(listOf("early", "late"), state.heroes.map { it.id })
    }

    @Test fun `choosing manually stops automatic checks`() {
        delays["one"] = 900
        delays["two"] = 900
        state.requestPlay(film("film"), null)
        turn(400)
        state.choosePendingStream()
        turn(1000)
        assertTrue(state.playStatus?.choosing == true)
        assertEquals(null, state.playback)
        state.cancelPlay()
        assertEquals(null, state.playStatus)
    }

    // MARK: A slow addon

    @Test fun `a new link takes over from one that isn't answering`() {
        delays += mapOf("slow" to 1500L)
        val base = "http://127.0.0.1:${server.localPort}"
        state.connect("$base/slow/manifest.json")
        state.skipConnecting()
        assertTrue(state.skippedConnecting && state.screen == app.encore.tv.store.Screen.Settings)
        state.connect("$base/quick/manifest.json")
        turn(2500)
        assertEquals("quick", state.manifest!!.name)
        assertEquals("$base/quick/manifest.json", state.settings.manifestUrl)
        assertTrue(!state.skippedConnecting && !state.connecting)
    }
}
