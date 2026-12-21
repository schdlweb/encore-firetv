package app.encore.tv.store

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

@androidx.compose.runtime.Stable
/** One profile's settings, kept in SharedPreferences and observable from Compose. */
class Settings(context: Context, profileId: String) {
    private val prefs = context.getSharedPreferences("settings-$profileId", Context.MODE_PRIVATE)

    var manifestUrl by pref("manifestUrl", "")
    /** Catalog keys ("type|id") hidden from Home. Stored as a newline-joined list. */
    var hiddenRowsRaw by pref("hiddenRows", "")
    /** Catalog keys in the order Home shows them; ones not listed follow in manifest order. */
    var rowOrderRaw by pref("rowOrder", "")
    /** Comma-separated audio languages to prefer, e.g. "eng" or "jpn,eng". Empty = file default. */
    var preferredAudioLanguages by pref("audioLangs", "")
    /** Play titles in their original language (Wikidata; Japanese for anime) when the file has it. */
    var preferOriginalAudio by pref("originalAudio", true)
    /** Subtitle language, e.g. "eng". Empty = only forced/default subtitles. */
    var subtitleLanguage by pref("subtitleLang", "eng")
    /** Plain subtitles in Encore Sans, and styled ones where their own font is missing. */
    var encoreSans by pref("encoreSans", true)
    /** Rank Dolby Vision-only (profile 5) releases last: for TVs that can't show Dolby Vision. */
    var avoidDolbyVisionOnly by pref("avoidDV", false)
    var autoplayNext by pref("autoplayNext", true)
    /** The blurred background changes to the focused title (Stremio/Nuvio TV) instead of only the hero/page. */
    var ambientFollowsFocus by pref("ambientFollowsFocus", false)
    var autoSkipIntro by pref("autoSkipIntro", false)
    var simklSync by pref("simklSync", false)
    var jellyfinSync by pref("jellyfinSync", false)
    /** The AIOStreams profile to sign in to its Jellyfin server as. */
    var jellyfinProfile by pref("jellyfinProfile", "")
    var jellyfinUserId by pref("jellyfinUserId", "")
    var jellyfinDeviceId by pref("jellyfinDeviceId", "")
    var simklLastPull by pref("simklLastPull", "")

    val hiddenRows: Set<String> get() = hiddenRowsRaw.split("\n").filter { it.isNotEmpty() }.toSet()
    val rowOrder: List<String> get() = rowOrderRaw.split("\n").filter { it.isNotEmpty() }

    fun setRowHidden(key: String, hidden: Boolean) {
        hiddenRowsRaw = (if (hidden) hiddenRows + key else hiddenRows - key).joinToString("\n")
    }

    fun moveRow(key: String, allKeys: List<String>, by: Int) {
        val order = (rowOrder.filter { it in allKeys } + allKeys.filter { it !in rowOrder }).toMutableList()
        val i = order.indexOf(key)
        val j = (i + by).coerceIn(0, order.lastIndex)
        if (i < 0 || i == j) return
        order.add(j, order.removeAt(i))
        rowOrderRaw = order.joinToString("\n")
    }

    private fun pref(key: String, default: String) = object {
        var state by mutableStateOf(prefs.getString(key, default) ?: default)
        operator fun getValue(thisRef: Any?, p: Any?): String = state
        operator fun setValue(thisRef: Any?, p: Any?, v: String) { state = v; prefs.edit { putString(key, v) } }
    }

    private fun pref(key: String, default: Boolean) = object {
        var state by mutableStateOf(prefs.getBoolean(key, default))
        operator fun getValue(thisRef: Any?, p: Any?): Boolean = state
        operator fun setValue(thisRef: Any?, p: Any?, v: Boolean) { state = v; prefs.edit { putBoolean(key, v) } }
    }
}
