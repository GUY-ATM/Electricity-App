package com.electry.myapplication

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/**
 * 主页入场动画的缓动曲线类型（用户可在「动画」设置里切换）。
 *
 * - [LINEAR] 线性：速度恒定，看起来最"直"，适合喜欢硬朗节奏的人；
 * - [BEZIER] 贝塞尔缓动：Compose 的 LinearOutSlowInEasing（cubic-bezier(0, 0, 0.2, 1)），
 *   起步就把速度拉起来、末尾慢慢收住，是最常见的 Material 入场手感。
 */
enum class AnimEasing(val label: String, val summary: String) {
    LINEAR("线性动画", "速度恒定，从头到尾一样快"),
    BEZIER("贝塞尔缓动", "起步快、末尾缓慢停住，收得更自然");

    companion object {
        /** 从 NVS 里存的 name 还原；脏数据/旧版本一律回落到默认的贝塞尔 */
        fun fromKey(key: String?): AnimEasing =
            entries.firstOrNull { it.name == key } ?: BEZIER
    }
}

/**
 * 动画开关全局单例：SharedPreferences 持久化 + 单个 mutableState 触发重组。
 * 控制主页各动画是否启用；电池液面无限波浪动画永久保留，不在此列。
 */
object AnimationStore {
    private const val PREFS_NAME = "dorm_theme"

    /** 速率滑杆范围与档位：0.5× ~ 2×，每档 0.1×（与 UI 上的 steps 保持一致） */
    const val SPEED_MIN = 0.5f
    const val SPEED_MAX = 2.0f
    const val SPEED_STEP = 0.1f

    /* ==================== 入场时间线（全页共用一个时钟） ====================
     * 唯一真源放在这里，因为**不止主页**要按它算时间：MainScreen 还得把
     * "预组合其余三页"排在这场动画之后（见其 PRE_COMPOSE_MARGIN_MS 注释）。
     * 常量散落在两个文件里，就会出现"改了时长、另一边还按旧数字排期"的事故。
     */

    /** 入场总时长基准：液柱 / 数字 / 辐射 / 柱状图末根都在这一刻落位 */
    const val INTRO_BASE_MS = 900

    /** 「数据跟随」时长基准：BLE 上报新值后的平滑过渡，不属于入场时间线 */
    const val FOLLOW_BASE_MS = 600

    /** 单根柱子的生长时长基准；错峰 = (入场总时长 − 它) ÷ (可见柱数 − 1) */
    const val BAR_GROW_BASE_MS = 520

    private lateinit var prefs: SharedPreferences

    private var _batteryFill by mutableStateOf(true)
    val batteryFill: Boolean get() = _batteryFill

    private var _deviceRadiation by mutableStateOf(true)
    val deviceRadiation: Boolean get() = _deviceRadiation

    private var _numberCount by mutableStateOf(true)
    val numberCount: Boolean get() = _numberCount

    private var _barChart by mutableStateOf(true)
    val barChart: Boolean get() = _barChart

    /** 缓动曲线类型：只影响"怎么动"，不影响"动多久" */
    private var _easing by mutableStateOf(AnimEasing.BEZIER)
    val easing: AnimEasing get() = _easing

    /**
     * 四个动画是否**全部**开启 —— 主开关「全开」显示的就是它。
     *
     * 故意不单独存 prefs：主开关是一个**推导量**，不是第五个开关。
     * - 打开主开关 → [setAll] 把四个都打开；
     * - 关掉主开关 → 四个都关，之后用户再逐个打开想看的（= 部分开启）；
     * - 用户单独关掉其中任意一个，主开关自己就跳回关闭态，不会出现
     *   "主开关说全开、实际只开了三个" 这种自相矛盾的状态。
     */
    val allOn: Boolean get() = _batteryFill && _deviceRadiation && _numberCount && _barChart

    /** 是否至少开了一个：主开关关闭时用它区分"部分开启"和"全关" */
    val anyOn: Boolean get() = _batteryFill || _deviceRadiation || _numberCount || _barChart

    /**
     * 动画速率倍数（1.0 = 基准时长，2.0 = 快一倍，0.5 = 慢一倍）。
     *
     * 只做**整体缩放**：主页所有动画（入场 + 数据跟随）的时长都除以这个值，
     * 先后关系、错峰间隔、收尾时刻一起等比缩放，所以无论调到多少，
     * 整页动画依旧同时开始、同时结束，不会出现"某个动画先停了在等别的"。
     */
    private var _speed by mutableStateOf(1f)
    val speed: Float get() = _speed

    /**
     * 把基准时长换算成实际时长（ms）。
     * 每个动画都必须走这里，不要自己乘系数 —— 一处漏乘就会破坏同步。
     */
    /**
     * 当前速率下的入场总时长（ms）：0.5× → 1800，1.0× → 900，2.0× → 450。
     *
     * 给"要排在入场动画之后"的排期用（目前只有 MainScreen 的预组合）。
     * 必须现算，禁止在调用方写死绝对毫秒数 —— 速率一变，写死的时刻就会砸进动画中间。
     */
    val introDurationMs: Int get() = scaledDuration(INTRO_BASE_MS)

    fun scaledDuration(baseMs: Int): Int =
        (baseMs / _speed).roundToInt().coerceAtLeast(1)

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _batteryFill = prefs.getBoolean("animBatteryFill", true)
        _deviceRadiation = prefs.getBoolean("animDeviceRadiation", true)
        _numberCount = prefs.getBoolean("animNumberCount", true)
        _barChart = prefs.getBoolean("animBarChart", true)
        _easing = AnimEasing.fromKey(prefs.getString("animEasing", null))
        _speed = prefs.getFloat("animSpeed", 1f).coerceIn(SPEED_MIN, SPEED_MAX)
    }

    fun setBatteryFill(value: Boolean) {
        _batteryFill = value
        prefs.edit().putBoolean("animBatteryFill", value).apply()
    }

    fun setDeviceRadiation(value: Boolean) {
        _deviceRadiation = value
        prefs.edit().putBoolean("animDeviceRadiation", value).apply()
    }

    fun setNumberCount(value: Boolean) {
        _numberCount = value
        prefs.edit().putBoolean("animNumberCount", value).apply()
    }

    fun setBarChart(value: Boolean) {
        _barChart = value
        prefs.edit().putBoolean("animBarChart", value).apply()
    }

    fun setEasing(value: AnimEasing) {
        if (_easing == value) return
        _easing = value
        prefs.edit().putString("animEasing", value.name).apply()
    }

    fun setSpeed(value: Float) {
        val v = value.coerceIn(SPEED_MIN, SPEED_MAX)
        if (_speed == v) return
        _speed = v
        prefs.edit().putFloat("animSpeed", v).apply()
    }

    /** 一键全开 / 全关：一次性写入全部动画开关。 */
    fun setAll(value: Boolean) {
        _batteryFill = value
        _deviceRadiation = value
        _numberCount = value
        _barChart = value
        prefs.edit()
            .putBoolean("animBatteryFill", value)
            .putBoolean("animDeviceRadiation", value)
            .putBoolean("animNumberCount", value)
            .putBoolean("animBarChart", value)
            .apply()
    }
}
