package com.electry.myapplication

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.electry.myapplication.ble.BleManager

/**
 * 演示模式开关：开启后 App 不再连接任何设备，界面用一份伪造数据驱动。
 *
 * 用途是"没有硬件 / 不想真连"时也能看到完整界面（主页电量、ESP32 设置页各项状态）。
 * 数据由 [BleManager] 每 5 秒推一帧，不写电量缓存、不写历史统计，
 * 关掉开关后主页会回到进演示前的那份真实读数。
 *
 * 持久化在 SharedPreferences：重启 App 后仍然是演示模式，
 * 否则用户开着演示重启一次就又会去连设备，反而困惑。
 */
object DemoModeStore {
    private const val PREFS_NAME = "dorm_demo"
    private const val KEY_ENABLED = "enabled"

    private lateinit var prefs: SharedPreferences

    private var _enabled by mutableStateOf(false)
    val enabled: Boolean get() = _enabled

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _enabled = prefs.getBoolean(KEY_ENABLED, false)
    }

    /** 用户在设置里切换开关：立刻落盘并让 BLE 层切换数据源 */
    fun setEnabled(value: Boolean) {
        _enabled = value
        if (::prefs.isInitialized) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }
        BleManager.setDemoMode(value)
    }

    /**
     * 冷启动时把上次的开关状态同步给 BLE 层。
     * 必须在 [BleManager.init] 之后调用（[BleManager.setDemoMode] 会写电量缓存与状态）。
     */
    fun applyToBle() {
        BleManager.setDemoMode(_enabled)
    }
}
