package com.docuscan.pro

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// HTML version ke :root colors
private class Pal(
    val bg: Color, val ink: Color, val mute: Color, val surface: Color,
    val line: Color, val acc: Color, val on: Color, val bad: Color, val dark: Boolean
)

private val LightPal = Pal(
    bg = Color(0xFFF1F5F7), ink = Color(0xFF0E1A2B), mute = Color(0xFF5B6B7F),
    surface = Color(0xFFFFFFFF), line = Color(0x1A0E1A2B), acc = Color(0xFF0B8F83),
    on = Color(0xFFFFFFFF), bad = Color(0xFFC2410C), dark = false
)
private val DarkPal = Pal(
    bg = Color(0xFF0A1220), ink = Color(0xFFE8EEF5), mute = Color(0xFF8FA0B5),
    surface = Color(0xFF141D2C), line = Color(0x1FFFFFFF), acc = Color(0xFF2DD4BF),
    on = Color(0xFF04211D), bad = Color(0xFFFB923C), dark = true
)
private val GreenPal = Pal(
    bg = Color(0xFFEDF7EF), ink = Color(0xFF0F2A1A), mute = Color(0xFF4F6B58),
    surface = Color(0xFFFFFFFF), line = Color(0x240F4623), acc = Color(0xFF1E8E3E),
    on = Color(0xFFFFFFFF), bad = Color(0xFFB45309), dark = false
)
private val RedPal = Pal(
    bg = Color(0xFFFBEFEF), ink = Color(0xFF2B1212), mute = Color(0xFF7A5555),
    surface = Color(0xFFFFFFFF), line = Color(0x24781414), acc = Color(0xFFC62828),
    on = Color(0xFFFFFFFF), bad = Color(0xFF8A4B08), dark = false
)

private fun Pal.scheme(): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = acc, onPrimary = on,
        primaryContainer = acc.copy(alpha = .18f), onPrimaryContainer = ink,
        secondary = acc, onSecondary = on,
        secondaryContainer = acc.copy(alpha = .18f), onSecondaryContainer = ink,
        background = bg, onBackground = ink,
        surface = surface, onSurface = ink,
        surfaceVariant = line, onSurfaceVariant = mute,
        outline = line, error = bad
    )
}

private val DocShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

// index: 0 System, 1 Light, 2 Dark, 3 Green, 4 Red
@Composable
fun DocuScanTheme(themeIndex: Int, content: @Composable () -> Unit) {
    val pal = when (themeIndex) {
        1 -> LightPal
        2 -> DarkPal
        3 -> GreenPal
        4 -> RedPal
        else -> if (isSystemInDarkTheme()) DarkPal else LightPal
    }
    MaterialTheme(colorScheme = pal.scheme(), shapes = DocShapes, content = content)
}
