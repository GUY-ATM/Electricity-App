package com.electry.myapplication

import com.electry.myapplication.ble.BleProtocol
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.round

/**
 * 演示模式的**伪造历史曲线**：让主页「今日 / 本周 / 近一个月剩余电量」三张图
 * 都有完整的柱子，而不是一片「暂无设备上报数据」。
 *
 * 设计原则：
 * 1. **不碰 [UsageStore]** —— 演示数据一个字节都不落盘，退出演示后真实历史原样还在，
 *    也不会把假的读数混进真实统计里。
 * 2. **同一根坐标轴** —— 时段标签直接用 [UsageStore.labels]，所以「周一到周日」
 *    「9/1 起五天」这些标签和真实模式完全一致。
 * 3. **倒推生成** —— 最后一根柱子恒等于 [NOW_KWH]（和 [com.electry.myapplication.ble.BleManager]
 *    演示帧的 54.4 度对得上），越往前越高，斜率按「一天大概掉 1.25 度」算；
 *    今天之后的日子 / 时刻不画柱子 —— 与真机行为一致，
 *    否则上午十点就看到 21 时的读数、周一就看到周日的读数，懂行的人一眼假。
 */
object DemoUsage {
    /** 演示读数：与演示帧同一个值（80 度容量 → 68%） */
    const val NOW_KWH = 54.4f

    /** 每个三小时时段大概掉多少度（今天那张图） */
    private const val PER_SLOT_KWH = 0.3f

    /** 每天大概掉多少度（本周那张图） */
    private const val PER_DAY_KWH = 1.25f

    /** 「近一个月」每 5 天一个桶，从最近往最久各掉多少度（月初刚充过电，越往前掉得越多） */
    private val PER_MONTH_WINDOW_KWH = floatArrayOf(4.4f, 4.6f, 4.9f, 5.1f, 5.2f)

    /** 电量上限：伪造值不许超过宿舍满电度数（跟随用户在 ESP32S3 页设的上限） */
    private val CAPACITY: Float get() = Esp32SettingsStore.dormCapacityKwh

    /**
     * 生成某个统计周期的柱子。
     *
     * 每次都按「现在」重新算，所以任何时刻打开都自洽：
     * 代表"此刻"的那一根（今天 / 今天所在的那个三小时段）= 当前读数，越往前越高。
     * 不会随真实采样推进，也不需要持久化。
     */
    fun bars(period: StatsPeriod): List<UsageStore.Bar> {
        val labels = UsageStore.labels(period)
        return when (period) {
            StatsPeriod.DAY -> dayBars(labels)
            StatsPeriod.WEEK -> weekBars(labels)
            StatsPeriod.MONTH -> monthBars(labels)
        }
    }

    /**
     * 今天：只有已经过去的时段有柱子（当前时刻所在的这个三小时段算"已经发生"），
     * 后面的时刻 kwh 给 null —— 界面就不画，和真机没采到数据时一模一样。
     */
    private fun dayBars(labels: List<String>): List<UsageStore.Bar> {
        // 12:48 → hour/3 = 4 → 0/3/6/9/12 时这五根
        val lastSlot = (LocalTime.now().hour / 3).coerceIn(0, labels.lastIndex)
        return labels.mapIndexed { i, label ->
            if (i > lastSlot) {
                UsageStore.Bar(label, null)
            } else {
                UsageStore.Bar(label, kwh(NOW_KWH + (lastSlot - i) * PER_SLOT_KWH))
            }
        }
    }

    /**
     * 本周：周一到周日固定七根。今天这一根 = 当前读数，往前的日子依次更高，
     * **今天之后的日子留空**（还没到，真机也不会有读数）。
     */
    private fun weekBars(labels: List<String>): List<UsageStore.Bar> {
        // 周一 = 0 … 周日 = 6，今天在横轴上的位置
        val todayIndex = (LocalDate.now().dayOfWeek.value - 1).coerceIn(0, labels.lastIndex)
        return labels.mapIndexed { i, label ->
            if (i > todayIndex) {
                UsageStore.Bar(label, null)
            } else {
                UsageStore.Bar(label, kwh(NOW_KWH + (todayIndex - i) * PER_DAY_KWH))
            }
        }
    }

    /** 近一个月：五天一根，最后一根（含今天的这五天）= 当前读数 */
    private fun monthBars(labels: List<String>): List<UsageStore.Bar> {
        val lastIndex = labels.lastIndex
        return labels.mapIndexed { i, label ->
            // 从最近这个桶往回累加：离现在越远，剩余电量越高
            var value = NOW_KWH
            for (step in 0 until (lastIndex - i)) {
                value += PER_MONTH_WINDOW_KWH[step % PER_MONTH_WINDOW_KWH.size]
            }
            UsageStore.Bar(label, kwh(value))
        }
    }

    /** 统一保留 1 位小数并钳在 (0, 容量] 之间：柱顶数字和量程标注都更好读 */
    private fun kwh(value: Float): Float =
        (round(value * 10f) / 10f).coerceIn(0.1f, CAPACITY)
}
