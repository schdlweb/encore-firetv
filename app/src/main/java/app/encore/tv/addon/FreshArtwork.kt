package app.encore.tv.addon

import android.graphics.BitmapFactory
import coil.annotation.ExperimentalCoilApi
import coil.decode.DataSource
import coil.disk.DiskCache
import coil.intercept.Interceptor
import coil.request.ImageResult
import coil.request.SuccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap

/**
 * Metahub gives a title's artwork one address for good, so a new poster replaces the old one there. A
 * saved copy over a week old still shows at once, and what's there now is saved behind it for the next
 * load (port of the Mac's ImagePipeline.refresh). The other sites give a new picture a new address.
 */
@OptIn(ExperimentalCoilApi::class)
class FreshArtwork(private val disk: () -> DiskCache?) : Interceptor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val oneAtATime = Mutex()
    private val asked: MutableSet<String> = ConcurrentHashMap.newKeySet() // once per launch

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val result = chain.proceed(chain.request)
        val url = chain.request.data as? String ?: return result
        if (result is SuccessResult && result.dataSource == DataSource.DISK && isMetahub(url) && asked.add(url)) scope.launch {
            // A whole Home can be due at once: one at a time, and never while something plays.
            oneAtATime.withLock {
                do delay(300) while (busy())
                runCatching { if (isOutdated(url, savedAt(url) ?: return@runCatching)) refresh(url) }
            }
        }
        return result
    }

    private fun savedAt(url: String): Long? = disk()?.openSnapshot(url)?.use { it.data.toFile().lastModified() }

    /** Replaces the saved copy, but only with a picture: a failed answer leaves the good one alone. */
    internal suspend fun refresh(url: String): Boolean {
        val bytes = with(Http) { quick.newCall(Request.Builder().url(url).build()).await() }.use { r ->
            val body = r.body?.takeIf { r.code == 200 } ?: return false
            if (body.source().request(MAX_BYTES + 1)) return false
            body.bytes()
        }
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        if (size.outWidth <= 0) return false
        val cache = disk() ?: return false
        val editor = cache.openEditor(url) ?: return false // being read just now
        return try {
            cache.fileSystem.write(editor.data) { write(bytes) }
            cache.fileSystem.write(editor.metadata) { } // empty: Coil then uses the picture as it is
            editor.commit()
            true
        } catch (e: Exception) { runCatching { editor.abort() }; false }
    }

    companion object {
        private const val MAX_BYTES = 6L shl 20
        private const val KEEP_MS = 7 * 86_400_000L

        /** Something is playing or starting (set by AppState). */
        @Volatile var busy: () -> Boolean = { false }

        fun isMetahub(url: String): Boolean = url.toHttpUrlOrNull()?.host.let { it == "metahub.space" || it?.endsWith(".metahub.space") == true }

        fun isOutdated(url: String, savedAt: Long, now: Long = System.currentTimeMillis()) = isMetahub(url) && now - savedAt > KEEP_MS
    }
}
