package com.riffley.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Ink, paper and indicators shared by the recorder and future song screens.
val Background = Color(0xFF062D23)
val Surface = Color(0xFF0D392D)
val SurfaceHigh = Color(0xFF194638)
val Cream = Color(0xFFFFF3D9)
val TextDim = Color(0xFFD4E5CE)
val Accent = Color(0xFFFFD05A)
val Beat = Color(0xFFBBE2A1)
val RecordRed = Color(0xFFFF795C)
val MuteOn = Accent
val CutHandle = Color(0xFFFF9E48)

private val colors = darkColorScheme(
    primary = Accent, onPrimary = Background,
    primaryContainer = SurfaceHigh, onPrimaryContainer = Cream,
    secondary = Beat, onSecondary = Background,
    secondaryContainer = Beat, onSecondaryContainer = Background,
    background = Background, onBackground = Cream,
    surface = Surface, onSurface = Cream,
    surfaceVariant = SurfaceHigh, onSurfaceVariant = TextDim,
    surfaceContainer = Surface, surfaceContainerHigh = SurfaceHigh,
    surfaceContainerHighest = SurfaceHigh, surfaceTint = Beat,
    outline = Color(0xFF91AE94), outlineVariant = Color(0xFF627F6B),
    inverseSurface = Cream, inverseOnSurface = Background,
    inversePrimary = SurfaceHigh,
    error = RecordRed, onError = Background,
)

private val type = Typography(
    bodyLarge = TextStyle(fontFamily = RiffleyFonts.body, fontSize = FontSizes.body, lineHeight = 22.sp),
    labelLarge = TextStyle(fontFamily = RiffleyFonts.body, fontSize = FontSizes.small, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontFamily = RiffleyFonts.display, fontSize = FontSizes.title, fontWeight = FontWeight.Bold),
)

private val shapes = Shapes(
    small = RiffleyShapes.badge,
    medium = RiffleyShapes.panel,
    large = RiffleyShapes.card,
)

@Composable
fun RiffleyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = type, shapes = shapes, content = content)
}
