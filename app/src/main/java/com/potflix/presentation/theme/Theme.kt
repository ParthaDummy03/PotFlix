package com.potflix.presentation.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val DarkColorScheme = darkColorScheme(
    primary = PotFlixRed,
    secondary = PotFlixPurple,
    tertiary = PotFlixBlue,
    background = PotFlixDark,
    surface = PotFlixSurface,
    onPrimary = PotFlixTextBright,
    onSecondary = PotFlixTextBright,
    onTertiary = PotFlixTextBright,
    onBackground = PotFlixTextPrimary,
    onSurface = PotFlixTextPrimary,
)

private val WhiteColorScheme = lightColorScheme(
    primary = PotFlixRed,
    secondary = PotFlixPurple,
    tertiary = PotFlixBlue,
    background = Color(0xFFF5F6FC),
    surface = Color(0xFFFDFDFF),
    surfaceVariant = Color(0xFFE9EAF3),
    onPrimary = Color.White,
    onSecondary = Color.White,
    onTertiary = Color.White,
    onBackground = Color(0xFF171827),
    onSurface = Color(0xFF171827),
    onSurfaceVariant = Color(0xFF55586B)
)

@Composable
fun PousheTheme(
    mode: PousheThemeMode = PousheThemeMode.AMOLED,
    content: @Composable () -> Unit
) {
    val darkTheme = mode != PousheThemeMode.WHITE
    val colorScheme = when (mode) {
        PousheThemeMode.WHITE -> WhiteColorScheme
        PousheThemeMode.DARK -> DarkColorScheme
        PousheThemeMode.AMOLED -> darkColorScheme(
            primary = PotFlixRed,
            secondary = PotFlixPurple,
            tertiary = PotFlixBlue,
            background = Color.Black,
            surface = Color(0xFF050505),
            surfaceVariant = Color(0xFF111111),
            onPrimary = Color.White,
            onSecondary = Color.White,
            onTertiary = Color.White,
            onBackground = Color.White,
            onSurface = Color(0xFFF5F5F5),
            onSurfaceVariant = Color(0xFFBDBDBD)
        )
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
