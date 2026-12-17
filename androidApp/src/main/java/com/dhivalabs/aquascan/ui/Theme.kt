// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.dhivalabs.aquascan.Accent
import com.dhivalabs.aquascan.AppSettings
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ThemeMode

val dynamicColorAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

// Palette: cool paper and deep ink, with one tide colour. Amber is kept for
// the single moment that matters most: the camera locking onto a page.
object Tide {
    val Paper = Color(0xFFF3F6F5)
    val Ink = Color(0xFF0E2430)
    val Current = Color(0xFF0A7C80)
    val Shallow = Color(0xFFD2ECE9)
    val Abyss = Color(0xFF061217)
    val Glow = Color(0xFF63D3CE)
    val Buoy = Color(0xFFF2A93B)
}

// Motion: one family of curves and springs for the whole app, so every
// movement feels like the same material.
object Motion {
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    fun <T> snappy() = spring<T>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
    fun <T> bouncy() = spring<T>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
    val offset = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset(1, 1))
}

@OptIn(ExperimentalTextApi::class)
private fun instrument(weight: Int, width: Float = 100f) = Font(
    R.font.instrument_sans,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)),
)

/** Instrument Sans, upright widths for reading. */
val Instrument = FontFamily(instrument(400), instrument(500), instrument(600), instrument(700))

/** Instrument Sans condensed, for titles: compact and upright like a label on a folder. */
val InstrumentCondensed = FontFamily(instrument(500, 80f), instrument(600, 80f), instrument(700, 80f))

private val AppType = Typography().let { t ->
    fun TextStyle.body() = copy(fontFamily = Instrument)
    t.copy(
        displaySmall = TextStyle(fontFamily = InstrumentCondensed, fontWeight = FontWeight(600), fontSize = 40.sp, lineHeight = 44.sp, letterSpacing = (-0.02).em),
        headlineLarge = TextStyle(fontFamily = InstrumentCondensed, fontWeight = FontWeight(600), fontSize = 34.sp, lineHeight = 38.sp, letterSpacing = (-0.015).em),
        headlineMedium = TextStyle(fontFamily = InstrumentCondensed, fontWeight = FontWeight(600), fontSize = 28.sp, lineHeight = 32.sp, letterSpacing = (-0.01).em),
        headlineSmall = TextStyle(fontFamily = InstrumentCondensed, fontWeight = FontWeight(600), fontSize = 24.sp, lineHeight = 28.sp),
        titleLarge = TextStyle(fontFamily = Instrument, fontWeight = FontWeight(600), fontSize = 20.sp, lineHeight = 26.sp),
        titleMedium = TextStyle(fontFamily = Instrument, fontWeight = FontWeight(600), fontSize = 16.sp, lineHeight = 22.sp),
        titleSmall = TextStyle(fontFamily = Instrument, fontWeight = FontWeight(600), fontSize = 14.sp, lineHeight = 19.sp),
        bodyLarge = t.bodyLarge.body(),
        bodyMedium = t.bodyMedium.body(),
        bodySmall = t.bodySmall.body(),
        labelLarge = t.labelLarge.copy(fontFamily = Instrument, fontWeight = FontWeight(600)),
        labelMedium = t.labelMedium.copy(fontFamily = Instrument, fontWeight = FontWeight(500)),
        labelSmall = t.labelSmall.copy(fontFamily = Instrument, fontWeight = FontWeight(500)),
        displayLarge = t.displayLarge.copy(fontFamily = InstrumentCondensed),
        displayMedium = t.displayMedium.copy(fontFamily = InstrumentCondensed),
    )
}

// Radii follow what a thing is: paper stays nearly square, controls are
// pills, sheets and panels are soft.
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

/** Corner radius of a scanned page: paper, not a card. */
val PaperShape = RoundedCornerShape(3.dp)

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
    MaterialTheme(colorScheme = scheme, shapes = AppShapes, typography = AppType, content = content)
}

private fun mix(top: Color, alpha: Float, bottom: Color) = top.copy(alpha = alpha).compositeOver(bottom)

fun accentScheme(accent: Accent, dark: Boolean): ColorScheme {
    val main = Color(accent.light)
    val soft = Color(accent.dark)
    return if (dark) {
        val base = mix(soft, 0.03f, Tide.Abyss)
        darkColorScheme(
            primary = soft,
            onPrimary = mix(main, 0.85f, Color.Black),
            primaryContainer = mix(main, 0.55f, Tide.Abyss),
            onPrimaryContainer = mix(soft, 0.3f, Color.White),
            secondary = mix(soft, 0.55f, Color(0xFFB9C6CA)),
            secondaryContainer = mix(soft, 0.16f, Color(0xFF15252B)),
            onSecondaryContainer = mix(soft, 0.25f, Color.White),
            tertiary = Tide.Buoy,
            background = base,
            surface = base,
            onSurface = Color(0xFFE3ECEE),
            onSurfaceVariant = Color(0xFF9EB0B5),
            surfaceContainerLowest = mix(soft, 0.02f, Color(0xFF030B0E)),
            surfaceContainerLow = mix(soft, 0.04f, Color(0xFF0D1B21)),
            surfaceContainer = mix(soft, 0.05f, Color(0xFF112127)),
            surfaceContainerHigh = mix(soft, 0.07f, Color(0xFF182A31)),
            surfaceContainerHighest = mix(soft, 0.09f, Color(0xFF20343C)),
            surfaceVariant = mix(soft, 0.09f, Color(0xFF20343C)),
            outline = Color(0xFF4F646B),
            outlineVariant = Color(0xFF263A41),
        )
    } else {
        val base = mix(main, 0.025f, Tide.Paper)
        lightColorScheme(
            primary = main,
            onPrimary = Color.White,
            primaryContainer = mix(main, 0.16f, Color.White),
            onPrimaryContainer = mix(main, 0.6f, Tide.Ink),
            secondary = mix(main, 0.45f, Color(0xFF4B5D64)),
            secondaryContainer = mix(main, 0.11f, Color.White),
            onSecondaryContainer = mix(main, 0.4f, Tide.Ink),
            tertiary = Color(0xFFB8741A),
            background = base,
            surface = base,
            onSurface = Tide.Ink,
            onSurfaceVariant = Color(0xFF52666D),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = mix(main, 0.025f, Color(0xFFFAFCFB)),
            surfaceContainer = mix(main, 0.04f, Color(0xFFEEF3F2)),
            surfaceContainerHigh = mix(main, 0.06f, Color(0xFFE7EEED)),
            surfaceContainerHighest = mix(main, 0.08f, Color(0xFFE0E8E7)),
            surfaceVariant = mix(main, 0.07f, Color(0xFFE0E8E7)),
            outline = Color(0xFF8197A0),
            outlineVariant = Color(0xFFD3DEDD),
        )
    }
}

private fun ColorScheme.blackened(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF080B0C),
    surfaceContainer = Color(0xFF0D1113),
    surfaceContainerHigh = Color(0xFF141A1C),
    surfaceContainerHighest = Color(0xFF1B2326),
)
