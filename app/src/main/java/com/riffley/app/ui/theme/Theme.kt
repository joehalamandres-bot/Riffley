package com.riffley.app.ui.theme

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Colours. Sizes, spacing, shapes and font sizes are in Tokens.kt.
val Background = Color(0xFF14121A)
val Surface = Color(0xFF201D28)
val SurfaceHigh = Color(0xFF2B2735)
val Accent = Color(0xFFFF7A3D)     // beat 1, record
val Beat = Color(0xFF4FD1C5)       // other beats, playback
val RecordRed = Color(0xFFFF4D5E)
val TextDim = Color(0xFFA59FB3)
val MuteOn = Color(0xFFFFC857)     // a lit M (mute) button

private val colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF1B0F08),
    secondary = Beat,
    onSecondary = Color(0xFF06201D),
    background = Background,
    onBackground = Color(0xFFF2EFF7),
    surface = Surface,
    onSurface = Color(0xFFF2EFF7),
    surfaceVariant = SurfaceHigh,
    onSurfaceVariant = TextDim,
    error = RecordRed,
)

@Composable
fun RiffleyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors) {
        ProvideTextStyle(LocalTextStyle.current.copy(fontFamily = RiffleyFonts.body), content = content)
    }
}
