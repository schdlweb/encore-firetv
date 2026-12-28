@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.encore.tv

import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import app.encore.tv.store.AppState
import app.encore.tv.ui.EncoreTheme
import app.encore.tv.ui.Root
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache

class EncoreApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        // Where the styled-subtitle library keeps its list of the TV's fonts. Android gives it nowhere by
        // default, so it read every font again (3.5 s) for each video, before the video could start.
        runCatching { android.system.Os.setenv("XDG_CACHE_HOME", cacheDir.absolutePath, true) }
        // The first play used to pay for these: the subtitle font, and asking the TV what it can decode.
        // Quietly and after a pause, so opening the app doesn't slow down instead.
        kotlin.concurrent.thread(isDaemon = true, name = "warm-up") {
            runCatching {
                android.os.Process.setThreadPriority(6)
                Thread.sleep(4_000)
                app.encore.tv.player.EncoreSans.typeface(this)
                // Make that list now if there isn't one, so the first anime doesn't wait for it.
                if (cacheDir.resolve("fontconfig").list().isNullOrEmpty()) {
                    val ass = io.github.peerless2012.ass.Ass()
                    ass.createRender().release()
                    ass.release()
                }
                for (type in listOf("video/hevc", "video/avc", "audio/eac3", "audio/ac3"))
                    androidx.media3.exoplayer.mediacodec.MediaCodecUtil.warmDecoderInfoCache(type, false, false)
            }
        }
    }

    // A modest memory cache: the 4K Plus has 2 GB of RAM shared with the video decoder.
    override fun newImageLoader() = ImageLoader.Builder(this)
        .components {
            add(app.encore.tv.addon.AnimeBackdrops(this@EncoreApp))
            add(app.encore.tv.addon.FreshArtwork { coil.Coil.imageLoader(this@EncoreApp).diskCache })
        }
        .memoryCache { MemoryCache.Builder(this).maxSizeBytes(48 * 1024 * 1024).build() }
        // Opaque images (posters, backdrops) decode at half the memory; logos keep their alpha.
        .allowRgb565(true)
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(300L * 1024 * 1024).build() }
        // Once artwork is on disk, use it, instead of asking the server again each time its (often
        // short) cache headers lapse. The one site whose pictures change is seen to by FreshArtwork.
        .respectCacheHeaders(false)
        // OkHttp's default is 5 downloads at a time per host, so a screen of posters from one
        // image server trickled in. Like Nuvio, allow many at once, with short timeouts.
        .okHttpClient {
            okhttp3.OkHttpClient.Builder()
                .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 32; maxRequestsPerHost = 16 })
                .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
        .bitmapFactoryMaxParallelism(3)
        .decoderDispatcher(app.encore.tv.store.Quiet.posters)
        .crossfade(180)
        .build()
}

class MainActivity : ComponentActivity() {
    private val state: AppState by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        setContent {
            EncoreTheme { Root(state, onExit = { finish() }) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /**
     * Lets the manifest URL be sent from a computer instead of typed with the remote:
     * adb shell am start -n app.encore.tv/.MainActivity --es manifest "https://…/manifest.json"
     */
    private fun handle(intent: Intent?) {
        intent?.getStringExtra("manifest")?.takeIf { it.isNotBlank() }?.let { url ->
            if (BuildConfig.APPLICATION_ID.endsWith(".test")) state.receiveManifest(url)
            else android.app.AlertDialog.Builder(this)
                .setTitle("Connect to this addon?")
                .setMessage("Use ${android.net.Uri.parse(url).host ?: "unknown host"} for the selected profile? This replaces its saved addon.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Connect") { _, _ -> state.receiveManifest(url) }
                .show()
         }
        // Only in the test copy (-PtestCopy): plays a file straight away.
        if (BuildConfig.APPLICATION_ID.endsWith(".test")) intent?.getStringExtra("play")?.let { 
            state.playTest(it, intent.getStringExtra("file"), intent.getStringExtra("language"), intent.getIntExtra("languageMs", 0).toLong(), intent.getStringExtra("alternate"))
            // Exercise recovery on the isolated copy without disrupting Fire OS audio.
            if (intent.getBooleanExtra("retryAudio", false)) state.playback?.let { request ->
                android.os.Handler(mainLooper).postDelayed({ state.retryAudio(request, 6000, false, 1f) }, 6000)
            }
            // Freezes the screen's thread for a while, to check what keeps moving regardless.
            intent.getIntExtra("freezeMs", 0).takeIf { it > 0 }?.let { ms ->
                android.os.Handler(mainLooper).postDelayed({ android.util.Log.i("EncoreFreeze", "start"); Thread.sleep(ms.toLong()); android.util.Log.i("EncoreFreeze", "end") }, 400)
            }
         }
        if ((BuildConfig.DEBUG || BuildConfig.APPLICATION_ID.endsWith(".test")) && intent?.getBooleanExtra("benchmark_ass", false) == true) app.encore.tv.player.AssBenchmark.run()
    }

    override fun onStart() {
        super.onStart()
        state.pullSyncSoon() // pick up what other apps played while Encore was in the background
    }

    override fun onStop() {
        super.onStop()
        if (state.profile != null) state.watch.flushNow()
    }
}
