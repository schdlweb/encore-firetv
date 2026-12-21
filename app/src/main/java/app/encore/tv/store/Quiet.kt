package app.encore.tv.store

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

/**
 * Threads for work that must not compete with drawing (reading catalogs, decoding posters). The stick
 * has four slow cores; at normal priority this work made the page stutter whenever rows loaded.
 */
object Quiet {
    val catalogs: CoroutineDispatcher = threads("catalogs", 2)
    val posters: CoroutineDispatcher = threads("posters", 3)

    private fun threads(name: String, count: Int) = Executors.newFixedThreadPool(count) { work ->
        // Below drawing, but above 10, where Android confines a thread to its small background share.
        Thread({ runCatching { android.os.Process.setThreadPriority(6) }; work.run() }, "quiet-$name").apply { isDaemon = true }
    }.asCoroutineDispatcher()
}
