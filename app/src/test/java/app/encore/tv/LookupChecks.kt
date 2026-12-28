package app.encore.tv

import android.graphics.Bitmap
import app.encore.tv.addon.AddonClient
import app.encore.tv.addon.AnimeInfo
import app.encore.tv.addon.FreshArtwork
import app.encore.tv.addon.Meta
import app.encore.tv.addon.Video
import coil.ImageLoader
import coil.disk.DiskCache
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** A lookup that failed must not pass for an answer. Against a server on this machine that says what it's told to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class LookupChecks {
    private lateinit var server: ServerSocket
    private lateinit var base: String
    /** Path (without its query) to status and body; anything else is a 503. */
    private val answers = ConcurrentHashMap<String, Pair<Int, ByteArray>>()
    private val urls = AnimeInfo.armUrl to AnimeInfo.aniListUrl

    @Before fun start() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        base = "http://127.0.0.1:${server.localPort}"
        AnimeInfo.armUrl = "$base/arm"; AnimeInfo.aniListUrl = "$base/anilist"
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { socket.use { c ->
                    val input = c.getInputStream().bufferedReader()
                    val path = input.readLine().split(" ")[1].substringBefore('?')
                    var length = 0
                    while (true) { val l = input.readLine(); if (l.isEmpty()) break; if (l.startsWith("Content-Length:", true)) length = l.substringAfter(':').trim().toInt() }
                    repeat(length) { input.read() }
                    val (code, body) = answers[path] ?: (503 to ByteArray(0))
                    c.getOutputStream().apply { write("HTTP/1.1 $code X\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
                } } }
            }
        }
    }
    @After fun stop() { server.close(); AnimeInfo.armUrl = urls.first; AnimeInfo.aniListUrl = urls.second }

    private fun say(path: String, code: Int, body: String) { answers[path] = code to body.toByteArray() }
    // Each test asks about a title of its own: answers are kept for the session.
    private fun show(id: String) = Meta(id = id, type = "series", name = "Show", genres = listOf("Animation"),
        videos = listOf(Video(id = "$id:1:1", title = "One", season = 1, episode = 1, released = Instant.now(), thumbnail = null, overview = null)))
    private fun seasons(vararg mal: Int) = mal.withIndex().joinToString(",", "[", "]") { (i, m) -> """{"myanimelist":$m,"media":"TV","thetvdb-season":${i + 1}}""" }

    @Test fun `a season is only settled once it has been answered`() = runBlocking {
        val client = AddonClient(base)
        suspend fun ask(id: String = "tt901") = AnimeInfo.addingMissingSeasons(show(id), client)
        assertFalse("ARM down", ask().second)
        say("/arm", 200, seasons(901, 902))
        assertFalse("the addon failed", ask().second)
        say("/meta/anime/mal:902.json", 404, "{}")
        assertTrue("the addon hasn't got it", ask().second)
        say("/meta/anime/mal:902.json", 200, """{"meta":{"id":"mal:902","type":"anime","name":"S2","videos":[{"id":"mal:902:1","season":1,"episode":1}]}}""")
        val (filled, complete) = ask()
        assertTrue(complete); assertEquals(listOf("tt901:1:1", "tt901:2:1"), filled.videos.map { it.id })
    }

    @Test fun `air times are only settled once AniList has answered`() = runBlocking {
        assertFalse("ARM down", AnimeInfo.withAirTimes(show("tt911")).second)
        say("/arm", 200, seasons(911))
        say("/anilist", 429, """{"data":null}""")
        assertFalse("asked too often", AnimeInfo.withAirTimes(show("tt911")).second)
        say("/anilist", 404, """{"errors":[{"status":404}],"data":{"Media":null}}""")
        assertTrue("AniList hasn't got it", AnimeInfo.withAirTimes(show("tt911")).second)
    }

    /** The picture loader needs the main thread, so the test itself runs on another. */
    private fun offMain(test: suspend () -> Unit) {
        val job = java.util.concurrent.CompletableFuture.runAsync { runBlocking { test() } }
        val end = System.currentTimeMillis() + 20_000
        while (!job.isDone && System.currentTimeMillis() < end) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(5) }
        job.get(1, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun picture(px: Int) = java.io.ByteArrayOutputStream().also {
        Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    @Test fun `saved artwork is replaced by a new picture, never by a failure`() = offMain {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val disk = DiskCache.Builder().directory(ctx.cacheDir.resolve("artwork-test")).maxSizeBytes(9_000_000).build()
        val loader = ImageLoader.Builder(ctx).diskCache(disk).memoryCache(null).respectCacheHeaders(false).build()
        val url = "$base/poster"
        suspend fun width() = (loader.execute(ImageRequest.Builder(ctx).data(url).size(coil.size.Size.ORIGINAL).build()) as? SuccessResult)?.drawable?.intrinsicWidth
        say("/poster", 404, "no")
        assertEquals("not there yet", null, width())
        answers["/poster"] = 200 to picture(10)
        assertEquals("and asked for again", 10, width())
        val fresh = FreshArtwork { disk }
        say("/poster", 500, "no"); assertFalse(fresh.refresh(url)); assertEquals(10, width())
        say("/poster", 200, "<html>"); assertFalse(fresh.refresh(url)); assertEquals(10, width())
        answers["/poster"] = 200 to picture(20)
        assertEquals("the saved copy shows meanwhile", 10, width())
        assertTrue(fresh.refresh(url)); say("/poster", 500, "no"); assertEquals(20, width())
    }

    // From Tests/main.swift "Preferred languages".
    @Test fun preferredLanguages() {
        val l = app.encore.tv.addon.Languages
        assertEquals(listOf("en"), l.chosen("en,eng")); assertEquals(emptyList<String>(), l.chosen(" , "))
        assertEquals(listOf("xx", "jpn"), l.chosen("xx, jpn"))
        assertEquals("en,jpn", l.toggled("jpn", "en,eng")); assertEquals("jpn", l.toggled("eng", "en, jpn,eng"))
        assertEquals("", l.toggled("ger", "deu,de")); assertEquals("", l.toggled("xx", "xx"))
        assertEquals("each is a language of its own", l.common.size, l.chosen(l.common.joinToString(",")).size)
    }
}
