package com.electry.myapplication

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 设备扫描偏好单例：SharedPreferences 持久化 + 单个 mutableState 触发重组。
 * 「只看 ESP32」开启后，扫描结果只保留 BATT 前缀的目标设备，列表不再混入附近其它蓝牙设备。
 */
object DeviceScanStore {
    private const val PREFS_NAME = "dorm_theme"

    private lateinit var prefs: SharedPreferences

    private var _onlyEsp32 by mutableStateOf(false)
    val onlyEsp32: Boolean get() = _onlyEsp32

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _onlyEsp32 = prefs.getBoolean("scanOnlyEsp32", false)
    }

    fun setOnlyEsp32(value: Boolean) {
        _onlyEsp32 = value
        prefs.edit().putBoolean("scanOnlyEsp32", value).apply()
    }
}
