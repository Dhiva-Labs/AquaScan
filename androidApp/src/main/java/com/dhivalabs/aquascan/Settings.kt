// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan

import android.content.SharedPreferences
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.dhivalabs.aquascan.core.PageSize
import com.dhivalabs.aquascan.core.ScanFilter

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * Accent colours used when Material You (wallpaper colours) is off or
 * unavailable: primary and primary container for light and dark
 * ("Sunlit Vellum & Calm Water" spec). All pass 5.7:1 (light) / 7.4:1 (dark).
 */
enum class Accent(val light: Long, val lightContainer: Long, val dark: Long, val darkContainer: Long) {
    AQUA(0xFF006B6F, 0xFFB2EFF1, 0xFF5AD8DC, 0xFF004F52),
    OCEAN(0xFF1B5AA6, 0xFFD5E3FF, 0xFFA6C8FF, 0xFF00448A),
    FOREST(0xFF1D6D3B, 0xFFB7F1C2, 0xFF89D99B, 0xFF005228),
    VIOLET(0xFF654EA3, 0xFFE9DDFF, 0xFFD0BCFF, 0xFF4D3689),
    SUNSET(0xFFA84A16, 0xFFFFDBCA, 0xFFFFB691, 0xFF7E3204),
    ROSE(0xFFA62655, 0xFFFFD9E2, 0xFFFFB1C6, 0xFF7F113D),
    SLATE(0xFF3F5566, 0xFFD2E5F5, 0xFFB6CADB, 0xFF283D4D),
}

enum class PageSizeOption(val size: PageSize) {
    A4(PageSize.A4),
    LETTER(PageSize.LETTER),
    FIT(PageSize.fromImage(200f)),
}

/** How long the page must be held still before auto capture fires. */
enum class CaptureSpeed(val holdMs: Long) { FAST(650), NORMAL(1000), CAREFUL(1400) }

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
    private val moveHintState = boolPref("move_hint", true)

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

    /** Show how to select and move pages, until the user has done it once. */
    var moveHint: Boolean
        get() = moveHintState.value
        set(v) = moveHintState.save("move_hint", v)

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
        moveHintState.value = true
    }
}
