package app.encore.tv

import app.encore.tv.addon.AddonClient
import app.encore.tv.addon.LenientJson
import app.encore.tv.addon.Manifest
import app.encore.tv.addon.Meta
import app.encore.tv.store.AppState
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
    private val asked = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()

    @Before fun start() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val base = "http://127.0.0.1:${server.localPort}"
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { socket.use { c ->
                    val lines = c.getInputStream().bufferedReader()
                    val kind = lines.readLine().split(" ")[1].split("/")[1]
                    while (lines.readLine().isNotEmpty()) Unit
                    asked.getOrPut(kind) { AtomicInteger() }.incrementAndGet()
                    Thread.sleep(delays[kind] ?: 0)
                    val body = when (kind) {
                        "stream" -> """{"streams":[{"name":"One","url":"$base/one/film.mkv"},{"name":"Two","url":"$base/two/film.mkv"},{"name":"Three","url":"$base/three/film.mkv"}]}"""
                        "subtitles" -> """{"subtitles":[{"id":"1","lang":"eng","url":"$base/a.srt"}]}"""
                        "slow", "quick" -> """{"id":"t","name":"$kind","version":"1","resources":["stream"],"types":["movie"],"catalogs":[]}"""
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
        assertTrue("took $took ms", took in 2500..6000)
    }

    @Test fun `a merely slow first stream still wins`() {
        delays += mapOf("one" to 2000L)
        play()
        assertEquals("One", state.playback!!.stream.name)
    }

    @Test fun `pressing Play while the title's check is running doesn't ask twice`() {
        delays += mapOf("one" to 1500L)
        state.prewarm(Meta(id = "film", type = "movie", name = "Film"), null)
        val until = System.currentTimeMillis() + 1200
        while (System.currentTimeMillis() < until) { shadowOf(android.os.Looper.getMainLooper()).idleFor(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(20) }
        play()
        assertEquals(1, asked["one"]!!.get())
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
