package com.electry.myapplication.ui

import com.electry.myapplication.ble.BatteryData
import java.util.Locale

/**
 * 设备自身电池的显示文案（分压 R3/R8 = 100k/100k + ADC 采样，见固件 vbat_monitor.h）。
 *
 * 注意别和宿舍电量搞混：`BatteryData.percent` 是宿舍剩余电量（驱动主页液面），
 * 这里读的是 `vbatMv` / `vbatPercent`，也就是 ESP32 自己那颗锂电池的剩余电量。
 *
 * @param withHint 低于 15% 时补一句「电量低」，给用户一个该充电的提示
 * @return 形如 `3.95 V · 62%`；固件没带该字段或采样无效时返回 `—`
 */
fun deviceBatteryLabel(data: BatteryData?, withHint: Boolean = true): String {
    val mv = data?.vbatMv ?: return "—"
    val volts = String.format(Locale.US, "%.2f V", mv / 1000f)
    val percent = data.vbatPercent
    val base = if (percent != null) "$volts · $percent%" else volts
    return if (withHint && percent != null && percent <= 15) "$base（电量低）" else base
}
