// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dhivalabs.aquascan.Accent
import com.dhivalabs.aquascan.AppSettings
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ThemeMode

// "Sunlit Vellum & Calm Water": a high-contrast Material 3 system for two
// extremes, bright outdoor sun and a dim room at 2 AM, that stays cheap to
// draw on 2-3 GB phones (no blur, no shadows in scrolling lists).

val dynamicColorAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Colours outside the Material roles: the camera and the paper itself. */
@Immutable
data class AquaSemanticColors(
    val cameraScrimDark: Color = Color(0xFF070C0E),
    val captureEdgeReady: Color = Color(0xFF5AD8DC),
    val captureEdgeLock: Color = Color(0xFFFFB951),
    val captureSuccess: Color = Color(0xFF5EE2A0),
    val paperSheet: Color = Color(0xFFFFFFFF),
    val paperHairline: Color = Color(0xFFCBD5D5),
)

val LocalAquaColors = staticCompositionLocalOf { AquaSemanticColors() }

/** Shorthand: `Aqua.colors.paperHairline`. */
object Aqua {
    val colors: AquaSemanticColors
        @Composable get() = LocalAquaColors.current
}

object Motion {
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    fun <T> press() = spring<T>(dampingRatio = 0.65f, stiffness = 900f)
    fun <T> stackBump() = spring<T>(dampingRatio = 0.55f, stiffness = 650f)
    fun <T> swatchLift() = spring<T>(dampingRatio = 0.72f, stiffness = 700f)
    fun <T> bouncy() = spring<T>(dampingRatio = 0.72f, stiffness = 700f)
    val reorder = spring(dampingRatio = 0.8f, stiffness = 450f, visibilityThreshold = IntOffset(1, 1))

    const val ScreenEnterMs = 300
    const val ScreenExitMs = 250
    const val CameraOpenMs = 280
    const val CameraCloseMs = 220
    const val FilterCrossfadeMs = 200
    const val CaptureFlightMs = 340
    const val CaptureFlashMs = 90
}

@OptIn(ExperimentalTextApi::class)
private fun instrument(weight: Int, width: Float) = Font(
    R.font.instrument_sans,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)),
)

/** Instrument Sans at regular width, for reading. */
val Instrument = FontFamily(instrument(400, 100f), instrument(500, 100f), instrument(600, 100f), instrument(700, 100f))

/** Slightly narrowed (wdth 88) for large titles: a drafting-label silhouette that still fits long translations. */
val InstrumentTitle = FontFamily(instrument(500, 88f), instrument(600, 88f), instrument(700, 88f))
private val InstrumentTitleBar = FontFamily(instrument(600, 94f), instrument(700, 94f))

/** Tabular figures, so counters like "Page 3 of 8" don't jitter as digits change. */
const val Tnum = "tnum"

// Tamil vowel signs and Devanagari matras need room: keep font padding on.
private val Padded = PlatformTextStyle(includeFontPadding = true)

private fun style(family: FontFamily, size: Int, weight: Int, line: Int, tracking: Float) = TextStyle(
    fontFamily = family,
    fontWeight = FontWeight(weight),
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.sp,
    platformStyle = Padded,
)

private val AppType = Typography(
    displaySmall = style(InstrumentTitle, 36, 600, 44, -0.5f),
    headlineLarge = style(InstrumentTitle, 30, 600, 38, -0.4f),
    headlineMedium = style(InstrumentTitle, 26, 600, 34, -0.3f),
    headlineSmall = style(InstrumentTitle, 22, 600, 30, -0.2f),
    titleLarge = style(InstrumentTitleBar, 20, 600, 28, -0.1f),
    titleMedium = style(Instrument, 16, 600, 24, 0f),
    titleSmall = style(Instrument, 14, 600, 20, 0.1f),
    bodyLarge = style(Instrument, 16, 400, 25, 0.15f),
    bodyMedium = style(Instrument, 14, 400, 21, 0.15f),
    bodySmall = style(Instrument, 12, 400, 18, 0.2f).copy(fontFeatureSettings = Tnum),
    labelLarge = style(Instrument, 14, 600, 20, 0.1f).copy(fontFeatureSettings = Tnum),
    labelMedium = style(Instrument, 12, 500, 16, 0.25f).copy(fontFeatureSettings = Tnum),
    labelSmall = style(Instrument, 11, 600, 14, 0.4f).copy(fontFeatureSettings = Tnum),
)

// Two shape grammars: cut paper (4 dp) for documents, fluid chrome for controls.
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** A scanned page or document: cut paper. */
val PaperShape = RoundedCornerShape(4.dp)

/** Bottom trays and docks: rounded on top only. */
val TrayShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

@Composable
fun isDarkTheme(settings: AppSettings): Boolean = when (settings.theme) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
fun AquaScanTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = isDarkTheme(settings)
    var scheme = if (settings.dynamicColor && dynamicColorAvailable) {
        val ctx = LocalContext.current
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else {
        accentScheme(settings.accent, dark)
    }
    val black = dark && settings.pureBlack
    if (black) scheme = scheme.withPureBlackOled()
    val semantic = AquaSemanticColors(
        paperHairline = when {
            black -> Color(0xFF2D3B3F)
            dark -> Color(0xFF364649)
            else -> Color(0xFFCBD5D5)
        },
    )
    CompositionLocalProvider(LocalAquaColors provides semantic) {
        MaterialTheme(colorScheme = scheme, shapes = AppShapes, typography = AppType, content = content)
    }
}

private val Light = lightColorScheme(
    primary = Color(0xFF006B6F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFB2EFF1),
    onPrimaryContainer = Color(0xFF002022),
    secondary = Color(0xFF486365),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCBE8EA),
    onSecondaryContainer = Color(0xFF041F21),
    tertiary = Color(0xFF945400),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDDB8),
    onTertiaryContainer = Color(0xFF301800),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF4F6F5),
    onBackground = Color(0xFF121D1E),
    surface = Color(0xFFF4F6F5),
    onSurface = Color(0xFF121D1E),
    surfaceVariant = Color(0xFFDCE4E4),
    onSurfaceVariant = Color(0xFF3E4C4D),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEDF1F0),
    surfaceContainer = Color(0xFFE7ECEB),
    surfaceContainerHigh = Color(0xFFE1E7E6),
    surfaceContainerHighest = Color(0xFFD8E0DF),
    outline = Color(0xFF6D7C7D),
    outlineVariant = Color(0xFFBFC9C9),
    inverseSurface = Color(0xFF253233),
    inverseOnSurface = Color(0xFFECF2F2),
    inversePrimary = Color(0xFF5AD8DC),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF5AD8DC),
    onPrimary = Color(0xFF003638),
    primaryContainer = Color(0xFF004F52),
    onPrimaryContainer = Color(0xFFB2EFF1),
    secondary = Color(0xFFB0CCCE),
    onSecondary = Color(0xFF1A3436),
    secondaryContainer = Color(0xFF304B4D),
    onSecondaryContainer = Color(0xFFCBE8EA),
    tertiary = Color(0xFFFFB951),
    onTertiary = Color(0xFF462700),
    tertiaryContainer = Color(0xFF663B00),
    onTertiaryContainer = Color(0xFFFFDDB8),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0D1517),
    onBackground = Color(0xFFDFE8E9),
    surface = Color(0xFF0D1517),
    onSurface = Color(0xFFDFE8E9),
    surfaceVariant = Color(0xFF243234),
    onSurfaceVariant = Color(0xFF9EB0B2),
    surfaceContainerLowest = Color(0xFF080E10),
    surfaceContainerLow = Color(0xFF131D20),
    surfaceContainer = Color(0xFF182327),
    surfaceContainerHigh = Color(0xFF202D31),
    surfaceContainerHighest = Color(0xFF29373C),
    outline = Color(0xFF6E8183),
    outlineVariant = Color(0xFF2E3E41),
    inverseSurface = Color(0xFFDFE8E9),
    inverseOnSurface = Color(0xFF172224),
    inversePrimary = Color(0xFF006B6F),
)

/** The accent-dependent roles; everything else comes from the base scheme. */
private class Roles(
    val primary: Long, val onPrimary: Long, val primaryContainer: Long, val onPrimaryContainer: Long,
    val secondary: Long, val onSecondary: Long, val secondaryContainer: Long, val onSecondaryContainer: Long,
    val inversePrimary: Long,
)

private val AccentRoles: Map<Accent, Pair<Roles, Roles>> = mapOf(
    Accent.AQUA to (Roles(0xFF006B6F, 0xFFFFFFFF, 0xFFB2EFF1, 0xFF002022, 0xFF486365, 0xFFFFFFFF, 0xFFCBE8EA, 0xFF041F21, 0xFF5AD8DC) to Roles(0xFF5AD8DC, 0xFF003638, 0xFF004F52, 0xFFB2EFF1, 0xFFB0CCCE, 0xFF1A3436, 0xFF304B4D, 0xFFCBE8EA, 0xFF006B6F)),
    Accent.OCEAN to (Roles(0xFF1B5AA6, 0xFFFFFFFF, 0xFFD5E3FF, 0xFF001B3E, 0xFF525F70, 0xFFFFFFFF, 0xFFD6E3F7, 0xFF0F1C2B, 0xFFA6C8FF) to Roles(0xFFA6C8FF, 0xFF003063, 0xFF00448A, 0xFFD5E3FF, 0xFFBAC7DB, 0xFF243140, 0xFF3B4858, 0xFFD6E3F7, 0xFF1B5AA6)),
    Accent.FOREST to (Roles(0xFF1D6D3B, 0xFFFFFFFF, 0xFFB7F1C2, 0xFF00210E, 0xFF4E6353, 0xFFFFFFFF, 0xFFD1E8D5, 0xFF0C1F13, 0xFF89D99B) to Roles(0xFF89D99B, 0xFF00391B, 0xFF005228, 0xFFB7F1C2, 0xFFB5CCB9, 0xFF213527, 0xFF374B3D, 0xFFD1E8D5, 0xFF1D6D3B)),
    Accent.VIOLET to (Roles(0xFF654EA3, 0xFFFFFFFF, 0xFFE9DDFF, 0xFF21005D, 0xFF615B71, 0xFFFFFFFF, 0xFFE7DEF8, 0xFF1D192B, 0xFFD0BCFF) to Roles(0xFFD0BCFF, 0xFF361E72, 0xFF4D3689, 0xFFE9DDFF, 0xFFCBC2DB, 0xFF322D41, 0xFF494458, 0xFFE7DEF8, 0xFF654EA3)),
    Accent.SUNSET to (Roles(0xFFA84A16, 0xFFFFFFFF, 0xFFFFDBCA, 0xFF361100, 0xFF74594C, 0xFFFFFFFF, 0xFFFFDBCA, 0xFF2A170D, 0xFFFFB691) to Roles(0xFFFFB691, 0xFF582000, 0xFF7E3204, 0xFFFFDBCA, 0xFFE3BFB0, 0xFF422B20, 0xFF5B4135, 0xFFFFDBCA, 0xFFA84A16)),
    Accent.ROSE to (Roles(0xFFA62655, 0xFFFFFFFF, 0xFFFFD9E2, 0xFF3E001B, 0xFF73565F, 0xFFFFFFFF, 0xFFFFD9E2, 0xFF2A151C, 0xFFFFB1C6) to Roles(0xFFFFB1C6, 0xFF64002E, 0xFF7F113D, 0xFFFFD9E2, 0xFFE2BDC6, 0xFF412931, 0xFF5A3F47, 0xFFFFD9E2, 0xFFA62655)),
    Accent.SLATE to (Roles(0xFF3F5566, 0xFFFFFFFF, 0xFFD2E5F5, 0xFF081E2B, 0xFF52606C, 0xFFFFFFFF, 0xFFD6E4F2, 0xFF0F1D27, 0xFFB6CADB) to Roles(0xFFB6CADB, 0xFF1D3242, 0xFF283D4D, 0xFFD2E5F5, 0xFFBAC8D6, 0xFF24323D, 0xFF3B4954, 0xFFD6E4F2, 0xFF3F5566)),
)

private fun ColorScheme.with(r: Roles) = copy(
    primary = Color(r.primary), onPrimary = Color(r.onPrimary),
    primaryContainer = Color(r.primaryContainer), onPrimaryContainer = Color(r.onPrimaryContainer),
    secondary = Color(r.secondary), onSecondary = Color(r.onSecondary),
    secondaryContainer = Color(r.secondaryContainer), onSecondaryContainer = Color(r.onSecondaryContainer),
    inversePrimary = Color(r.inversePrimary),
)

/** The base scheme with the chosen accent's roles. */
fun accentScheme(accent: Accent, dark: Boolean): ColorScheme {
    val (light, darkRoles) = AccentRoles.getValue(accent)
    return if (dark) Dark.with(darkRoles) else Light.with(light)
}

private fun ColorScheme.withPureBlackOled(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    onBackground = Color(0xFFE6EEEE),
    onSurface = Color(0xFFE6EEEE),
    surfaceVariant = Color(0xFF1B2628),
    onSurfaceVariant = Color(0xFFA4B5B7),
    tertiaryContainer = Color(0xFF522F00),
    errorContainer = Color(0xFF7A0008),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0F10),
    surfaceContainer = Color(0xFF111719),
    surfaceContainerHigh = Color(0xFF182023),
    surfaceContainerHighest = Color(0xFF202A2E),
    outlineVariant = Color(0xFF253236),
    inverseSurface = Color(0xFFE6EEEE),
    inverseOnSurface = Color(0xFF111A1C),
)
