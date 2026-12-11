package `in`.bipul.passman.crypto

import java.security.SecureRandom
import java.util.Base64

/** Little-endian framing, Base64 and wiping, shared by the crypto code. */
object Bytes {
    val random: SecureRandom by lazy { SecureRandom() }

    fun random(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    fun intLE(value: Int): ByteArray = byteArrayOf(value.toByte(), (value ushr 8).toByte(), (value ushr 16).toByte(), (value ushr 24).toByte())

    fun longLE(bytes: ByteArray, offset: Int): Long {
        var r = 0L
        for (i in 7 downTo 0) r = (r shl 8) or (bytes[offset + i].toLong() and 0xff)
        return r
    }

    fun putLongLE(value: Long, bytes: ByteArray, offset: Int) {
        for (i in 0 until 8) bytes[offset + i] = (value ushr (8 * i)).toByte()
    }

    fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    /** Null for anything that isn't valid Base64. */
    fun fromBase64(text: String): ByteArray? = try {
        Base64.getDecoder().decode(text)
    } catch (e: IllegalArgumentException) {
        null
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    fun wipe(vararg arrays: ByteArray?) {
        for (a in arrays) a?.fill(0)
    }
}
