package app.encore.tv.store

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.encore.tv.addon.Http
import app.encore.tv.addon.Http.await
import app.encore.tv.addon.LenientJson
import app.encore.tv.addon.Meta
import app.encore.tv.addon.SavedTitle
import app.encore.tv.addon.Video
import app.encore.tv.addon.parseISODate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant

/**
 * Optional Simkl tracking (port of SimklSync.swift): scrobbles what Encore plays and sends Mark as
 * Watched / Unwatched to your Simkl history; pulls Simkl's resume points and recent watches.
 * Signing in is approving a code at simkl.com/pin (OAuth 2.0 device flow) under Encore's Simkl app id.
 */
class SimklSync(private val settings: Settings, private val secrets: Secrets, private val scope: CoroutineScope) {
    sealed class Status {
        data object Off : Status()
        data object SignedOut : Status()
        data class WaitingForCode(val code: String, val url: String) : Status()
        data object SignedIn : Status()
        data class Failed(val message: String) : Status()
    }

    var status by mutableStateOf<Status>(Status.Off); private set
    private val token get() = secrets.get("simkl.token")
    private var polling: Job? = null

    init { refreshStatus() }

    fun refreshStatus() {
        status = if (!settings.simklSync) Status.Off else if (token == null) Status.SignedOut else Status.SignedIn
    }

    private val active get() = settings.simklSync && status == Status.SignedIn

    // MARK: Signing in

    fun signIn() {
        polling?.cancel()
        polling = scope.launch {
            val device = postJson("/oauth2/device", mapOf("client_id" to CLIENT_ID)) as? JsonObject
            val code = device?.str("user_code")
            val deviceCode = device?.str("device_code")
            if (code == null || deviceCode == null) { status = Status.Failed("Couldn't reach Simkl."); return@launch }
            status = Status.WaitingForCode(code, device.str("verification_uri") ?: "https://simkl.com/pin")
            val deadline = System.currentTimeMillis() + (device.num("expires_in") ?: 900) * 1000L
            var wait = maxOf(device.num("interval") ?: 5, 3)
            while (isActive && System.currentTimeMillis() < deadline) {
                delay(wait * 1000L)
                val t = postJson("/oauth2/token", mapOf(
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    "device_code" to deviceCode, "client_id" to CLIENT_ID,
                )) as? JsonObject ?: continue
                t.str("access_token")?.let { secrets.set("simkl.token", it); status = Status.SignedIn; return@launch }
                when (val e = t.str("error")) {
                    null, "authorization_pending" -> continue
                    "slow_down" -> wait += 5
                    "access_denied" -> { status = Status.Failed("Sign-in was declined on Simkl."); return@launch }
                    else -> { status = Status.Failed("Simkl sign-in failed ($e)."); return@launch }
                }
            }
            if (isActive) status = Status.Failed("The code expired; try again.")
        }
    }

    fun signOut() {
        polling?.cancel()
        secrets.set("simkl.token", null)
        refreshStatus()
    }

    // MARK: Requests

    private suspend fun postJson(path: String, body: Map<String, String>): JsonElement? = Http.postJson(
        "$API$path", buildJsonObject { body.forEach { (k, v) -> put(k, v) } }.toString())

    /** False if it's worth trying again later. */
    private suspend fun post(path: String, body: JsonObject): Boolean = withContext(Dispatchers.IO) { postOnIO(path, body) }

    private suspend fun postOnIO(path: String, body: JsonObject): Boolean {
        val token = token ?: return true
        val req = Request.Builder().url("$API$path")
            .header("simkl-api-key", CLIENT_ID).header("Authorization", "Bearer $token")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val code = runCatching { Http.quick.newCall(req).await().use { it.code } }.getOrNull() ?: return false
        if (code == 401) { secrets.set("simkl.token", null); status = Status.Failed("Simkl signed Encore out; sign in again."); return true }
        return code < 500 && code != 429
    }

    private suspend fun get(path: String): JsonElement? = withContext(Dispatchers.IO) { getOnIO(path) }

    private suspend fun getOnIO(path: String): JsonElement? {
        val token = token ?: return null
        val req = Request.Builder().url("$API$path").header("simkl-api-key", CLIENT_ID).header("Authorization", "Bearer $token").build()
        return runCatching {
            Http.client.newCall(req).await().use { r ->
                if (r.code == 401) { secrets.set("simkl.token", null); status = Status.Failed("Simkl signed Encore out; sign in again."); return@use null }
                if (!r.isSuccessful) return@use null
                LenientJson.parseToJsonElement(withContext(Dispatchers.IO) { r.body?.string() ?: "null" })
            }
        }.getOrNull()
    }

    private fun subject(meta: Meta, video: Video?): JsonObject? {
        val imdb = meta.imdbId ?: return null
        return buildJsonObject {
            if (video?.season != null && video.episode != null) {
                putJsonObject("show") { putJsonObject("ids") { put("imdb", imdb) } }
                putJsonObject("episode") { put("season", video.season); put("number", video.episode) }
            } else putJsonObject("movie") { putJsonObject("ids") { put("imdb", imdb) } }
        }
    }

    // MARK: Scrobbling

    fun scrobble(action: String, meta: Meta, video: Video?, position: Double, duration: Double) {
        if (!active || duration <= 0) return
        val s = subject(meta, video) ?: return
        val body = JsonObject(s + ("progress" to JsonPrimitive((position / duration * 100).coerceIn(0.0, 100.0))))
        if (action == "stop") Outbox.sendReliably { post("/scrobble/$action", body) } else Outbox.send { post("/scrobble/$action", body) }
    }

    fun setWatched(meta: Meta, videos: List<Video>, watched: Boolean) {
        if (!active) return
        val imdb = meta.imdbId ?: return
        val body = if (videos.isEmpty() || meta.type == "movie") {
            buildJsonObject { put("movies", buildJsonArray { add(buildJsonObject { putJsonObject("ids") { put("imdb", imdb) } }) }) }
        } else {
            val bySeason = videos.filter { it.season != null && it.episode != null }.groupBy { it.season!! }
            buildJsonObject {
                put("shows", buildJsonArray {
                    add(buildJsonObject {
                        putJsonObject("ids") { put("imdb", imdb) }
                        put("seasons", buildJsonArray {
                            bySeason.forEach { (s, eps) ->
                                add(buildJsonObject {
                                    put("number", s)
                                    put("episodes", buildJsonArray { eps.forEach { add(buildJsonObject { put("number", it.episode!!) }) } })
                                })
                            }
                        })
                    })
                })
            }
        }
        Outbox.sendReliably { post(if (watched) "/sync/history" else "/sync/history/remove", body) }
    }

    // MARK: Pulling

    /** Simkl's resume points and what was watched since the last pull (30 days the first time). Newer wins. */
    suspend fun pull(watch: WatchStore, metaFor: suspend (String, String) -> Meta?) {
        if (!active) return
        val metas = HashMap<String, Meta?>()
        suspend fun meta(type: String, imdb: String) = metas.getOrPut(imdb) { metaFor(type, imdb) }
        fun time(s: String?) = s?.let(::parseISODate)?.toEpochMilli()

        (get("/sync/playback") as? JsonArray)?.forEach { el ->
            val p = el as? JsonObject ?: return@forEach
            val pct = p.dbl("progress") ?: return@forEach
            val at = time(p.str("paused_at")) ?: return@forEach
            if (pct <= 1 || pct >= 95) return@forEach
            val isEpisode = p.str("type") == "episode"
            val imdb = (if (isEpisode) p.o("show") else p.o("movie"))?.o("ids")?.str("imdb") ?: return@forEach
            if ((watch.entry(imdb)?.updatedAt ?: 0L) >= at || watch.wasRemoved(imdb, at)) return@forEach
            val m = meta(if (isEpisode) "series" else "movie", imdb) ?: return@forEach
            val ep = p.o("episode")
            val s = ep?.num("season")
            val e = ep?.num("episode") ?: ep?.num("number")
            val videoId = if (isEpisode) "$imdb:${s ?: 1}:${e ?: 1}" else imdb
            val video = m.videos.firstOrNull { it.id == videoId }
            val minutes = (m.runtime?.filter { it.isDigit() }?.toIntOrNull() ?: if (isEpisode) 24 else 110).toDouble()
            watch.applyRemoteProgress(SavedTitle(m), videoId, s, e, video?.title ?: ep?.str("title"), video?.thumbnail,
                pct / 100 * minutes * 60, minutes * 60, at)
        }

        val since = settings.simklLastPull.toLongOrNull() ?: (System.currentTimeMillis() - 30L * 86_400_000)
        val all = get("/sync/all-items/?episode_watched_at=yes&date_from=${Instant.ofEpochMilli(since)}") as? JsonObject ?: return
        val shows = ((all["shows"] as? JsonArray).orEmpty() + (all["anime"] as? JsonArray).orEmpty()).mapNotNull { it as? JsonObject }
        for (show in shows) {
            val imdb = show.o("show")?.o("ids")?.str("imdb") ?: continue
            val watched = mutableListOf<Triple<Int, Int, Long>>()
            (show["seasons"] as? JsonArray)?.forEach { se ->
                val season = (se as? JsonObject)?.num("number") ?: return@forEach
                (se["episodes"] as? JsonArray)?.forEach { ep ->
                    val o = ep as? JsonObject ?: return@forEach
                    val n = o.num("number") ?: return@forEach
                    val at = time(o.str("watched_at")) ?: return@forEach
                    if (at > since) watched += Triple(season, n, at)
                }
            }
            if (watched.isEmpty()) continue
            val m = meta("series", imdb) ?: continue
            for ((s, n, at) in watched.sortedBy { it.third }) {
                val videoId = "$imdb:$s:$n"
                val video = m.videos.firstOrNull { it.id == videoId }
                watch.applyRemoteWatched(SavedTitle(m), videoId, s, n, video?.title, video?.thumbnail, at)
            }
        }
        (all["movies"] as? JsonArray)?.forEach { el ->
            val mv = el as? JsonObject ?: return@forEach
            if (mv.str("status") != null && mv.str("status") != "completed") return@forEach
            val imdb = mv.o("movie")?.o("ids")?.str("imdb") ?: return@forEach
            val at = time(mv.str("last_watched_at")) ?: return@forEach
            if (at <= since) return@forEach
            val m = meta("movie", imdb) ?: return@forEach
            watch.applyRemoteWatched(SavedTitle(m), imdb, null, null, null, null, at)
        }
        settings.simklLastPull = System.currentTimeMillis().toString()
    }

    companion object {
        private const val API = "https://api.simkl.com"
        /** Encore's own Simkl app id (public by design: it names the app, not the person). */
        const val CLIENT_ID = "2ed7591b53d479327ab3fbfaf59ddd2c1b64babdf28526d499d0110f4b8ba8c5"
    }
}

internal fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.o(k: String) = this[k] as? JsonObject
internal fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()
internal fun JsonObject.dbl(k: String) = (this[k] as? JsonPrimitive)?.content?.toDoubleOrNull()
