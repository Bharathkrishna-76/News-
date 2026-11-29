package com.example.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// Primary Brand - Electric Indigo & Google Blue
val PrimaryIndigo = Color(0xFF4F46E5)
val PrimaryIndigoLight = Color(0xFF818CF8)
val PrimaryBlue = Color(0xFF1A73E8) // Google News signature blue
val SecondaryTeal = Color(0xFF0D9488)
val SecondaryTealLight = Color(0xFF14B8A6)
val AccentAmber = Color(0xFFF59E0B)
val AccentRose = Color(0xFFF43F5E)

// Deep Luxury Dark Surface Palette
val BackgroundDark = Color(0xFF0B0F19) // Rich obsidian dark
val SurfaceDark = Color(0xFF151C2C) // Clean elevated slate card
val SurfaceVariantDark = Color(0xFF1E283D) // Subtle container
val SurfaceGlassDark = Color(0xE6151C2C)
val OnSurfaceDark = Color(0xFFF8FAFC)
val OnSurfaceVariantDark = Color(0xFF94A3B8)

// Crisp Light Surface Palette
val BackgroundLight = Color(0xFFF6F8FA) // Google News subtle off-white
val SurfaceLight = Color(0xFFFFFFFF)
val SurfaceVariantLight = Color(0xFFEEF2F6)
val SurfaceGlassLight = Color(0xF2FFFFFF)
val OnSurfaceLight = Color(0xFF0F172A)
val OnSurfaceVariantLight = Color(0xFF64748B)

// Status & Accents
val BreakingRed = Color(0xFFEF4444)
val BreakingRedGlow = Color(0x33EF4444)
val LiveBroadcastRed = Color(0xFFE11D48)
val SuccessGreen = Color(0xFF10B981)
val VideoPlayRed = Color(0xFFFF0000) // YouTube brand red

// Gradients
val HeroGradient = Brush.horizontalGradient(
    listOf(Color(0xFF4F46E5), Color(0xFF7C3AED), Color(0xFFDB2777))
)

val CardShineGradient = Brush.linearGradient(
    listOf(Color.White.copy(alpha = 0.08f), Color.Transparent)
)

val TopBarGradient = Brush.verticalGradient(
    listOf(Color(0xFF4F46E5).copy(alpha = 0.08f), Color.Transparent)
)

val CardGlassBorder = Color(0xFF38BDF8).copy(alpha = 0.15f)
val DarkGlassBorder = Color(0xFF94A3B8).copy(alpha = 0.12f)

// Splash Broadcast Backdrop Palette (matches adaptive launcher icon #1D1A4F)
val SplashBackdropTop = Color(0xFF1D1A4F)
val SplashBackdropMid = Color(0xFF13133A)
val SplashSkylineColor = Color(0xFF282566)
val SplashWindowGlow = Color(0xFF38BDF8)


