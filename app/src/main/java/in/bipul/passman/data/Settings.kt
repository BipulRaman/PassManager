package `in`.bipul.passman.data

import android.content.SharedPreferences
import androidx.core.content.edit
import `in`.bipul.passman.generator.GeneratorMode
import `in`.bipul.passman.generator.GeneratorOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** How long the vault stays unlocked once PassManager is out of sight. */
enum class AutoLock(val millis: Long) {
    IMMEDIATELY(0),
    ONE_MINUTE(60_000),
    FIVE_MINUTES(5 * 60_000),
    FIFTEEN_MINUTES(15 * 60_000),
    ONE_HOUR(60 * 60_000),

    /** Only when the app is closed (or the phone restarts). */
    NEVER(-1),
}

/** How long a copied password stays on the clipboard. */
enum class ClipboardClear(val seconds: Int) {
    NEVER(0),
    THIRTY_SECONDS(30),
    ONE_MINUTE(60),
    TWO_MINUTES(120),
    FIVE_MINUTES(300),
}

data class Preferences(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val autoLock: AutoLock = AutoLock.FIVE_MINUTES,
    val clipboardClear: ClipboardClear = ClipboardClear.ONE_MINUTE,
    /** Off: Android blocks screenshots and screen recording of PassManager, and hides it in Recents. */
    val allowScreenshots: Boolean = false,
    /** Autofill offers to save logins typed in other apps and websites. */
    val offerToSave: Boolean = true,
    /** The vault's "Get started" card was closed. */
    val checklistDismissed: Boolean = false,
    /** 2FA codes the user chose to keep in a login for another service (see the 2FA tab's review). */
    val keptTotp: Set<String> = emptySet(),
    val generator: GeneratorOptions = GeneratorOptions(),
)

/** The app's settings, kept in SharedPreferences (none of them secret) and observable by the UI. */
class Settings(private val prefs: SharedPreferences) {

    private val state = MutableStateFlow(read())
    val values: StateFlow<Preferences> = state.asStateFlow()
    val current: Preferences get() = state.value

    fun update(change: (Preferences) -> Preferences) {
        synchronized(this) {
            val next = change(state.value)
            if (next == state.value) return
            write(next)
            state.value = next
        }
    }

    private fun read(): Preferences {
        val g = GeneratorOptions()
        return Preferences(
            theme = enumOr(prefs.getString(THEME, null), ThemeMode.SYSTEM),
            dynamicColor = prefs.getBoolean(DYNAMIC_COLOR, true),
            autoLock = enumOr(prefs.getString(AUTO_LOCK, null), AutoLock.FIVE_MINUTES),
            clipboardClear = enumOr(prefs.getString(CLIPBOARD, null), ClipboardClear.ONE_MINUTE),
            allowScreenshots = prefs.getBoolean(SCREENSHOTS, false),
            offerToSave = prefs.getBoolean(OFFER_TO_SAVE, true),
            checklistDismissed = prefs.getBoolean(CHECKLIST_DISMISSED, false),
            keptTotp = prefs.getStringSet(KEPT_TOTP, null)?.toSet().orEmpty(),
            generator = GeneratorOptions(
                mode = enumOr(prefs.getString(GEN_MODE, null), GeneratorMode.PASSWORD),
                length = prefs.getInt(GEN_LENGTH, g.length).coerceIn(GeneratorOptions.MIN_LENGTH, GeneratorOptions.MAX_LENGTH),
                upper = prefs.getBoolean(GEN_UPPER, g.upper),
                lower = prefs.getBoolean(GEN_LOWER, g.lower),
                digits = prefs.getBoolean(GEN_DIGITS, g.digits),
                symbols = prefs.getBoolean(GEN_SYMBOLS, g.symbols),
                avoidAmbiguous = prefs.getBoolean(GEN_AMBIGUOUS, g.avoidAmbiguous),
                words = prefs.getInt(GEN_WORDS, g.words).coerceIn(GeneratorOptions.MIN_WORDS, GeneratorOptions.MAX_WORDS),
                separator = prefs.getString(GEN_SEPARATOR, null)?.takeIf { it in GeneratorOptions.SEPARATORS } ?: g.separator,
                capitalize = prefs.getBoolean(GEN_CAPITALIZE, g.capitalize),
                includeNumber = prefs.getBoolean(GEN_NUMBER, g.includeNumber),
            ),
        )
    }

    private fun write(p: Preferences) {
        prefs.edit {
            putString(THEME, p.theme.name)
            putBoolean(DYNAMIC_COLOR, p.dynamicColor)
            putString(AUTO_LOCK, p.autoLock.name)
            putString(CLIPBOARD, p.clipboardClear.name)
            putBoolean(SCREENSHOTS, p.allowScreenshots)
            putBoolean(OFFER_TO_SAVE, p.offerToSave)
            putBoolean(CHECKLIST_DISMISSED, p.checklistDismissed)
            putStringSet(KEPT_TOTP, p.keptTotp)
            val g = p.generator
            putString(GEN_MODE, g.mode.name)
            putInt(GEN_LENGTH, g.length)
            putBoolean(GEN_UPPER, g.upper)
            putBoolean(GEN_LOWER, g.lower)
            putBoolean(GEN_DIGITS, g.digits)
            putBoolean(GEN_SYMBOLS, g.symbols)
            putBoolean(GEN_AMBIGUOUS, g.avoidAmbiguous)
            putInt(GEN_WORDS, g.words)
            putString(GEN_SEPARATOR, g.separator)
            putBoolean(GEN_CAPITALIZE, g.capitalize)
            putBoolean(GEN_NUMBER, g.includeNumber)
        }
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback

    private companion object {
        const val THEME = "theme"
        const val DYNAMIC_COLOR = "dynamic_color"
        const val AUTO_LOCK = "auto_lock"
        const val CLIPBOARD = "clipboard_clear"
        const val SCREENSHOTS = "allow_screenshots"
        const val OFFER_TO_SAVE = "offer_to_save"
        const val CHECKLIST_DISMISSED = "checklist_dismissed"
        const val KEPT_TOTP = "kept_totp"
        const val GEN_MODE = "gen_mode"
        const val GEN_LENGTH = "gen_length"
        const val GEN_UPPER = "gen_upper"
        const val GEN_LOWER = "gen_lower"
        const val GEN_DIGITS = "gen_digits"
        const val GEN_SYMBOLS = "gen_symbols"
        const val GEN_AMBIGUOUS = "gen_ambiguous"
        const val GEN_WORDS = "gen_words"
        const val GEN_SEPARATOR = "gen_separator"
        const val GEN_CAPITALIZE = "gen_capitalize"
        const val GEN_NUMBER = "gen_number"
    }
}
