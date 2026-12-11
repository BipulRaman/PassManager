package `in`.bipul.passman.crypto

import java.security.GeneralSecurityException
import java.text.Normalizer
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** How hard Argon2id works to turn the master password into a key. Stored with each vault. */
data class KdfParams(val memoryKiB: Int, val iterations: Int, val parallelism: Int) {
    companion object {
        /** 64 MiB, 3 passes, 4 lanes: Bitwarden's Argon2id defaults, above OWASP's recommendation. */
        val DEFAULT = KdfParams(memoryKiB = 64 * 1024, iterations = 3, parallelism = 4)

        /** The most a vault file may ask for, so a damaged or hostile one can't exhaust the phone's memory. */
        const val MAX_MEMORY_KIB = 1024 * 1024
    }
}

/** The data didn't decrypt: a wrong key or password, or the file was changed. */
class BadKeyException : GeneralSecurityException("Wrong key, or the data was changed")

/**
 * AES-256-GCM (Android's built-in, hardware-accelerated implementation), a fresh random 96-bit
 * nonce for every message, stored in front of the ciphertext and its 128-bit tag.
 */
object Aead {
    const val KEY_BYTES = 32
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128

    fun seal(key: ByteArray, plaintext: ByteArray, associated: ByteArray): ByteArray {
        require(key.size == KEY_BYTES)
        val nonce = Bytes.random(NONCE_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(associated)
        val sealed = cipher.doFinal(plaintext)
        return nonce + sealed
    }

    /** @throws BadKeyException if [key] is wrong or the data or [associated] changed. */
    fun open(key: ByteArray, sealed: ByteArray, associated: ByteArray): ByteArray {
        require(key.size == KEY_BYTES)
        if (sealed.size < NONCE_BYTES + TAG_BITS / 8) throw BadKeyException()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_BYTES))
        cipher.updateAAD(associated)
        return try {
            cipher.doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
        } catch (e: AEADBadTagException) {
            throw BadKeyException()
        }
    }
}

object MasterKey {
    const val SALT_BYTES = 16

    /**
     * The 256-bit key [password] gives with [salt]. The password is NFC-normalised first, so the
     * same password typed on another keyboard (é as one character or as e + ´) still opens the vault.
     */
    fun derive(password: String, salt: ByteArray, params: KdfParams): ByteArray {
        val bytes = Normalizer.normalize(password, Normalizer.Form.NFC).toByteArray(Charsets.UTF_8)
        try {
            return Argon2.argon2id(bytes, salt, params.memoryKiB, params.iterations, params.parallelism, Aead.KEY_BYTES)
        } finally {
            bytes.fill(0)
        }
    }
}
