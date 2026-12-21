package app.encore.tv.addon

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant

/** An anime's seasons (ARM) and exact air times (AniList). Port of the Mac's DiscoveryService parts. */
object AnimeInfo {
    private const val KEEP_MS = 6 * 3600_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** One request per key however many ask, answers kept six hours; failures aren't kept. */
    private class Cache<K, V : Any>(private val load: suspend (K) -> V?) {
        private val store = HashMap<K, Pair<Deferred<V?>, Long>>()
        suspend fun get(key: K): V? {
            val now = System.currentTimeMillis()
            val job = synchronized(store) {
                store[key]?.takeIf { now - it.second < KEEP_MS }?.first
                    ?: scope.async { runCatching { load(key) }.getOrNull() }.also { store[key] = it to now }
            }
            val result = job.await()
            if (result == null) synchronized(store) { if (store[key]?.first === job) store.remove(key) }
            return result
        }
    }

    private val arm = Cache<String, JsonArray> { Http.getJson("https://arm.haglund.dev/api/v2/imdb?id=$it") as? JsonArray }

    /** ARM's entries for an IMDb id; null when it couldn't be reached. */
    suspend fun armEntries(imdb: String): JsonArray? = arm.get(imdb)

    /** Each TV season's MyAnimeList id. Anime databases keep every season as its own entry. */
    suspend fun seasons(imdb: String): Map<Int, Int> = armEntries(imdb)?.let(::seasonsOf) ?: emptyMap()

    fun seasonsOf(entries: JsonArray): Map<Int, Int> {
        val out = LinkedHashMap<Int, Int>()
        for (o in entries.mapNotNull { it as? JsonObject }) {
            if ((o.str("media") ?: "TV") != "TV") continue
            val s = o.int("thetvdb-season") ?: continue
            val mal = o.int("myanimelist") ?: continue
            if (s > 0) out.putIfAbsent(s, mal)
        }
        return out
    }

    /**
     * IMDb-keyed listings of anime often stop at the first season while anime databases already have
     * the next. Seasons with no episodes here are filled from the addon's anime entry for them, with
     * IMDb-style ids so streams resolve the same way. `complete` is false when one didn't answer in time.
     */
    suspend fun addingMissingSeasons(meta: Meta, client: AddonClient): Pair<Meta, Boolean> {
        val imdb = meta.imdbId ?: return meta to true
        if (!meta.isSeriesLike || !meta.id.startsWith("tt")) return meta to true
        if (!meta.isAnimeLike && meta.genres.none { it.equals("animation", true) }) return meta to true
        val have = meta.videos.mapNotNull { it.season }.toSet()
        val missing = (withTimeoutOrNull(4000) { seasons(imdb) } ?: return meta to false).filterKeys { it !in have }
        if (missing.isEmpty()) return meta to true
        var complete = true
        val entries = coroutineScope {
            missing.map { (season, mal) ->
                async {
                    // null: no answer in time; otherwise it answered, maybe with nothing.
                    season to withTimeoutOrNull(6000) { listOfNotNull(runCatching { client.meta("anime", "mal:$mal") }.getOrNull()) }
                }
            }.awaitAll()
        }
        val found = HashMap<Int, List<Video>>()
        for ((season, answer) in entries) {
            if (answer == null) complete = false else answer.firstOrNull()?.let { found[season] = it.videos }
        }
        return withSeasons(meta, imdb, found) to complete
    }

    /** [meta] with these seasons' episodes added, renumbered as that season. */
    fun withSeasons(meta: Meta, imdb: String, found: Map<Int, List<Video>>): Meta {
        val seen = meta.videos.map { it.id }.toHashSet()
        val added = found.toSortedMap().flatMap { (season, videos) ->
            videos.filter { (it.season ?: 1) > 0 }
                .map { v -> v.copy(season = season, id = v.episode?.let { "$imdb:$season:$it" } ?: v.id) }
        }.filter { seen.add(it.id) }
        return if (added.isEmpty()) meta else meta.copy(videos = meta.videos + added)
    }

    private val schedules = Cache<Int, Map<Int, Instant>> { mal ->
        val q = "{ Media(idMal: $mal, type: ANIME) { airingSchedule(perPage: 100) { nodes { episode airingAt } } } }"
        val r = Http.postJson("https://graphql.anilist.co", buildJsonObject { put("query", q) }.toString()) as? JsonObject
        (r?.obj("data")?.obj("Media")?.obj("airingSchedule")?.get("nodes") as? JsonArray)?.mapNotNull { n ->
            val o = n as? JsonObject ?: return@mapNotNull null
            (o.int("episode") ?: return@mapNotNull null) to Instant.ofEpochSecond(o.long("airingAt") ?: return@mapNotNull null)
        }?.toMap()
    }

    /**
     * Episode listings often give the Japanese local time labelled as UTC, nine hours late. Seasons
     * with an episode in the last two weeks or still to come get AniList's broadcast times instead.
     */
    suspend fun withAirTimes(meta: Meta, now: Instant = Instant.now()): Meta {
        val imdb = meta.imdbId ?: return meta
        if (!meta.isSeriesLike || !meta.id.startsWith("tt")) return meta
        val since = now.minus(Duration.ofDays(14))
        val current = meta.videos.filter { (it.season ?: 0) > 0 && it.released?.isAfter(since) == true }.mapNotNull { it.season }.toSet()
        if (current.isEmpty()) return meta
        var videos = meta.videos
        for ((season, mal) in seasons(imdb)) if (season in current) videos = corrected(videos, season, schedules.get(mal) ?: continue)
        return meta.copy(videos = videos)
    }

    /** Only corrections under two days: a bigger gap means the numbering doesn't line up, not a wrong time zone. */
    fun corrected(videos: List<Video>, season: Int, schedule: Map<Int, Instant>): List<Video> = videos.map { v ->
        val exact = v.episode?.let { schedule[it] }
        val listed = v.released
        if (v.season != season || exact == null || listed == null || Duration.between(exact, listed).abs() >= Duration.ofDays(2)) v
        else v.copy(released = exact)
    }
}
