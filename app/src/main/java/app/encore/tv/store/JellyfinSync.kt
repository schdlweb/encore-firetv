package app.encore.tv.store

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.encore.tv.BuildConfig
import app.encore.tv.addon.Http
import app.encore.tv.addon.Http.await
import app.encore.tv.addon.LenientJson
import app.encore.tv.addon.Meta
import app.encore.tv.addon.SavedTitle
import app.encore.tv.addon.Video
import app.encore.tv.addon.parseISODate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.util.UUID

/**
 * Shares watch progress with AIOStreams' built-in Jellyfin server as one of its profiles (port of
 * JellyfinSync.swift). Encore reports what it plays and pulls the profile's Continue Watching and
 * recent history, so either app can pick up where the other left off. Items are addressed by
 * AIOStreams' "packed" ids, which encode an IMDb id with the season and episode.
 */
class JellyfinSync(private val settings: Settings, private val secrets: Secrets, private val watch: WatchStore) {
    sealed class Status {
        data object Off : Status()
        data object SignedOut : Status()
        data object SigningIn : Status()
        data class SignedIn(val name: String) : Status()
        data class Failed(val message: String) : Status()
    }

    var status by mutableStateOf<Status>(Status.Off); private set
    private val token get() = secrets.get("jellyfin.token")
    private val userId get() = settings.jellyfinUserId.ifEmpty { null }
    private val deviceId: String
        get() = settings.jellyfinDeviceId.ifEmpty { UUID.randomUUID().toString().also { settings.jellyfinDeviceId = it } }

    init { refreshStatus() }

    fun refreshStatus() {
        status = when {
            !settings.jellyfinSync -> Status.Off
            token != null && userId != null -> Status.SignedIn(settings.jellyfinProfile)
            else -> Status.SignedOut
        }
    }

    private val active get() = settings.jellyfinSync && status is Status.SignedIn

    /** `https://host/jellyfin` and the config id, from `https://host/stremio/<uuid>/<secret>/manifest.json`. */
    val server: Pair<String, String>?
        get() {
            val u = runCatching { URI(settings.manifestUrl.replace("stremio://", "https://")) }.getOrNull() ?: return null
            val parts = (u.path ?: "").split("/").filter { it.isNotEmpty() }
            val i = parts.indexOf("stremio")
            if (i < 0 || i + 1 >= parts.size || u.host == null) return null
            val port = if (u.port > 0) ":${u.port}" else ""
            return "${u.scheme}://${u.host}$port/jellyfin" to parts[i + 1]
        }

    val hasSavedPassword get() = secrets.get("jellyfin.password") != null

    private val authHeader: String
        get() {
            var h = "MediaBrowser Client=\"Encore\", Device=\"Fire TV\", DeviceId=\"$deviceId\", Version=\"${BuildConfig.VERSION_NAME}\""
            token?.let { h += ", Token=\"$it\"" }
            return h
        }

    // MARK: Signing in

    /** Signs in as `<config id>/<profile>` with the AIOStreams password (`password/PIN` with a PIN). Blank keeps the saved one. */
    suspend fun signIn(passwordIn: String) = withContext(Dispatchers.IO) { signInOnIO(passwordIn) }

    private suspend fun signInOnIO(passwordIn: String) {
        val password = passwordIn.ifEmpty { secrets.get("jellyfin.password") ?: "" }
        if (password.isEmpty()) { status = Status.Failed("Enter your AIOStreams password."); return }
        val (base, configId) = server ?: run { status = Status.Failed("Connect an AIOStreams addon first."); return }
        val profile = settings.jellyfinProfile.trim()
        if (profile.isEmpty()) { status = Status.Failed("Enter the profile name."); return }
        status = Status.SigningIn
        secrets.set("jellyfin.token", null)
        val body = buildJsonObject { put("Username", "$configId/$profile"); put("Pw", password) }
        val req = Request.Builder().url("$base/Users/AuthenticateByName").header("Authorization", authHeader)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        try {
            Http.client.newCall(req).await().use { r ->
                val text = withContext(Dispatchers.IO) { r.body?.string() } ?: ""
                val auth = runCatching { LenientJson.parseToJsonElement(text) as JsonObject }.getOrNull()
                val accessToken = auth?.str("AccessToken")
                val uid = auth?.o("User")?.str("Id")
                if (r.code != 200 || accessToken == null || uid == null) {
                    status = Status.Failed(when (r.code) {
                        401 -> "Wrong password or PIN for that profile."
                        404 -> "No profile called $profile."
                        429 -> "Too many tries; wait a minute."
                        else -> "Sign-in failed (HTTP ${r.code})."
                    })
                    return
                }
                secrets.set("jellyfin.token", accessToken)
                secrets.set("jellyfin.password", password)
                settings.jellyfinUserId = uid
                status = Status.SignedIn(auth.o("User")?.str("Name") ?: profile)
            }
        } catch (e: Exception) {
            status = Status.Failed(e.message ?: "Sign-in failed.")
        }
    }

    fun signOut() {
        secrets.set("jellyfin.token", null)
        secrets.set("jellyfin.password", null)
        settings.jellyfinUserId = ""
        refreshStatus()
    }

    // MARK: Requests

    private var reauthenticating = false

    private suspend fun send(method: String, path: String, query: Map<String, String> = emptyMap(), body: JsonObject? = null): String? =
        withContext(Dispatchers.IO) { sendOnIO(method, path, query, body) }

    private suspend fun sendOnIO(method: String, path: String, query: Map<String, String>, body: JsonObject?): String? {
        val (base, _) = server ?: return null
        val url = "$base/$path".toHttpUrlOrNull()?.newBuilder()?.apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }?.build() ?: return null
        val rb = body?.toString()?.toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url(url).header("Authorization", authHeader)
            .method(method, rb ?: if (method == "POST") ByteArray(0).toRequestBody(null) else null).build()
        val (code, text) = runCatching {
            Http.quick.newCall(req).await().use { it.code to withContext(Dispatchers.IO) { it.body?.string() ?: "" } }
        }.getOrNull() ?: return null
        if (code >= 500) return null
        if (code == 401) {
            // The token was revoked: sign back in with the saved password if there is one.
            secrets.set("jellyfin.token", null)
            if (hasSavedPassword && !reauthenticating) {
                reauthenticating = true
                try { signIn("") } finally { reauthenticating = false }
                if (status is Status.SignedIn) return send(method, path, query, body)
            }
            status = Status.Failed("Signed out by AIOStreams; sign in again.")
            return null
        }
        return text
    }

    private data class Req(val method: String, val path: String, val query: Map<String, String> = emptyMap(), val body: JsonObject? = null)

    /** Sends these in order, retrying through a bad patch of network from wherever it got to. */
    private fun deliver(requests: List<Req>) {
        val left = requests.toMutableList()
        Outbox.sendReliably {
            while (left.isNotEmpty()) {
                if (!active) return@sendReliably true
                val r = left.first()
                send(r.method, r.path, r.query, r.body) ?: return@sendReliably false
                left.removeAt(0)
            }
            true
        }
    }

    private val userQuery get() = userId?.let { mapOf("userId" to it) } ?: emptyMap()
    private fun ticks(seconds: Double) = (maxOf(0.0, seconds) * 10_000_000).toLong()

    private fun itemId(meta: Meta, video: Video?): String? {
        val imdb = meta.imdbId ?: return null
        return if (video?.season != null && video.episode != null) itemId(imdb, meta.type, video.season, video.episode)
        else itemId(imdb, meta.type)
    }

    // MARK: Reporting what Encore plays

    fun playbackStarted(meta: Meta, video: Video?, position: Double) {
        if (!active) return
        val id = itemId(meta, video) ?: return
        Outbox.send { send("POST", "Sessions/Playing", body = buildJsonObject {
            put("ItemId", id); put("PositionTicks", ticks(position)); put("CanSeek", true); put("PlayMethod", "DirectPlay")
        }) }
    }

    fun playbackProgress(meta: Meta, video: Video?, position: Double, paused: Boolean) {
        if (!active) return
        val id = itemId(meta, video) ?: return
        Outbox.send { send("POST", "Sessions/Playing/Progress", body = buildJsonObject {
            put("ItemId", id); put("PositionTicks", ticks(position)); put("IsPaused", paused)
        }) }
    }

    fun playbackStopped(meta: Meta, video: Video?, position: Double, finished: Boolean) {
        if (!active) return
        val id = itemId(meta, video) ?: return
        val requests = mutableListOf(Req("POST", "Sessions/Playing/Stopped", body = buildJsonObject { put("ItemId", id); put("PositionTicks", ticks(position)) }))
        if (finished) requests += Req("POST", "UserPlayedItems/$id", userQuery)
        deliver(requests)
    }

    fun setWatched(meta: Meta, videos: List<Video>, watched: Boolean) {
        if (!active) return
        val ids = if (videos.isEmpty()) listOfNotNull(itemId(meta, null)) else videos.mapNotNull { itemId(meta, it) }
        deliver(ids.map { Req(if (watched) "POST" else "DELETE", "UserPlayedItems/$it", userQuery) })
    }

    fun playedUpTo(meta: Meta, video: Video) {
        if (!active) return
        val id = itemId(meta, video) ?: return
        deliver(listOf(Req("POST", "AIOStreams/PlayedUpTo/$id")))
    }

    /** Removing from Continue Watching: the resume point goes back to the start. */
    fun clearResume(imdb: String, type: String, season: Int?, episode: Int?) {
        if (!active) return
        val id = itemId(imdb, type, season, episode) ?: return
        deliver(listOf(Req("POST", "UserItems/$id/UserData", userQuery, buildJsonObject { put("PlaybackPositionTicks", 0) })))
    }

    // MARK: Pulling what the other app played

    suspend fun pull(metaFor: suspend (String, String) -> Meta?) {
        if (!active) return
        val text = send("GET", "UserItems/Resume", userQuery + mapOf("Limit" to "40", "Fields" to "ProviderIds", "EnableUserData" to "true")) ?: return
        val items = (runCatching { LenientJson.parseToJsonElement(text) }.getOrNull() as? JsonObject)?.get("Items") as? JsonArray ?: return
        for (el in items) {
            val item = el as? JsonObject ?: continue
            val ids = decode(item.str("Id") ?: continue) ?: continue
            val ud = item.o("UserData")
            val t = ud?.dbl("PlaybackPositionTicks")?.toLong() ?: continue
            if (t <= 0) continue
            val whenMs = ud.str("LastPlayedDate")?.let(::parseISODate)?.toEpochMilli() ?: System.currentTimeMillis()
            val isEpisode = ids.episode != null
            val videoId = if (isEpisode) "${ids.imdb}:${ids.season ?: 1}:${ids.episode}" else ids.imdb
            if ((watch.entry(ids.imdb)?.updatedAt ?: 0L) >= whenMs || watch.wasRemoved(ids.imdb, whenMs)) continue
            val meta = metaFor(if (isEpisode) "series" else "movie", ids.imdb) ?: continue
            val video = meta.videos.firstOrNull { it.id == videoId }
            watch.applyRemoteProgress(SavedTitle(meta), videoId, ids.season, ids.episode, video?.title ?: item.str("Name"),
                video?.thumbnail, t / 1e7, (item.dbl("RunTimeTicks") ?: 0.0) / 1e7, whenMs)
        }
        pullHistory(metaFor)
    }

    /** The profile's recent plays: finished ones are checked off here, unfinished newer ones become resume points. */
    private suspend fun pullHistory(metaFor: suspend (String, String) -> Meta?) {
        val uid = userId ?: return
        val text = send("GET", "AIOStreams/History", mapOf("userId" to uid, "limit" to "150")) ?: return
        val entries = (runCatching { LenientJson.parseToJsonElement(text) }.getOrNull() as? JsonObject)?.get("items") as? JsonArray ?: return
        val metas = HashMap<String, Meta?>()
        for (el in entries.reversed()) { // oldest first, so the newest play of each title sticks
            val entry = el as? JsonObject ?: continue
            val item = entry.o("item") ?: continue
            val ids = decode(item.str("Id") ?: continue) ?: continue
            val at = (entry.dbl("lastPlayedAt") ?: 0.0).toLong()
            val played = (entry["played"] as? JsonPrimitive)?.content == "true"
            val isEpisode = ids.episode != null
            val videoId = if (isEpisode) "${ids.imdb}:${ids.season ?: 1}:${ids.episode}" else ids.imdb
            val localAt = watch.entry(ids.imdb)?.updatedAt ?: 0L
            if (!played && (localAt >= at || watch.wasRemoved(ids.imdb, at))) continue
            if (played && watch.progress(videoId) >= 1 && localAt >= at) continue
            val meta = metas.getOrPut(ids.imdb) { metaFor(if (isEpisode) "series" else "movie", ids.imdb) } ?: continue
            val video = meta.videos.firstOrNull { it.id == videoId }
            if (played) {
                watch.applyRemoteWatched(SavedTitle(meta), videoId, ids.season, ids.episode, video?.title ?: item.str("Name"), video?.thumbnail, at)
            } else {
                val pos = entry.dbl("positionMs") ?: continue
                if (pos > 30_000) watch.applyRemoteProgress(SavedTitle(meta), videoId, ids.season, ids.episode,
                    video?.title ?: item.str("Name"), video?.thumbnail, pos / 1000, (entry.dbl("durationMs") ?: 0.0) / 1000, at)
            }
        }
    }

    data class Ids(val imdb: String, val kind: Int, val season: Int?, val episode: Int?)

    companion object {
        /** AIOStreams' packed item id: a1, kind<<4 | 1 (IMDb), media type, IMDb number (48 bits), season, episode. */
        fun itemId(imdb: String, type: String, season: Int? = null, episode: Int? = null, kind: String? = null): String? {
            if (!imdb.startsWith("tt")) return null
            val numeric = imdb.drop(2).toLongOrNull() ?: return null
            val kindCode = when (kind ?: if (episode != null) "episode" else if (season != null) "season" else if (type == "movie") "movie" else "series") {
                "movie" -> 1; "series" -> 2; "season" -> 3; "episode" -> 4; else -> 2
            }
            val media = when (type) { "movie" -> 1; "anime" -> 3; "tv" -> 4; else -> 2 }
            val b = IntArray(16)
            b[0] = 0xa1; b[1] = (kindCode shl 4) or 1; b[2] = media
            for (i in 0 until 6) b[3 + i] = ((numeric shr (8 * (5 - i))) and 0xff).toInt()
            val s = season ?: 0xffff
            val e = episode ?: 0xffff
            b[9] = (s shr 8) and 0xff; b[10] = s and 0xff; b[11] = (e shr 8) and 0xff; b[12] = e and 0xff
            return b.joinToString("") { "%02x".format(it) }
        }

        fun decode(id: String): Ids? {
            val hex = id.replace("-", "").lowercase()
            if (hex.length != 32 || !hex.startsWith("a1")) return null
            val b = (0 until 16).map { hex.substring(it * 2, it * 2 + 2).toIntOrNull(16) ?: 0 }
            if (b[1] and 0x0f != 1) return null
            var numeric = 0L
            for (k in 3 until 9) numeric = (numeric shl 8) or b[k].toLong()
            val s = (b[9] shl 8) or b[10]
            val e = (b[11] shl 8) or b[12]
            return Ids("tt" + "%07d".format(numeric), b[1] shr 4, s.takeIf { it != 0xffff }, e.takeIf { it != 0xffff })
        }
    }
}

