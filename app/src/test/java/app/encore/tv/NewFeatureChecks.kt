package app.encore.tv

import app.encore.tv.addon.Languages
import app.encore.tv.addon.readLimited
import okhttp3.ResponseBody.Companion.toResponseBody
import app.encore.tv.addon.unescapeHtml
import app.encore.tv.addon.MkvChapters
import app.encore.tv.addon.SegmentService
import app.encore.tv.addon.SkipSegment
import app.encore.tv.store.CutoffRecovery
import app.encore.tv.store.JellyfinSync
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class NewFeatureChecks {
    @Test fun decodedResponseLimits() {
        assertEquals("abcd", "abcd".toResponseBody().readLimited(4))
        val chunked = object : okhttp3.ResponseBody() {
            val data = okio.Buffer().writeUtf8("abcde")
            override fun contentType(): okhttp3.MediaType? = null
            override fun contentLength() = -1L
            override fun source() = data
        }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { chunked.readLimited(4) }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { "abcde".toResponseBody().readLimited(4) }
    }

    // Ported from Tests/main.swift "CutoffRecovery".
    @Test fun cutoffRecovery() {
        fun ending(p: Double, d: Double) = CutoffRecovery.isRealEnding(p, d)
        assertFalse(ending(18.0, 90.0))
        assertFalse(ending(700.0, 1440.0))
        assertTrue(ending(1439.0, 1440.0))
        assertTrue(ending(1420.0, 1440.0))
        assertFalse(ending(1380.0, 1440.0))
        assertTrue(ending(7100.0, 7200.0))
        assertTrue(ending(12.0, 0.0))
        val first = CutoffRecovery.after(null, 600.0)
        assertEquals(CutoffRecovery.Action.RETRY_SAME_STREAM, first.action)
        val second = CutoffRecovery.after(first, 601.0)
        assertEquals(CutoffRecovery.Action.TRY_ANOTHER_STREAM, second.action)
        val third = CutoffRecovery.after(second, 602.0)
        assertEquals(CutoffRecovery.Action.TRY_ANOTHER_STREAM, third.action)
        assertEquals(CutoffRecovery.Action.GIVE_UP, CutoffRecovery.after(third, 603.0).action)
        assertEquals(600.0, third.position, 0.0)
        assertEquals(CutoffRecovery(900.0, 1), CutoffRecovery.after(third, 900.0))
    }

    // Ported from Tests/main.swift "JellyfinSync item ids".
    @Test fun jellyfinIds() {
        val id = JellyfinSync.itemId("tt0903747", "series", 2, 13)!!
        val back = JellyfinSync.decode(id)!!
        assertEquals("tt0903747", back.imdb)
        assertEquals(2, back.season)
        assertEquals(13, back.episode)
        val movie = JellyfinSync.decode(JellyfinSync.itemId("tt0111161", "movie")!!)!!
        assertNull(movie.season); assertNull(movie.episode)
        assertNull(JellyfinSync.itemId("mal:5114", "anime"))
        assertNull(JellyfinSync.decode("not-an-id"))
    }

    @Test fun languageCodes() {
        assertTrue(Languages.codes("jpn").contains("ja"))
        assertTrue(Languages.codes("chi").containsAll(listOf("chi", "zho", "zh")))
        assertTrue(Languages.codes("fre").contains("fr"))
        assertEquals(Languages.codes("ger").size, Languages.codes("ger").toSet().size)
    }

    @Test fun chapterSegments() {
        val ch = listOf(
            MkvChapters.Chapter("Prologue", 0.0), MkvChapters.Chapter("Opening", 5.0), MkvChapters.Chapter("Part A", 95.0),
            MkvChapters.Chapter("Ending", 1200.0), MkvChapters.Chapter("Preview", 1290.0),
        )
        val segs = SegmentService.fromChapters(ch, 1300.0)
        assertEquals(listOf(SkipSegment.Kind.INTRO, SkipSegment.Kind.OUTRO), segs.map { it.kind })
        assertEquals(5.0, segs[0].start, 0.0); assertEquals(95.0, segs[0].end, 0.0)
        assertEquals(1200.0, segs[1].start, 0.0)
        // A 20-minute "Intro" is a mislabel.
        assertTrue(SegmentService.fromChapters(listOf(MkvChapters.Chapter("Intro", 0.0), MkvChapters.Chapter("Main", 1200.0)), 2400.0).isEmpty())
        assertEquals(1, SegmentService.fromChapters(listOf(MkvChapters.Chapter("OP 1", 0.0), MkvChapters.Chapter("A", 90.0)), 1400.0).size)
    }

    /** Reads chapters from a real MKV over HTTP ranges (needs ENCORE_TEST_MKV_URL; see the README). */
    @Test fun mkvChaptersOverHttp() = runBlocking {
        val url = System.getenv("ENCORE_TEST_MKV_URL")
        assumeTrue(url != null)
        val expected = listOf("Prologue" to 0.0, "Opening" to 5.0, "Part A" to 95.0, "Ending" to 1200.0, "Preview" to 1290.0)
        val inHead = MkvChapters.read(url!!, emptyMap())
        assertEquals(expected, inHead.map { it.title to it.time })
        // A tiny first read: the Chapters element is only found through the SeekHead and a second range request.
        for (head in listOf(120, 200, 400)) {
            assertEquals("head=$head", expected, MkvChapters.read(url, emptyMap(), headBytes = head).map { it.title to it.time })
        }
    }

    @Test fun htmlEntities() {
        assertEquals("Jun'ya Enoki", "Jun&apos;ya Enoki".unescapeHtml())
        assertEquals("Tom & Jerry “live”", "Tom &amp; Jerry &ldquo;live&rdquo;".unescapeHtml())
        assertEquals("caf\u00e9 &unknown;", "caf&#233; &unknown;".unescapeHtml())
    }
}
