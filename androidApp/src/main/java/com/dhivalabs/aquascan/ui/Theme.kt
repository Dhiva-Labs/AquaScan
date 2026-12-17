// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dhivalabs.aquascan.Accent
import com.dhivalabs.aquascan.AppSettings
import com.dhivalabs.aquascan.ThemeMode

val dynamicColorAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun isDarkTheme(settings: AppSettings): Boolean = when (settings.theme) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

/**
 * Material You colours when the user wants them (Android 12+), otherwise a
 * scheme built from the chosen accent. Optional pure black for OLED screens.
 */
@Composable
fun AquaScanTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = isDarkTheme(settings)
    var scheme = if (settings.dynamicColor && dynamicColorAvailable) {
        val ctx = LocalContext.current
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else {
        accentScheme(settings.accent, dark)
    }
    if (dark && settings.pureBlack) scheme = scheme.blackened()
    MaterialTheme(colorScheme = scheme, shapes = AppShapes, content = content)
}

private fun mix(top: Color, alpha: Float, bottom: Color) = top.copy(alpha = alpha).compositeOver(bottom)

fun accentScheme(accent: Accent, dark: Boolean): ColorScheme {
    val main = Color(accent.light)
    val soft = Color(accent.dark)
    return if (dark) {
        val base = Color(0xFF111416)
        darkColorScheme(
            primary = soft,
            onPrimary = mix(main, 0.9f, Color.Black),
            primaryContainer = mix(main, 0.75f, Color.Black),
            onPrimaryContainer = mix(soft, 0.35f, Color.White),
            secondary = mix(soft, 0.6f, Color(0xFFC4C8CC)),
            secondaryContainer = mix(main, 0.35f, base),
            onSecondaryContainer = mix(soft, 0.3f, Color.White),
            tertiary = mix(soft, 0.5f, Color(0xFFE8C8A0)),
            background = base,
            surface = base,
            surfaceContainerLowest = mix(soft, 0.02f, Color(0xFF0C0F10)),
            surfaceContainerLow = mix(soft, 0.04f, Color(0xFF181C1E)),
            surfaceContainer = mix(soft, 0.06f, Color(0xFF1C2022)),
            surfaceContainerHigh = mix(soft, 0.08f, Color(0xFF262B2D)),
            surfaceContainerHighest = mix(soft, 0.10f, Color(0xFF313638)),
            surfaceVariant = mix(soft, 0.10f, Color(0xFF3A3F42)),
        )
    } else {
        val base = mix(main, 0.03f, Color(0xFFFBFCFD))
        lightColorScheme(
            primary = main,
            onPrimary = Color.White,
            primaryContainer = mix(main, 0.18f, Color.White),
            onPrimaryContainer = mix(main, 0.9f, Color.Black),
            secondary = mix(main, 0.55f, Color(0xFF55606A)),
            secondaryContainer = mix(main, 0.12f, Color.White),
            onSecondaryContainer = mix(main, 0.6f, Color(0xFF1A1F24)),
            tertiary = mix(main, 0.4f, Color(0xFF7A5A30)),
            background = base,
            surface = base,
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = mix(main, 0.04f, Color(0xFFF6F8F9)),
            surfaceContainer = mix(main, 0.06f, Color(0xFFF0F3F4)),
            surfaceContainerHigh = mix(main, 0.08f, Color(0xFFEAEEEF)),
            surfaceContainerHighest = mix(main, 0.10f, Color(0xFFE4E8EA)),
            surfaceVariant = mix(main, 0.08f, Color(0xFFE1E5E7)),
        )
    }
}

private fun ColorScheme.blackened(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0B0C),
    surfaceContainer = Color(0xFF101112),
    surfaceContainerHigh = Color(0xFF17181A),
    surfaceContainerHighest = Color(0xFF1E2022),
)
