package `in`.bipul.passman.otp

import java.net.URLDecoder
import java.net.URLEncoder
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** A 2FA secret and how its codes are made. [algorithm] is SHA1, SHA256, SHA512 or STEAM (Steam Guard). */
class OtpSecret(
    val secret: ByteArray,
    val algorithm: String = "SHA1",
    val digits: Int = 6,
    val period: Int = 30,
    val issuer: String = "",
    val account: String = "",
)

/** Time-based one-time passwords (TOTP, RFC 6238), the 6-digit codes of authenticator apps. */
object Totp {
    private const val STEAM_ALPHABET = "23456789BCDFGHJKMNPQRTVWXY"

    /**
     * Reads a 2FA setup: an otpauth://totp/… URI (from a QR code), a steam://… secret, or a bare Base32
     * key as websites show it ("JBSW Y3DP EHPK 3PXP"). Null if it's none of these (or a counter-based
     * hotp:// code, which isn't supported).
     */
    fun parse(input: String): OtpSecret? {
        val text = input.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("steam://", ignoreCase = true)) {
            return Base32.decode(text.substring(8))?.let { OtpSecret(it, algorithm = "STEAM", digits = 5) }
        }
        if (!text.startsWith("otpauth://", ignoreCase = true)) return Base32.decode(text)?.let { OtpSecret(it) }
        val rest = text.substring(10)
        val type = rest.substringBefore('/').lowercase()
        if (type != "totp") return null
        val label = decode(rest.substringAfter('/', "").substringBefore('?'))
        val params = rest.substringAfter('?', "").split('&').mapNotNull {
            val name = it.substringBefore('=').lowercase()
            if (name.isEmpty()) null else name to decode(it.substringAfter('=', ""))
        }.toMap()
        val secret = Base32.decode(params["secret"] ?: return null) ?: return null
        val algorithm = (params["algorithm"] ?: "SHA1").uppercase().replace("-", "")
        if (algorithm !in setOf("SHA1", "SHA256", "SHA512")) return null
        val digits = params["digits"]?.toIntOrNull() ?: 6
        val period = params["period"]?.toIntOrNull() ?: 30
        if (digits !in 6..8 || period !in 1..3600) return null
        val issuer = params["issuer"]?.ifBlank { null } ?: label.substringBefore(':', "")
        val account = label.substringAfter(':').trim()
        return OtpSecret(secret, algorithm, digits, period, issuer.trim(), account)
    }

    /** The code for [millis] (now, by default). */
    fun code(secret: OtpSecret, millis: Long = System.currentTimeMillis()): String {
        val counter = Math.floorDiv(millis / 1000, secret.period.toLong())
        val message = ByteArray(8) { i -> (counter ushr (8 * (7 - i))).toByte() }
        val hmac = when (secret.algorithm) {
            "SHA256" -> "HmacSHA256"
            "SHA512" -> "HmacSHA512"
            else -> "HmacSHA1"
        }
        val mac = Mac.getInstance(hmac)
        mac.init(SecretKeySpec(secret.secret, hmac))
        val hash = mac.doFinal(message)
        val offset = hash[hash.size - 1].toInt() and 0x0f
        var binary = ((hash[offset].toInt() and 0x7f) shl 24) or ((hash[offset + 1].toInt() and 0xff) shl 16) or
            ((hash[offset + 2].toInt() and 0xff) shl 8) or (hash[offset + 3].toInt() and 0xff)
        if (secret.algorithm == "STEAM") {
            return buildString {
                repeat(secret.digits) {
                    append(STEAM_ALPHABET[binary % STEAM_ALPHABET.length])
                    binary /= STEAM_ALPHABET.length
                }
            }
        }
        var modulus = 1
        repeat(secret.digits) { modulus *= 10 }
        return (binary % modulus).toString().padStart(secret.digits, '0')
    }

    /** Seconds until the code changes. */
    fun secondsLeft(secret: OtpSecret, millis: Long = System.currentTimeMillis()): Int =
        secret.period - (Math.floorMod(millis / 1000, secret.period.toLong())).toInt()

    /** The otpauth:// URI (or steam:// for Steam Guard) for [secret], to keep it with its settings. */
    fun uri(secret: OtpSecret): String {
        if (secret.algorithm == "STEAM") return "steam://" + Base32.encode(secret.secret)
        val label = listOf(secret.issuer, secret.account).filter { it.isNotBlank() }.joinToString(":") { encode(it) }
        val params = buildList {
            add("secret=" + Base32.encode(secret.secret))
            if (secret.issuer.isNotBlank()) add("issuer=" + encode(secret.issuer))
            if (secret.algorithm != "SHA1") add("algorithm=" + secret.algorithm)
            if (secret.digits != 6) add("digits=" + secret.digits)
            if (secret.period != 30) add("period=" + secret.period)
        }
        return "otpauth://totp/$label?" + params.joinToString("&")
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (e: IllegalArgumentException) {
        s
    }

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/** Base32 (RFC 4648), as 2FA keys are written: case, spaces, dashes and padding don't matter. */
object Base32 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun decode(text: String): ByteArray? {
        val clean = text.filterNot { it.isWhitespace() || it == '-' }.trimEnd('=').uppercase()
        if (clean.length < 8 || clean.any { it !in ALPHABET }) return null
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in clean) {
            buffer = (buffer shl 5) or ALPHABET.indexOf(c)
            bits += 5
            if (bits >= 8) {
                out.write((buffer ushr (bits - 8)) and 0xff)
                bits -= 8
            }
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    fun encode(bytes: ByteArray): String = buildString {
        var buffer = 0
        var bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                append(ALPHABET[(buffer ushr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) append(ALPHABET[(buffer shl (5 - bits)) and 31])
    }
}
