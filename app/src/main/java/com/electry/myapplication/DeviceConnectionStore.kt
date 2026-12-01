package com.electry.myapplication

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 设备连接状态快照：是否已连接 ESP32 + 设备名 + 最新电量数据。
 * 电量数据由 BleManager 收到 notify 后写入，主页/设备页共享读取。
 *
 * lastSyncAt 是"这份电量是什么时候拿到的"（epoch 毫秒，0 表示从未拿到过）。
 * 它同时承担"有没有历史数据"的判断：App 重启后从 SharedPreferences 恢复，
 * 于是没连设备也能看到上次连接时的剩余电量，而不是掉到占位假数据。
 */
data class DeviceConnectionState(
    val isConnected: Boolean = false,
    val deviceName: String = "",
    val deviceAddress: String = "",
    /** 剩余电量（度） */
    val remainingKwh: Float = 0f,
    /** 剩余电量百分比 0~100 */
    val remainingPercent: Float = 0f,
    /** 预计可用天数 */
    val remainingDays: Int = 0,
    /** 最近一次拿到电量的时间（epoch 毫秒）；0 = 从未拿到过 */
    val lastSyncAt: Long = 0L,
) {
    /** 是否有可用的历史电量（连接中拿到过，或上次运行留下过） */
    val hasReading: Boolean get() = lastSyncAt > 0L
}

/**
 * 设备连接全局单例：让「设备界面」「主页设备状态卡片」「主页电量展示」共享同一份状态。
 * BleManager 收到真实数据后调用 [updateBattery] / [updateConnection] 写入这里。
 *
 * 持久化：电量快照落 SharedPreferences，App 冷启动时先恢复它，
 * 这样主页在"还没连上设备"时显示的是上次连接后的真实剩余电量。
 * 注意只缓存电量，不缓存连接状态 —— 连接永远以 BLE 实际状态为准。
 */
object DeviceConnectionStore {
    private const val PREFS_NAME = "dorm_device_cache"
    private const val KEY_KWH = "last_kwh"
    private const val KEY_PERCENT = "last_percent"
    private const val KEY_DAYS = "last_days"
    private const val KEY_SYNC_AT = "last_sync_at"

    /** 即使数值没变，也至少这么久把时间戳刷一次（避免每帧都写盘） */
    private const val PERSIST_MIN_INTERVAL_MS = 5 * 60 * 1000L

    private var prefs: SharedPreferences? = null
    private var lastPersistAt = 0L

    private var _state by mutableStateOf(DeviceConnectionState())
    val state: DeviceConnectionState get() = _state

    /** 在 Application.onCreate() 里调用：恢复上次运行留下的电量快照。 */
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p

        val syncAt = p.getLong(KEY_SYNC_AT, 0L)
        if (syncAt <= 0L) return   // 第一次安装，没有任何历史电量

        // 只恢复电量；isConnected 保持 false，连接状态只认 BLE
        _state = _state.copy(
            remainingKwh = p.getFloat(KEY_KWH, 0f),
            remainingPercent = p.getFloat(KEY_PERCENT, 0f),
            remainingDays = p.getInt(KEY_DAYS, 0),
            lastSyncAt = syncAt,
        )
        lastPersistAt = syncAt
    }

    fun connect(deviceName: String, deviceAddress: String = "") {
        _state = _state.copy(
            isConnected = true,
            deviceName = deviceName,
            deviceAddress = deviceAddress,
        )
    }

    /**
     * 断开连接：清掉设备身份，但**保留电量与时间戳** ——
     * 主页要能继续显示上次拿到手的剩余电量（并标注"上次同步"）。
     */
    fun disconnect() {
        _state = _state.copy(
            isConnected = false,
            deviceName = "",
            deviceAddress = "",
        )
    }

    /**
     * 恢复一份状态快照。
     * 演示模式退出时用：把进入演示前的真实电量放回去，
     * 避免示例数据留在主页（以及被当成"上次同步的真实读数"）。
     */
    fun restore(snapshot: DeviceConnectionState) {
        _state = snapshot
    }

    /**
     * 写入一帧电量。
     *
     * @param persist false 时只更新内存、不落 SharedPreferences（演示模式用：
     *        示例数据不该变成"上次连接时的真实读数"）
     * @param keepSyncTime true 时不动 lastSyncAt（用户改容量上限导致的**重算**用：
     *        度数没变、只是除数变了，如果把同步时间刷成"现在"，界面会谎称刚拿到新数据）
     */
    fun updateBattery(
        kwh: Float,
        percent: Float,
        days: Int,
        persist: Boolean = true,
        keepSyncTime: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        val syncAt = if (keepSyncTime) _state.lastSyncAt else now
        val changed = kwh != _state.remainingKwh ||
            percent != _state.remainingPercent ||
            days != _state.remainingDays

        _state = _state.copy(
            remainingKwh = kwh,
            remainingPercent = percent,
            remainingDays = days,
            lastSyncAt = syncAt,
        )

        if (!persist) return

        // 电量每 5 秒推一帧，逐帧写盘既费 IO 又磨损 flash（等同 SharedPreferences 的写放大）。
        // 数值变了就存；数值没变则最多每 5 分钟刷一次时间戳。
        if (changed || now - lastPersistAt >= PERSIST_MIN_INTERVAL_MS) {
            lastPersistAt = now
            prefs?.edit()
                ?.putFloat(KEY_KWH, kwh)
                ?.putFloat(KEY_PERCENT, percent)
                ?.putInt(KEY_DAYS, days)
                ?.putLong(KEY_SYNC_AT, syncAt)
                ?.apply()
        }
    }
}
