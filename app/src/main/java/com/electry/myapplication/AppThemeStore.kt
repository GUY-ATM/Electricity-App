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
import com.sukisu.ultra.ui.theme.keyColorOptions

/**
 * 出厂默认主题（四项一起看才成立）：
 * - 深浅色「深色」：本来就是夜里看电量的场景，亮色界面晃眼；
 * - 风格「柔和同色」：低饱和同色系，比原来的「张扬」在日常界面里耐看得多；
 * - 规范「2025 版」：新版对比更柔和，跟「柔和同色」才配；
 * - 种子色取色块列表的**第二个**（正红 #F44336）。
 *
 * 为什么要专门写个默认种子色：色块第一格是「跟随壁纸」（keyColor = 0），
 * 它拿的是系统 wallpaper primary，不少机型抽出来是偏青的绿松石色 ——
 * 就是用户说「现在的青色太不好看了」的那个。默认直接钉在第二格，不再看壁纸脸色。
 */
private val DEFAULT_KEY_COLOR: Int = keyColorOptions.first()
private val DEFAULT_PALETTE_STYLE: PaletteStyle = PaletteStyle.TonalSpot
private val DEFAULT_COLOR_SPEC: ColorSpec.SpecVersion = ColorSpec.SpecVersion.SPEC_2025
private val DEFAULT_COLOR_MODE: ColorMode = ColorMode.DARK

/**
 * 默认值版本号。改动上面四个默认值（深浅色 / 风格 / 规范 / 种子色）时必须 +1：
 * 老用户机器上 SharedPreferences 里已经落了旧值，光改 `getXxx(key, 默认值)` 是没用的
 * —— 键存在就永远读旧值。init() 发现版本落后就把这四项覆盖回新默认（其余偏好不好动）。
 */
private const val DEFAULTS_VERSION = 2

/**
 * 主题设置的不可变状态快照。
 * 关键设计：所有主题相关字段打包成一个不可变 data class，
 * 用【单个】 mutableStateOf 持有，切换任意一项只触发一次重组，
 * 避免「多个独立 mutableStateOf + 每次新建 AppSettings 对象」导致的重复重组与卡顿。
 */
data class ThemeState(
    val colorMode: ColorMode = DEFAULT_COLOR_MODE,
    val keyColor: Int = DEFAULT_KEY_COLOR,
    val paletteStyle: PaletteStyle = DEFAULT_PALETTE_STYLE,
    val colorSpec: ColorSpec.SpecVersion = DEFAULT_COLOR_SPEC,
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

    private const val KEY_COLOR_MODE = "colorMode"
    private const val KEY_KEY_COLOR = "keyColor"
    private const val KEY_PALETTE_STYLE = "paletteStyle"
    private const val KEY_COLOR_SPEC = "colorSpec"
    private const val KEY_PAGE_SCALE = "pageScale"
    private const val KEY_UI_MODE = "uiMode"
    private const val KEY_ALTERNATIVE_ICON = "alternativeIcon"
    private const val KEY_DEFAULTS_VERSION = "defaultsVersion"

    private lateinit var prefs: SharedPreferences

    private var _state by mutableStateOf(ThemeState())
    val state: ThemeState get() = _state

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // 老安装：把「深浅色 / 风格 / 规范 / 种子色」四项拉到新默认，
        // 只动一次；之后用户自己改什么就是什么（缩放、界面风格、图标偏好一律不动）。
        if (prefs.getInt(KEY_DEFAULTS_VERSION, 0) < DEFAULTS_VERSION) {
            prefs.edit()
                .putInt(KEY_DEFAULTS_VERSION, DEFAULTS_VERSION)
                .putInt(KEY_COLOR_MODE, DEFAULT_COLOR_MODE.value)
                .putInt(KEY_KEY_COLOR, DEFAULT_KEY_COLOR)
                .putString(KEY_PALETTE_STYLE, DEFAULT_PALETTE_STYLE.name)
                .putString(KEY_COLOR_SPEC, DEFAULT_COLOR_SPEC.name)
                .apply()
        }

        _state = ThemeState(
            colorMode = ColorMode.fromValue(prefs.getInt(KEY_COLOR_MODE, DEFAULT_COLOR_MODE.value)),
            keyColor = prefs.getInt(KEY_KEY_COLOR, DEFAULT_KEY_COLOR),
            paletteStyle = try {
                PaletteStyle.valueOf(prefs.getString(KEY_PALETTE_STYLE, DEFAULT_PALETTE_STYLE.name)!!)
            } catch (_: Exception) {
                DEFAULT_PALETTE_STYLE
            },
            colorSpec = try {
                ColorSpec.SpecVersion.valueOf(prefs.getString(KEY_COLOR_SPEC, DEFAULT_COLOR_SPEC.name)!!)
            } catch (_: Exception) {
                DEFAULT_COLOR_SPEC
            },
            pageScale = prefs.getFloat(KEY_PAGE_SCALE, 1.0f),
            uiMode = prefs.getString(KEY_UI_MODE, UiMode.Material.value) ?: UiMode.Material.value,
            alternativeIcon = prefs.getBoolean(KEY_ALTERNATIVE_ICON, false),
        )
    }

    // 兼容旧的直接访问方式（MainActivity / MainScreen / SettingsScreen 可能引用）
    fun appSettings(): AppSettings = _state.toAppSettings()
    val pageScale: Float get() = _state.pageScale
    val uiMode: String get() = _state.uiMode
    val alternativeIcon: Boolean get() = _state.alternativeIcon

    fun updateColorMode(value: ColorMode) {
        _state = _state.copy(colorMode = value)
        prefs.edit().putInt(KEY_COLOR_MODE, value.value).apply()
    }

    fun updateKeyColor(value: Int) {
        _state = _state.copy(keyColor = value)
        prefs.edit().putInt(KEY_KEY_COLOR, value).apply()
    }

    fun updatePaletteStyle(value: PaletteStyle) {
        _state = _state.copy(paletteStyle = value)
        prefs.edit().putString(KEY_PALETTE_STYLE, value.name).apply()
    }

    fun updateColorSpec(value: ColorSpec.SpecVersion) {
        _state = _state.copy(colorSpec = value)
        prefs.edit().putString(KEY_COLOR_SPEC, value.name).apply()
    }

    fun updatePageScale(value: Float) {
        _state = _state.copy(pageScale = value)
        prefs.edit().putFloat(KEY_PAGE_SCALE, value).apply()
    }

    fun updateUiMode(value: String) {
        _state = _state.copy(uiMode = value)
        prefs.edit().putString(KEY_UI_MODE, value).apply()
    }

    fun updateAlternativeIcon(value: Boolean) {
        _state = _state.copy(alternativeIcon = value)
        prefs.edit().putBoolean(KEY_ALTERNATIVE_ICON, value).apply()
    }
}
