package app.encore.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.encore.tv.BuildConfig
import app.encore.tv.addon.Languages
import app.encore.tv.addon.Meta
import app.encore.tv.addon.SearchService
import app.encore.tv.addon.StreamItem
import app.encore.tv.addon.Video
import app.encore.tv.store.AppState
import app.encore.tv.store.JellyfinSync
import app.encore.tv.store.Screen
import app.encore.tv.store.SimklSync
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val errorColor = Color(0xFFFF8A80)

/**
 * A text field for the remote: landing on it doesn't open the keyboard (it would grab the D-pad);
 * OK does. ▲/▼ always move on to the next control. Styled as the Mac's glass fields.
 */
@Composable
fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    onDone: () -> Unit = {},
    password: Boolean = false,
    leading: ImageVector? = null,
    large: Boolean = false,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(editing) { if (editing) keyboard?.show() }
    androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(primary = Theme.accent)) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = { androidx.compose.material3.Text(label, color = Theme.textTertiary, fontSize = if (large) 18.sp else 14.sp) },
            leadingIcon = leading?.let { { Icon(it, null, tint = Theme.textSecondary, modifier = Modifier.size(20.dp)) } },
            singleLine = true,
            readOnly = !editing,
            textStyle = TextStyle(color = Color.White, fontSize = if (large) 19.sp else 14.sp, fontWeight = FontWeight.Medium),
            shape = RoundedCornerShape(if (large) 16.dp else 12.dp),
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboardType, imeAction = ImeAction.Done),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardActions = KeyboardActions(onDone = { editing = false; keyboard?.hide(); onDone() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                focusedContainerColor = Color.Black.copy(alpha = 0.35f), unfocusedContainerColor = Color.Black.copy(alpha = 0.28f),
                focusedBorderColor = Color.White, unfocusedBorderColor = Color.White.copy(alpha = 0.14f),
                cursorColor = Theme.accent,
            ),
            modifier = modifier
                .onFocusChanged { if (!it.isFocused) editing = false }
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (e.key) {
                        Key.DirectionDown -> { focus.moveFocus(FocusDirection.Down); true }
                        Key.DirectionUp -> { focus.moveFocus(FocusDirection.Up); true }
                        // Sideways moves the cursor only while typing; otherwise it leaves, as anywhere else.
                        Key.DirectionLeft -> if (!editing) { focus.moveFocus(FocusDirection.Left); true } else false
                        Key.DirectionRight -> if (!editing) { focus.moveFocus(FocusDirection.Right); true } else false
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (!editing) { editing = true; true } else false
                        else -> false
                    }
                },
        )
    }
}

// MARK: Welcome (Mac: OnboardingView)

@Composable
fun WelcomeScreen(state: AppState) {
    var url by remember { mutableStateOf(state.settings.manifestUrl) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.width(620.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(app.encore.tv.R.drawable.encore_icon), null, Modifier.size(64.dp))
                Text("Encore", color = Color.White, fontSize = 44.sp, fontWeight = FontWeight.Black)
            }
            Text("Paste your AIOStreams manifest URL. Any Stremio addon works.", color = Theme.textSecondary, fontSize = 15.sp)
            TvTextField(url, { url = it }, "https://…/manifest.json", Modifier.fillMaxWidth().focusRequester(focus),
                keyboardType = KeyboardType.Uri, onDone = { state.connect(url) })
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Connect", { state.connect(url) }, kind = PillKind.PRIMARY)
                state.profile?.let { Pill("Switch Profile (${it.name})", { state.signOut() }) }
            }
            state.manifestError?.let { Text(it, color = errorColor, fontSize = 13.sp) }
            GlassCard(null, Modifier.padding(top = 10.dp)) {
                Text("Typing a long URL with the remote is slow. From a computer on the same network:", color = Theme.textSecondary, fontSize = 12.sp)
                Text("./install.sh <fire-tv-ip> \"https://…/manifest.json\"", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Text("The Amazon Fire TV phone app's keyboard also works for pasting.", color = Theme.textTertiary, fontSize = 12.sp)
            }
        }
    }
}

// MARK: Search (Mac: SearchView)

@Composable
fun SearchScreen(state: AppState) {
    // Query and results live in AppState, so opening a title and coming back keeps them.
    val query = state.searchQuery
    val results = state.searchResults
    var searching by remember { mutableStateOf(false) }
    val firstKey = remember { FocusRequester() }
    var dictating by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { firstKey.requestFocus() } }
    // Results as you type: a short pause after the last letter, then search.
    var providerFailed by remember { mutableStateOf(false) }
    LaunchedEffect(query.trim()) {
        val q = query.trim()
        searching = false
        if (q == state.searchedFor && q.length >= 2) return@LaunchedEffect
        providerFailed = false
        state.searchedFor = ""
        state.searchResults = emptyList()
        if (q.length < 2) return@LaunchedEffect
        delay(300)
        searching = true
        try {
            SearchService.search(q) { sections, failed ->
                if (state.searchQuery.trim() == q) {
                    state.searchResults = sections
                    providerFailed = failed
                }
            }
            if (!providerFailed && state.searchQuery.trim() == q) state.searchedFor = q
        } finally {
            searching = false
        }
    }
    WithSideNav(state, onRight = { runCatching { firstKey.requestFocus() } }, active = !dictating) { Box(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
        // If the remote's microphone/search key reaches the app, go straight to voice.
        val c = e.nativeKeyEvent.keyCode
        if (e.type == KeyEventType.KeyDown && (c == android.view.KeyEvent.KEYCODE_SEARCH || c == android.view.KeyEvent.KEYCODE_VOICE_ASSIST)) {
            dictating = true; true
        } else false
    }) {
        Row(Modifier.fillMaxSize().padding(start = SIDE_NAV, top = 32.dp)) {
            // Left: the query, a voice button and an on-screen keyboard (Netflix/Prime TV layout).
            Column(Modifier.width(330.dp).padding(start = Theme.gutter, end = 18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).height(48.dp).glass(RoundedCornerShape(14.dp), Color.White.copy(0.07f)).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Search, null, tint = Theme.textSecondary, modifier = Modifier.size(19.dp))
                        Row(Modifier.weight(1f).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(query.ifEmpty { "Search" }, color = if (query.isEmpty()) Theme.textTertiary else Color.White, fontSize = 17.sp,
                                fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                            if (query.isNotEmpty()) Box(Modifier.padding(start = 2.dp).size(width = 2.dp, height = 20.dp).background(Theme.accent))
                        }
                        if (searching) ThinSpinner(16.dp)
                    }
                    Spacer(Modifier.width(10.dp))
                    MicButton(Modifier) { dictating = true }
                }
                Spacer(Modifier.height(16.dp))
                SearchKeyboard(
                    firstKey,
                    onKey = { state.searchQuery = (state.searchQuery + it).take(60) },
                    onSpace = { if (state.searchQuery.isNotEmpty() && !state.searchQuery.endsWith(" ")) state.searchQuery += " " },
                    onDelete = { state.searchQuery = state.searchQuery.dropLast(1) },
                    onClear = { state.searchQuery = "" },
                )
            }
            // Right: results, updating as you type.
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                if (query.trim().length < 2) item {
                    Text("Movies, shows and anime", color = Theme.textTertiary, fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp, top = 8.dp))
                }
                if (providerFailed) item {
                    Text("Some search services are unavailable. Try again shortly.", color = Theme.textSecondary)
                }
                if (!searching && results.isEmpty() && query.trim().length >= 2 && state.searchedFor == query.trim()) item {
                    Text("No results for “${query.trim()}”.", color = Theme.textSecondary, modifier = Modifier.padding(start = 8.dp, top = 8.dp))
                }
                items(results, key = { it.title }, contentType = { "posters" }) { section ->
                    ShelfRow(section.title, section.items, key = { it.id }, state = state.rowList("search|${section.title}")) { _, m ->
                        PosterCard(m, onClick = { state.open(Screen.Detail(m)) }, onFocus = { state.focusArt(m.background ?: m.poster) })
                    }
                }
            }
        }
        if (dictating) DictationField(state.searchQuery, onDone = { text -> state.searchQuery = text; dictating = false })
    } }
}

private val keyRows = listOf("abcdef", "ghijkl", "mnopqr", "stuvwx", "yz1234", "567890")
private val keySize = 44.dp
private val keyGap = 6.dp

@Composable
private fun SearchKeyboard(first: FocusRequester, onKey: (String) -> Unit, onSpace: () -> Unit, onDelete: () -> Unit, onClear: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(keyGap)) {
        keyRows.forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(keyGap)) {
                row.forEachIndexed { c, ch ->
                    KeyCap(Modifier.size(keySize).then(if (r == 0 && c == 0) Modifier.focusRequester(first) else Modifier),
                        onClick = { onKey(ch.toString()) }) {
                        Text(ch.uppercase(), fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        // Bottom row spans the same width as the letters: space (3 keys), delete, clear (2 keys).
        Row(horizontalArrangement = Arrangement.spacedBy(keyGap)) {
            KeyCap(Modifier.size(width = keySize * 3 + keyGap * 2, height = keySize), onClick = onSpace) {
                Icon(Icons.Filled.SpaceBar, "Space", modifier = Modifier.size(22.dp))
            }
            KeyCap(Modifier.size(keySize), onClick = onDelete) {
                Icon(Icons.AutoMirrored.Filled.Backspace, "Delete", modifier = Modifier.size(19.dp))
            }
            KeyCap(Modifier.size(width = keySize * 2 + keyGap, height = keySize), onClick = onClear) {
                Text("Clear", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun KeyCap(modifier: Modifier, onClick: () -> Unit, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    androidx.tv.material3.Surface(
        onClick = onClick,
        modifier = modifier,
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(shape),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        border = androidx.tv.material3.ClickableSurfaceDefaults.border(
            border = androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(0.06f)), shape = shape),
        ),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.06f), contentColor = Color.White.copy(0.9f),
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
            pressedContainerColor = Color.White.copy(0.8f), pressedContentColor = Color.Black,
        ),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
    }
}

/** Voice search, beside the query: one press up from the keyboard. */
@Composable
private fun MicButton(modifier: Modifier, onClick: () -> Unit) {
    androidx.tv.material3.Surface(
        onClick = onClick,
        modifier = modifier.size(48.dp),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.CircleShape),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = Theme.accent.copy(alpha = 0.18f), contentColor = Theme.accent,
            focusedContainerColor = Theme.accent, focusedContentColor = Color.Black,
        ),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Mic, "Voice search", modifier = Modifier.size(22.dp))
        }
    }
}

/**
 * The Fire TV system keyboard, opened straight away: its dictation (hold the remote's microphone
 * button) is the voice input sideloaded apps can use; Fire OS has no speech recognizer for apps.
 */
@Composable
private fun DictationField(initial: String, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() }; delay(150); keyboard?.show() }
    androidx.activity.compose.BackHandler { onDone(text) }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.padding(top = 60.dp).width(560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Hold the microphone button on your remote and say what to search for", color = Color.White, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 12.dp))
            androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(primary = Theme.accent)) {
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 18.sp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onDone(text) }, onDone = { keyboard?.hide(); onDone(text) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
        }
    }
}

// MARK: Library

@Composable
fun LibraryScreen(state: AppState) {
    val favorites = state.watch.favorites
    val first = remember { FocusRequester() }
    WithSideNav(state, onRight = { runCatching { first.requestFocus() } }) {
        Column(Modifier.fillMaxSize().padding(start = SIDE_NAV)) {
            ScreenTitle("Library")
            if (favorites.isEmpty()) {
                Centered("Titles you add with + on their page show up here.")
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(Theme.posterWidth + 14.dp),
                    contentPadding = PaddingValues(start = Theme.gutter, end = Theme.gutter, top = 6.dp, bottom = 40.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(favorites, key = { _, it -> it.id }) { i, t ->
                        val m = t.toMeta()
                        PosterCard(m, onClick = { state.open(Screen.Detail(m)) }, onFocus = { state.focusArt(m.background ?: m.poster) },
                            modifier = if (i == 0) Modifier.focusRequester(first) else Modifier)
                    }
                }
            }
        }
    }
}

// MARK: Streams (Mac: StreamPicker sheet)

/** Every stream for a title or episode, in the order Play would try them. */
@Composable
fun StreamsScreen(state: AppState, meta: Meta, video: Video?) {
    var streams by remember { mutableStateOf<List<StreamItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(meta.id, video?.id) {
        try {
            val found = state.preparedStreams(meta, video).await()
            streams = state.order(found.streams, found.matcher, meta, video, null)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            error = e.message ?: "Couldn't get streams"
        }
    }
    Box(Modifier.fillMaxSize().padding(horizontal = 120.dp, vertical = 36.dp)) {
        Column(Modifier.fillMaxSize().glass(RoundedCornerShape(22.dp), Color.Black.copy(alpha = 0.45f)).padding(22.dp)) {
            Text("Choose a Stream", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(listOfNotNull(meta.name, video?.label, video?.title?.ifEmpty { null }).joinToString(" · "),
                color = Theme.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp, bottom = 12.dp))
            val list = streams
            when {
                error != null -> Centered(error!!)
                list == null -> Centered("Finding streams…")
                list.isEmpty() -> Centered("No playable streams")
                else -> {
                    val selected = remember { FocusRequester() }
                    val first = remember(list) {
                        val last = state.watch.streamChoice(meta.id)
                        list.indexOfFirst { last?.matches(it) == true }.coerceAtLeast(0)
                    }
                    val scroll = androidx.compose.foundation.lazy.rememberLazyListState(first)
                    var chosen by remember(list) { mutableStateOf(first) }
                    val waiting = state.playStatus != null
                    LaunchedEffect(waiting, list) {
                        if (!waiting) {
                            if (scroll.layoutInfo.visibleItemsInfo.none { it.index == chosen }) scroll.scrollToItem(chosen)
                            selected.focusWhenReady()
                        }
                    }
                    LazyColumn(state = scroll, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(list.size) { i ->
                            val s = list[i]
                            StreamListRow(s, state.streamFailure(s),
                                modifier = if (i == chosen) Modifier.focusRequester(selected) else Modifier,
                                onClick = { chosen = i; state.requestPlay(meta, video, s, list) })
                        }
                    }
                }
            }
        }
    }
}

// MARK: Settings (Mac: SettingsView — a title and glass cards)

@Composable
fun SettingsScreen(state: AppState) {
    val s = state.settings
    var url by remember { mutableStateOf(s.manifestUrl) }
    fun onOff(b: Boolean) = if (b) "On" else "Off"
    val catalogs = remember(state.manifest) { state.browsableCatalogs }
    val firstSetting = remember { FocusRequester() }
    val page = remember { FocusRequester() }
    // Back from picking languages, that setting has focus rather than the first one.
    val back = remember { state.languagePicked.also { state.languagePicked = null } }
    val languages = remember { FocusRequester() }
    LaunchedEffect(Unit) { (if (back == null) firstSetting else languages).focusWhenReady() }
    fun names(list: String, none: String) = Languages.chosen(list).joinToString(", ", transform = ::languageLabel).ifEmpty { none } + "  ›"

    WithSideNav(state, onRight = { runCatching { page.requestFocus() } }) {
        LazyColumn(
            state = androidx.compose.foundation.lazy.rememberLazyListState(when (back) { true -> 2; false -> 3; null -> 0 }),
            modifier =
            // Back from the sidebar, the setting you were on gets focus again. No fallback to the first
            // setting: scrolled away it isn't there, and asking for it crashes.
            Modifier.fillMaxSize().focusRequester(page).focusRestorer(),
            contentPadding = PaddingValues(start = 150.dp, end = 150.dp, top = 36.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item { Text("Settings", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold) }
            item {
                GlassCard("Addon") {
                    Text("Paste your AIOStreams manifest URL. Any Stremio addon works.", color = Theme.textSecondary, fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TvTextField(url, { url = it }, "https://…/manifest.json", Modifier.weight(1f).focusRequester(firstSetting), KeyboardType.Uri, onDone = { state.connect(url) })
                        Spacer(Modifier.width(10.dp))
                        Pill("Connect", { state.connect(url) })
                    }
                    state.manifestError?.let { Text(it, color = errorColor, fontSize = 12.sp) }
                    state.manifest?.let { Text("${it.name} ${it.version ?: ""}".trim(), color = Theme.textTertiary, fontSize = 12.sp) }
                    ListRow("Reload Home", "Fetch every catalog again", onClick = { state.loadRows() })
                }
            }
            item {
                GlassCard("Audio") {
                    ListRow("Prefer the original language", "Japanese for anime, Korean for K-dramas… (Wikidata)", onOff(s.preferOriginalAudio),
                        { s.preferOriginalAudio = !s.preferOriginalAudio })
                    ListRow(if (s.preferOriginalAudio) "Otherwise prefer" else "Preferred languages", "Tried in order",
                        names(s.preferredAudioLanguages, "The file's default"), { state.open(Screen.LanguagePick(audio = true)) },
                        if (back == true) Modifier.focusRequester(languages) else Modifier)
                }
            }
            item {
                GlassCard("Subtitles") {
                    ListRow("Language", null, names(s.subtitleLanguage, "None"), { state.open(Screen.LanguagePick(audio = false)) },
                        if (back == false) Modifier.focusRequester(languages) else Modifier)
                    ListRow("Encore Sans", "The Mac app's subtitle font", onOff(s.encoreSans), { s.encoreSans = !s.encoreSans })
                    Text(if (s.encoreSans) "Styled (ASS) subtitles keep their own fonts, and use it when one is missing."
                        else "Styled (ASS) subtitles keep their own fonts.", color = Theme.textTertiary, fontSize = 12.sp)
                }
            }
            item {
                GlassCard("Playback") {
                    ListRow("Play the next episode automatically", null, onOff(s.autoplayNext), { s.autoplayNext = !s.autoplayNext })
                    ListRow("Skip intros automatically", "Otherwise a Skip button appears; press OK", onOff(s.autoSkipIntro),
                        { s.autoSkipIntro = !s.autoSkipIntro })
                    ListRow("Avoid Dolby Vision-only releases", "Turn on if your TV can't show Dolby Vision (green/purple tint)",
                        onOff(s.avoidDolbyVisionOnly), { s.avoidDolbyVisionOnly = !s.avoidDolbyVisionOnly })
                }
            }
            item {
                GlassCard("Appearance") {
                    ListRow("Background follows the focused title", "Off: it changes only with the carousel and title pages (smoother on older sticks)",
                        onOff(s.ambientFollowsFocus), { s.ambientFollowsFocus = !s.ambientFollowsFocus })
                }
            }
            item { GlassCard("Sync") { SimklSettings(state); JellyfinSettings(state) } }
            if (catalogs.isNotEmpty()) item {
                GlassCard("Home") {
                    val hidden = s.hiddenRows.count { k -> catalogs.any { it.key == k } }
                    ListRow("Home Rows", "Show, hide and reorder your addon's ${catalogs.size} catalogs" +
                        (if (hidden > 0) " · $hidden hidden" else ""), "›", { state.open(Screen.HomeRows) })
                }
            }
            item {
                GlassCard("Profile") {
                    ListRow("Switch Profile", state.profile?.let { "Signed in as ${it.name}" }, onClick = { state.signOut() })
                    var confirmClear by remember { mutableStateOf(false) }
                    val inProgress = state.watch.continueRow.size
                    ListRow(if (confirmClear) "Press again to clear $inProgress title${if (inProgress == 1) "" else "s"}" else "Clear Continue Watching",
                        if (inProgress == 0) "Nothing in progress" else "Empties the row; episodes you finished stay marked watched",
                        onClick = { if (confirmClear || inProgress == 0) { state.clearContinueWatching(); confirmClear = false } else confirmClear = true })
                    ListRow("Disconnect Addon", "Back to the welcome screen (this profile only)", onClick = { state.disconnect() })
                }
            }
            item { Text("Encore for Fire TV ${BuildConfig.VERSION_NAME}", color = Theme.textTertiary, fontSize = 12.sp) }
        }
    }
}

@Composable
private fun SimklSettings(state: AppState) {
    val s = state.settings
    val simkl = state.simkl
    ListRow("Simkl", "Scrobble what you watch; sync watched episodes and resume points", if (s.simklSync) "On" else "Off",
        { s.simklSync = !s.simklSync; simkl.refreshStatus() })
    if (s.simklSync) when (val st = simkl.status) {
        is SimklSync.Status.SignedIn -> ListRow("Signed in to Simkl", "Select to sign out", onClick = { simkl.signOut() })
        is SimklSync.Status.WaitingForCode -> Column(Modifier.padding(start = 4.dp)) {
            Text("On your phone or computer, go to simkl.com/pin and enter:", color = Theme.textSecondary, fontSize = 13.sp)
            Text(st.code, color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp))
            Text("Encore signs in by itself once you approve it.", color = Theme.textTertiary, fontSize = 12.sp)
            ListRow("Cancel Sign-In", onClick = { simkl.signOut() }, modifier = Modifier.padding(top = 8.dp))
        }
        is SimklSync.Status.Failed -> {
            Text(st.message, color = errorColor, fontSize = 12.sp)
            ListRow("Sign In with Simkl", onClick = { simkl.signIn() })
        }
        else -> ListRow("Sign In with Simkl", "Shows a code to enter at simkl.com/pin", onClick = { simkl.signIn() })
    }
}

@Composable
private fun JellyfinSettings(state: AppState) {
    val s = state.settings
    val jf = state.jellyfin
    val scope = rememberCoroutineScope()
    var profile by remember { mutableStateOf(s.jellyfinProfile) }
    var password by remember { mutableStateOf("") }
    ListRow("AIOStreams Profile", "Share progress with apps on AIOStreams' Jellyfin server (Odin…)", if (s.jellyfinSync) "On" else "Off",
        { s.jellyfinSync = !s.jellyfinSync; jf.refreshStatus() })
    if (!s.jellyfinSync) return
    if (jf.server == null) {
        Text("This needs an AIOStreams manifest URL (…/stremio/<id>/<secret>/manifest.json).", color = Theme.textTertiary, fontSize = 12.sp)
        return
    }
    // Signing in or out replaces the button you pressed, so the highlight moves to what took its place.
    val button = remember { FocusRequester() }
    val signedIn = jf.status is JellyfinSync.Status.SignedIn
    var was by remember { mutableStateOf(signedIn) }
    LaunchedEffect(signedIn) { if (was != signedIn) { was = signedIn; button.focusWhenReady() } }
    when (val st = jf.status) {
        is JellyfinSync.Status.SignedIn -> ListRow("Signed in as ${st.name}", "Select to sign out", onClick = { jf.signOut() },
            modifier = Modifier.focusRequester(button))
        else -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TvTextField(profile, { profile = it }, "Profile name", Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                TvTextField(password, { password = it },
                    if (jf.hasSavedPassword) "Password (saved; leave empty)" else "Password (password/PIN with a PIN)",
                    Modifier.weight(1.3f), password = true)
                Spacer(Modifier.width(10.dp))
                Pill(if (st is JellyfinSync.Status.SigningIn) "Signing In…" else "Sign In", {
                    s.jellyfinProfile = profile.trim()
                    scope.launch { jf.signIn(password); password = ""; if (jf.status is JellyfinSync.Status.SignedIn) state.pullSyncSoon() }
                }, Modifier.focusRequester(button))
            }
            if (st is JellyfinSync.Status.Failed) Text(st.message, color = errorColor, fontSize = 12.sp)
        }
    }
}


// MARK: Preferred languages

private fun languageLabel(code: String) = app.encore.tv.player.languageName(Languages.main(code) ?: code)

@Composable
fun LanguagePickScreen(state: AppState, audio: Boolean) {
    val s = state.settings
    val list = if (audio) s.preferredAudioLanguages else s.subtitleLanguage
    val chosen = Languages.chosen(list)
    // The order stays as it was on opening: a row that moved when pressed would take the highlight along.
    val codes = remember {
        val now = Languages.chosen(list)
        (if (audio) emptyList() else listOf("")) + now + Languages.common.filter { c -> now.none { Languages.same(it, c) } }
    }
    val first = remember { if (audio || chosen.isEmpty()) 0 else 1 }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { state.languagePicked = audio; focus.focusWhenReady() }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 150.dp, end = 150.dp, top = 40.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(Modifier.padding(bottom = 10.dp)) {
                Text(if (audio) "Audio Languages" else "Subtitle Language", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(if (audio) "OK adds or removes a language. They're tried in the order you add them." else "OK picks a language.",
                    color = Theme.textTertiary, fontSize = 12.sp)
            }
        }
        itemsIndexed(codes, key = { _, c -> c }) { i, c ->
            val at = if (c.isEmpty()) (if (chosen.isEmpty()) 0 else -1) else chosen.indexOfFirst { Languages.same(it, c) }
            ListRow(if (c.isEmpty()) "None" else languageLabel(c), if (c.isEmpty()) "Only subtitles the file turns on by itself" else null,
                when { at < 0 -> null; audio && chosen.size > 1 -> "${at + 1}"; else -> "✓" },
                { if (audio) s.preferredAudioLanguages = Languages.toggled(c, s.preferredAudioLanguages) else { s.subtitleLanguage = c; state.back() } },
                if (i == first) Modifier.focusRequester(focus) else Modifier)
        }
    }
}

// MARK: Home Rows (its own screen: an AIOStreams manifest can have 50+ catalogs)

@Composable
fun HomeRowsScreen(state: AppState) {
    val s = state.settings
    var catalogs by remember { mutableStateOf(state.browsableCatalogs) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    // Reload Home once, on the way out, rather than after every change.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { state.loadRows() } }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 150.dp, end = 150.dp, top = 40.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(Modifier.padding(bottom = 10.dp)) {
                Text("Home Rows", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text("OK shows or hides a row. ▲ / ▼ beside it move it up or down.", color = Theme.textTertiary, fontSize = 12.sp)
            }
        }
        itemsIndexed(catalogs, key = { _, c -> c.key }) { i, c ->
            val hidden = c.key in s.hiddenRows
            Row(verticalAlignment = Alignment.CenterVertically) {
                ListRow("${c.name} · ${c.displayType}", null, if (hidden) "Hidden" else "Shown",
                    { s.setRowHidden(c.key, !hidden) }, if (i == 0) Modifier.weight(1f).focusRequester(first) else Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Pill("▲", { s.moveRow(c.key, catalogs.map { it.key }, -1); catalogs = state.browsableCatalogs }, small = true)
                Spacer(Modifier.width(6.dp))
                Pill("▼", { s.moveRow(c.key, catalogs.map { it.key }, 1); catalogs = state.browsableCatalogs }, small = true)
            }
        }
    }
}
