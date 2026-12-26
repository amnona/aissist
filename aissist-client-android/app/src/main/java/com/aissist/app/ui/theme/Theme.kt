package com.aissist.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// A warm "morning paper" palette: ink indigo, sunrise amber, sea teal on cream.
private val LightColors = lightColorScheme(
    primary = Color(0xFF4A3FB0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE5DEFF),
    onPrimaryContainer = Color(0xFF170A64),
    secondary = Color(0xFF8A5100),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDCBC),
    onSecondaryContainer = Color(0xFF2C1600),
    tertiary = Color(0xFF006A66),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC8F1EC),
    onTertiaryContainer = Color(0xFF00201F),
    background = Color(0xFFFBF7F2),
    onBackground = Color(0xFF1C1B20),
    surface = Color(0xFFFBF7F2),
    onSurface = Color(0xFF1C1B20),
    surfaceVariant = Color(0xFFE8E1EC),
    onSurfaceVariant = Color(0xFF4A4552),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFCF8),
    surfaceContainer = Color(0xFFF4EFEA),
    surfaceContainerHigh = Color(0xFFEEE9E4),
    surfaceContainerHighest = Color(0xFFE8E3DE),
    outline = Color(0xFF7B7583),
    outlineVariant = Color(0xFFCCC4D2),
    error = Color(0xFFBA1A1A),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFC8BFFF),
    onPrimary = Color(0xFF2A1C8C),
    primaryContainer = Color(0xFF3F33A0),
    onPrimaryContainer = Color(0xFFE5DEFF),
    secondary = Color(0xFFFFB86E),
    onSecondary = Color(0xFF492900),
    secondaryContainer = Color(0xFF693C00),
    onSecondaryContainer = Color(0xFFFFDCBC),
    tertiary = Color(0xFF80D5CF),
    onTertiary = Color(0xFF003734),
    tertiaryContainer = Color(0xFF00504D),
    onTertiaryContainer = Color(0xFFC8F1EC),
    background = Color(0xFF13121C),
    onBackground = Color(0xFFE6E1E9),
    surface = Color(0xFF13121C),
    onSurface = Color(0xFFE6E1E9),
    surfaceVariant = Color(0xFF494551),
    onSurfaceVariant = Color(0xFFCAC4D0),
    surfaceContainerLowest = Color(0xFF0E0D16),
    surfaceContainerLow = Color(0xFF1B1A25),
    surfaceContainer = Color(0xFF201E2A),
    surfaceContainerHigh = Color(0xFF2A2834),
    surfaceContainerHighest = Color(0xFF35333F),
    outline = Color(0xFF948F9A),
    outlineVariant = Color(0xFF494551),
)

private val base = Typography()
private val Serif = FontFamily.Serif

val AissistTypography = base.copy(
    displaySmall = base.displaySmall.copy(fontFamily = Serif, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    headlineMedium = base.headlineMedium.copy(fontFamily = Serif, fontWeight = FontWeight.SemiBold),
    headlineSmall = base.headlineSmall.copy(fontFamily = Serif, fontWeight = FontWeight.SemiBold, lineHeight = 32.sp),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, lineHeight = 27.sp),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelSmall = base.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp),
)

@Composable
fun AissistTheme(dark: Boolean = isSystemInDarkTheme(), dynamic: Boolean = true, content: @Composable () -> Unit) {
    val colors = when {
        dynamic && Build.VERSION.SDK_INT >= 31 -> {
            val ctx = LocalContext.current
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        dark -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, typography = AissistTypography, content = content)
}
