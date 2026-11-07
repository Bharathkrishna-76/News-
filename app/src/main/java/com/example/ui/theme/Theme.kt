package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme =
    darkColorScheme(
        primary = PrimaryIndigo,
        secondary = SecondaryTeal,
        tertiary = AccentAmber,
        background = BackgroundDark,
        surface = SurfaceDark,
        surfaceVariant = SurfaceVariantDark,
        onSurface = OnSurfaceDark,
        onPrimary = OnSurfaceDark,
        onSecondary = OnSurfaceDark
    )

private val LightColorScheme =
    lightColorScheme(
        primary = PrimaryIndigo,
        secondary = SecondaryTeal,
        tertiary = AccentAmber,
        background = BackgroundLight,
        surface = SurfaceLight,
        surfaceVariant = SurfaceVariantLight,
        onSurface = OnSurfaceLight,
        onPrimary = SurfaceLight,
        onSecondary = SurfaceLight
    )

@Composable
fun CityVoiceTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme =
        when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                val context = LocalContext.current
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            darkTheme -> DarkColorScheme
            else -> LightColorScheme
        }

    MaterialTheme(colorScheme = colorScheme, typography = Typography, content = content)
}
