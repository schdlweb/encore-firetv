package app.encore.tv.addon

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import app.encore.tv.addon.Http.await
import kotlinx.coroutines.CancellationException
import okhttp3.Request
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Checks that a stream actually leads to a video before the player opens it.
 *
 * Debrid links from AIOStreams and Torrentio resolve on request and redirect to the file.
 * When resolving fails they redirect to a short explainer video instead, which a player
 * would happily play. Following the redirect and reading only the response headers tells
 * the two apart, and the final URL is handed to the player so the link isn't resolved twice.
 */
object StreamProbe {
    sealed class Result {
        data class Playable(val url: String) : Result()
        data class Failed(val reason: String) : Result()
        /** Couldn't get an answer at all: the connection, not the stream. */
        data class Unreachable(val reason: String) : Result()
    }

    private val client = Http.client.newBuilder()
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .build()

    /** AIOStreams' StaticFiles and Torrentio's status videos, by file name. */
    private val errorVideos = listOf(
        "download_failed" to "Debrid download failed",
        "failed_download" to "Debrid download failed",
        "downloading" to "Not cached yet (debrid is still downloading it)",
        "no_matching_file" to "No matching file in that release",
        "store_limit_exceeded" to "Debrid storage limit reached",
        "limits_exceeded" to "Debrid limits reached",
        "content_proxy_limit_reached" to "Too many proxy connections",
        "unavailable_for_legal_reasons" to "Blocked by the debrid service",
        "failed_infringement" to "Blocked by the debrid service",
        "payment_required" to "Debrid subscription required",
        "failed_access" to "Debrid account problem",
        "failed_rar" to "Release is a RAR archive",
        "failed_opening" to "Debrid couldn't open the file",
        "429" to "Rate limited by the debrid service",
        "403" to "Debrid service refused access",
        "401" to "Debrid login failed",
        "500" to "AIOStreams error",
    )

    // On a background thread: closing a half-read response is network I/O, which Android forbids on the main thread.
    suspend fun check(stream: StreamItem): Result = withContext(Dispatchers.IO) { probe(stream) }

    private suspend fun probe(stream: StreamItem): Result {
        val raw = stream.url ?: return Result.Failed("No direct link")
        val req = runCatching {
            Request.Builder().url(raw)
                .header("Range", "bytes=0-")
                .header("User-Agent", "Encore/1.0")
                .apply { stream.requestHeaders.forEach { (k, v) -> header(k, v) } }
                .build()
        }.getOrElse { return Result.Failed("Bad link") }

        return try {
            // Returns once headers arrive; closing skips the body.
            client.newCall(req).await().use { r ->
                val final = r.request.url.toString()
                errorVideoReason(final)?.let { return Result.Failed(it) }
                if (r.code !in 200..299) return Result.Failed("HTTP ${r.code}")
                val type = (r.header("Content-Type") ?: "").lowercase()
                if (type.contains("text/html") || type.contains("json") || type.startsWith("text/plain")) {
                    return Result.Failed("Got a web page instead of a video")
                }
                // A tiny file standing in for a big release is an error clip we don't know by name.
                val size = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    ?: r.body?.contentLength()?.takeIf { it > 0 }
                if (size != null && size < 3_000_000 && (stream.videoSize ?: Long.MAX_VALUE) > 50_000_000) {
                    return Result.Failed("Got a ${size / 1000} KB file instead of the video")
                }
                Result.Playable(final)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            Result.Unreachable("Timed out waiting for the debrid service")
        } catch (e: InterruptedIOException) {
            Result.Unreachable("Timed out waiting for the debrid service")
        } catch (e: UnknownHostException) {
            Result.Unreachable("Can't find the server (no internet?)")
        } catch (e: ConnectException) {
            Result.Unreachable("Can't connect to the server")
        } catch (e: Exception) {
            Result.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    fun errorVideoReason(url: String): String? {
        val path = runCatching { URI(url).path }.getOrNull() ?: return null
        val parts = path.split("/").filter { it.isNotEmpty() }
        if (parts.size < 2 || !parts.last().lowercase().endsWith(".mp4")) return null
        val dir = parts[parts.size - 2]
        if (dir != "static" && dir != "videos") return null
        val name = parts.last().substringBeforeLast('.').lowercase()
        if (name == "200") return null
        return errorVideos.firstOrNull { name.contains(it.first) }?.second ?: "The addon returned an error video ($name)"
    }
}
