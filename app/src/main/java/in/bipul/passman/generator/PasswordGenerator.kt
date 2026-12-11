package `in`.bipul.passman.generator

import android.content.Context
import `in`.bipul.passman.R
import `in`.bipul.passman.crypto.Bytes
import java.security.SecureRandom
import kotlin.math.log2

/** Random passwords and passphrases, from Android's cryptographically secure random number generator. */
object PasswordGenerator {
    const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    const val LOWER = "abcdefghijklmnopqrstuvwxyz"
    const val DIGITS = "0123456789"

    /** Symbols nearly every website accepts. */
    const val SYMBOLS = "!@#$%^&*-_=+?"
    private const val AMBIGUOUS = "Il1O0o"

    fun generate(options: GeneratorOptions, words: List<String>, random: SecureRandom = Bytes.random): String =
        if (options.mode == GeneratorMode.PASSPHRASE) passphrase(options, words, random) else password(options, random)

    /** At least one character of every kind asked for, the rest from all of them, in random order. */
    fun password(options: GeneratorOptions, random: SecureRandom = Bytes.random): String {
        val sets = characterSets(options)
        val all = sets.joinToString("")
        val length = options.length.coerceIn(GeneratorOptions.MIN_LENGTH, GeneratorOptions.MAX_LENGTH)
        val chars = CharArray(length) { i -> if (i < sets.size) sets[i].pick(random) else all.pick(random) }
        for (i in chars.indices.reversed()) {
            val j = random.nextInt(i + 1)
            val t = chars[i]
            chars[i] = chars[j]
            chars[j] = t
        }
        return String(chars)
    }

    /** Random words from the EFF's long word list (7,776 words: about 12.9 bits each). */
    fun passphrase(options: GeneratorOptions, words: List<String>, random: SecureRandom = Bytes.random): String {
        require(words.isNotEmpty())
        val count = options.words.coerceIn(GeneratorOptions.MIN_WORDS, GeneratorOptions.MAX_WORDS)
        val picked = MutableList(count) {
            val word = words[random.nextInt(words.size)]
            if (options.capitalize) word.replaceFirstChar(Char::uppercaseChar) else word
        }
        if (options.includeNumber) {
            val i = random.nextInt(count)
            picked[i] = picked[i] + random.nextInt(10)
        }
        return picked.joinToString(options.separator)
    }

    /** How many bits of randomness [options] give (what guessing would have to get through). */
    fun entropyBits(options: GeneratorOptions, wordCount: Int): Double = when (options.mode) {
        GeneratorMode.PASSWORD -> {
            val pool = characterSets(options).sumOf { it.length }
            options.length.coerceIn(GeneratorOptions.MIN_LENGTH, GeneratorOptions.MAX_LENGTH) * log2(pool.toDouble())
        }
        GeneratorMode.PASSPHRASE -> {
            val count = options.words.coerceIn(GeneratorOptions.MIN_WORDS, GeneratorOptions.MAX_WORDS)
            count * log2(wordCount.coerceAtLeast(2).toDouble()) + if (options.includeNumber) log2(10.0 * count) else 0.0
        }
    }

    private fun characterSets(options: GeneratorOptions): List<String> {
        val sets = buildList {
            if (options.upper) add(UPPER)
            if (options.lower) add(LOWER)
            if (options.digits) add(DIGITS)
            if (options.symbols) add(SYMBOLS)
        }.ifEmpty { listOf(LOWER) }
        return if (options.avoidAmbiguous) sets.map { s -> s.filterNot { it in AMBIGUOUS } } else sets
    }

    private fun String.pick(random: SecureRandom): Char = this[random.nextInt(length)]
}

/** The EFF's long word list for passphrases (CC BY 3.0 US, https://www.eff.org/dice), read once. */
object Wordlist {
    @Volatile
    private var words: List<String>? = null

    fun get(context: Context): List<String> = words ?: synchronized(this) {
        words ?: context.resources.openRawResource(R.raw.wordlist).bufferedReader().use { r ->
            r.readLines().map(String::trim).filter(String::isNotEmpty)
        }.also { words = it }
    }
}
