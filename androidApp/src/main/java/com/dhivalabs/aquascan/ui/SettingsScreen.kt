// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhivalabs.aquascan.Accent
import com.dhivalabs.aquascan.BuildConfig
import com.dhivalabs.aquascan.CaptureSpeed
import com.dhivalabs.aquascan.PageSizeOption
import com.dhivalabs.aquascan.Quality
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.ThemeMode
import com.dhivalabs.aquascan.core.ScanFilter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: ScanViewModel) {
    val s = vm.settings
    val ctx = LocalContext.current
    val dark = isDarkTheme(s)
    var confirmReset by remember { mutableStateOf(false) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            androidx.compose.material3.LargeTopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) { vm.back() } },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Section(R.string.settings_appearance) {
                Label(R.string.settings_theme)
                Segmented(ThemeMode.entries, s.theme, { it.label() }) { s.theme = it }
                if (dynamicColorAvailable) {
                    SwitchRow(R.string.settings_dynamic, R.string.settings_dynamic_hint, s.dynamicColor) { s.dynamicColor = it }
                }
                val accentsEnabled = !(s.dynamicColor && dynamicColorAvailable)
                Label(R.string.settings_accent)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).alpha(if (accentsEnabled) 1f else 0.45f),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (a in Accent.entries) {
                        val c = Color(if (dark) a.dark else a.light)
                        val ringColor = MaterialTheme.colorScheme.onSurface
                        val chosen = s.accent == a && accentsEnabled
                        // 40 dp swatch in a 48 dp touch box; the chosen one gets an outer ring.
                        Box(
                            Modifier.size(48.dp).pressScale(0.9f)
                                .border(if (chosen) 2.5.dp else 0.dp, if (chosen) ringColor else Color.Transparent, CircleShape)
                                .clip(CircleShape)
                                .clickable(enabled = accentsEnabled) { s.accent = a },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(if (chosen) 36.dp else 40.dp).background(c, CircleShape), contentAlignment = Alignment.Center) {
                                if (chosen) Ic(R.drawable.ic_check, null, Modifier.size(20.dp), tint = if (dark) Color.Black else Color.White)
                            }
                        }
                    }
                }
                if (!accentsEnabled) Hint(R.string.using_wallpaper)
                SwitchRow(R.string.settings_black, R.string.settings_black_hint, s.pureBlack) { s.pureBlack = it }
            }

            Section(R.string.settings_scanning) {
                SwitchRow(R.string.settings_auto_capture, R.string.settings_auto_capture_hint, s.autoCapture) { s.autoCapture = it }
                Label(R.string.settings_capture_speed)
                Segmented(CaptureSpeed.entries, s.captureSpeed, { it.label() }) { s.captureSpeed = it }
                Label(R.string.settings_default_filter)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (f in ScanFilter.entries) {
                        FilterChip(selected = s.defaultFilter == f, onClick = { s.defaultFilter = f }, label = { Text(stringResource(f.label())) })
                    }
                }
                SwitchRow(R.string.settings_auto_rotate, R.string.settings_auto_rotate_hint, s.autoRotate) { s.autoRotate = it }
                SwitchRow(R.string.settings_haptics, null, s.haptics) { s.haptics = it }
            }

            Section(R.string.settings_export) {
                Label(R.string.export_page_size)
                Segmented(PageSizeOption.entries, s.pageSize, { it.label() }) { s.pageSize = it }
                Label(R.string.export_quality)
                Segmented(Quality.entries, s.quality, { it.label() }) { s.quality = it }
                if (vm.ocrLanguages.isNotEmpty()) {
                    SwitchRow(R.string.export_searchable, R.string.settings_searchable_hint, s.searchable) { s.searchable = it }
                    Label(R.string.ocr_language)
                    LanguageChips(vm)
                }
            }

            Section(R.string.settings_about) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Ic(R.drawable.ic_lock, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.size(12.dp))
                    Text(stringResource(R.string.settings_privacy), style = MaterialTheme.typography.bodyMedium)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Text(
                    stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.settings_source),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable {
                        try {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Dhiva-Labs/AquaScan")))
                        } catch (_: ActivityNotFoundException) {
                        }
                    }.padding(vertical = 4.dp),
                )
                TextButton(onClick = { confirmReset = true }) {
                    Text(stringResource(R.string.settings_reset), color = MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.settings_reset)) },
            text = { Text(stringResource(R.string.settings_reset_text)) },
            confirmButton = { TextButton(onClick = { s.resetAll(); confirmReset = false }) { Text(stringResource(R.string.settings_reset_confirm)) } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Section(title: Int, content: @Composable () -> Unit) {
    Column {
        Text(
            stringResource(title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
        )
        // Pure black needs a hairline to tell cards from the background.
        val oled = MaterialTheme.colorScheme.surface == Color.Black
        Card(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = if (oled) androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        }
    }
}

@Composable
private fun Label(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun Hint(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SwitchRow(title: Int, hint: Int?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
            if (hint != null) Hint(hint)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

fun ThemeMode.label(): Int = when (this) {
    ThemeMode.SYSTEM -> R.string.theme_system
    ThemeMode.LIGHT -> R.string.theme_light
    ThemeMode.DARK -> R.string.theme_dark
}

fun CaptureSpeed.label(): Int = when (this) {
    CaptureSpeed.FAST -> R.string.speed_fast
    CaptureSpeed.NORMAL -> R.string.speed_normal
    CaptureSpeed.CAREFUL -> R.string.speed_careful
}
