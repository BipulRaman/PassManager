package `in`.bipul.passman.otp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TotpTest {

    @Test
    fun `Base32 encodes and decodes with spaces, dashes, case and padding`() {
        val raw = "12345678901234567890".toByteArray(Charsets.US_ASCII)
        val encoded = Base32.encode(raw)
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", encoded)
        assertArrayEquals(raw, Base32.decode("gezd-gnbv gy3t qojq gezd gnbv gy3t qojq===="))
        assertNull(Base32.decode("TOO1SHORT"))
        assertNull(Base32.decode("ABCDEF"))
    }

    @Test
    fun `TOTP matches RFC 6238 SHA1, SHA256 and SHA512 test vectors`() {
        val sha1Key = "12345678901234567890".toByteArray(Charsets.US_ASCII)
        val sha256Key = "12345678901234567890123456789012".toByteArray(Charsets.US_ASCII)
        val sha512Key = "1234567890123456789012345678901234567890123456789012345678901234".toByteArray(Charsets.US_ASCII)

        val sha1 = OtpSecret(sha1Key, algorithm = "SHA1", digits = 8, period = 30)
        val sha256 = OtpSecret(sha256Key, algorithm = "SHA256", digits = 8, period = 30)
        val sha512 = OtpSecret(sha512Key, algorithm = "SHA512", digits = 8, period = 30)

        assertEquals("94287082", Totp.code(sha1, 59_000L))
        assertEquals("46119246", Totp.code(sha256, 59_000L))
        assertEquals("90693936", Totp.code(sha512, 59_000L))

        assertEquals("07081804", Totp.code(sha1, 1_111_111_109_000L))
        assertEquals("68084774", Totp.code(sha256, 1_111_111_109_000L))
        assertEquals("25091201", Totp.code(sha512, 1_111_111_109_000L))

        assertEquals("89005924", Totp.code(sha1, 1_234_567_890_000L))
        assertEquals("91819424", Totp.code(sha256, 1_234_567_890_000L))
        assertEquals("93441116", Totp.code(sha512, 1_234_567_890_000L))

        assertEquals("69279037", Totp.code(sha1, 2_000_000_000_000L))
    }

    @Test
    fun `parses otpauth URIs, bare keys, Steam URIs, and rejects HOTP or bad params`() {
        val uri = "otpauth://totp/GitHub:alice%40example.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub&algorithm=SHA-256&digits=8&period=60"
        val parsed = Totp.parse(uri)
        assertNotNull(parsed)
        assertEquals("GitHub", parsed!!.issuer)
        assertEquals("alice@example.com", parsed.account)
        assertEquals("SHA256", parsed.algorithm)
        assertEquals(8, parsed.digits)
        assertEquals(60, parsed.period)

        // Round-trip URI
        val reparsed = Totp.parse(Totp.uri(parsed))!!
        assertEquals(parsed.issuer, reparsed.issuer)
        assertEquals(parsed.account, reparsed.account)
        assertEquals(parsed.algorithm, reparsed.algorithm)
        assertEquals(parsed.digits, reparsed.digits)
        assertEquals(parsed.period, reparsed.period)
        assertArrayEquals(parsed.secret, reparsed.secret)

        // Bare Base32 key
        val bare = Totp.parse("JBSW Y3DP EHPK 3PXP")
        assertNotNull(bare)
        assertEquals("SHA1", bare!!.algorithm)
        assertEquals(6, bare.digits)
        assertEquals(30, bare.period)

        // Steam Guard + URI round-trip
        val steam = Totp.parse("steam://JBSWY3DPEHPK3PXP")
        assertNotNull(steam)
        assertEquals("STEAM", steam!!.algorithm)
        assertEquals(5, steam.digits)
        val steamCode = Totp.code(steam, 59_000L)
        assertEquals(5, steamCode.length)
        val steamReparsed = Totp.parse(Totp.uri(steam))
        assertNotNull(steamReparsed)
        assertEquals("STEAM", steamReparsed!!.algorithm)
        assertEquals(steamCode, Totp.code(steamReparsed, 59_000L))

        // Rejected inputs
        assertNull(Totp.parse(""))
        assertNull(Totp.parse("otpauth://hotp/Test?secret=JBSWY3DPEHPK3PXP&counter=1"))
        assertNull(Totp.parse("otpauth://totp/Test?secret=JBSWY3DPEHPK3PXP&algorithm=MD5"))
        assertNull(Totp.parse("otpauth://totp/Test?secret=JBSWY3DPEHPK3PXP&digits=4"))
        assertNull(Totp.parse("otpauth://totp/Test?secret=JBSWY3DPEHPK3PXP&period=0"))
    }

    @Test
    fun `secondsLeft counts down across period boundaries`() {
        val secret = Totp.parse("JBSWY3DPEHPK3PXP")!!
        assertEquals(30, Totp.secondsLeft(secret, 0L))
        assertEquals(1, Totp.secondsLeft(secret, 29_500L))
        assertEquals(30, Totp.secondsLeft(secret, 30_000L))
    }

    @Test
    fun `parseAll decodes Google Authenticator otpauth-migration payloads and skips HOTP`() {
        fun protoField(fieldNum: Int, bytes: ByteArray): ByteArray {
            val tag = ((fieldNum shl 3) or 2).toByte()
            return byteArrayOf(tag, bytes.size.toByte()) + bytes
        }
        fun protoVarint(fieldNum: Int, value: Int): ByteArray =
            byteArrayOf(((fieldNum shl 3) or 0).toByte(), value.toByte())

        val key1 = "12345678901234567890".toByteArray(Charsets.US_ASCII)
        val key2 = "ABCDEFGHIJKLMNOPQRST".toByteArray(Charsets.US_ASCII)
        val totp1 = protoField(1, key1) +
            protoField(2, "GitHub:alice@example.com".toByteArray()) +
            protoField(3, "GitHub".toByteArray()) +
            protoVarint(4, 1) + // SHA1
            protoVarint(5, 1) + // 6 digits
            protoVarint(6, 2)   // TOTP
        val hotpSkipped = protoField(1, key2) +
            protoField(2, "CounterOnly".toByteArray()) +
            protoVarint(6, 1) // HOTP
        val totp2 = protoField(1, key2) +
            protoField(2, "Cloudflare:ops@example.com".toByteArray()) +
            protoVarint(4, 2) + // SHA256
            protoVarint(5, 2) + // 8 digits
            protoVarint(6, 2)   // TOTP
        val payload = protoField(1, totp1) + protoField(1, hotpSkipped) + protoField(1, totp2)
        val encoded = java.net.URLEncoder.encode(java.util.Base64.getEncoder().encodeToString(payload), "UTF-8")
        val uri = "otpauth-migration://offline?data=$encoded"

        val parsed = Totp.parseAll(uri)
        assertEquals(2, parsed.size)
        assertEquals("GitHub", parsed[0].issuer)
        assertEquals("alice@example.com", parsed[0].account)
        assertEquals("SHA1", parsed[0].algorithm)
        assertEquals(6, parsed[0].digits)
        assertArrayEquals(key1, parsed[0].secret)

        assertEquals("Cloudflare", parsed[1].issuer)
        assertEquals("ops@example.com", parsed[1].account)
        assertEquals("SHA256", parsed[1].algorithm)
        assertEquals(8, parsed[1].digits)
        assertArrayEquals(key2, parsed[1].secret)

        // Multi-account migration returns null from single-entry parse(), single-account succeeds.
        assertNull(Totp.parse(uri))
        val singlePayload = protoField(1, totp1)
        val singleUri = "otpauth-migration://offline?data=" +
            java.net.URLEncoder.encode(java.util.Base64.getEncoder().encodeToString(singlePayload), "UTF-8")
        assertEquals("GitHub", Totp.parse(singleUri)?.issuer)
    }
}
