package app.unfeed.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.unfeed.data.ThemeMode

private val dark = darkColorScheme(
    primary = Color(0xFFB4A1FF), onPrimary = Color(0xFF21104F), primaryContainer = Color(0xFF4B3A8C), onPrimaryContainer = Color(0xFFEAE3FF),
    secondary = Color(0xFFC9C3DC), onSecondary = Color(0xFF312D41), secondaryContainer = Color(0xFF2A2738), onSecondaryContainer = Color(0xFFE6E0F9),
    tertiary = Color(0xFFD48FC4), background = Color(0xFF0E1014), onBackground = Color(0xFFF1F0F5), surface = Color(0xFF0E1014), onSurface = Color(0xFFF1F0F5),
    onSurfaceVariant = Color(0xFFA5A4AE), surfaceVariant = Color(0xFF24262D), outline = Color(0xFF7C7B86), outlineVariant = Color(0xFF26282F),
    surfaceContainerLowest = Color(0xFF0A0B0E), surfaceContainerLow = Color(0xFF14161B), surfaceContainer = Color(0xFF191B21),
    surfaceContainerHigh = Color(0xFF22242B), surfaceContainerHighest = Color(0xFF2B2D35), error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF5C1A1B), onErrorContainer = Color(0xFFFFDAD6),
)
private val light = lightColorScheme(
    primary = Color(0xFF6246C9), onPrimary = Color.White, primaryContainer = Color(0xFFE8DFFF), onPrimaryContainer = Color(0xFF1E0A5E),
    secondary = Color(0xFF605B71), secondaryContainer = Color(0xFFEAE5F6), onSecondaryContainer = Color(0xFF1D192B), tertiary = Color(0xFFA9488F),
    background = Color(0xFFFBFAFF), onBackground = Color(0xFF1B1A20), surface = Color(0xFFFBFAFF), onSurface = Color(0xFF1B1A20),
    onSurfaceVariant = Color(0xFF5F5D69), surfaceVariant = Color(0xFFE9E7F0), outline = Color(0xFF7A7885), outlineVariant = Color(0xFFE2E0E9),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF6F4FB), surfaceContainer = Color(0xFFF1EFF7),
    surfaceContainerHigh = Color(0xFFEBE9F2), surfaceContainerHighest = Color(0xFFE5E3EC),
)

private val type = Typography().let {
    it.copy(
        headlineLarge = it.headlineLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
        titleLarge = it.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = it.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        bodyLarge = it.bodyLarge.copy(letterSpacing = 0.sp),
        bodyMedium = it.bodyMedium.copy(letterSpacing = 0.sp),
    )
}

@Composable
fun isDark(mode: ThemeMode) = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }

@Composable
fun UnfeedTheme(mode: ThemeMode = ThemeMode.SYSTEM, dynamic: Boolean = false, content: @Composable () -> Unit) {
    val isDark = isDark(mode)
    val context = LocalContext.current
    val colors = when {
        dynamic && Build.VERSION.SDK_INT >= 31 -> if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        isDark -> dark
        else -> light
    }
    MaterialTheme(colors, Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(24.dp)), type, content)
}
