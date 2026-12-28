package app.encore.tv.ui

import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.tv.material3.Border
import androidx.tv.material3.Icon
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.encore.tv.store.AppState
import app.encore.tv.store.Profile
import app.encore.tv.store.ProfileStore

private sealed class Mode {
    data object Pick : Mode()
    data class Unlock(val profile: Profile, val thenEdit: Boolean) : Mode()
    data class Edit(val profile: Profile?) : Mode() // null = new profile
}

private val errorColor = Color(0xFFFF8A80)

/** "Who's watching?" on launch: pick a profile (entering its PIN if it has one), add or manage profiles. */
@Composable
fun ProfileScreen(state: AppState, onExit: () -> Unit) {
    val store = state.profiles
    var mode by remember { mutableStateOf<Mode>(if (store.profiles.isEmpty()) Mode.Edit(null) else Mode.Pick) }
    var managing by remember { mutableStateOf(false) }

    BackHandler {
        when {
            mode !is Mode.Pick && store.profiles.isNotEmpty() -> mode = Mode.Pick
            managing -> managing = false
            else -> onExit()
        }
    }

    // The screen takes its colour from whoever is highlighted: their picture, blurred, or their colour.
    var lit by remember { mutableStateOf(store.profiles.firstOrNull { it.id == store.lastUsed } ?: store.profiles.firstOrNull()) }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ProfileBackdrop(lit)
        when (val m = mode) {
            Mode.Pick -> Picker(
                store, managing,
                onPick = { p ->
                    mode = when {
                        managing && p.hasPassword -> Mode.Unlock(p, thenEdit = true)
                        managing -> Mode.Edit(p)
                        p.hasPassword -> Mode.Unlock(p, thenEdit = false)
                        else -> { state.selectProfile(p); Mode.Pick }
                    }
                },
                onFocus = { lit = it },
                onAdd = { mode = Mode.Edit(null) },
                onToggleManage = { managing = !managing },
            )
            is Mode.Unlock -> Unlock(store, m.profile, onCancel = { mode = Mode.Pick }) {
                if (m.thenEdit) mode = Mode.Edit(m.profile) else state.selectProfile(m.profile)
            }
            is Mode.Edit -> Editor(state, m.profile, canCancel = store.profiles.isNotEmpty(), onDone = { managing = false; mode = Mode.Pick })
        }
    }
}

private fun profileColor(p: Profile) = Color(ProfileStore.AVATAR_COLORS[p.color % ProfileStore.AVATAR_COLORS.size])

@Composable
private fun ProfileBackdrop(profile: Profile?) {
    if (profile == null) return
    if (profile.avatar != null) {
        AmbientBackground { profile.avatar }
        // Pictures are often pale; the shade keeps the words and the ring standing out.
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Theme.base.copy(0.35f), Theme.base.copy(0.85f)))))
    } else {
        val color by androidx.compose.animation.animateColorAsState(profileColor(profile), androidx.compose.animation.core.tween(450), label = "backdrop")
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(color.copy(0.30f).compositeOver(Theme.base), Theme.base))))
    }
}

@Composable
private fun Picker(store: ProfileStore, managing: Boolean, onPick: (Profile) -> Unit, onFocus: (Profile) -> Unit, onAdd: () -> Unit, onToggleManage: () -> Unit) {
    val first = remember { FocusRequester() }
    val profiles = store.profiles
    val startIndex = profiles.indexOfFirst { it.id == store.lastUsed }.coerceAtLeast(0)
    var shown by remember { mutableStateOf(false) }
    var landed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        shown = true
        // The row lays its pictures out a frame or two after the screen appears; until then there's nothing to highlight.
        repeat(20) { if (!landed) { androidx.compose.runtime.withFrameNanos { }; runCatching { first.requestFocus() } } }
    }
    val enter by androidx.compose.animation.core.animateFloatAsState(if (shown) 1f else 0f, androidx.compose.animation.core.tween(450), label = "enter")
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = enter; translationY = (1f - enter) * 14.dp.toPx() }) {
        Row(Modifier.align(Alignment.TopCenter).padding(top = 34.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(app.encore.tv.R.drawable.encore_icon), null, Modifier.size(30.dp))
            Text("Encore", color = Color.White.copy(0.85f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 9.dp))
        }
        Column(Modifier.align(Alignment.Center).padding(top = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (managing) "Manage Profiles" else "Who's watching?", color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Bold)
            // Kept in place when not managing, so the pictures don't shift.
            Text(if (managing) "Choose a profile to rename it, change its PIN or delete it." else " ", color = Theme.textSecondary,
                fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            // The row clips at its edges: the padding leaves room for the highlighted picture's ring.
            LazyRow(Modifier.padding(top = 10.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 40.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                items(profiles.size) { i ->
                    val p = profiles[i]
                    Avatar(
                        name = p.name, color = profileColor(p), image = p.avatar, edit = managing,
                        onClick = { onPick(p) }, onFocus = { landed = true; onFocus(p) },
                        modifier = if (i == startIndex) Modifier.focusRequester(first) else Modifier,
                    )
                }
                if (!managing && profiles.size < 8) item {
                    Avatar("Add Profile", Color.White.copy(alpha = 0.10f), add = true, onClick = onAdd,
                        modifier = if (profiles.isEmpty()) Modifier.focusRequester(first) else Modifier)
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp)) { PillButton(if (managing) "Done" else "Manage Profiles", onToggleManage) }
    }
}

/** A round picture with its name. Highlighted, it grows, a ring appears around it and its name brightens; the others sit back. */
@Composable
private fun Avatar(name: String, color: Color, onClick: () -> Unit, modifier: Modifier = Modifier, initial: String? = null, image: String? = null,
                   edit: Boolean = false, add: Boolean = false, onFocus: () -> Unit = {}) {
    var focused by remember { mutableStateOf(false) }
    val lift by androidx.compose.animation.core.animateFloatAsState(if (focused) 1f else 0f, androidx.compose.animation.core.tween(180), label = "lift")
    Column(Modifier.width(150.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.padding(8.dp).size(124.dp)
                .graphicsLayer { val k = 1f + 0.08f * lift; scaleX = k; scaleY = k }
                .drawBehind {
                    if (lift > 0f) drawCircle(Color.White.copy(lift), size.minDimension / 2 + 5.dp.toPx(),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
                },
        ) {
            Surface(
                onClick = onClick,
                modifier = modifier.fillMaxSize().onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() },
                shape = ClickableSurfaceDefaults.shape(CircleShape),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
                colors = ClickableSurfaceDefaults.colors(containerColor = color, focusedContainerColor = color,
                    contentColor = Color.White, focusedContentColor = Color.White),
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (add) Icon(Icons.Filled.Add, null, Modifier.size(44.dp))
                    else Text(initial ?: name.take(1).uppercase(), color = Color.White, fontSize = 50.sp, fontWeight = FontWeight.SemiBold)
                    if (image != null) RemoteImage(image, Modifier.fillMaxSize(), widthPx = 290, alignment = Alignment.TopCenter)
                    if (!add) Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black.copy(if (edit) 0.5f else 0.22f * (1f - lift))) })
                    if (edit) Icon(Icons.Filled.Edit, null, Modifier.size(34.dp))
                }
            }
        }
        if (name.isNotEmpty()) Text(name, Modifier.padding(top = 10.dp), color = Color.White.copy(0.62f + 0.38f * lift), fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold, maxLines = if (focused) 2 else 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** Wrong PINs per profile this session, for the lockout (a 4-digit PIN is easy to guess otherwise). */
private val wrongTries = HashMap<String, Pair<Int, Long>>()

@Composable
private fun Unlock(store: ProfileStore, profile: Profile, onCancel: () -> Unit, onUnlocked: () -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val lockedUntil = wrongTries[profile.id]?.second ?: 0L
    LaunchedEffect(lockedUntil) {
        while (System.currentTimeMillis() < lockedUntil) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(500) }
        now = System.currentTimeMillis()
    }
    val locked = now < lockedUntil
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var verifying by remember { mutableStateOf(false) }
    PinPad(
        title = "Enter the PIN for ${profile.name}",
        error = if (locked) "Too many wrong PINs. Try again in ${(lockedUntil - now) / 1000 + 1} s." else error,
        enabled = !locked && !verifying,
        onCancel = onCancel,
    ) { pin ->
        if (verifying) return@PinPad
        verifying = true
        scope.launch {
            val valid = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { store.verify(profile, pin) }
            verifying = false
            if (valid) {
                wrongTries.remove(profile.id)
                onUnlocked()
            } else {
                val tries = (wrongTries[profile.id]?.first ?: 0) + 1
                wrongTries[profile.id] = if (tries >= 5) 0 to System.currentTimeMillis() + 30_000 else tries to 0L
                error = "That's not the right PIN."
            }
        }
    }
}

private sealed class PinStage {
    data object Choose : PinStage()
    data class Confirm(val first: String) : PinStage()
}

@Composable
private fun Editor(state: AppState, profile: Profile?, canCancel: Boolean, onDone: () -> Unit) {
    val store = state.profiles
    var name by remember { mutableStateOf(profile?.name ?: "") }
    var shareAddon by remember { mutableStateOf(false) }
    /** The PIN to save: null = unchanged, "" = remove it. */
    var newPin by remember { mutableStateOf<String?>(null) }
    var stage by remember { mutableStateOf<PinStage?>(null) }
    var pinError by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var avatar by remember { mutableStateOf(profile?.avatar) }
    var picking by remember { mutableStateOf(false) }
    val hasPin = if (newPin != null) newPin!!.isNotEmpty() else profile?.hasPassword == true

    when (val st = stage) {
        PinStage.Choose -> {
            PinPad("Choose a 4-digit PIN", error = pinError, onCancel = { stage = null; pinError = null }) { pinError = null; stage = PinStage.Confirm(it) }
            return
        }
        is PinStage.Confirm -> {
            PinPad("Enter the same PIN again", onCancel = { stage = null }) {
                if (it == st.first) { newPin = it; stage = null } else { pinError = "Those didn't match. Choose a PIN again."; stage = PinStage.Choose }
            }
            return
        }
        null -> Unit
    }
    if (picking) {
        AvatarPicker(state, current = avatar, onCancel = { picking = false }) { avatar = it; picking = false }
        return
    }

    val focus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    // Type a name first; once there is one (e.g. back from the PIN pad), land on Save rather than reopening the keyboard.
    LaunchedEffect(Unit) { runCatching { if (name.isBlank()) focus.requestFocus() else saveFocus.requestFocus() } }

    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    BackHandler(enabled = saving) {}
    fun save() {
        if (saving) return
        if (name.isBlank()) { error = "Give the profile a name."; return }
        saving = true
        val title = name
        val pin = newPin
        val picture = avatar
        val inherit = shareAddon
        scope.launch {
            try {
                val created = kotlinx.coroutines.withContext(app.encore.tv.store.WatchStore.storage) {
                    if (profile == null) {
                        state.createProfile(title, pin?.ifEmpty { null }, inherit).also {
                            if (picture != null) store.setAvatar(it.id, picture)
                        }
                    } else {
                        store.rename(profile.id, title)
                        store.setAvatar(profile.id, picture)
                        pin?.let { store.setPassword(profile.id, it.ifEmpty { null }) }
                        null
                    }
                }
                if (created != null && store.profiles.size == 1) state.selectProfile(created)
                onDone()
            } catch (_: java.io.IOException) {
                error = "Couldn't save this profile. Check free space and try again."
            } finally {
                saving = false
            }
        }
    }

    Column(Modifier.width(620.dp).onPreviewKeyEvent { saving }) {
        Text(
            when { profile != null -> "Edit ${profile.name}"; store.profiles.isEmpty() -> "Create your profile"; else -> "Add a profile" },
            color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.SemiBold,
        )
        Text("Each profile has its own addon, watch progress, My List and settings.", color = Theme.textSecondary,
            fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp, bottom = 20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val color = Color(ProfileStore.AVATAR_COLORS[(profile?.color ?: store.profiles.size) % ProfileStore.AVATAR_COLORS.size])
            Avatar("", color, onClick = { picking = true }, initial = name.take(1).uppercase().ifEmpty { "?" }, image = avatar,
                modifier = Modifier)
            Column(Modifier.padding(start = 12.dp)) {
                TvTextField(name, { name = it; error = null }, "Name", Modifier.width(420.dp).focusRequester(focus), onDone = { save() })
                Text("Select the picture to choose one from movies, shows and anime.", color = Theme.textTertiary, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp))
            }
        }
        Text(
            when {
                newPin == "" -> "PIN will be removed when you save."
                newPin != null -> "PIN set. Press Save to keep it."
                hasPin -> "This profile has a PIN."
                else -> "No PIN: anyone can open this profile."
            },
            color = Theme.textSecondary, fontSize = 14.sp, modifier = Modifier.padding(top = 14.dp),
        )
        error?.let { Text(it, color = errorColor, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp)) }
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (profile == null && state.canShareAddon) PillButton(
                if (shareAddon) "Share last addon ✓" else "Share last addon", { shareAddon = !shareAddon })
            PillButton(if (saving) "Saving…" else "Save", { save() }, Modifier.focusRequester(saveFocus), primary = true)
            PillButton(if (hasPin) "Change PIN" else "Set PIN", { stage = PinStage.Choose })
            if (hasPin) PillButton("Remove PIN", { newPin = "" })
            if (profile != null) PillButton(if (confirmDelete) "Press again to delete" else "Delete", {
                if (confirmDelete) { store.delete(profile.id); onDone() } else confirmDelete = true
            })
            if (canCancel) PillButton("Cancel", onDone)
        }
        if (confirmDelete) Text("Deleting removes this profile's watch history, My List and settings from this Fire TV.",
            color = Theme.textTertiary, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
    }
}

/**
 * A 4-digit PIN pad for the remote: D-pad over the digits, OK to press one; a remote's number
 * keys also work. Back deletes a digit (or cancels when empty). Calls [onComplete] at 4 digits.
 */
@Composable
fun PinPad(title: String, error: String? = null, enabled: Boolean = true, onCancel: () -> Unit, onComplete: (String) -> Unit) {
    var digits by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    LaunchedEffect(title) { digits = ""; runCatching { first.requestFocus() } }
    fun press(d: String) {
        if (!enabled || digits.length >= 4) return
        digits += d
        if (digits.length == 4) { val pin = digits; digits = ""; onComplete(pin) }
    }
    BackHandler { if (digits.isNotEmpty()) digits = digits.dropLast(1) else onCancel() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.onPreviewKeyEvent { e ->
            val code = e.nativeKeyEvent.keyCode
            if (e.type == KeyEventType.KeyDown && code in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9) {
                press((code - android.view.KeyEvent.KEYCODE_0).toString()); true
            } else false
        },
    ) {
        Text(title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.padding(vertical = 22.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(4) { i ->
                Box(Modifier.size(20.dp).background(if (i < digits.length) Color.White else Color.White.copy(alpha = 0.18f), CircleShape))
            }
        }
        val keys = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("⌫", "0", "Cancel"))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            keys.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { k ->
                        PadKey(k, Modifier.then(if (k == "1") Modifier.focusRequester(first) else Modifier)) {
                            when (k) {
                                "⌫" -> digits = digits.dropLast(1)
                                "Cancel" -> onCancel()
                                else -> press(k)
                            }
                        }
                    }
                }
            }
        }
        Text(error ?: " ", color = errorColor, fontSize = 14.sp, modifier = Modifier.padding(top = 16.dp))
    }
}

@Composable
private fun PadKey(label: String, modifier: Modifier, onClick: () -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
    Surface(
        onClick = onClick,
        modifier = modifier.size(width = 96.dp, height = 64.dp),
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.10f), contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(label, fontSize = if (label.length > 1) 16.sp else 26.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** Pictures from popular anime, TV shows and movies (AvatarCatalog), in a row each, Netflix style. */
@Composable
private fun AvatarPicker(state: AppState, current: String?, onCancel: () -> Unit, onPick: (String?) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var groups by remember { mutableStateOf<List<app.encore.tv.store.AvatarGroup>?>(null) }
    var focusedLabel by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { groups = app.encore.tv.store.AvatarCatalog.load(ctx) }
    LaunchedEffect(groups) { if (groups != null) { kotlinx.coroutines.delay(50); runCatching { first.requestFocus() } } }
    BackHandler(onBack = onCancel)
    Column(Modifier.fillMaxSize().padding(top = 40.dp)) {
        Row(Modifier.padding(horizontal = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Choose a profile picture", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                Text(focusedLabel.ifEmpty { " " }, color = Theme.textSecondary, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
            }
            PillButton("No picture", { onPick(null) })
        }
        val g = groups
        when {
            g == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ThinSpinner(28.dp) }
            g.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Couldn't load pictures. Check the connection and try again.", color = Theme.textSecondary)
            }
            else -> androidx.compose.foundation.lazy.LazyColumn(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 18.dp, bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                g.forEachIndexed { gi, group ->
                    item(group.title) {
                        Column {
                            Text(group.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 56.dp, bottom = 10.dp))
                            LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 56.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                items(group.picks.size) { i ->
                                    val pick = group.picks[i]
                                    val selected = pick.url == current
                                    Surface(
                                        onClick = { onPick(pick.url) },
                                        modifier = Modifier.size(96.dp)
                                            .then(if (gi == 0 && i == 0) Modifier.focusRequester(first) else Modifier)
                                            .onFocusChanged { if (it.isFocused) focusedLabel = if (pick.name == pick.from || pick.name.isEmpty()) pick.from else "${pick.name} · ${pick.from}" },
                                        shape = ClickableSurfaceDefaults.shape(CircleShape),
                                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
                                        colors = ClickableSurfaceDefaults.colors(containerColor = Color.White.copy(0.08f), focusedContainerColor = Color.White.copy(0.08f)),
                                        border = ClickableSurfaceDefaults.border(
                                            border = if (selected) Border(BorderStroke(3.dp, Theme.accent), shape = CircleShape) else Border.None,
                                            focusedBorder = Border(BorderStroke(4.dp, Color.White), shape = CircleShape),
                                        ),
                                    ) {
                                        RemoteImage(pick.url, Modifier.fillMaxSize(), widthPx = 220, alignment = Alignment.TopCenter)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
