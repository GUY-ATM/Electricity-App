package com.electry.myapplication.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver

/**
 * 主页电池液体的颜色定义 —— 也是同步给 ESP32 屏幕的唯一色源。
 *
 * 为什么要单独抽出来：
 *  - 主页把液体以 0.9 的 alpha 叠在电池外壳（surfaceContainer）上绘制，人眼看到的是
 *    **混合后的颜色**，不是 primary 原值。直接下发 primary，屏幕上的液柱会比 App 里
 *    亮一档，两端对不上。
 *  - 所以这里用同一个公式算出"肉眼看到的液体色"，主页绘制和 BLE 下发都调它，
 *    以后调整 alpha 或换背景色，两端也不会脱钩。
 *
 * 用户不需要选色：颜色始终跟随 App 当前主题，连上设备时自动下发。
 */
object BatteryLiquidStyle {

    /** 液体绘制不透明度。主页 Canvas 与 compositeOver 必须用同一个值。 */
    const val LIQUID_ALPHA = 0.9f

    /**
     * 液体在屏幕上实际呈现（不透明）的颜色。
     *
     * @param primary 主题主色（MaterialTheme.colorScheme.primary）
     * @param shell   电池外壳底色（MaterialTheme.colorScheme.surfaceContainer）
     */
    fun liquidColor(primary: Color, shell: Color): Color =
        primary.copy(alpha = LIQUID_ALPHA).compositeOver(shell)
}
