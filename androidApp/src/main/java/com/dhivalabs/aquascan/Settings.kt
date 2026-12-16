// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan

import android.content.SharedPreferences
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.dhivalabs.aquascan.core.PageSize
import com.dhivalabs.aquascan.core.ScanFilter

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Accent colours used when Material You (wallpaper colours) is off or unavailable. */
enum class Accent(val light: Long, val dark: Long) {
    AQUA(0xFF0E7C86, 0xFF7FD3DB),
    OCEAN(0xFF2B5EA7, 0xFFA9C7FF),
    FOREST(0xFF2E7D32, 0xFF94D89A),
    VIOLET(0xFF6750A4, 0xFFD0BCFF),
    SUNSET(0xFFB3541E, 0xFFFFB68F),
    ROSE(0xFFB0305C, 0xFFFFB1C5),
    SLATE(0xFF4A5A6A, 0xFFB8C8DA),
}

enum class PageSizeOption(val size: PageSize) {
    A4(PageSize.A4),
    LETTER(PageSize.LETTER),
    FIT(PageSize.fromImage(200f)),
}

/** How long the page must be held still before auto capture fires. */
enum class CaptureSpeed(val holdMs: Long) { FAST(550), NORMAL(900), CAREFUL(1400) }

enum class SortOrder { NEWEST, OLDEST, NAME, SIZE }

/**
 * The user's choices, kept in private SharedPreferences and exposed as
 * Compose state so the UI follows every change at once.
 */
class AppSettings(private val prefs: SharedPreferences) {

    private fun <E : Enum<E>> enumPref(key: String, default: E, values: Array<E>): MutableState<E> =
        mutableStateOf(values.firstOrNull { it.name == prefs.getString(key, null) } ?: default)

    private fun boolPref(key: String, default: Boolean) = mutableStateOf(prefs.getBoolean(key, default))

    private val themeState = enumPref("theme", ThemeMode.SYSTEM, ThemeMode.entries.toTypedArray())
    private val dynamicState = boolPref("dynamic_color", true)
    private val accentState = enumPref("accent", Accent.AQUA, Accent.entries.toTypedArray())
    private val blackState = boolPref("pure_black", false)

    private val filterState = enumPref("default_filter", ScanFilter.ENHANCE, ScanFilter.entries.toTypedArray())
    private val autoCaptureState = boolPref("auto_capture", true)
    private val speedState = enumPref("capture_speed", CaptureSpeed.NORMAL, CaptureSpeed.entries.toTypedArray())
    private val autoRotateState = boolPref("auto_rotate", true)
    private val hapticsState = boolPref("haptics", true)

    private val sizeState = enumPref("page_size", PageSizeOption.A4, PageSizeOption.entries.toTypedArray())
    private val qualityState = enumPref("quality", Quality.BALANCED, Quality.entries.toTypedArray())
    private val searchableState = boolPref("searchable", true)

    private val sortState = enumPref("sort", SortOrder.NEWEST, SortOrder.entries.toTypedArray())
    private val gridState = boolPref("grid", true)

    private fun <T> MutableState<T>.save(key: String, v: T) {
        value = v
        prefs.edit().apply {
            when (v) {
                is Boolean -> putBoolean(key, v)
                is Enum<*> -> putString(key, v.name)
                else -> putString(key, v.toString())
            }
        }.apply()
    }

    var theme: ThemeMode
        get() = themeState.value
        set(v) = themeState.save("theme", v)
    var dynamicColor: Boolean
        get() = dynamicState.value
        set(v) = dynamicState.save("dynamic_color", v)
    var accent: Accent
        get() = accentState.value
        set(v) = accentState.save("accent", v)
    var pureBlack: Boolean
        get() = blackState.value
        set(v) = blackState.save("pure_black", v)

    var defaultFilter: ScanFilter
        get() = filterState.value
        set(v) = filterState.save("default_filter", v)
    var autoCapture: Boolean
        get() = autoCaptureState.value
        set(v) = autoCaptureState.save("auto_capture", v)
    var captureSpeed: CaptureSpeed
        get() = speedState.value
        set(v) = speedState.save("capture_speed", v)
    var autoRotate: Boolean
        get() = autoRotateState.value
        set(v) = autoRotateState.save("auto_rotate", v)
    var haptics: Boolean
        get() = hapticsState.value
        set(v) = hapticsState.save("haptics", v)

    var pageSize: PageSizeOption
        get() = sizeState.value
        set(v) = sizeState.save("page_size", v)
    var quality: Quality
        get() = qualityState.value
        set(v) = qualityState.save("quality", v)
    var searchable: Boolean
        get() = searchableState.value
        set(v) = searchableState.save("searchable", v)

    var sort: SortOrder
        get() = sortState.value
        set(v) = sortState.save("sort", v)
    var grid: Boolean
        get() = gridState.value
        set(v) = gridState.save("grid", v)

    fun resetAll() {
        prefs.edit().clear().apply()
        themeState.value = ThemeMode.SYSTEM
        dynamicState.value = true
        accentState.value = Accent.AQUA
        blackState.value = false
        filterState.value = ScanFilter.ENHANCE
        autoCaptureState.value = true
        speedState.value = CaptureSpeed.NORMAL
        autoRotateState.value = true
        hapticsState.value = true
        sizeState.value = PageSizeOption.A4
        qualityState.value = Quality.BALANCED
        searchableState.value = true
        sortState.value = SortOrder.NEWEST
        gridState.value = true
    }
}
