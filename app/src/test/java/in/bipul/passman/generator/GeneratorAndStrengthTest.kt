package `in`.bipul.passman.generator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class GeneratorAndStrengthTest {

    @Test
    fun `generated passwords satisfy requested character sets and length`() {
        val opts = GeneratorOptions(length = 24, upper = true, lower = true, digits = true, symbols = true, avoidAmbiguous = true)
        repeat(20) {
            val pw = PasswordGenerator.password(opts)
            assertEquals(24, pw.length)
            assertTrue(pw.any { it in PasswordGenerator.UPPER })
            assertTrue(pw.any { it in PasswordGenerator.LOWER })
            assertTrue(pw.any { it in PasswordGenerator.DIGITS })
            assertTrue(pw.any { it in PasswordGenerator.SYMBOLS })
            assertFalse("Must exclude ambiguous chars", pw.any { it in "Il1O0o" })
        }

        // All checkboxes off falls back to lowercase
        val fallback = PasswordGenerator.password(GeneratorOptions(length = 12, upper = false, lower = false, digits = false, symbols = false))
        assertEquals(12, fallback.length)
        assertTrue(fallback.all { it in PasswordGenerator.LOWER })
    }

    @Test
    fun `bundled EFF wordlist has 7776 words and generates passphrases`() {
        val words = Wordlist.get(RuntimeEnvironment.getApplication())
        assertEquals(7776, words.size)
        // A space: a few words in the list have a hyphen of their own (t-shirt, yo-yo).
        val opts = GeneratorOptions(mode = GeneratorMode.PASSPHRASE, words = 5, separator = " ", capitalize = true, includeNumber = true)
        val phrase = PasswordGenerator.generate(opts, words)
        val parts = phrase.split(' ')
        assertEquals(5, parts.size)
        assertTrue(parts.all { it[0].isUpperCase() })
        assertEquals(1, parts.count { it.last().isDigit() })
        assertTrue(PasswordGenerator.entropyBits(opts, words.size) > 65.0)
    }

    @Test
    fun `StrengthMeter flags common passwords, leet, runs and rates random passwords strongly`() {
        val meter = StrengthMeter.get(RuntimeEnvironment.getApplication())

        for (common in listOf("password", "P@ssw0rd", "password1!", "dragon2024!", "123456")) {
            val s = meter.estimate(common)
            assertTrue("Expected $common to be common", s.common)
            assertEquals("Expected $common to be VERY_WEAK", StrengthLevel.VERY_WEAK, s.level)
        }

        assertTrue(meter.estimate("aaaaaaaaaaaa").weak)
        assertTrue(meter.estimate("qwertyuiop").weak)
        assertEquals(StrengthLevel.VERY_WEAK, meter.estimate("").level)

        val generated = PasswordGenerator.password(GeneratorOptions(length = 20))
        val strong = meter.estimate(generated)
        assertFalse(strong.weak)
        assertEquals(StrengthLevel.VERY_STRONG, strong.level)
    }
}
