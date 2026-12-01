package com.electry.myapplication

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.sukisu.ultra.ui.UiMode
import com.sukisu.ultra.ui.theme.AppSettings
import com.sukisu.ultra.ui.theme.ColorMode

/**
 * 主题设置的不可变状态快照。
 * 关键设计：所有主题相关字段打包成一个不可变 data class，
 * 用【单个】 mutableStateOf 持有，切换任意一项只触发一次重组，
 * 避免「多个独立 mutableStateOf + 每次新建 AppSettings 对象」导致的重复重组与卡顿。
 */
data class ThemeState(
    val colorMode: ColorMode = ColorMode.SYSTEM,
    val keyColor: Int = 0,
    val paletteStyle: PaletteStyle = PaletteStyle.Expressive,
    val colorSpec: ColorSpec.SpecVersion = ColorSpec.SpecVersion.SPEC_2025,
    val pageScale: Float = 1.0f,
    val uiMode: String = UiMode.Material.value,
    val alternativeIcon: Boolean = false,
) {
    fun toAppSettings(): AppSettings = AppSettings(colorMode, keyColor, paletteStyle, colorSpec)
}

/**
 * 主题设置单例：SharedPreferences 持久化 + 单个 mutableState 触发重组。
 */
object AppThemeStore {
    private const val PREFS_NAME = "dorm_theme"

    private lateinit var prefs: SharedPreferences

    private var _state by mutableStateOf(ThemeState())
    val state: ThemeState get() = _state

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        _state = ThemeState(
            colorMode = ColorMode.fromValue(prefs.getInt("colorMode", ColorMode.SYSTEM.value)),
            keyColor = prefs.getInt("keyColor", 0),
            paletteStyle = try {
                PaletteStyle.valueOf(prefs.getString("paletteStyle", PaletteStyle.Expressive.name)!!)
            } catch (_: Exception) {
                PaletteStyle.Expressive
            },
            colorSpec = try {
                ColorSpec.SpecVersion.valueOf(prefs.getString("colorSpec", ColorSpec.SpecVersion.SPEC_2025.name)!!)
            } catch (_: Exception) {
                ColorSpec.SpecVersion.SPEC_2025
            },
            pageScale = prefs.getFloat("pageScale", 1.0f),
            uiMode = prefs.getString("uiMode", UiMode.Material.value) ?: UiMode.Material.value,
            alternativeIcon = prefs.getBoolean("alternativeIcon", false),
        )
    }

    // 兼容旧的直接访问方式（MainActivity / MainScreen / SettingsScreen 可能引用）
    fun appSettings(): AppSettings = _state.toAppSettings()
    val pageScale: Float get() = _state.pageScale
    val uiMode: String get() = _state.uiMode
    val alternativeIcon: Boolean get() = _state.alternativeIcon

    fun updateColorMode(value: ColorMode) {
        _state = _state.copy(colorMode = value)
        prefs.edit().putInt("colorMode", value.value).apply()
    }

    fun updateKeyColor(value: Int) {
        _state = _state.copy(keyColor = value)
        prefs.edit().putInt("keyColor", value).apply()
    }

    fun updatePaletteStyle(value: PaletteStyle) {
        _state = _state.copy(paletteStyle = value)
        prefs.edit().putString("paletteStyle", value.name).apply()
    }

    fun updateColorSpec(value: ColorSpec.SpecVersion) {
        _state = _state.copy(colorSpec = value)
        prefs.edit().putString("colorSpec", value.name).apply()
    }

    fun updatePageScale(value: Float) {
        _state = _state.copy(pageScale = value)
        prefs.edit().putFloat("pageScale", value).apply()
    }

    fun updateUiMode(value: String) {
        _state = _state.copy(uiMode = value)
        prefs.edit().putString("uiMode", value).apply()
    }

    fun updateAlternativeIcon(value: Boolean) {
        _state = _state.copy(alternativeIcon = value)
        prefs.edit().putBoolean("alternativeIcon", value).apply()
    }
}
