package `in`.bipul.passman.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import `in`.bipul.passman.crypto.Bytes
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Fingerprint and face unlock: a second copy of the vault key, sealed with an AES key that lives in
 * the Android Keystore (in the phone's secure hardware where there is some) and works only right
 * after a strong biometric check. Android deletes that key when a fingerprint or face is added or
 * the screen lock is removed, which turns fingerprint unlock off until it's set up again.
 *
 * The sealed copy is kept in a no-backup folder: the Keystore key can't leave this phone anyway.
 */
class BiometricUnlock(private val context: Context, dir: File) {
    private val store = AtomicFile(File(dir, "biometric.json"))

    enum class Availability { READY, NOT_ENROLLED, UNAVAILABLE }

    sealed interface Start {
        data class Ready(val cipher: Cipher) : Start

        /** The key is gone: a fingerprint or face was added, or the screen lock removed. */
        data object Invalidated : Start
        data object Off : Start
    }

    val enabled: Boolean get() = store.baseFile.exists()

    fun availability(): Availability = when (BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG)) {
        BiometricManager.BIOMETRIC_SUCCESS -> Availability.READY
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> Availability.NOT_ENROLLED
        else -> Availability.UNAVAILABLE
    }

    /** A cipher, under a new Keystore key, to seal the vault key with once the user has authenticated. */
    fun enrollCipher(): Cipher {
        val keyStore = keyStore()
        if (keyStore.containsAlias(ALIAS)) keyStore.deleteEntry(ALIAS)
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                // Every use needs a fresh strong biometric check (before Android 11 that's the default).
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            }
            .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(spec)
        return Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, generator.generateKey()) }
    }

    /** Keeps [vaultKey], sealed by [cipher] (from [enrollCipher], unlocked by the biometric prompt). */
    fun save(cipher: Cipher, vaultKey: ByteArray, vaultId: String) {
        val sealed = cipher.doFinal(vaultKey)
        val json = JSONObject()
            .put("vault", vaultId)
            .put("iv", Bytes.base64(cipher.iv))
            .put("key", Bytes.base64(sealed))
            .toString()
        val out = store.startWrite()
        try {
            out.write(json.toByteArray(Charsets.UTF_8))
            store.finishWrite(out)
        } catch (e: IOException) {
            store.failWrite(out)
            throw e
        }
    }

    /** The cipher that opens the saved copy for vault [vaultId], once the user has authenticated. */
    fun unlockCipher(vaultId: String?): Start {
        val saved = read() ?: return Start.Off
        if (saved.vaultId != vaultId) {
            disable()
            return Start.Off
        }
        return try {
            val key = keyStore().getKey(ALIAS, null) as? SecretKey
            if (key == null) {
                disable()
                return Start.Invalidated
            }
            Start.Ready(Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, saved.iv)) })
        } catch (e: KeyPermanentlyInvalidatedException) {
            disable()
            Start.Invalidated
        } catch (e: GeneralSecurityException) {
            disable()
            Start.Invalidated
        }
    }

    /** The vault key, from the cipher the biometric prompt unlocked; null if it can't be opened. */
    fun open(cipher: Cipher): ByteArray? {
        val saved = read() ?: return null
        return try {
            cipher.doFinal(saved.key)
        } catch (e: GeneralSecurityException) {
            null
        }
    }

    fun disable() {
        store.delete()
        try {
            keyStore().deleteEntry(ALIAS)
        } catch (e: GeneralSecurityException) {
            // Nothing to delete.
        } catch (e: IOException) {
            // Nothing to delete.
        }
    }

    private class Saved(val vaultId: String, val iv: ByteArray, val key: ByteArray)

    private fun read(): Saved? = try {
        val o = JSONObject(String(store.readFully(), Charsets.UTF_8))
        val iv = Bytes.fromBase64(o.optString("iv"))
        val key = Bytes.fromBase64(o.optString("key"))
        if (iv == null || key == null) null else Saved(o.optString("vault"), iv, key)
    } catch (e: IOException) {
        null
    } catch (e: JSONException) {
        null
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "passmanager-biometric"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
