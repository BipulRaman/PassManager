package `in`.bipul.passman.otp

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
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
     * Reads one or more 2FA setups from [input]: a single otpauth://totp/… URI, a steam://… key,
     * a bare Base32 key, or a Google Authenticator otpauth-migration://offline?data=… export QR.
     */
    fun parseAll(input: String): List<OtpSecret> {
        val text = input.trim()
        if (text.startsWith("otpauth-migration://", ignoreCase = true)) {
            return parseGoogleMigration(text)
        }
        return listOfNotNull(parse(text))
    }

    /**
     * Reads a 2FA setup: an otpauth://totp/… URI (from a QR code), a steam://… secret, or a bare Base32
     * key as websites show it ("JBSW Y3DP EHPK 3PXP"). Null if it's none of these (or a counter-based
     * hotp:// code, which isn't supported).
     */
    fun parse(input: String): OtpSecret? {
        val text = input.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("otpauth-migration://", ignoreCase = true)) {
            return parseGoogleMigration(text).singleOrNull()
        }
        if (text.startsWith("steam://", ignoreCase = true)) {
            return Base32.decode(text.substring(8))?.let { OtpSecret(it, algorithm = "STEAM", digits = 5) }
        }
        if (!text.startsWith("otpauth://", ignoreCase = true)) return Base32.decode(text)?.let { OtpSecret(it) }
        val rest = text.substring(10)
        val type = rest.substringBefore('/').lowercase()
        if (type != "totp" && type != "steam") return null
        val label = decode(rest.substringAfter('/', "").substringBefore('?'))
        val params = rest.substringAfter('?', "").split('&').mapNotNull {
            val name = it.substringBefore('=').lowercase()
            if (name.isEmpty()) null else name to decode(it.substringAfter('=', ""))
        }.toMap()
        val secret = Base32.decode(params["secret"] ?: return null) ?: return null
        val issuer = params["issuer"]?.ifBlank { null } ?: label.substringBefore(':', "")
        val account = label.substringAfter(':').trim()
        if (type == "steam") return OtpSecret(secret, "STEAM", 5, 30, issuer.trim().ifBlank { "Steam" }, account)
        val algorithm = (params["algorithm"] ?: "SHA1").uppercase().replace("-", "")
        if (algorithm !in setOf("SHA1", "SHA256", "SHA512")) return null
        val digits = params["digits"]?.toIntOrNull() ?: 6
        val period = params["period"]?.toIntOrNull() ?: 30
        if (digits !in 6..8 || period !in 1..3600) return null
        return OtpSecret(secret, algorithm, digits, period, issuer.trim(), account)
    }

    /** Decodes Google Authenticator's MigrationPayload protobuf (TOTP entries only). */
    private fun parseGoogleMigration(uri: String): List<OtpSecret> {
        val query = uri.substringAfter('?', "")
        val dataParam = query.split('&').firstNotNullOfOrNull { part ->
            val key = part.substringBefore('=').lowercase()
            if (key == "data") decodeMigrationParam(part.substringAfter('=', "")) else null
        } ?: return emptyList()
        val bytes = try {
            val normalized = dataParam.replace('-', '+').replace('_', '/').filterNot(Char::isWhitespace)
            val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
            Base64.getDecoder().decode(padded)
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        val out = mutableListOf<OtpSecret>()
        val r = ProtoReader(bytes)
        while (r.hasMore) {
            val tag = r.readVarint() ?: return out
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            if (field == 1 && wire == 2) {
                val entry = r.readBytes() ?: return out
                parseMigrationOtp(entry)?.let { out += it }
            } else if (!r.skip(wire)) {
                return out
            }
        }
        return out
    }

    private fun parseMigrationOtp(bytes: ByteArray): OtpSecret? {
        var secret: ByteArray? = null
        var name = ""
        var issuer = ""
        var algorithm = "SHA1"
        var digits = 6
        var type = 2 // default TOTP if unspecified
        val r = ProtoReader(bytes)
        while (r.hasMore) {
            val tag = r.readVarint() ?: return null
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            when {
                field == 1 && wire == 2 -> secret = r.readBytes() ?: return null
                field == 2 && wire == 2 -> name = (r.readBytes() ?: return null).toString(Charsets.UTF_8)
                field == 3 && wire == 2 -> issuer = (r.readBytes() ?: return null).toString(Charsets.UTF_8)
                field == 4 && wire == 0 -> algorithm = when (r.readVarint()?.toInt()) {
                    2 -> "SHA256"
                    3 -> "SHA512"
                    0, 1 -> "SHA1"
                    else -> return null
                }
                field == 5 && wire == 0 -> digits = when (r.readVarint()?.toInt()) {
                    2 -> 8
                    0, 1 -> 6
                    else -> return null
                }
                field == 6 && wire == 0 -> type = r.readVarint()?.toInt() ?: return null
                else -> if (!r.skip(wire)) return null
            }
        }
        if (type == 1) return null // HOTP isn't supported
        val key = secret?.takeIf { it.isNotEmpty() } ?: return null
        val cleanIssuer = issuer.trim().ifEmpty { name.substringBefore(':', "").trim() }
        val cleanAccount = name.substringAfter(':').trim()
        return OtpSecret(key, algorithm, digits, 30, cleanIssuer, cleanAccount)
    }

    private fun decodeMigrationParam(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: IllegalArgumentException) {
        s
    }

    private class ProtoReader(private val data: ByteArray) {
        private var pos = 0
        val hasMore: Boolean get() = pos < data.size

        fun readVarint(): Long? {
            var result = 0L
            var shift = 0
            while (pos < data.size && shift < 64) {
                val b = data[pos++].toInt() and 0xff
                result = result or ((b and 0x7f).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            return null
        }

        fun readBytes(): ByteArray? {
            val len = readVarint()?.toInt() ?: return null
            if (len < 0 || pos + len > data.size) return null
            val slice = data.copyOfRange(pos, pos + len)
            pos += len
            return slice
        }

        fun skip(wire: Int): Boolean = when (wire) {
            0 -> readVarint() != null
            1 -> if (pos + 8 <= data.size) { pos += 8; true } else false
            2 -> readBytes() != null
            5 -> if (pos + 4 <= data.size) { pos += 4; true } else false
            else -> false
        }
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
