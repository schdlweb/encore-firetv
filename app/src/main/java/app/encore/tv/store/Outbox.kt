package app.encore.tv.store

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Sync reports on their way out (Simkl, AIOStreams' Jellyfin), sent in the background. */
object Outbox {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun send(work: suspend () -> Unit) { scope.launch { runCatching { work() } } }

    /** For reports that matter later (finished, marked watched). `work` returns false to be tried again. */
    fun sendReliably(work: suspend () -> Boolean) = send {
        for (wait in listOf(5_000L, 30_000L, 120_000L, 600_000L)) {
            if (runCatching { work() }.getOrDefault(false)) return@send
            delay(wait)
        }
        runCatching { work() }
    }
}
