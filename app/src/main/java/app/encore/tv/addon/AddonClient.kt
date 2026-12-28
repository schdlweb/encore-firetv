package app.encore.tv.addon

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

// Limit decoded bytes even for gzip and chunked bodies without a Content-Length.
internal fun okhttp3.ResponseBody.readLimited(limit: Long): String {
    if (contentLength() > limit || source().request(limit + 1)) throw IOException("Response too large")
    return string()
}

sealed class AddonException(message: String) : Exception(message) {
    class BadUrl : AddonException("Check the addon manifest URL.")
    class Http(val code: Int, path: String) : AddonException("The addon returned HTTP $code for $path")

    /** An addon behind AIOStreams failed (timed out, rate limited, down). */
    class Upstream(val addon: String, val detail: String?) :
        AddonException(detail?.let { "$addon didn't respond: $it" } ?: "$addon didn't respond")
}

/** Shared HTTP plumbing. */
object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    /** Quick lookups (search, ARM, AniList, IntroDB): short timeouts so extras never hold anything up. */
    val quick: OkHttpClient = client.newBuilder().readTimeout(10, TimeUnit.SECONDS).connectTimeout(8, TimeUnit.SECONDS).build()

    suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) { cont.resume(response) { _, _, _ -> response.close() } }
        })
    }

    suspend fun getJson(url: String, client: OkHttpClient = quick): JsonElement? = withContext(Dispatchers.IO) { runCatching {
        client.newCall(Request.Builder().url(url).build()).await().use { r ->
            if (!r.isSuccessful) return@use null
            val body = withContext(Dispatchers.IO) { r.body?.readLimited(4L shl 20) } ?: return@use null
            LenientJson.parseToJsonElement(body)
        }
    }.getOrNull() }

    /** [orNotFound]: a "not found" answer's body counts too. */
    suspend fun postJson(url: String, json: String, client: OkHttpClient = quick, orNotFound: Boolean = false): JsonElement? = withContext(Dispatchers.IO) { runCatching {
        val req = Request.Builder().url(url)
            .header("Accept", "application/json")
            .post(json.toRequestBody("application/json".toMediaType())).build()
        client.newCall(req).await().use { r ->
            if (!r.isSuccessful && !(orNotFound && r.code == 404)) return@use null
            val body = withContext(Dispatchers.IO) { r.body?.readLimited(4L shl 20) } ?: return@use null
            LenientJson.parseToJsonElement(body)
        }
    }.getOrNull() }
}

/** Talks the Stremio addon protocol to one addon (in practice, an AIOStreams manifest). */
class AddonClient(manifestUrl: String) {
    val base: String

    init {
        // Accepts https://…/manifest.json, stremio://…/manifest.json, or the bare base URL.
        var s = manifestUrl.trim()
        if (s.startsWith("stremio://")) s = "https://" + s.removePrefix("stremio://")
        s = s.removeSuffix("/manifest.json").trimEnd('/')
        if (!(s.startsWith("http://") || s.startsWith("https://")) || s.length < 10) throw AddonException.BadUrl()
        base = s
    }

    private suspend fun get(path: String, parseOn: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO): JsonObject =
        withContext(Dispatchers.IO) { getOnIO(path, parseOn) }

    private suspend fun getOnIO(path: String, parseOn: kotlinx.coroutines.CoroutineDispatcher): JsonObject {
        val req = Request.Builder().url(base + path).build()
        return with(Http) { Http.client.newCall(req).await() }.use { r ->
            if (!r.isSuccessful) throw AddonException.Http(r.code, path)
            val body = withContext(Dispatchers.IO) { r.body?.readLimited(if (path.startsWith("/manifest")) 2L shl 20 else 12L shl 20) ?: "{}" }
            withContext(parseOn) { LenientJson.parseToJsonElement(body) as JsonObject }
        }
    }

    suspend fun manifest(): Manifest = Manifest.parse(get("/manifest.json"))

    suspend fun catalog(c: CatalogDef, search: String? = null, genre: String? = null, skip: Int = 0): List<Meta> {
        val extras = buildList {
            if (search != null) add("search" to search)
            (genre ?: c.defaultGenre)?.let { add("genre" to it) }
            if (skip > 0) add("skip" to skip.toString())
        }
        var path = "/catalog/${enc(c.type)}/${enc(c.id)}"
        if (extras.isNotEmpty()) path += "/" + extras.joinToString("&") { "${enc(it.first)}=${enc(it.second)}" }
        val json = get("$path.json", app.encore.tv.store.Quiet.catalogs)
        return withContext(app.encore.tv.store.Quiet.catalogs) { realTitles(json.lossy("metas") { Meta.parse(it as JsonObject) }) }
    }

    suspend fun meta(type: String, id: String): Meta? {
        val o = get("/meta/${enc(type)}/${enc(id)}.json").obj("meta") ?: return null
        val meta = withContext(Dispatchers.Default) { Meta.parse(o) }
        meta.upstreamError?.let { throw it }
        return meta
    }

    suspend fun streams(type: String, videoId: String): List<StreamItem> {
        val json = get("/stream/${enc(type)}/${enc(videoId)}.json")
        return withContext(Dispatchers.Default) { json.lossy("streams") { StreamItem.parse(it as JsonObject) } }
    }

    suspend fun subtitles(type: String, videoId: String): List<SubtitleItem> =
        get("/subtitles/${enc(type)}/${enc(videoId)}.json").lossy("subtitles") { SubtitleItem.parse(it as JsonObject) }

    companion object {
        /** Path components are encoded like the reference SDK's encodeURIComponent (keeping ':'). */
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
            .replace("+", "%20").replace("%21", "!").replace("%27", "'")
            .replace("%28", "(").replace("%29", ")").replace("%7E", "~").replace("%3A", ":")

        /** Drops AIOStreams' error stand-ins and repeated titles; when only stand-ins came, the catalog failed. */
        fun realTitles(metas: List<Meta>): List<Meta> {
            val real = metas.filter { it.upstreamError == null }
            if (real.isEmpty()) metas.firstNotNullOfOrNull { it.upstreamError }?.let { throw it }
            return real.distinctBy { it.id }
        }
    }
}
