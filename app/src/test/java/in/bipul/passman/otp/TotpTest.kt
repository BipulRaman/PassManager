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
}
