package app.encore.tv.addon

import android.content.Context
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI

/**
 * IMDb-keyed titles get their backdrop from metahub, which collects it from public artwork sites, and
 * an anime's there can be fan art that isn't safe. The addon's anime entry for the same show uses
 * curated art, so that is shown instead (port of the Mac's BackdropSwap).
 *
 * Done where images load, so every screen gets it and metahub's is never drawn first. Each title is
 * looked up once (ARM says whether it's anime) and the answer kept.
 */
class AnimeBackdrops(context: Context) : Interceptor {
    private val known by lazy { context.getSharedPreferences("anime-backdrops", Context.MODE_PRIVATE) }
    /** When each "not anime" was last confirmed: ARM can take a while to list a new anime. */
    private val confirmed by lazy { context.getSharedPreferences("anime-backdrops-confirmed", Context.MODE_PRIVATE) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = HashMap<String, Deferred<String?>>()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val imdb = (request.data as? String)?.let(::imdbIdOf) ?: return chain.proceed(request)
        val saved = known.getString(imdb, null)
        // Asked behind the picture; a new answer counts from the next load.
        if (saved != null && isDue(saved, confirmed.getLong(imdb, 0))) scope.launch { find(imdb) }
        return when (val swap = saved ?: find(imdb)) {
            null, KEEP -> chain.proceed(request) // couldn't ask, or not anime
            // An anime whose own backdrop couldn't be had just now: nothing, rather than metahub's.
            UNAVAILABLE -> ErrorResult(request.error, request, IllegalStateException("No safe backdrop yet"))
            else -> chain.proceed(request.newBuilder().data(swap).build())
        }
    }

    private suspend fun find(imdb: String): String? {
        val job = synchronized(running) { running.getOrPut(imdb) { scope.async { runCatching { resolve(imdb) }.getOrNull() } } }
        return try { job.await() } finally { if (job.isCompleted) synchronized(running) { running.remove(imdb, job) } }
    }

    private suspend fun resolve(imdb: String): String? {
        val ask = lookup ?: return null
        val mal = malOf(AnimeInfo.armEntries(imdb) ?: return null)
        val found = if (mal == null) KEEP else ask(mal) ?: return UNAVAILABLE
        // The anime entry pointing back at metahub would gain nothing.
        val keep = if (imdbIdOf(found) != null) KEEP else found
        known.edit().putString(imdb, keep).apply()
        confirmed.edit().apply { if (keep == KEEP) putLong(imdb, System.currentTimeMillis()) else remove(imdb) }.apply()
        return keep
    }

    companion object {
        private const val KEEP = ""
        private const val UNAVAILABLE = "-"

        /** Whether a saved answer should be asked for again: "not anime" after three days. */
        fun isDue(answer: String, confirmedAt: Long, now: Long = System.currentTimeMillis()) =
            answer == KEEP && now - confirmedAt > 3 * 86_400_000L

        /** The addon's backdrop for a MyAnimeList id (set by AppState once it can ask). */
        @Volatile var lookup: (suspend (Int) -> String?)? = null

        /** The IMDb id in a metahub backdrop's address (…/background/<size>/tt123/img), if it is one. */
        fun imdbIdOf(url: String): String? {
            if ("metahub.space/background/" !in url) return null
            val u = runCatching { URI(url) }.getOrNull()?.takeIf { it.host == "images.metahub.space" } ?: return null
            val parts = u.path.split("/").filter { it.isNotEmpty() }
            return parts.getOrNull(2)?.takeIf { parts[0] == "background" && it.startsWith("tt") }
        }

        /** The first TV season's MyAnimeList id among ARM's entries, else the first one at all; null: not anime. */
        fun malOf(entries: JsonArray): Int? =
            AnimeInfo.seasonsOf(entries).minByOrNull { it.key }?.value
                ?: entries.firstNotNullOfOrNull { (it as? JsonObject)?.int("myanimelist") }

        suspend fun anilistBanner(mal: Int): String? {
            val body = buildJsonObject { put("query", "{ Media(idMal: $mal, type: ANIME) { bannerImage } }") }
            return (Http.postJson("https://graphql.anilist.co", body.toString()) as? JsonObject)?.obj("data")?.obj("Media")?.str("bannerImage")
        }
    }
}
