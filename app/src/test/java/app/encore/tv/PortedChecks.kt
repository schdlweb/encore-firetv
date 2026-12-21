package app.encore.tv

import app.encore.tv.addon.AddonClient
import app.encore.tv.addon.EpisodeMatcher
import app.encore.tv.addon.Meta
import app.encore.tv.addon.StreamItem
import app.encore.tv.addon.StreamProbe
import app.encore.tv.addon.StreamRanking
import app.encore.tv.addon.Video
import app.encore.tv.store.StreamChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The checks from Encore's Tests/main.swift that cover logic this port shares. */
class PortedChecks {
    private fun stream(file: String, group: String? = null, size: Long? = null, url: String? = "https://x/$file") =
        StreamItem(null, null, null, url, null, null, null, group, file, size, emptyMap())

    @Test fun errorVideoReason() {
        fun r(s: String) = StreamProbe.errorVideoReason(s)
        assertEquals("Debrid download failed", r("https://aio.example/static/download_failed.mp4"))
        assertEquals("Not cached yet (debrid is still downloading it)", r("https://aio.example/static/downloading.mp4"))
        assertEquals("Release is a RAR archive", r("https://torrentio.example/videos/failed_rar_v2.mp4"))
        assertTrue(r("https://aio.example/static/something_new.mp4")!!.contains("something_new"))
        assertNull(r("https://aio.example/static/200.mp4"))
        assertNull(r("https://cdn.example/files/Show.S01E01.mp4"))
        assertNull(r("https://cdn.example/static/Show.S01E01.mkv"))
    }

    @Test fun markers() {
        fun m(s: String) = EpisodeMatcher.markers(s).let { Triple(it.season, it.episode, it.seasonRange) }
        assertEquals(Triple(1, 5, null), m("Show.S01E05.1080p.mkv"))
        assertEquals(Triple(3, 1, null), m("Show S3 - 01 [1080p]"))
        assertEquals(Triple(2, 1, null), m("Kaguya 2 - 01.mkv"))
        assertEquals(Triple(null, 5, null), m("[Group] Show - 05v2 [1080p].mkv"))
        assertEquals(Triple(null, null, 1..3), m("Show.S01-S03.Complete"))
        assertEquals(Triple(null, null, 1..3), m("Show Seasons 1 to 3"))
        assertEquals(Triple(2, null, null), m("Show Season 2 Batch"))
        assertEquals(Triple(2, null, null), m("Show 2nd Season"))
        assertEquals(Triple(null, null, null), m("Just A Movie 2019 1080p"))
    }

    @Test fun isMismatch() {
        val s1e1 = EpisodeMatcher(1, 1, listOf("the first kiss that never ends"))
        assertFalse(s1e1.isMismatch("Show.S01E01.mkv"))
        assertTrue(s1e1.isMismatch("Show.S02E01.mkv"))
        assertTrue(s1e1.isMismatch("Show.S01E02.mkv"))
        assertTrue(s1e1.isMismatch("Kaguya 2 - 01.mkv"))
        assertTrue(s1e1.isMismatch("Kaguya-sama - The First Kiss Never Ends - S01E01.mkv"))
        assertFalse(s1e1.isMismatch("Show.S01-S03.Complete"))
        assertTrue(s1e1.isMismatch("Show.S02-S03.Complete"))
        assertFalse(s1e1.isMismatch("Show 1080p BluRay"))
        val s3e1 = EpisodeMatcher(3, 1, emptyList(), absoluteEpisode = 49)
        assertFalse(s3e1.isMismatch("Show - 49 [1080p].mkv"))
        assertTrue(s3e1.isMismatch("Show - 48 [1080p].mkv"))
        assertFalse(EpisodeMatcher.NONE.isMismatch("Show.S09E09.mkv"))
    }

    @Test fun nameChecks() {
        assertTrue(StreamItem.isExtraName("Show - OVA 1 [BD].mkv"))
        assertTrue(StreamItem.isExtraName("Show NCED 01"))
        assertTrue(StreamItem.isExtraName("Show.S01E00.Special.mkv"))
        assertFalse(StreamItem.isExtraName("Show.S01E01.1080p.mkv"))
        assertTrue(stream("Movie.2160p.DV.WEB-DL.mkv").isDolbyVisionOnly)
        assertFalse(stream("Movie.2160p.DV.HDR10.WEB-DL.mkv").isDolbyVisionOnly)
    }

    @Test fun ranking() {
        val ep = Video("tt1:1:1", "Pilot", 1, 1, null, null, null)
        val matcher = EpisodeMatcher(1, 1, emptyList())
        fun rank(s: List<StreamItem>, remembered: StreamChoice? = null, group: String? = null) =
            StreamRanking.order(s, matcher, ep, ep.id, remembered, group, penalizeDolbyVisionOnly = true).map { it.filename }

        val a = stream("Show.S01E01.A.mkv", "A", 1_500_000_000)
        val b = stream("Show.S01E01.B.mkv", "B", 1_400_000_000)
        val wrongSeason = stream("Show.S02E01.mkv", size = 1_500_000_000)
        val ova = stream("Show.OVA.01.mkv", size = 700_000_000)
        val dv = stream("Show.S01E01.DV.mkv", size = 4_000_000_000)
        val pack = stream("Show.Complete.BluRay", size = 33_000_000_000)
        val torrentOnly = stream("Show.S01E01.torrent.mkv", url = null)

        assertEquals(listOf("Show.S01E01.A.mkv", "Show.S01E01.B.mkv"), rank(listOf(a, b)))
        assertEquals(listOf("Show.S01E01.A.mkv", "Show.S01E01.DV.mkv", "Show.OVA.01.mkv", "Show.Complete.BluRay", "Show.S02E01.mkv"),
            rank(listOf(wrongSeason, ova, dv, pack, a)))
        assertEquals(listOf("Show.S01E01.B.mkv", "Show.S01E01.A.mkv"), rank(listOf(a, b), group = "B"))
        assertEquals(listOf("Show.S01E01.B.mkv", "Show.S01E01.A.mkv"), rank(listOf(a, b), StreamChoice("tt1:1:9", bingeGroup = "B")))
        assertEquals(listOf("Show.S01E01.B.mkv", "Show.S01E01.A.mkv"), rank(listOf(a, b), StreamChoice(ep.id, url = b.url)))
        assertEquals(listOf("Show.S01E01.A.mkv", "Show.S02E01.mkv"), rank(listOf(a, wrongSeason), StreamChoice(ep.id, url = wrongSeason.url)))
        assertEquals(listOf("Show.S01E01.A.mkv", "Show.S01E01.B.mkv"), rank(listOf(a, a, torrentOnly, b)))
        assertEquals(emptyList<String>(), rank(emptyList()))
    }

    @Test fun manifestUrls() {
        assertEquals("https://a.example/x", AddonClient(" https://a.example/x/manifest.json \n").base)
        assertEquals("https://a.example/x", AddonClient("stremio://a.example/x/manifest.json").base)
        assertEquals("https://a.example/x", AddonClient("https://a.example/x///").base)
        assertTrue(runCatching { AddonClient("ftp://a.example") }.isFailure)
        assertTrue(runCatching { AddonClient("not a url") }.isFailure)
    }

    @Test fun upstreamStandIns() {
        val stub = Meta(id = "x", type = "movie", name = "[❌] AIOMetadata", description = "429 - Too Many Requests")
        val fansub = Meta(id = "y", type = "other", name = "[DragsterPS] Kaguya-sama S01 [720p]")
        val real = Meta(id = "z", type = "movie", name = "Dune")
        assertEquals("AIOMetadata didn't respond: 429 - Too Many Requests", stub.upstreamError?.message)
        assertNull(fansub.upstreamError)
        assertEquals(listOf("z"), AddonClient.realTitles(listOf(real, stub)).map { it.id })
        assertTrue(runCatching { AddonClient.realTitles(listOf(stub)) }.isFailure)
        assertEquals(0, AddonClient.realTitles(emptyList()).size)
    }
}
