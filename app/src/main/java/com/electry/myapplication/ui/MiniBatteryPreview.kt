package com.electry.myapplication.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 主页顶部那颗电池的迷你版，专供「屏幕颜色校准」页做肉眼对比。
 *
 * 与主页 [LiquidPowerGauge] 的区别（刻意简化）：
 *  - **满电**：液体铺满整个外壳，得到一块完整、无渐变的纯色区域 —— 校色时人眼最容易
 *    判断"这块蓝和屏幕上那块蓝是不是同一个蓝"。半满会出现液体/空白两块颜色，
 *    对比时眼睛不知道该看哪一块。
 *  - **不做波浪动画**：液面是一条直线。主页那条正弦波在几十 dp 的小尺寸里会变成
 *    毛边，反而干扰判断，也省掉每帧重绘。
 *  - **尺寸更小**：塞进设置卡片里，滑动滑块时能和实体屏幕同屏对照。
 *
 * 颜色仍走 [BatteryLiquidStyle.liquidColor]，与主页液面、下发到硬件的值是同一个源，
 * 所以把这个小电池和 ESP32 屏幕上的液柱放一起看，就是在比同一个颜色。
 *
 * @param ratio 液位（0~1），默认满电
 * @param width 壳体宽度
 * @param height 壳体高度（圆角、极耳尺寸都按它等比推导）
 * @param label 壳体中央的文字，null 则不显示
 */
@Composable
fun MiniBatteryPreview(
    modifier: Modifier = Modifier,
    ratio: Float = 1f,
    width: Dp = 132.dp,
    height: Dp = 48.dp,
    label: String? = "100%",
) {
    val shell = MaterialTheme.colorScheme.surfaceContainer
    val outline = MaterialTheme.colorScheme.outline
    // 与主页液面同源：0.9 alpha 预合成到外壳底色上
    val liquid = BatteryLiquidStyle.liquidColor(MaterialTheme.colorScheme.primary, shell)

    // 主页壳体是 28dp / 150dp 高，这里按同一比例缩放，形状才像同一颗电池
    val bodyShape = RoundedCornerShape(height * 0.26f)
    val nibShape = RoundedCornerShape(topEnd = height * 0.08f, bottomEnd = height * 0.08f)

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 电池主体：外壳 + 液体（直线液面）+ 中央百分比
        Box(
            modifier = Modifier
                .width(width)
                .height(height)
                .clip(bodyShape)
                .background(shell)
                .border(1.dp, outline, bodyShape),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val fillWidth = size.width * ratio.coerceIn(0f, 1f)
                if (fillWidth > 0f) {
                    drawRect(
                        color = liquid,
                        topLeft = Offset.Zero,
                        size = Size(fillWidth, size.height),
                    )
                }
            }
            if (label != null) {
                Text(
                    text = label,
                    // 字号跟随壳体高度，改尺寸时不用再调
                    fontSize = (height.value * 0.34f).sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        // 右侧极耳（充电触点）：与主体同色填充 —— 首页那颗电池的极耳是空壳，
        // 但这里要的是"多一块纯色给眼睛采样"，所以跟着液体一起上色；描边保持与主体一致
        Spacer(Modifier.width(2.dp))
        Box(
            modifier = Modifier
                .width(height * 0.14f)
                .height(height * 0.42f)
                .clip(nibShape)
                .background(liquid)
                .border(1.dp, outline, nibShape),
        )
    }
}
