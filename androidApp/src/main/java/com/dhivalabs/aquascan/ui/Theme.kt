// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val Aqua = Color(0xFF0E7C86)
private val AquaLight = Color(0xFF7FD3DB)

private val Light = lightColorScheme(
    primary = Aqua,
    secondary = Color(0xFF4A6366),
    tertiary = Color(0xFF4F5F7D),
)

private val Dark = darkColorScheme(
    primary = AquaLight,
    secondary = Color(0xFFB1CBCE),
    tertiary = Color(0xFFB7C7EA),
)

/** Material You colours on Android 12+, AquaScan's own palette before that. */
@Composable
fun AquaScanTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val ctx = LocalContext.current
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else {
        if (dark) Dark else Light
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
