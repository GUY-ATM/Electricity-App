package com.electry.myapplication

import android.app.Application
import com.electry.myapplication.ble.BleManager
import com.electry.myapplication.feature.media.MediaRepository

class DormPowerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppThemeStore.init(this)
        StatsPeriodStore.init(this)
        AnimationStore.init(this)
        DeviceScanStore.init(this)
        // ESP32 侧偏好：是否同步电池配色（关掉则硬件用默认白）
        Esp32SettingsStore.init(this)
        // 恢复上次运行缓存的电量快照：没连设备时主页也能显示剩余的度/百分比
        DeviceConnectionStore.init(this)
        // 历史用电采样点：主页「今日 / 本周 / 近一个月」只按真实上报算
        UsageStore.init(this)
        // 演示模式开关：开启后不连设备、只用示例数据
        DemoModeStore.init(this)
        BleManager.init(this)
        // 冷启动对账：缓存里的百分比可能是"上一次容量设置"算出来的，按当前上限重算一次，
        // 免得用户改了上限、重开 App 又看到旧百分比（等设备下次上报要一小时）。
        BleManager.recalcDormPercent()
        // 媒体中继：只做初始化（偏好 + 媒体桥），**不**在这里启动会话监听 ——
        // 那是媒体页可见或中继服务在跑时才该付的开销
        MediaRepository.init(this)
        // 上次退出时开着演示模式的话，冷启动继续用示例数据，不要偷偷去连设备
        DemoModeStore.applyToBle()
    }
}
