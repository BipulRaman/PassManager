package `in`.bipul.passman.vault

import `in`.bipul.passman.crypto.Bytes
import `in`.bipul.passman.crypto.KdfParams
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest

/** The file isn't a PassManager vault (or backup) at all. */
class NotVaultException : IOException("Not a PassManager vault")

/** A vault written by a newer version of the app, in a format this one can't read. */
class NewerVaultException : IOException("Vault from a newer version of PassManager")

/**
 * A vault as stored on the phone, and as backed up and exported: one small JSON document.
 *
 * - [kdf] and [salt] say how Argon2id turns the master password into the master key.
 * - [key] is the vault's own random 256-bit key, sealed (AES-256-GCM) with the master key. Changing
 *   the master password only seals it again; fingerprint unlock keeps another copy of it, sealed
 *   with a key in the Android Keystore (never in this file).
 * - [data] is every item ([VaultContents] as JSON), sealed with the vault key.
 *
 * Both are bound to [vaultId] (GCM associated data), so blobs can't be swapped between vaults.
 * Nothing else is in the clear: not the number of items, nor any name or website.
 */
class VaultFile(
    val vaultId: String,
    val kdf: KdfParams,
    val salt: ByteArray,
    val key: ByteArray,
    val data: ByteArray,
) {
    fun withData(data: ByteArray) = VaultFile(vaultId, kdf, salt, key, data)

    fun withKey(kdf: KdfParams, salt: ByteArray, key: ByteArray) = VaultFile(vaultId, kdf, salt, key, data)

    /** Whether [other] seals the vault key with the same master password setup (same KDF, salt and sealed key). */
    fun sameKeyAs(other: VaultFile): Boolean =
        vaultId == other.vaultId && kdf == other.kdf && salt.contentEquals(other.salt) && key.contentEquals(other.key)

    /**
     * A SHA-256 of this file's master password setup (KDF, salt and sealed key), which each save puts
     * inside the encrypted data ([VaultContents.keyCheck]): only the vault key can make the two match,
     * so another phone can trust a new master password from a file without knowing it.
     */
    fun keyCheck(): String {
        val setup = "PassManager key check|$vaultId|${kdf.memoryKiB}|${kdf.iterations}|${kdf.parallelism}|${Bytes.base64(salt)}|${Bytes.base64(key)}"
        return Bytes.base64(MessageDigest.getInstance("SHA-256").digest(setup.toByteArray(Charsets.UTF_8)))
    }

    fun toBytes(): ByteArray = JSONObject()
        .put("app", APP)
        .put("format", FORMAT)
        .put("vault", vaultId)
        .put(
            "kdf",
            JSONObject()
                .put("algorithm", "argon2id")
                .put("memoryKiB", kdf.memoryKiB)
                .put("iterations", kdf.iterations)
                .put("parallelism", kdf.parallelism)
                .put("salt", Bytes.base64(salt)),
        )
        .put("key", Bytes.base64(key))
        .put("data", Bytes.base64(data))
        .toString(2)
        .toByteArray(Charsets.UTF_8)

    companion object {
        private const val APP = "PassManager"
        private const val FORMAT = 1
        const val FILE_NAME = "passmanager-backup.json"
        const val MIME_TYPE = "application/json"

        fun keyContext(vaultId: String) = "PassManager key|$vaultId".toByteArray(Charsets.UTF_8)

        fun dataContext(vaultId: String) = "PassManager data|$vaultId".toByteArray(Charsets.UTF_8)

        /**
         * @throws NotVaultException if [bytes] aren't a vault, or are a damaged one.
         * @throws NewerVaultException if a newer version of the app wrote it.
         */
        fun parse(bytes: ByteArray): VaultFile {
            val o = try {
                JSONObject(String(bytes, Charsets.UTF_8))
            } catch (e: JSONException) {
                throw NotVaultException()
            }
            if (o.optString("app") != APP) throw NotVaultException()
            val format = o.optInt("format", -1)
            if (format > FORMAT) throw NewerVaultException()
            if (format != FORMAT) throw NotVaultException()
            val kdf = o.optJSONObject("kdf") ?: throw NotVaultException()
            if (kdf.optString("algorithm") != "argon2id") throw NewerVaultException()
            val params = KdfParams(kdf.optInt("memoryKiB"), kdf.optInt("iterations"), kdf.optInt("parallelism"))
            // Bounds, so a damaged or hostile file can't make unlocking run out of memory or never end.
            val sane = params.parallelism in 1..64 && params.iterations in 1..100 &&
                params.memoryKiB >= 8 * params.parallelism && params.memoryKiB <= KdfParams.MAX_MEMORY_KIB
            val vaultId = o.optString("vault")
            val salt = Bytes.fromBase64(kdf.optString("salt"))
            val key = Bytes.fromBase64(o.optString("key"))
            val data = Bytes.fromBase64(o.optString("data"))
            if (!sane || vaultId.isBlank() || salt == null || salt.size < 8 || key == null || data == null) throw NotVaultException()
            return VaultFile(vaultId, params, salt, key, data)
        }

        /** Whether [bytes] look like a PassManager vault, without opening it. */
        fun isVault(bytes: ByteArray): Boolean = try {
            parse(bytes)
            true
        } catch (e: IOException) {
            false
        }
    }
}
