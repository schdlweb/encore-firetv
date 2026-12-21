package app.encore.tv.addon

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Sanity-checks that a stream's file is the episode that was asked for (port of
 * EpisodeMatcher.swift). Reads the season/episode markers in file names, and for anime also
 * learns the names of the franchise's other entries (via ARM + AniList) so files from those
 * can be recognised.
 */
data class EpisodeMatcher(
    val season: Int?,
    val episode: Int?,
    /** Distinctive title phrases of other entries (other seasons, movies, OVAs), normalized. */
    val foreignPhrases: List<String>,
    /** The episode's number counting through all earlier seasons. */
    val absoluteEpisode: Int? = null,
) {
    /** True when the text clearly names a different season/episode or entry. */
    fun isMismatch(text: String): Boolean {
        val season = season ?: return false
        val norm = " " + significant(text).joinToString(" ") + " "
        if (foreignPhrases.any { phrase ->
                val w = significant(phrase)
                w.size >= 2 && norm.contains(" " + w.joinToString(" ") + " ")
            }) return true
        val m = markers(text)
        m.seasonRange?.let { return season !in it }
        if (m.season != null && m.season != season) return true
        if (m.episode != null && m.season == season && episode != null && m.episode != episode) return true
        // A bare episode number ("Show - 05"), as files inside series packs are often named.
        if (m.season == null && m.episode != null && episode != null && m.episode != episode && m.episode != absoluteEpisode) return true
        return false
    }

    /** Whether the stream's name says which season or episode it is at all. */
    fun identifiesEpisode(s: StreamItem): Boolean {
        val m = markers(listOfNotNull(s.filename, s.title, s.description).joinToString(" "))
        return m.season != null || m.episode != null || m.seasonRange != null
    }

    fun isMismatch(s: StreamItem) = isMismatch(listOfNotNull(s.filename, s.title).joinToString(" "))

    data class Markers(val season: Int? = null, val episode: Int? = null, val seasonRange: IntRange? = null)

    companion object {
        val NONE = EpisodeMatcher(null, null, emptyList())

        suspend fun make(meta: Meta, video: Video?): EpisodeMatcher {
            val season = video?.season ?: return NONE
            if (season <= 0) return NONE
            var phrases = emptyList<String>()
            meta.imdbId?.let { imdb ->
                // An extra, so it doesn't get to hold up Play for long on a slow connection.
                phrases = withTimeoutOrNull(4000) {
                    PhraseCache.phrases("$imdb:$season") { foreignTitlePhrases(imdb, season, meta.name) }
                } ?: emptyList()
            }
            val earlier = meta.videos.count { (it.season ?: 0) in 1 until season }
            return EpisodeMatcher(season, video.episode, phrases, video.episode?.let { earlier + it })
        }

        /** Franchise phrases per show and season, kept for the session (AniList allows 30 requests/min). */
        private object PhraseCache {
            private val lock = Mutex()
            private val done = HashMap<String, List<String>>()
            suspend fun phrases(key: String, load: suspend () -> List<String>): List<String> {
                lock.withLock { done[key]?.let { return it } }
                val result = load()
                if (result.isNotEmpty()) lock.withLock { done[key] = result }
                return result
            }
        }

        private suspend fun anilist(query: String): JsonObject? =
            Http.postJson("https://graphql.anilist.co", buildJsonObject { put("query", query) }.toString()) as? JsonObject

        /** Titles of the franchise's entries that aren't the requested season, reduced to distinctive words. */
        private suspend fun foreignTitlePhrases(imdb: String, season: Int, baseTitle: String): List<String> {
            val arr = AnimeInfo.armEntries(imdb) ?: return emptyList()
            data class Arm(val mal: Int?, val media: String?, val tvdbSeason: Int?)
            val entries = arr.mapNotNull { (it as? JsonObject)?.let { o -> Arm(o.int("myanimelist"), o.str("media"), o.int("thetvdb-season")) } }
            val mine = entries.filter { it.tvdbSeason == season && (it.media ?: "TV") == "TV" }.mapNotNull { it.mal }.toSet()
            val anchor = mine.firstOrNull() ?: return emptyList()
            val known = entries.mapNotNull { it.mal }.toSet() + anchor
            val related = coroutineScope { known.take(8).map { async { relatedMalIds(it) } }.awaitAll() }.flatten().toSet()
            val others = (known + related) - mine - 0
            if (others.isEmpty()) return emptyList()

            val ids = (mine + others).joinToString(",")
            val resp = anilist("{ Page(perPage: 50) { media(idMal_in: [$ids], type: ANIME) { idMal title { english romaji } synonyms } } }")
                ?: return emptyList()
            val media = (resp.obj("data")?.obj("Page")?.get("media") as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return emptyList()
            fun titles(m: JsonObject) = listOfNotNull(m.obj("title")?.str("english"), m.obj("title")?.str("romaji"))

            val common = words(baseTitle).toMutableSet()
            for (m in media) if (m.int("idMal") in mine) {
                (titles(m) + (m.strings("synonyms") ?: emptyList())).forEach { common += words(it) }
            }
            val phrases = HashSet<String>()
            for (m in media) if (m.int("idMal") !in mine) {
                for (t in titles(m)) {
                    var best = listOf<String>()
                    val run = mutableListOf<String>()
                    for (w in words(t)) {
                        if (w in common) run.clear() else { run += w; if (run.size > best.size) best = run.toList() }
                    }
                    if (best.size >= 2) phrases += best.joinToString(" ")
                }
            }
            return phrases.toList()
        }

        private suspend fun relatedMalIds(mal: Int): Set<Int> {
            val resp = anilist("{ Media(idMal: $mal, type: ANIME) { relations { edges { node { idMal type relations { edges { node { idMal type } } } } } } } }")
                ?: return emptySet()
            val out = HashSet<Int>()
            fun edges(o: JsonObject?) = (o?.obj("relations")?.get("edges") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.obj("node") } ?: emptyList()
            for (n in edges(resp.obj("data")?.obj("Media"))) {
                if (n.str("type") != "ANIME") continue
                n.int("idMal")?.let { out += it }
                for (n2 in edges(n)) if (n2.str("type") == "ANIME") n2.int("idMal")?.let { out += it }
            }
            return out
        }

        // MARK: Parsing

        fun normalize(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), " ")

        private val stopWords = setOf("the", "a", "an", "of", "that", "to", "is", "and", "in", "on", "wa", "no", "ga", "wo", "ni")

        fun significant(s: String) = words(s).filter { it !in stopWords }
        private fun words(s: String) = normalize(s).split(" ").filter { it.isNotEmpty() }

        private fun re(p: String) = Regex(p, RegexOption.IGNORE_CASE)
        private val rSeasonRange = re("""\bS(\d{1,2})\s*-\s*S?(\d{1,2})\b(?!\s*\d)""")
        private val rSeasonsRange = re("""\bSeasons?\s*(\d{1,2})\s*(?:-|to|~)\s*(\d{1,2})\b""")
        private val rSE = re("""\bS(\d{1,2})[ ._-]?E(\d{1,4})\b""")
        private val rSDash = re("""\bS(\d{1,2})\s+-\s+(\d{1,4})\b""")
        private val rSeason = re("""\bSeason[ ._-]?(\d{1,2})\b""")
        private val rNthSeason = re("""\b(\d)(?:st|nd|rd|th)[ ._-]Season\b""")
        private val rS = re("""\bS(\d{1,2})(?:v\d)?\b""")
        private val rTitleN = re("""[A-Za-z][ ._]([2-9])[ ._]-[ ._](\d{2,4})\b""")
        private val rBareEp = re("""\s-\s(\d{1,3})(?:v\d)?(?=[\s\[(._]|$)""")

        fun markers(text: String): Markers {
            fun g(r: Regex) = r.find(text)?.groupValues?.drop(1)
            g(rSeasonRange)?.let { val a = it[0].toInt(); val b = it[1].toInt(); if (b > a) return Markers(seasonRange = a..b) }
            g(rSeasonsRange)?.let { val a = it[0].toInt(); val b = it[1].toInt(); if (b > a) return Markers(seasonRange = a..b) }
            g(rSE)?.let { return Markers(it[0].toInt(), it[1].toInt()) }
            g(rSDash)?.let { return Markers(it[0].toInt(), it[1].toInt()) }
            g(rSeason)?.let { return Markers(season = it[0].toInt()) }
            g(rNthSeason)?.let { return Markers(season = it[0].toInt()) }
            g(rS)?.let { return Markers(season = it[0].toInt()) }
            g(rTitleN)?.let { return Markers(it[0].toInt(), it[1].toInt()) }
            g(rBareEp)?.let { return Markers(episode = it[0].toInt()) }
            return Markers()
        }
    }
}

internal fun JsonPrimitive.intOrNull() = content.toIntOrNull()
