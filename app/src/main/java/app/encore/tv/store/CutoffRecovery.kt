package app.encore.tv.store

/**
 * What to do when a stream stops well before the end (port of CutoffRecovery in PlayerView.swift):
 * a stream that keeps playing for a while can be reconnected any number of times; one that dies
 * at the same spot gets one retry, then two other sources.
 */
data class CutoffRecovery(val position: Double, val attempts: Int) {
    enum class Action { RETRY_SAME_STREAM, TRY_ANOTHER_STREAM, GIVE_UP }

    val action
        get() = when (attempts) { 1 -> Action.RETRY_SAME_STREAM; 2, 3 -> Action.TRY_ANOTHER_STREAM; else -> Action.GIVE_UP }

    companion object {
        /** How long to keep checking for a lost connection before giving up. */
        const val CONNECTION_PATIENCE_MS = 300_000L
        /** Playing this far past the last cutoff counts as having recovered from it. */
        const val PROGRESS_THAT_COUNTS = 30.0

        /** Stopping this close to the end is the end: containers often overstate the length. */
        fun isRealEnding(position: Double, duration: Double): Boolean =
            duration <= 0 || duration - position <= maxOf(15.0, duration * 0.02)

        fun after(previous: CutoffRecovery?, position: Double): CutoffRecovery =
            if (previous == null || position - previous.position >= PROGRESS_THAT_COUNTS) CutoffRecovery(position, 1)
            else CutoffRecovery(previous.position, previous.attempts + 1)
    }
}
