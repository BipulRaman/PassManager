package `in`.bipul.passman.generator

import android.content.Context
import `in`.bipul.passman.R
import kotlin.math.log2

enum class StrengthLevel { VERY_WEAK, WEAK, FAIR, STRONG, VERY_STRONG }

data class Strength(val bits: Double, val level: StrengthLevel, val common: Boolean = false) {
    val weak: Boolean get() = level <= StrengthLevel.WEAK
}

/**
 * Estimates how hard a password is to guess, offline: how many bits of guessing it takes, in the
 * spirit of zxcvbn. Passwords among the 10,000 most common ones (and their l33t spellings, or with
 * digits and symbols tacked on) are very weak; runs (aaaa, abcd, 4321, qwerty) and common words
 * inside a password count for little; everything else counts by the kinds of characters used.
 */
class StrengthMeter(private val common: Set<String>) {

    fun estimate(password: String): Strength {
        if (password.isEmpty()) return Strength(0.0, StrengthLevel.VERY_WEAK)
        val lower = password.lowercase()
        val plain = unleet(lower)
        // The password without digits and symbols tacked on at either end (Dragon2024!, !password1).
        val core = unleet(lower.trim { !it.isLetter() })
        if (lower in common || plain in common || (core.length >= MIN_WORD && core in common && core.length >= lower.length - 5)) {
            return Strength(10.0, StrengthLevel.VERY_WEAK, common = true)
        }
        val perChar = log2(poolSize(password).toDouble())
        val bits = DoubleArray(password.length) { perChar }
        // Common words inside the password: worth about as much as picking one from the list.
        var i = 0
        while (i < plain.length) {
            val word = longestCommonWordAt(plain, i)
            if (word > 0) {
                bits.fill(0.0, i, i + word)
                bits[i] = WORD_BITS
                i += word
            } else {
                i++
            }
        }
        // Runs of repeated, consecutive or keyboard-adjacent characters: worth one character and their length.
        var start = 0
        while (start < lower.length) {
            val run = runLength(lower, start)
            if (run >= 3) {
                val worth = bits.slice(start until start + run).sum()
                bits.fill(0.0, start, start + run)
                bits[start] = minOf(worth, perChar + log2(run.toDouble()))
                start += run
            } else {
                start++
            }
        }
        val total = bits.sum()
        return Strength(total, levelOf(total))
    }

    private fun longestCommonWordAt(text: String, start: Int): Int {
        for (length in minOf(MAX_WORD, text.length - start) downTo MIN_WORD) {
            val candidate = text.substring(start, start + length)
            if (candidate.all { it.isLetter() } && candidate in common) return length
        }
        return 0
    }

    private fun runLength(text: String, start: Int): Int {
        if (start + 2 >= text.length) return 1
        val step = relation(text[start], text[start + 1]) ?: return 1
        var end = start + 1
        while (end + 1 < text.length && relation(text[end], text[end + 1]) == step) end++
        return end - start + 1
    }

    /** How two neighbouring characters relate: the same, one up or down (abc, 321), or keys side by side (qwe). */
    private fun relation(a: Char, b: Char): Int? = when {
        a == b -> 0
        a.isLetterOrDigit() && b.isLetterOrDigit() && b - a == 1 && a.isDigit() == b.isDigit() -> 1
        a.isLetterOrDigit() && b.isLetterOrDigit() && a - b == 1 && a.isDigit() == b.isDigit() -> -1
        KEYBOARD_ROWS.any { row -> val x = row.indexOf(a); x >= 0 && x + 1 < row.length && row[x + 1] == b } -> 2
        KEYBOARD_ROWS.any { row -> val x = row.indexOf(a); x > 0 && row[x - 1] == b } -> -2
        else -> null
    }

    private fun poolSize(password: String): Int {
        var pool = 0
        if (password.any { it in 'a'..'z' }) pool += 26
        if (password.any { it in 'A'..'Z' }) pool += 26
        if (password.any { it.isDigit() && it.code < 128 }) pool += 10
        if (password.any { it.code in 32..126 && !it.isLetterOrDigit() }) pool += 33
        if (password.any { it.code > 126 }) pool += 100
        return pool.coerceAtLeast(2)
    }

    private fun unleet(text: String): String = buildString(text.length) {
        for (c in text) append(LEET[c] ?: c)
    }

    companion object {
        private const val WORD_BITS = 13.3
        private const val MIN_WORD = 4
        private const val MAX_WORD = 12
        private val KEYBOARD_ROWS = listOf("`1234567890-=", "qwertyuiop[]", "asdfghjkl;'", "zxcvbnm,./")
        private val LEET = mapOf('4' to 'a', '@' to 'a', '8' to 'b', '3' to 'e', '6' to 'g', '1' to 'i', '!' to 'i', '0' to 'o', '$' to 's', '5' to 's', '7' to 't', '+' to 't', '2' to 'z')

        fun levelOf(bits: Double): StrengthLevel = when {
            bits < 28 -> StrengthLevel.VERY_WEAK
            bits < 40 -> StrengthLevel.WEAK
            bits < 60 -> StrengthLevel.FAIR
            bits < 80 -> StrengthLevel.STRONG
            else -> StrengthLevel.VERY_STRONG
        }

        @Volatile
        private var shared: StrengthMeter? = null

        /** The meter with the 10,000 most common passwords (SecLists, MIT licence), read once. */
        fun get(context: Context): StrengthMeter = shared ?: synchronized(this) {
            shared ?: StrengthMeter(
                context.resources.openRawResource(R.raw.common_passwords).bufferedReader().use { r ->
                    r.readLines().map { it.trim().lowercase() }.filter(String::isNotEmpty).toHashSet()
                },
            ).also { shared = it }
        }
    }
}
