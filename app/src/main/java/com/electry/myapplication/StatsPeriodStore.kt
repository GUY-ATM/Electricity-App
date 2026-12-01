package com.electry.myapplication

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 统计周期枚举：一天 / 本周 / 一个月。
 */
enum class StatsPeriod(val label: String) {
    DAY("一天"),
    WEEK("本周"),
    MONTH("一个月");

    companion object {
        fun fromValue(value: Int): StatsPeriod = entries.getOrElse(value) { WEEK }
    }
}

/**
 * 统计周期单例：SharedPreferences 持久化 + 单个 mutableState 触发重组。
 */
object StatsPeriodStore {
    private const val PREFS_NAME = "dorm_theme"

    private lateinit var prefs: SharedPreferences

    private var _period by mutableStateOf(StatsPeriod.WEEK)
    val period: StatsPeriod get() = _period

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _period = StatsPeriod.fromValue(prefs.getInt("statsPeriod", StatsPeriod.WEEK.ordinal))
    }

    fun updatePeriod(value: StatsPeriod) {
        _period = value
        prefs.edit().putInt("statsPeriod", value.ordinal).apply()
    }
}
