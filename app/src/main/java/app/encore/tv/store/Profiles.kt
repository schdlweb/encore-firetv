package app.encore.tv.store

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * One person's Encore: their own addon URL, settings, watch progress and My List.
 * A 4-digit PIN is optional; only a salted hash of it is kept.
 */
@Serializable
data class Profile(
    val id: String,
    val name: String,
    val color: Int,
    val salt: String? = null,
    val passwordHash: String? = null,
    /** A picture URL (see AvatarCatalog); null = the colored initial. */
    val avatar: String? = null,
) {
    val hasPassword get() = passwordHash != null
}

@Serializable
private data class ProfilesDisk(val profiles: List<Profile> = emptyList(), val lastUsed: String? = null)

/** The profile list, saved as profiles.json. Each profile's data lives in files named after its id. */
class ProfileStore(private val context: Context) {
    private val file = File(context.filesDir, "profiles.json")
    private val json = Json { ignoreUnknownKeys = true }
    private var disk by mutableStateOf(load())

    val profiles: List<Profile> get() = disk.profiles
    val lastUsed: String? get() = disk.lastUsed

    private fun load(): ProfilesDisk = runCatching { json.decodeFromString<ProfilesDisk>(file.readText()) }.getOrElse { ProfilesDisk() }

    private fun save(d: ProfilesDisk) {
        val tmp = File(file.parentFile, "profiles.json.tmp")
        tmp.writeText(json.encodeToString(ProfilesDisk.serializer(), d))
        if (!tmp.renameTo(file)) throw java.io.IOException("Could not commit profiles")
        disk = d
    }

    fun create(name: String, password: String?): Profile {
        val color = disk.profiles.size % AVATAR_COLORS.size
        var p = Profile(UUID.randomUUID().toString().take(8), name.trim().ifEmpty { "Profile ${disk.profiles.size + 1}" }, color)
        if (!password.isNullOrEmpty()) p = withPassword(p, password)
        save(disk.copy(profiles = disk.profiles + p))
        return p
    }

    fun setAvatar(id: String, url: String?) = edit(id) { it.copy(avatar = url) }

    fun rename(id: String, name: String) = edit(id) { it.copy(name = name.trim().ifEmpty { it.name }) }

    /** Sets, changes or (with null/empty) removes a profile's password. */
    fun setPassword(id: String, password: String?) = edit(id) {
        if (password.isNullOrEmpty()) it.copy(salt = null, passwordHash = null) else withPassword(it, password)
    }

    fun delete(id: String) {
        save(disk.copy(profiles = disk.profiles.filter { it.id != id }, lastUsed = disk.lastUsed.takeIf { it != id }))
        val library = File(context.filesDir, "library-$id.json")
        WatchStore.storage.executor.execute { android.util.AtomicFile(library).delete() }
        context.deleteSharedPreferences("settings-$id")
    }

    fun markUsed(id: String) { if (disk.lastUsed != id) save(disk.copy(lastUsed = id)) }

    fun verify(p: Profile, password: String): Boolean {
        val salt = p.salt ?: return !p.hasPassword
        return MessageDigest.isEqual(hash(password, salt).toByteArray(), (p.passwordHash ?: "").toByteArray())
    }

    private fun edit(id: String, change: (Profile) -> Profile) =
        save(disk.copy(profiles = disk.profiles.map { if (it.id == id) change(it) else it }))

    private fun withPassword(p: Profile, password: String): Profile {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        return p.copy(salt = salt, passwordHash = hash(password, salt))
    }

    private fun hash(password: String, salt: String): String {
        val spec = PBEKeySpec(password.toCharArray(), salt.toByteArray(), 20_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded.joinToString("") { "%02x".format(it) }
    }

    companion object {
        val AVATAR_COLORS = listOf(0xFF4F8EF7, 0xFFE8607A, 0xFF3DBE8B, 0xFFF2A93B, 0xFF9B6CF2, 0xFF2BB8C9, 0xFFE57A44, 0xFF8A9BB0)
    }
}
