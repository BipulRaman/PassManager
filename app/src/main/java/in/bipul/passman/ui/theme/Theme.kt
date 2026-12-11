package `in`.bipul.passman.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import `in`.bipul.passman.data.Preferences
import `in`.bipul.passman.data.ThemeMode
import `in`.bipul.passman.generator.StrengthLevel
import `in`.bipul.passman.vault.ItemType

// Indigo, with teal as the accent: PassManager's own Material 3 palette, for phones without Material You.
private val LightColors = lightColorScheme(
    primary = Color(0xFF4355B9), onPrimary = Color.White,
    primaryContainer = Color(0xFFDEE0FF), onPrimaryContainer = Color(0xFF00105C),
    secondary = Color(0xFF5B5D72), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E1F9), onSecondaryContainer = Color(0xFF181A2C),
    tertiary = Color(0xFF006A60), onTertiary = Color.White,
    tertiaryContainer = Color(0xFF74F8E5), onTertiaryContainer = Color(0xFF00201C),
    background = Color(0xFFFBF8FF), onBackground = Color(0xFF1B1B21),
    surface = Color(0xFFFBF8FF), onSurface = Color(0xFF1B1B21),
    surfaceVariant = Color(0xFFE3E1EC), onSurfaceVariant = Color(0xFF46464F),
    outline = Color(0xFF767680), outlineVariant = Color(0xFFC6C5D0),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF5F2FA),
    surfaceContainer = Color(0xFFEFEDF4), surfaceContainerHigh = Color(0xFFE9E7EF),
    surfaceContainerHighest = Color(0xFFE4E1E9),
    error = Color(0xFFBA1A1A), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFBAC3FF), onPrimary = Color(0xFF08218A),
    primaryContainer = Color(0xFF293CA0), onPrimaryContainer = Color(0xFFDEE0FF),
    secondary = Color(0xFFC4C5DD), onSecondary = Color(0xFF2D2F42),
    secondaryContainer = Color(0xFF434659), onSecondaryContainer = Color(0xFFE0E1F9),
    tertiary = Color(0xFF53DBC9), onTertiary = Color(0xFF003731),
    tertiaryContainer = Color(0xFF005048), onTertiaryContainer = Color(0xFF74F8E5),
    background = Color(0xFF121318), onBackground = Color(0xFFE4E1E9),
    surface = Color(0xFF121318), onSurface = Color(0xFFE4E1E9),
    surfaceVariant = Color(0xFF46464F), onSurfaceVariant = Color(0xFFC6C5D0),
    outline = Color(0xFF90909A), outlineVariant = Color(0xFF46464F),
    surfaceContainerLowest = Color(0xFF0D0E13), surfaceContainerLow = Color(0xFF1B1B21),
    surfaceContainer = Color(0xFF1F1F25), surfaceContainerHigh = Color(0xFF2A292F),
    surfaceContainerHighest = Color(0xFF34343A),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
)

/** Whether the app is currently dark (it can differ from the system with the Theme setting). */
val LocalDarkTheme = staticCompositionLocalOf { false }

@Composable
fun PassTheme(prefs: Preferences, content: @Composable () -> Unit) {
    val dark = when (prefs.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val colors = when {
        prefs.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    CompositionLocalProvider(LocalDarkTheme provides dark) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}

/** Soft, dimensional fills in the spirit of the app icon: lighter towards the top-left, deeper below. */
object Depth {
    private val tileColors = listOf(
        0xFF3F6DE0, 0xFF2E9E6A, 0xFFE0533F, 0xFFF08C2E, 0xFF8E44C8, 0xFF13998A,
        0xFF4250C8, 0xFFD6427A, 0xFF7A5A48, 0xFF4F6B7D, 0xFF0B98B5, 0xFF6EA83A,
    ).map(::Color)

    /** Each website (or name) keeps the same tile colour. */
    fun tileColor(key: String): Color = tileColors[(key.lowercase().hashCode() and Int.MAX_VALUE) % tileColors.size]

    fun typeColor(type: ItemType): Color = when (type) {
        ItemType.LOGIN -> Color(0xFF4F6BED)
        ItemType.NOTE -> Color(0xFFF2A93B)
        ItemType.CARD -> Color(0xFF13A08A)
        ItemType.IDENTITY -> Color(0xFFE8615A)
    }

    fun gradient(base: Color): Brush = Brush.linearGradient(
        listOf(lerp(base, Color.White, 0.30f), base, lerp(base, Color.Black, 0.16f)),
    )

    /** A glassy top highlight to lay over a gradient fill. */
    val gloss: Brush = Brush.verticalGradient(0f to Color.White.copy(alpha = 0.34f), 0.55f to Color.Transparent)

    fun strength(level: StrengthLevel): Color = when (level) {
        StrengthLevel.VERY_WEAK -> Color(0xFFD93025)
        StrengthLevel.WEAK -> Color(0xFFEA6A10)
        StrengthLevel.FAIR -> Color(0xFFE3A008)
        StrengthLevel.STRONG -> Color(0xFF1E9E4A)
        StrengthLevel.VERY_STRONG -> Color(0xFF0B8A6F)
    }

    val Success = Color(0xFF1E9E4A)
    val Warning = Color(0xFFE37400)
    val Danger = Color(0xFFD93025)
    val Star = Color(0xFFF4B400)

    /** Digits and symbols in generated passwords, so they're easy to tell apart. */
    val Digit = Color(0xFF2F7DE1)
    val Symbol = Color(0xFFD2486B)
}
