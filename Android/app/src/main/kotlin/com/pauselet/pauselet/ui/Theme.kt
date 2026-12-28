package com.pauselet.pauselet.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.pauselet.core.Priority

/** Pauselet's teal, as a full Material scheme with text contrast to spare. */
private val lightColors = lightColorScheme(
    primary = Color(0xFF00695F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFBDECE3),
    onPrimaryContainer = Color(0xFF00201C),
    secondary = Color(0xFF4A635F),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCE8E2),
    onSecondaryContainer = Color(0xFF05201C),
    tertiary = Color(0xFF3F5F90),
    onTertiary = Color.White,
    background = Color(0xFFF6FAF9),
    onBackground = Color(0xFF171D1B),
    surface = Color(0xFFF6FAF9),
    onSurface = Color(0xFF171D1B),
    surfaceVariant = Color(0xFFDAE5E1),
    onSurfaceVariant = Color(0xFF3F4947),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF0F5F3),
    surfaceContainer = Color(0xFFEAEFED),
    surfaceContainerHigh = Color(0xFFE4E9E7),
    surfaceContainerHighest = Color(0xFFDEE4E1),
    outline = Color(0xFF6F7976),
    outlineVariant = Color(0xFFBEC9C5),
    error = Color(0xFFBA1A1A),
)

private val darkColors = darkColorScheme(
    primary = Color(0xFF6BD9C7),
    onPrimary = Color(0xFF003730),
    primaryContainer = Color(0xFF005047),
    onPrimaryContainer = Color(0xFFBDECE3),
    secondary = Color(0xFFB1CCC6),
    onSecondary = Color(0xFF1C3531),
    secondaryContainer = Color(0xFF334B47),
    onSecondaryContainer = Color(0xFFCCE8E2),
    tertiary = Color(0xFFA9C7FF),
    onTertiary = Color(0xFF08305F),
    background = Color(0xFF0F1514),
    onBackground = Color(0xFFDEE4E1),
    surface = Color(0xFF0F1514),
    onSurface = Color(0xFFDEE4E1),
    surfaceVariant = Color(0xFF3F4947),
    onSurfaceVariant = Color(0xFFBEC9C5),
    surfaceContainerLowest = Color(0xFF0A0F0E),
    surfaceContainerLow = Color(0xFF171D1B),
    surfaceContainer = Color(0xFF1B211F),
    surfaceContainerHigh = Color(0xFF252B2A),
    surfaceContainerHighest = Color(0xFF303634),
    outline = Color(0xFF899390),
    outlineVariant = Color(0xFF3F4947),
)

@Composable
fun PauseletTheme(isDark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isDark) darkColors else lightColors, content = content)

/** Colours with a meaning of their own, the same on every platform. */
object Tint {
    /**
     * The tier's colour, used everywhere a tier is shown: a blue dot in the
     * list means a blue icon when it fires.
     */
    fun of(priority: Priority): Color = when (priority) {
        Priority.SUBTLE -> Color(0xFF5CB8AB)
        Priority.NORMAL -> Color(0xFF0A84FF)
        Priority.IMPORTANT -> Color(0xFFFF9500)
        Priority.CRITICAL -> Color(0xFFFF3B30)
    }

    /** Orange for text: "not allowed", "due", a caution under a setting. */
    val caution: Color
        @Composable @ReadOnlyComposable
        get() = if (isSystemInDarkTheme()) Color(0xFFFFB77C) else Color(0xFF9A4B00)

    val success: Color
        @Composable @ReadOnlyComposable
        get() = if (isSystemInDarkTheme()) Color(0xFF7BD88F) else Color(0xFF1B6E34)
}
