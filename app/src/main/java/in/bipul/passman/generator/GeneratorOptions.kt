package `in`.bipul.passman.generator

enum class GeneratorMode { PASSWORD, PASSPHRASE }

/** The generator's settings; the last ones used are remembered. */
data class GeneratorOptions(
    val mode: GeneratorMode = GeneratorMode.PASSWORD,
    val length: Int = 20,
    val upper: Boolean = true,
    val lower: Boolean = true,
    val digits: Boolean = true,
    val symbols: Boolean = true,
    /** Leaves out characters that are easy to misread: I l 1 O 0 o. */
    val avoidAmbiguous: Boolean = false,
    val words: Int = 5,
    val separator: String = "-",
    val capitalize: Boolean = true,
    val includeNumber: Boolean = false,
) {
    companion object {
        const val MIN_LENGTH = 8
        const val MAX_LENGTH = 64
        const val MIN_WORDS = 3
        const val MAX_WORDS = 12
        val SEPARATORS = listOf("-", " ", ".", "_", ",", "")
    }
}
