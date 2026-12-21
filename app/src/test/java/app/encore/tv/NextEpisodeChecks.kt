package app.encore.tv

import app.encore.tv.addon.AirCountdown
import app.encore.tv.addon.AnimeInfo
import app.encore.tv.addon.Meta
import app.encore.tv.addon.SavedTitle
import app.encore.tv.addon.StreamItem
import app.encore.tv.addon.Video
import app.encore.tv.store.NextEpisodes
import app.encore.tv.store.WatchEntry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Ported from the Mac's Tests/main.swift where it has them, plus the Fire TV's own rules. */
class NextEpisodeChecks {
    private val now = Instant.parse("2026-12-11T15:00:00Z")
    private fun ago(days: Long) = now.minus(Duration.ofDays(days))
    private fun v(s: Int?, e: Int?, released: Instant? = ago(400), title: String = "", id: String = "tt1:$s:$e") =
        Video(id, title, s, e, released, null, null)
    private fun show(vararg videos: Video) = Meta(id = "tt1", type = "series", name = "Show", videos = videos.toList())
    private fun entry(videoId: String, position: Double = 100.0, at: Instant = ago(1), id: String = "tt1", name: String = "Show",
                      s: Int? = 1, e: Int? = 1, type: String = "series", year: String? = null) =
        WatchEntry(SavedTitle(id, type, name, releaseInfo = year), videoId, s, e, null, null, position, 100.0, at.toEpochMilli())
    private val none = { _: String -> false }

    @Test fun furthestAndNext() {
        val eps = listOf(v(0, 1), v(1, 1)) + (1..10).map { v(2, it) }
        val watched = setOf("tt1:2:10", "tt1:2:3")
        assertEquals("tt1:2:10", NextEpisodes.furthestWatched(eps, "tt1:2:9", watched::contains)?.id)
        assertEquals("tt1:2:9", NextEpisodes.furthestWatched(eps, "tt1:2:9", none)?.id)
        assertEquals("tt1:1:1", NextEpisodes.furthestWatched(eps, "tt1:1:1") { it == "tt1:0:1" }?.id)
        assertEquals("tt1:2:1", NextEpisodes.nextToWatch(eps, "tt1:1:1", none)?.id)
        assertEquals("tt1:1:1", NextEpisodes.nextToWatch(eps, "", none)?.id)
        assertNull(NextEpisodes.nextToWatch(eps, "tt1:2:10", none))
    }

    @Test fun nextCard() {
        val ended = show(v(1, 1), v(1, 2), v(1, 3))
        val card = NextEpisodes.card(ended, entry("tt1:1:1"), none, now)!!
        assertEquals("tt1:1:2", card.videoId)
        assertTrue(card.isUpNext); assertFalse(card.isNew)
        // Watched long ago, and nothing new since: no card.
        assertNull(NextEpisodes.card(ended, entry("tt1:1:1", at = ago(90)), none, now))
        // ...but a new episode since then brings it back.
        val airing = show(v(1, 1), v(1, 2, ago(2)))
        assertTrue(NextEpisodes.card(airing, entry("tt1:1:1", at = ago(90)), none, now)!!.isNew)
        // Not out yet, the last one watched, or never finished one.
        assertNull(NextEpisodes.card(show(v(1, 1), v(1, 2, now.plusSeconds(60))), entry("tt1:1:1"), none, now))
        assertNull(NextEpisodes.card(ended, entry("tt1:1:3"), none, now))
        assertNull(NextEpisodes.card(ended, entry("tt1:1:1", position = 10.0), none, now))
        assertNull(NextEpisodes.card(ended, entry("tt1:1:1", type = "movie"), none, now))
        // The card belongs to the saved title, even if the addon answers under another id.
        assertEquals("mal:7", NextEpisodes.card(ended, entry("tt1:1:1", id = "mal:7"), none, now)!!.title.id)
    }

    /** As The Apothecary Diaries was listed on 2026-12-19: Season 3's second half is months away, with no dates. */
    @Test fun undatedEpisodes() {
        val meta = show(v(1, 1, ago(60)), v(1, 2, ago(1)), v(1, 3, null), v(1, 4, null))
        assertEquals(listOf(true, true, false, false), meta.videos.map { meta.isOut(it, now) })
        assertNull(NextEpisodes.card(meta, entry("tt1:1:2"), none, now))
        assertEquals("tt1:1:2" to "Watch Again S01E02", NextEpisodes.offer(meta, meta.videos[2], now).let { it.first.id to it.second })
        assertEquals("Play S01E02", NextEpisodes.offer(meta, meta.videos[1], now).second)
        // Missing dates that mean nothing: an old show, an ended one, no dates at all, or a gap before one that's out.
        fun out(m: Meta, i: Int) = m.isOut(m.videos[i], now)
        assertTrue(out(show(v(1, 1, ago(500)), v(1, 2, null)), 1))
        assertTrue(out(meta.copy(status = "Ended"), 2))
        assertTrue(out(show(v(1, 1, null), v(1, 2, null)), 1))
        assertTrue(out(show(v(1, 1, ago(20)), v(1, 2, null), v(1, 3, ago(5))), 1))
    }

    /** Firefly Wedding: finished episode 1 the day episode 2 is still a week off. */
    @Test fun playButtonWaits() {
        val meta = show(v(1, 1, ago(1)), v(1, 2, now.plusSeconds(7 * 86400)))
        assertEquals("Watch Again S01E01", NextEpisodes.offer(meta, meta.videos[1], now).second)
        val unaired = show(v(1, 1, now.plusSeconds(60)))
        assertEquals("Play S01E01", NextEpisodes.offer(unaired, unaired.videos[0], now).second)
    }

    @Test fun japaneseLogo() {
        assertNull(app.encore.tv.addon.englishLogo("https://images.metahub.space/logo/medium/tt39394153/img"))
        assertEquals("https://x/tt1/img", app.encore.tv.addon.englishLogo("https://x/tt1/img"))
    }

    @Test fun oneCard() {
        val row = NextEpisodes.oneCardPerEpisode(listOf(
            entry("mal:7:3", id = "mal:7", name = "Frieren!", e = 3), entry("tt9:1:1", id = "tt9", name = "Other"),
            entry("tt7:1:3", id = "tt7", name = "frieren", e = 3), entry("mal:7:3", id = "kitsu:7", name = "Sousou", e = 3)))
        assertEquals(listOf("mal:7", "tt9"), row.map { it.title.id })
        val films = listOf("1984", "2021").map { entry("m$it", id = "m$it", name = "Dune", s = null, e = null, type = "movie", year = it) }
        assertEquals(2, NextEpisodes.oneCardPerEpisode(films).size)
    }

    @Test fun previousEpisode() {
        assertEquals("tt1:2:4", NextEpisodes.previousEpisodeId("tt1:2:5"))
        assertEquals("mal:123:4", NextEpisodes.previousEpisodeId("mal:123:5"))
        listOf("tt1:2:1", "tt1", "mal:123").forEach { assertNull(NextEpisodes.previousEpisodeId(it)) }
    }

    @Test fun animeSeasons() {
        val arm = Json.parseToJsonElement("""[{"myanimelist":10,"media":"TV","thetvdb-season":1},{"myanimelist":11,"media":"OVA","thetvdb-season":2},
            {"myanimelist":20,"media":"TV","thetvdb-season":2},{"myanimelist":21,"media":"TV","thetvdb-season":2},{"myanimelist":5,"media":"TV","thetvdb-season":0}]""").jsonArray
        assertEquals(mapOf(1 to 10, 2 to 20), AnimeInfo.seasonsOf(arm))
        val filled = AnimeInfo.withSeasons(show(v(1, 1)), "tt1", mapOf(2 to listOf(v(1, 1, id = "mal:20:1"), v(1, 2, id = "mal:20:2"), v(0, 1, id = "x"))))
        assertEquals(listOf("tt1:1:1", "tt1:2:1", "tt1:2:2"), filled.videos.map { it.id })
        assertEquals(listOf(1, 2, 2), filled.videos.map { it.season })
    }

    @Test fun airTimes() {
        val listed = Instant.parse("2026-12-10T23:30:00Z")
        val exact = listed.minus(Duration.ofHours(9))
        val out = AnimeInfo.corrected(listOf(v(1, 1, listed), v(1, 2, listed), v(2, 1, listed)), 1, mapOf(1 to exact, 2 to listed.minus(Duration.ofDays(30))))
        assertEquals(listOf(exact, listed, listed), out.map { it.released })
    }

    @Test fun countdown() {
        val ny = ZoneId.of("America/New_York")
        fun c(s: String, at: Instant = now) = AirCountdown.until(Instant.parse(s), at, ny)
        assertEquals(AirCountdown("Next episode in", "3", "days"), c("2026-12-14T14:00:00Z"))
        assertEquals(AirCountdown("Next episode in", "5", "hours"), c("2026-12-11T20:00:00Z"))
        assertEquals(AirCountdown("Next episode in", "20", "minutes"), c("2026-12-11T15:20:00Z"))
        assertEquals("Tomorrow", c("2026-12-12T00:00:00Z").unit) // date only: the 12th, not the evening of the 11th
        assertEquals("hours", c("2026-12-12T11:00:00Z", Instant.parse("2026-12-12T04:00:00Z")).unit)
        assertFalse(" at " in AirCountdown.at(Instant.parse("2026-12-18T00:00:00Z"), ny))
        assertTrue(" at " in AirCountdown.at(Instant.parse("2026-12-14T14:00:00Z"), ny))
        assertEquals("S3 · E11 · The Banquet", AirCountdown.episodeLine(v(3, 11, title = "The Banquet")))
        assertEquals("S3 · E11", AirCountdown.episodeLine(v(3, 11, title = "Episode 11")))
    }

    @Test fun failureKeys() {
        fun s(url: String, file: String) = StreamItem("A", null, null, url, null, null, null, null, file, 5, emptyMap())
        val first = s("u1", "a.mkv").failureKeys.toSet()
        assertTrue(first.intersect(s("u2", "a.mkv").failureKeys.toSet()).isNotEmpty())
        assertTrue(first.intersect(s("u3", "b.mkv").failureKeys.toSet()).isEmpty())
        assertNotNull(first.firstOrNull { it == "u1" })
    }
}
