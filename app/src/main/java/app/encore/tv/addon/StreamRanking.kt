package app.encore.tv.addon

import app.encore.tv.store.StreamChoice

/**
 * The order Play tries a title's streams in (port of StreamRanking.swift): the exact stream
 * last played for this episode, then the same release group, then AIOStreams' own order,
 * with last resorts (worst last): files from another season/entry, series packs, OVAs when a
 * regular episode was asked for, and (optionally) Dolby Vision-only files.
 */
object StreamRanking {
    fun order(
        streams: List<StreamItem>,
        matcher: EpisodeMatcher,
        video: Video?,
        videoId: String,
        remembered: StreamChoice?,
        preferBingeGroup: String?,
        penalizeDolbyVisionOnly: Boolean,
    ): List<StreamItem> {
        val group = preferBingeGroup ?: remembered?.bingeGroup
        val seen = HashSet<String>()
        val playable = streams.filter { it.isPlayable && seen.add(it.url!!) }
        val grouped = playable.filter { group != null && it.bingeGroup == group } +
            playable.filter { group == null || it.bingeGroup != group }
        val wantsRegularEpisode = (video?.season ?: 1) > 0 && !StreamItem.isExtraName(video?.title ?: "")

        // Series packs: no episode in the name and far bigger than the real episodes. The
        // debrid service picks some file inside, often from another season, so they go last.
        val episodeSizes = playable.filter { matcher.identifiesEpisode(it) }.mapNotNull { it.videoSize }.sorted()
        val typicalSize = episodeSizes.getOrNull(episodeSizes.size / 2)
        fun looksLikePack(s: StreamItem): Boolean {
            if (video?.season == null || matcher.identifiesEpisode(s)) return false
            val size = s.videoSize ?: return false
            return size > maxOf(8_000_000_000L, (typicalSize ?: 0L) * 4)
        }
        fun penalty(s: StreamItem) =
            (if (matcher.isMismatch(s)) 4 else 0) + (if (looksLikePack(s)) 3 else 0) +
                (if (wantsRegularEpisode && s.looksLikeExtra) 2 else 0) +
                (if (penalizeDolbyVisionOnly && s.isDolbyVisionOnly) 1 else 0)

        // Matching file names is slow, so each stream is scored once. (The sort keeps ties in order.)
        val ordered = grouped.map { penalty(it) to it }.sortedBy { it.first }.map { it.second }.toMutableList()
        // The user's own pick (or what last played fine) beats the heuristics, unless it's
        // from another season/entry, so a wrong file played once can't stick.
        if (remembered != null && remembered.videoId == videoId) {
            val i = ordered.indexOfFirst { remembered.matches(it) && !matcher.isMismatch(it) }
            if (i > 0) ordered.add(0, ordered.removeAt(i))
        }
        return ordered
    }
}
