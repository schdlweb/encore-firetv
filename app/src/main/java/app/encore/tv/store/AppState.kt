package app.encore.tv.store

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.encore.tv.addon.AddonClient
import app.encore.tv.addon.AnimeInfo
import app.encore.tv.addon.CatalogDef
import app.encore.tv.addon.EpisodeMatcher
import app.encore.tv.addon.Manifest
import app.encore.tv.addon.Meta
import app.encore.tv.addon.StreamItem
import app.encore.tv.addon.StreamProbe
import app.encore.tv.addon.StreamRanking
import app.encore.tv.addon.SubtitleItem
import app.encore.tv.addon.Video
import app.encore.tv.addon.Languages
import app.encore.tv.player.formatTime
import app.encore.tv.player.languageName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed class Screen {
    data object Home : Screen()
    data object Search : Screen()
    data object Library : Screen()
    data object Settings : Screen()
    data object HomeRows : Screen()
    data class Detail(val preview: Meta) : Screen()
    data class Streams(val meta: Meta, val video: Video?) : Screen()
}

data class Row(val catalog: CatalogDef, val items: List<Meta> = emptyList(), val error: String? = null, val loading: Boolean = true)

data class PlayStatus(
    val meta: Meta,
    val video: Video?,
    val failed: Boolean = false,
    val message: String,
    val detail: String? = null,
    val failures: List<String> = emptyList(),
    /** After a failure: the streams to pick another from, right on the loading screen. */
    val streams: List<StreamItem> = emptyList(),
    /** Going on to the next episode from the player. */
    val comingUp: Boolean = false,
) {
    val label get() = video?.label?.let { "${meta.name} · $it" } ?: meta.name
}

data class PlaybackRequest(
    val meta: Meta,
    val video: Video?,
    val stream: StreamItem,
    val url: String,
    val alternatives: List<StreamItem>,
    val startAt: Double?,
    val subtitles: List<SubtitleItem>,
    val matcher: EpisodeMatcher,
    /** Audio languages to prefer, every spelling (original language first when that setting is on). */
    val audioLanguages: List<String> = emptyList(),
    /** Set while the original language isn't known yet: [audioLanguages] goes by a guess until this answers. */
    val languageLookup: Deferred<String?>? = null,
    /** Set when this request continues a stream that cut out (see CutoffRecovery). */
    val recovery: CutoffRecovery? = null,
    /** Stream URLs already tried for this video in this session. */
    val tried: Set<String> = emptySet(),
    /** A short message to show when the player opens ("Reconnecting…"). */
    val notice: String? = null,
    val comingUp: Boolean = false,
    /**
     * One per time Play leads to the player; recovering from a cutoff keeps it. A prepared next episode
     * can replace this one within a single frame, so the player screen is told apart by it.
     */
    val session: Int = 0,
)

class PreparedStreams(val streams: List<StreamItem>, val matcher: EpisodeMatcher)

@androidx.compose.runtime.Stable
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
/** The app's state and actions: addon, Home rows, navigation and Play (port of AppState). */
/** How long one stream's check may take before the next pick may go first. */
private const val SLOW_CHECK_MS = 3_000L

class AppState(private val app: Application) : AndroidViewModel(app) {
    val profiles = ProfileStore(app)
    /** The signed-in profile; null shows the profile picker. */
    var profile by mutableStateOf<Profile?>(null); private set
    // Placeholders until a profile is picked (nothing is shown that uses them before then).
    var settings by mutableStateOf(Settings(app, "none")); private set
    var watch by mutableStateOf(WatchStore(app, viewModelScope, "none")); private set
    var simkl by mutableStateOf(SimklSync(settings, Secrets(app, "none"), viewModelScope)); private set
    var jellyfin by mutableStateOf(JellyfinSync(settings, Secrets(app, "none"), watch)); private set
    /** Shown by the player when recovering from a cutoff fails for good. */
    var playerProblem by mutableStateOf<String?>(null)
    /** Shown by the player while it waits for the connection to come back. */
    var playerNotice by mutableStateOf<String?>(null)
    private var syncJob: Job? = null
    /** A manifest URL sent by adb before a profile was picked. */
    private var pendingManifest: String? = null
    /** Bumped on profile switch so a slow manifest load can't land in the wrong profile. */
    private var generation = 0

    var client by mutableStateOf<AddonClient?>(null); private set
    var manifest by mutableStateOf<Manifest?>(null); private set
    var manifestError by mutableStateOf<String?>(null); private set
    var rows by mutableStateOf<List<Row>>(emptyList()); private set
    /** The Home carousel: a few titles with backdrops from the first rows (Mac: heroes). */
    var heroes by mutableStateOf<List<Meta>>(emptyList()); private set
    // Where you were, so coming back to a screen puts you on the same row and title (streaming apps
    // never send you back to the top). Lazy list states live here, outside the screens.
    val homeList = androidx.compose.foundation.lazy.LazyListState()
    private val rowLists = HashMap<String, androidx.compose.foundation.lazy.LazyListState>()
    /** Each row's cards are built a few at a time, in spare moments, before the row scrolls into view. */
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    fun rowList(key: String) = rowLists.getOrPut(key) {
        androidx.compose.foundation.lazy.LazyListState(
            prefetchStrategy = androidx.compose.foundation.lazy.LazyListPrefetchStrategy(nestedPrefetchItemCount = 7))
    }
    /** "row key|title id" of the card focused last on Home; null = the hero. */
    var homeFocusKey: String? = null
    var searchQuery by mutableStateOf("")
    var searchResults by mutableStateOf<List<app.encore.tv.addon.SearchService.Section>>(emptyList())
    var searchedFor = ""
    /** The detail page's scroll and focus, per title (back from the player lands on the episode played). */
    private val detailLists = HashMap<String, androidx.compose.foundation.lazy.LazyListState>()
    fun detailList(id: String) = detailLists.getOrPut(id) { androidx.compose.foundation.lazy.LazyListState() }
    val detailFocus = HashMap<String, String>()

    /** A card got focus: the background follows it if that's switched on. */
    fun focusArt(url: String?) { if (url != null && settings.ambientFollowsFocus) ambientImage = url }

    /** The artwork blurred behind everything (Mac: ambientImage). */
    var ambientImage by mutableStateOf<String?>(null)

    val stack = mutableStateListOf<Screen>(Screen.Home)
    val screen: Screen get() = stack.last()

    var playStatus by mutableStateOf<PlayStatus?>(null); private set
    var playback by mutableStateOf<PlaybackRequest?>(null); private set
    /** The player has something of its own to show (the video, its controls or a problem): the loading screen goes. */
    var playerShowing by mutableStateOf(false)

    /** For the test copy of the app: plays [url] as a made-up film. */
    fun playTest(url: String, file: String?, language: String? = null, languageMs: Long = 0) {
        profile = profiles.profiles.firstOrNull() ?: Profile(id = "test", name = "Test", color = 0)
        val meta = Meta(id = "test", type = "movie", name = "Test Film", releaseInfo = "2026", description = "A test pattern.")
        val stream = StreamItem("Test", null, null, url, null, null, null, null, file, null, emptyMap())
        playerShowing = false
        playback = PlaybackRequest(meta, null, stream, url, listOf(stream), null, emptyList(), EpisodeMatcher(null, null, emptyList()),
            audioLanguages = if (language != null) Languages.codes("eng") else emptyList(),
            languageLookup = language?.let { l -> viewModelScope.async { delay(languageMs); l } })
    }

    private var playJob: Job? = null
    private class CachedMeta(val meta: Meta, val freshUntil: Long)
    private val metaCache = HashMap<String, CachedMeta>()
    private val metaFetches = HashMap<String, Deferred<Meta?>>()
    /** Details as the addon gave them, while missing seasons and air times are still being added. */
    private val partialMeta = androidx.compose.runtime.mutableStateMapOf<String, Meta>()
    private val subtitleFetches = HashMap<String, Pair<Deferred<List<SubtitleItem>>, Long>>()
    private val streamFailures = androidx.compose.runtime.mutableStateMapOf<String, Pair<String, Long>>()
    private val prepared = HashMap<String, Pair<Deferred<PreparedStreams>, Long>>()
    private val probed = HashMap<String, Pair<String, Long>>()

    // MARK: Profiles

    fun selectProfile(p: Profile) {
        if (profile != null) watch.flushNow()
        generation++
        connecting = false; skippedConnecting = false
        cancelPlay()
        playback = null
        client = null; manifest = null; manifestError = null; rows = emptyList(); heroes = emptyList(); ambientImage = null
        homeFocusKey = null; rowLists.clear(); detailLists.clear(); detailFocus.clear(); searchQuery = ""; searchResults = emptyList()
        runCatching { viewModelScope.launch { homeList.scrollToItem(0) } }
        clearLookups()
        stack.clear(); stack.add(Screen.Home)
        settings = Settings(app, p.id)
        watch = WatchStore(app, viewModelScope, p.id)
        val secrets = Secrets(app, p.id)
        simkl = SimklSync(settings, secrets, viewModelScope)
        jellyfin = JellyfinSync(settings, secrets, watch)
        profile = p
        startSyncLoop()
        profiles.markUsed(p.id)
        val url = pendingManifest ?: settings.manifestUrl
        pendingManifest = null
        if (url.isNotEmpty()) connect(url)
    }

    /** A new profile starts with the addon of the profile used last, so it isn't typed again. */
    fun createProfile(name: String, password: String?): Profile {
        val inherited = profiles.lastUsed?.let { Settings(app, it).manifestUrl } ?: ""
        val p = profiles.create(name, password)
        if (inherited.isNotEmpty()) Settings(app, p.id).manifestUrl = inherited
        return p
    }

    fun signOut() {
        if (profile != null) watch.flushNow()
        generation++
        connecting = false; skippedConnecting = false
        cancelPlay()
        playback = null
        client = null; manifest = null; rows = emptyList()
        clearLookups()
        syncJob?.cancel()
        profile = null
    }

    // MARK: Sync (AIOStreams' Jellyfin, Simkl)

    /** Picks up what other apps played: after connecting, when Encore comes back to the front, and every 5 minutes. */
    private fun startSyncLoop() {
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            while (true) {
                delay(300_000)
                pullSync()
            }
        }
    }

    fun pullSyncSoon() { if (profile != null) viewModelScope.launch { pullSync() } }

    private suspend fun pullSync() {
        if (client == null || playback != null) return
        val gen = generation
        val metaFor: suspend (String, String) -> Meta? = { type, id -> if (gen == generation) fullMeta(type, id) else null }
        runCatching { jellyfin.pull(metaFor) }
        runCatching { simkl.pull(watch, metaFor) }
        if (gen == generation) refreshNextUp()
    }

    // MARK: Next episodes (Continue Watching)

    private var nextUpJob: Job? = null
    private var nextUpAt = 0L
    /** What was watched at the last look, so it's looked again when that changes. */
    private var nextUpKey: List<Any>? = null

    /**
     * Finds the next episode of the shows watched lately: after every sync, at most every 30 minutes
     * unless something was watched. A few at a time, and never during playback (a stick is easily flooded).
     */
    private fun refreshNextUp() {
        if (client == null || playback != null || nextUpJob?.isActive == true) return
        val followed = watch.followed
        val key = followed.map { Triple(it.title.id, it.videoId, it.isFinished) }
        val now = System.currentTimeMillis()
        if (now - nextUpAt < 30 * 60_000 && key == nextUpKey) return
        nextUpAt = now; nextUpKey = key
        val gen = generation
        nextUpJob = viewModelScope.launch {
            val slots = kotlinx.coroutines.sync.Semaphore(3)
            val metas = followed.map { e ->
                async {
                    slots.acquire()
                    try { if (playback != null) null else fullMeta(e.title.type, e.title.id, mustBeFresh = true) } finally { slots.release() }
                }
            }.map { it.await() }
            if (gen != generation) return@launch
            // Worked out now, from what's been watched by this point.
            val old = watch.nextUp.associateBy { it.title.id }
            watch.setNextUp(followed.zip(metas).mapNotNull { (e, meta) ->
                val entry = watch.entry(e.title.id) ?: return@mapNotNull null
                // Not looked up, or missing the season you're in (it was slow to answer): keep the card it had.
                if (meta == null || (old[e.title.id] != null && meta.videos.none { it.id == entry.videoId })) old[e.title.id]
                else NextEpisodes.card(meta, entry, watch::isWatched)
            })
            // Some couldn't be looked up: they keep what they had, and it's tried again at the next sync.
            if (metas.any { it == null }) nextUpAt = 0
        }
    }

    /** One show's next episode, right after something in it was watched or marked. */
    private fun updateNextUp(meta: Meta) {
        val card = watch.entry(meta.id)?.let { NextEpisodes.card(meta, it, watch::isWatched) }
        watch.setNextUp(watch.nextUp.filter { it.title.id != meta.id } + listOfNotNull(card))
    }

    fun setWatched(meta: Meta, videos: List<Video>, watched: Boolean) {
        watch.setWatched(meta, videos, watched)
        updateNextUp(meta)
        jellyfin.setWatched(meta, videos, watched)
        simkl.setWatched(meta, videos, watched)
    }

    /** Watched through this episode and every regular one before it. */
    fun markWatchedUpTo(meta: Meta, video: Video) {
        val ordered = meta.orderedEpisodes
        val upTo = ordered.take(ordered.indexOfFirst { it.id == video.id } + 1)
        if (upTo.isEmpty()) return
        watch.setWatched(meta, upTo, true)
        updateNextUp(meta)
        jellyfin.playedUpTo(meta, video)
        simkl.setWatched(meta, upTo, true)
    }

    fun removeFromContinue(entry: WatchEntry) {
        // The same episode saved under another id goes too, or it would take its place.
        for (e in watch.twins(entry)) {
            watch.removeFromContinue(e.title.id)
            if (e.isUpNext) continue // nothing to resume
            val imdb = metaCache["${e.title.type}|${e.title.id}"]?.meta?.imdbId ?: e.title.id
            jellyfin.clearResume(imdb, e.title.type, e.season, e.episode)
        }
    }

    /** From an adb intent: applies now, or once a profile is picked. */
    fun receiveManifest(url: String) {
        if (profile == null) pendingManifest = url else connect(url)
    }

    // MARK: Navigation

    fun open(s: Screen) {
        if (s is Screen.Home || s is Screen.Search || s is Screen.Settings) {
            stack.clear(); stack.add(s)
        } else stack.add(s)
    }

    /** Back: returns false when there's nowhere to go (the app should close). */
    fun back(): Boolean {
        if (playStatus != null) { cancelPlay(); return true }
        if (stack.size > 1) { stack.removeAt(stack.lastIndex); return true }
        if (stack.last() != Screen.Home) { stack[0] = Screen.Home; return true }
        return false
    }

    // MARK: Addon

    /** True while the addon's manifest is loading (the splash shows instead of the welcome screen). */
    var connecting by mutableStateOf(false); private set
    /** Went on to Settings while the addon was taking long to answer (it's still being tried). */
    var skippedConnecting by mutableStateOf(false); private set
    /** Which call to [connect] is the latest: an earlier one still waiting gives way to it. */
    private var connectAttempt = 0

    fun skipConnecting() { skippedConnecting = true; open(Screen.Settings) }

    fun connect(url: String) {
        manifestError = null
        val c = try { AddonClient(url) } catch (e: Exception) { manifestError = e.message; return }
        val gen = generation
        val attempt = ++connectAttempt
        fun current() = gen == generation && attempt == connectAttempt
        connecting = true
        viewModelScope.launch {
            try {
                val m = c.manifest()
                if (!current()) return@launch
                skippedConnecting = false
                settings.manifestUrl = url.trim()
                client = c
                manifest = m
                loadRows()
                pullSync()
            } catch (e: Exception) {
                if (!current()) return@launch
                manifestError = "Couldn't load the manifest: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (current()) connecting = false
            }
        }
    }

    fun disconnect() {
        settings.manifestUrl = ""
        client = null; manifest = null; rows = emptyList()
        clearLookups()
    }

    private fun clearLookups() {
        nextUpJob?.cancel(); nextUpAt = 0; nextUpKey = null
        nextPrepJob?.cancel()
        metaFetches.values.forEach { it.cancel() }
        metaFetches.clear(); metaCache.clear(); partialMeta.clear()
        prepared.clear(); probed.clear(); subtitleFetches.clear(); streamFailures.clear()
    }

    /** Catalogs Home can show, in the user's order. */
    val browsableCatalogs: List<CatalogDef>
        get() {
            val all = manifest?.catalogs?.filter { it.isBrowsable }?.distinctBy { it.key } ?: return emptyList()
            val order = settings.rowOrder
            return all.sortedBy { c -> order.indexOf(c.key).let { if (it < 0) order.size + all.indexOf(c) else it } }
        }

    private val rowJobs = HashMap<String, Deferred<Unit>>()

    /**
     * Sets up Home's rows. Only the first few catalogs load now (for the carousel and what's on
     * screen); the rest load as Home scrolls near them ([ensureRow]). An AIOStreams manifest can
     * have 50+ catalogs, and asking for all of them at once flooded the stick.
     */
    fun loadRows() {
        if (client == null) return
        val gen = generation
        val hidden = settings.hiddenRows
        val catalogs = browsableCatalogs.filter { it.key !in hidden }
        rowJobs.clear()
        rows = catalogs.map { Row(it) }
        heroes = emptyList()
        val first = catalogs.take(4).map { ensureRow(it.key) }
        // The carousel: up to 3 titles with backdrops from each of the first rows, 6 in all,
        // then their full metadata for logos and cast.
        viewModelScope.launch {
            first.forEach { runCatching { it?.await() } }
            if (gen != generation) return@launch
            val picked = mutableListOf<Meta>()
            for (r in rows) {
                picked += r.items.filter { it.background != null && picked.none { p -> p.id == it.id } }.take(3)
                if (picked.size >= 6) break
            }
            heroes = picked.take(6)
            if (ambientImage == null) ambientImage = heroes.firstOrNull()?.background
            // Each as it arrives: one slow title doesn't hold up the others' logos.
            for (h in heroes) launch {
                val full = fullMeta(h.type, h.id) ?: return@launch
                if (gen == generation) heroes = heroes.map { if (it.id == h.id) it.mergedWith(full) else it }
            }
        }
    }

    /** Loads one row's catalog if it hasn't been asked for yet. */
    fun ensureRow(key: String): Deferred<Unit>? {
        rowJobs[key]?.let { return it }
        val c = client ?: return null
        val cat = rows.firstOrNull { it.catalog.key == key }?.catalog ?: return null
        val gen = generation
        val job = viewModelScope.async {
            // A timeout or rate limit (an addon behind AIOStreams having a bad moment) gets two more
            // tries, 15 s and 45 s later, before the row is listed as broken.
            var result = runCatching { c.catalog(cat) }
            for (wait in listOf(15_000L, 45_000L)) {
                val why = result.exceptionOrNull()?.message ?: break
                if (!isTransient(why) || gen != generation) break
                delay(wait)
                result = runCatching { c.catalog(cat) }
            }
            if (gen != generation) return@async
            rows = rows.map { r ->
                if (r.catalog.key != key) r
                else result.fold({ r.copy(items = it, loading = false, error = null) }, { r.copy(error = it.message, loading = false) })
            }
        }
        rowJobs[key] = job
        return job
    }

    /** Settings → Clear Continue Watching: empties the row (finished-episode marks stay). */
    fun clearContinueWatching() { watch.continueRow.forEach { removeFromContinue(it) } }

    /** Continue Watching → Mark as Watched: checks off the episode (or movie); a show moves on to its next one. */
    fun markWatched(entry: WatchEntry) {
        viewModelScope.launch {
            val meta = fullMeta(entry.title.type, entry.title.id) ?: entry.title.toMeta()
            setWatched(meta, listOfNotNull(videoOf(entry, meta)), true)
        }
    }

    private fun isTransient(why: String) =
        listOf("504", "502", "503", "429", "timed out", "timeout", "Too Many").any { why.contains(it, ignoreCase = true) }

    /** Rows that failed or came back empty (Home lists them, as the Mac app does). */
    val brokenRows: List<Row> get() = rows.filter { !it.loading && it.items.isEmpty() }

    /** Home → Retry: asks the broken rows' catalogs again. */
    fun retryBrokenRows() {
        brokenRows.forEach { r ->
            rowJobs.remove(r.catalog.key)
            rows = rows.map { if (it.catalog.key == r.catalog.key) it.copy(loading = true, error = null) else it }
            ensureRow(r.catalog.key)
        }
    }

    /** Continue Watching: straight back into the episode (or movie), as streaming apps do. */
    fun resume(entry: WatchEntry) {
        viewModelScope.launch {
            val preview = entry.title.toMeta()
            playStatus = PlayStatus(preview, null, message = "Loading…")
            val meta = fullMeta(entry.title.type, entry.title.id)
            if (meta == null) { playStatus = null; open(Screen.Detail(preview)); return@launch }
            requestPlay(meta, videoOf(entry, meta))
        }
    }

    /** The episode an entry is for, even if the addon doesn't list it right now. */
    private fun videoOf(entry: WatchEntry, meta: Meta): Video? = meta.videos.firstOrNull { it.id == entry.videoId }
        ?: if (entry.episode == null) null
        else Video(entry.videoId, entry.episodeTitle ?: "", entry.season, entry.episode, null, entry.episodeThumbnail, null)

    /** What's known of a title right now: its details, old ones included, or the addon's answer so far. */
    fun knownMeta(type: String, id: String): Meta? = metaCache["$type|$id"]?.meta ?: partialMeta["$type|$id"]

    /**
     * A title's details, kept for an hour. Expired ones come back at once while they're refreshed
     * behind it, unless [mustBeFresh]. If the refresh fails, the earlier copy stands.
     */
    suspend fun fullMeta(type: String, id: String, mustBeFresh: Boolean = false): Meta? {
        val key = "$type|$id"
        val cached = metaCache[key]
        if (cached != null && System.currentTimeMillis() < cached.freshUntil) return cached.meta
        val fetch = fetchMeta(type, id) ?: return cached?.meta
        return if (cached != null && !mustBeFresh) cached.meta else fetch.await()
    }

    /** One request per title, however many things are waiting for it. */
    private fun fetchMeta(type: String, id: String): Deferred<Meta?>? {
        val key = "$type|$id"
        metaFetches[key]?.let { return it }
        val c = client ?: return null
        val job = viewModelScope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val base = try { c.meta(type, id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
                ?: return@async metaCache[key]?.meta
            partialMeta[key] = base
            val (filled, complete) = AnimeInfo.addingMissingSeasons(base, c)
            val m = withTimeoutOrNull(2000) { AnimeInfo.withAirTimes(filled) } ?: filled
            // A season that didn't come in time is asked for again in two minutes.
            metaCache[key] = CachedMeta(m, System.currentTimeMillis() + if (complete) 3600_000 else 120_000)
            m
        }
        metaFetches[key] = job
        job.invokeOnCompletion {
            viewModelScope.launch { if (metaFetches[key] === job) { metaFetches.remove(key); partialMeta.remove(key) } }
        }
        job.start()
        return job
    }

    // MARK: Streams that didn't work

    /** Marked for 30 minutes: long enough to come back to the list, short enough that a source still getting ready isn't marked for good. */
    fun noteStreamFailed(s: StreamItem, reason: String) {
        if (reason.contains("cancel", ignoreCase = true)) return
        val now = System.currentTimeMillis()
        streamFailures.entries.filter { now - it.value.second > FAILURE_MEMORY_MS }.map { it.key }.forEach { streamFailures.remove(it) }
        s.failureKeys.forEach { streamFailures[it] = reason to now }
    }

    /** It played after all: no longer marked. */
    fun noteStreamWorked(s: StreamItem) = s.failureKeys.forEach { streamFailures.remove(it) }

    /** Why this stream didn't work, if it failed in the last half hour. */
    fun streamFailure(s: StreamItem): String? = s.failureKeys.firstNotNullOfOrNull { streamFailures[it] }
        ?.takeIf { System.currentTimeMillis() - it.second < FAILURE_MEMORY_MS }?.first

    private companion object { const val FAILURE_MEMORY_MS = 30 * 60_000L }

    // MARK: Playback

    fun isStarting(videoId: String) = playStatus?.let { !it.failed && (it.video?.id ?: it.meta.id) == videoId } == true

    fun cancelPlay() {
        playJob?.cancel(); playJob = null; playStatus = null
    }

    /** Finds streams and plays the first one that checks out. */
    fun requestPlay(meta: Meta, video: Video?, preferBingeGroup: String? = null, comingUp: Boolean = false) {
        playJob?.cancel()
        playJob = viewModelScope.launch { startPlayback(meta, video, preferBingeGroup, comingUp) }
    }

    /** Plays one stream the user picked, after checking it. */
    fun requestPlay(meta: Meta, video: Video?, stream: StreamItem, alternatives: List<StreamItem>) {
        playJob?.cancel()
        playJob = viewModelScope.launch {
            playStatus = PlayStatus(meta, video, message = "Checking stream…", detail = stream.oneLine)
            val extras = extras(meta, video)
            val matcher = runCatching { preparedStreams(meta, video).await().matcher }.getOrDefault(EpisodeMatcher.NONE)
            when (val r = check(stream)) {
                is StreamProbe.Result.Playable -> play(meta, video, stream, r.url, alternatives, matcher, extras)
                is StreamProbe.Result.Failed -> playStatus = PlayStatus(meta, video, true, "That stream didn't work", r.reason, streams = alternatives)
                is StreamProbe.Result.Unreachable -> playStatus = PlayStatus(meta, video, true, "That stream didn't work", r.reason, streams = alternatives)
            }
        }
    }

    private suspend fun startPlayback(meta: Meta, video: Video?, preferBingeGroup: String?, comingUp: Boolean) {
        var status = PlayStatus(meta, video, message = "Finding streams…", comingUp = comingUp)
        playStatus = status
        val extras = extras(meta, video)
        val found = try {
            preparedStreams(meta, video).await()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            playStatus = status.copy(failed = true, message = "Couldn't get streams", detail = e.message)
            return
        }
        val ordered = order(found.streams, found.matcher, meta, video, preferBingeGroup)
        val candidates = ordered.take(8)

        // Check one stream ahead of the one being waited on.
        val checks = HashMap<Int, Deferred<StreamProbe.Result>>()
        fun launchCheck(i: Int) {
            if (i < candidates.size && checks[i] == null) checks[i] = viewModelScope.async { check(candidates[i]) }
        }
        var unreachable = 0
        try {
            launchCheck(0)
            for ((i, stream) in candidates.withIndex()) {
                if (checkedUrl(stream) == null) launchCheck(i + 1)
                status = status.copy(
                    message = if (candidates.size > 1) "Checking stream ${i + 1} of ${candidates.size}…" else "Checking stream…",
                    detail = stream.oneLine,
                )
                playStatus = status
                var result = withTimeoutOrNull(SLOW_CHECK_MS) { checks[i]!!.await() }
                val ahead = checks[i + 1]
                if (result == null && ahead != null) {
                    // This one is slow to answer (a debrid service can take most of a minute): if the next
                    // pick is ready first, play that instead of waiting.
                    val next = select<StreamProbe.Result?> {
                        checks[i]!!.onAwait { result = it; null }
                        ahead.onAwait { it }
                    }
                    if (next is StreamProbe.Result.Playable) {
                        play(meta, video, candidates[i + 1], next.url, ordered, found.matcher, extras, comingUp)
                        return
                    }
                }
                when (val r = result ?: checks[i]!!.await()) {
                    is StreamProbe.Result.Playable -> {
                        play(meta, video, stream, r.url, ordered, found.matcher, extras, comingUp)
                        return
                    }
                    is StreamProbe.Result.Failed -> status = status.copy(failures = status.failures + "${stream.oneLine}: ${r.reason}")
                    is StreamProbe.Result.Unreachable -> {
                        unreachable++
                        status = status.copy(failures = status.failures + "${stream.oneLine}: ${r.reason}")
                    }
                }
            }
        } finally {
            checks.values.forEach { it.cancel() }
        }
        status = when {
            found.streams.isEmpty() -> status.copy(message = "No streams found", detail = "Your addon didn't return anything for this.")
            candidates.isEmpty() -> status.copy(message = "No playable streams",
                detail = "Only torrent or external results came back; those need a debrid service in AIOStreams.")
            unreachable == candidates.size -> status.copy(message = "Can't reach the streams", detail = "Check your connection and try again.")
            else -> status.copy(message = "None of the top ${candidates.size} streams worked", detail = null)
        }
        playStatus = status.copy(failed = true, streams = ordered)
    }

    fun order(streams: List<StreamItem>, matcher: EpisodeMatcher, meta: Meta, video: Video?, preferBingeGroup: String?) =
        StreamRanking.order(streams, matcher, video, video?.id ?: meta.id, watch.streamChoice(meta.id), preferBingeGroup,
            settings.avoidDolbyVisionOnly)

    private suspend fun streams(meta: Meta, video: Video?): List<StreamItem> {
        val c = client ?: throw IllegalStateException("No addon set up")
        return c.streams(meta.type, video?.id ?: meta.id)
    }

    /** The stream list and matcher for a video, shared between prefetching and Play; kept 15 minutes. */
    fun preparedStreams(meta: Meta, video: Video?): Deferred<PreparedStreams> {
        val key = video?.id ?: meta.id
        val now = System.currentTimeMillis()
        prepared[key]?.let { (d, at) ->
            val failed = d.isCompleted && (runCatching { d.getCompleted().streams.isEmpty() }.getOrDefault(true))
            if (now - at < 15 * 60_000 && !failed && !d.isCancelled) return d
        }
        val d = viewModelScope.async {
            val matcher = async { EpisodeMatcher.make(meta, video) }
            val list = streams(meta, video)
            PreparedStreams(list, matcher.await())
        }
        prepared[key] = d to now
        return d
    }

    /** Where a stream leads, if it was checked recently. */
    private fun checkedUrl(stream: StreamItem): String? =
        probed[stream.url]?.takeIf { System.currentTimeMillis() - it.second < 20 * 60_000 }?.first

    /** Checks a stream, reusing a recent success (debrid links stay valid for hours). */
    suspend fun check(stream: StreamItem): StreamProbe.Result {
        val key = stream.url ?: return StreamProbe.check(stream)
        checkedUrl(stream)?.let { return StreamProbe.Result.Playable(it) }
        // One already on its way (started when the title was highlighted) is waited for, not asked again.
        return checking.getOrPut(key) {
            viewModelScope.async { try { checkNow(stream, key) } finally { checking.remove(key) } }
        }.await()
    }

    private val checking = HashMap<String, Deferred<StreamProbe.Result>>()

    private suspend fun checkNow(stream: StreamItem, key: String): StreamProbe.Result {
        val r = StreamProbe.check(stream)
        // Every stream that was tried and didn't answer with a video is marked in the stream lists.
        when (r) {
            is StreamProbe.Result.Playable -> probed[key] = r.url to System.currentTimeMillis()
            is StreamProbe.Result.Failed -> noteStreamFailed(stream, r.reason)
            is StreamProbe.Result.Unreachable -> noteStreamFailed(stream, r.reason)
        }
        return r
    }

    private var prewarmJob: Job? = null

    /** Gets a title ready before Play is pressed: its stream list and a check of the first pick. */
    /** Continue Watching: get the episode's stream ready while its card is focused. */
    fun prewarm(entry: WatchEntry) {
        if (client == null || playback != null) return
        prewarmJob?.cancel()
        prewarmJob = viewModelScope.launch {
            delay(500)
            val meta = fullMeta(entry.title.type, entry.title.id) ?: return@launch
            val video = videoOf(entry, meta)
            extras(meta, video)
            val found = runCatching { preparedStreams(meta, video).await() }.getOrNull() ?: return@launch
            order(found.streams, found.matcher, meta, video, null).firstOrNull()?.let { check(it) }
        }
    }

    /** After a movie (or a show's last episode) finishes: back on its page, as streaming apps do. */
    fun returnToTitle(meta: Meta) {
        if ((stack.lastOrNull() as? Screen.Detail)?.preview?.id != meta.id) open(Screen.Detail(meta))
    }

    /** [afterMs]: how long it has to stay in view first. */
    fun prewarm(meta: Meta, video: Video?, afterMs: Long = 600) {
        if (client == null || playback != null || (meta.isSeriesLike && video == null)) return
        prewarmJob?.cancel()
        prewarmJob = viewModelScope.launch {
            delay(afterMs)
            extras(meta, video)
            val found = runCatching { preparedStreams(meta, video).await() }.getOrNull() ?: return@launch
            val first = order(found.streams, found.matcher, meta, video, null).firstOrNull() ?: return@launch
            ensureActive()
            check(first)
        }
    }

    private var nextPrepJob: Job? = null

    /**
     * Near the end of an episode: gets the next one ready (its streams, a check of the one Play would
     * pick first, its subtitles and language), so going on to it starts almost at once.
     */
    fun prepareNext(meta: Meta, video: Video, preferBingeGroup: String?) {
        if (client == null) return
        nextPrepJob?.cancel()
        nextPrepJob = viewModelScope.launch {
            extras(meta, video)
            val found = runCatching { preparedStreams(meta, video).await() }.getOrNull() ?: return@launch
            ensureActive()
            order(found.streams, found.matcher, meta, video, preferBingeGroup).firstOrNull()?.let { check(it) }
        }
    }

    /** The addon's subtitles for a video, kept 15 minutes (they're asked for ahead of the next episode). */
    private fun subtitles(meta: Meta, videoId: String): Deferred<List<SubtitleItem>> {
        val now = System.currentTimeMillis()
        subtitleFetches[videoId]?.let { (d, at) -> if (now - at < 15 * 60_000 && !d.isCancelled) return d }
        val c = client.takeIf { manifest?.supports("subtitles") == true }
        val d = viewModelScope.async { runCatching { c?.subtitles(meta.type, videoId) }.getOrNull() ?: emptyList() }
        subtitleFetches.entries.removeAll { now - it.value.second > 15 * 60_000 }
        subtitleFetches[videoId] = d to now
        return d
    }

    /** What the player wants besides the stream, asked for at the same time as it rather than once it's been checked. */
    private class Extras(val subtitles: Deferred<List<SubtitleItem>>, val language: Deferred<String?>?, val startedAt: Long)

    private fun extras(meta: Meta, video: Video?): Extras {
        return Extras(subtitles(meta, video?.id ?: meta.id), languageLookup(meta), android.os.SystemClock.elapsedRealtime())
    }

    private suspend fun play(meta: Meta, video: Video?, stream: StreamItem, url: String, alternatives: List<StreamItem>, matcher: EpisodeMatcher,
                             extras: Extras, comingUp: Boolean = false) {
        val videoId = video?.id ?: meta.id
        playStatus = playStatus?.copy(message = "Starting playback…", detail = stream.oneLine)
        // Extras don't hold up playback for long: subtitles get 4 s in all, most of it already spent
        // while the stream was found and checked. The player waits for the language, if the file needs it.
        val spent = android.os.SystemClock.elapsedRealtime() - extras.startedAt
        val subs = withTimeoutOrNull((4000 - spent).coerceAtLeast(500)) { extras.subtitles.await() } ?: emptyList()
        // Their names, looked up here rather than one by one while the player is being set up.
        withContext(Dispatchers.Default) { subs.forEach { languageName(it.lang) } }
        watch.rememberStream(stream, meta.id, videoId)
        playStatus = null
        playerProblem = null
        playerShowing = false
        playback = PlaybackRequest(meta, video, stream, url, alternatives, watch.resumePosition(meta.id, videoId), subs, matcher,
            audioLanguages(meta), languageLookup = extras.language.takeIf { knownLanguage(meta) == null }, tried = setOf(url, stream.url ?: url), comingUp = comingUp, session = ++playSessions)
    }

    private var playSessions = 0

    // MARK: Audio language

    private fun manualAudio() = settings.preferredAudioLanguages.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        .flatMap { Languages.codes(it) }

    /** Original languages Wikidata has given, by IMDb id, kept for good: they don't change. A failed lookup isn't kept. */
    private val knownLanguages by lazy {
        app.deleteSharedPreferences("original-languages") // the old lookup's: any one of several languages
        app.getSharedPreferences("original-languages-2", android.content.Context.MODE_PRIVATE)
    }
    private val languageLookups = HashMap<String, Deferred<String?>>()
    /** (Replaced in tests.) */
    internal var lookUpLanguage: suspend (String, String?) -> String? = Languages::lookUp

    private fun knownLanguage(meta: Meta): String? = meta.imdbId?.let { knownLanguages.getString(it, null) }

    /** Looks up the title's original language, or joins a lookup under way; null when there's nothing to look up. */
    private fun languageLookup(meta: Meta): Deferred<String?>? {
        val imdb = meta.imdbId ?: return null
        if (!settings.preferOriginalAudio || knownLanguage(meta) != null) return null
        // Its own job: leaving the page doesn't throw away a lookup that's half done.
        return languageLookups[imdb] ?: viewModelScope.async {
            lookUpLanguage(imdb, Languages.guess(meta))?.also { knownLanguages.edit().putString(imdb, it).apply() }
        }.also { d ->
            languageLookups[imdb] = d
            d.invokeOnCompletion { viewModelScope.launch { languageLookups.remove(imdb, d) } }
        }
    }

    /** The title's original language (when that setting is on; [found], else a saved answer, else a guess), then the manual list. */
    fun audioLanguages(meta: Meta, found: String? = null): List<String> {
        if (!settings.preferOriginalAudio) return manualAudio()
        val code = found ?: knownLanguage(meta) ?: Languages.guess(meta)
        return ((code?.let { Languages.codes(it) } ?: emptyList()) + manualAudio()).distinct()
    }

    // MARK: Cutoff recovery

    /**
     * The stream stopped well before the end. It isn't the end of the episode: get a fresh link
     * and carry on from the same spot, or failing that, another source.
     */
    fun recoverFromCutoff(req: PlaybackRequest, at: Double) {
        val attempt = CutoffRecovery.after(req.recovery, at)
        if (attempt.action != CutoffRecovery.Action.RETRY_SAME_STREAM) noteStreamFailed(req.stream, "Stopped at ${formatTime((at * 1000).toLong())}")
        when (attempt.action) {
            CutoffRecovery.Action.RETRY_SAME_STREAM ->
                resumeWith(req, req.stream, at, attempt, "Lost the stream, reconnecting") { moveToAnotherStream(req, at, attempt) }
            CutoffRecovery.Action.TRY_ANOTHER_STREAM -> moveToAnotherStream(req, at, attempt)
            CutoffRecovery.Action.GIVE_UP -> playerProblem = "Playback stopped at ${formatTime((at * 1000).toLong())}"
        }
    }

    private fun moveToAnotherStream(req: PlaybackRequest, at: Double, attempt: CutoffRecovery, tries: Int = 4, tried: Set<String> = req.tried) {
        val alt = req.alternatives.firstOrNull {
            it.isPlayable && !it.looksLikeExtra && !req.matcher.isMismatch(it) && it.url !in tried
        }
        if (tries <= 0 || alt == null) {
            playerProblem = "Playback stopped at ${formatTime((at * 1000).toLong())}"
            return
        }
        resumeWith(req.copy(tried = tried + alt.url!!), alt, at, attempt, "Lost the stream, trying another source") {
            moveToAnotherStream(req, at, attempt, tries - 1, tried + alt.url)
        }
    }

    /** Switches to `s` at `at`. If the connection is down, no source would work, so it waits for it instead. */
    private fun resumeWith(req: PlaybackRequest, s: StreamItem, at: Double, attempt: CutoffRecovery, notice: String, otherwise: () -> Unit) {
        viewModelScope.launch {
            s.url?.let { probed.remove(it) } // the old link may be what died
            playerNotice = notice
            when (val r = check(s)) {
                is StreamProbe.Result.Playable -> {
                    playerNotice = null
                    playback = req.copy(stream = s, url = r.url, startAt = at, recovery = attempt, tried = req.tried + r.url, notice = notice, comingUp = false)
                }
                is StreamProbe.Result.Failed -> { playerNotice = null; otherwise() }
                is StreamProbe.Result.Unreachable -> {
                    playerNotice = "Waiting for the connection…"
                    val deadline = System.currentTimeMillis() + CutoffRecovery.CONNECTION_PATIENCE_MS
                    var pause = 2000L
                    while (System.currentTimeMillis() < deadline && playback?.meta?.id == req.meta.id) {
                        delay(pause)
                        pause = minOf((pause * 1.5).toLong(), 15_000L)
                        val again = StreamProbe.check(s)
                        if (again is StreamProbe.Result.Unreachable) continue
                        playerNotice = null
                        if (again is StreamProbe.Result.Playable) {
                            // It was the connection, so the stream starts with a clean slate.
                            playback = req.copy(stream = s, url = again.url, startAt = at, recovery = null, notice = "Reconnected", comingUp = false)
                        } else otherwise()
                        return@launch
                    }
                    playerNotice = null
                    playerProblem = "Playback stopped at ${formatTime((at * 1000).toLong())}"
                }
            }
        }
    }

    fun endPlayback() {
        playback?.let { updateNextUp(it.meta) }
        playback = null
        playerProblem = null
        playerNotice = null
        watch.flushNow()
    }

    fun nextVideo(meta: Meta, after: Video?): Video? {
        val v = after ?: return null
        val ordered = meta.orderedEpisodes
        val i = ordered.indexOfFirst { it.id == v.id }
        return if (i >= 0 && i + 1 < ordered.size) ordered[i + 1] else null
    }

    /** Where "Play" should start for a title: the episode in progress, else the next one, else the first. */
    fun resumeTarget(meta: Meta): Pair<Video?, String> {
        if (!meta.isSeriesLike || meta.videos.isEmpty()) {
            val e = watch.entry(meta.id)
            if (e != null && e.position > 30 && !e.isFinished) return null to "Resume · ${formatRemaining(e.remaining)} left"
            return null to "Play"
        }
        val ordered = meta.orderedEpisodes
        val e = watch.entry(meta.id)
        val current = e?.let { entry -> ordered.firstOrNull { it.id == entry.videoId } }
        if (e != null && current != null) {
            // "Resume" only when there's somewhere to resume from (playback restarts under 30 s in).
            if (!e.isFinished) return current to (if (e.position > 30) "Resume ${e.episodeLabel ?: ""}" else "Play ${current.label ?: ""}").trim()
            nextVideo(meta, current)?.let { return NextEpisodes.offer(meta, it) }
        }
        // No entry (removed from Continue Watching, or marked elsewhere): go by what's checked off.
        (NextEpisodes.nextToWatch(ordered, "", watch::isWatched) ?: ordered.firstOrNull())?.let { return NextEpisodes.offer(meta, it) }
        return null to "Play"
    }

    override fun onCleared() {
        if (profile != null) watch.flushNow()
        viewModelScope.cancel()
    }
}

fun formatRemaining(seconds: Double): String {
    val m = (seconds / 60).toInt()
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "${maxOf(1, m)}m"
}
