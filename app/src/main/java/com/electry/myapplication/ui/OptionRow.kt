package com.electry.myapplication.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/**
 * ESP32 页单行选项的统一高度：56dp。
 *
 * 取 56dp 是为了和「连接状态」那张卡片里的 `SegmentedListItem`（M3 单行 ListItem）
 * 严丝合缝地对齐，整页从上到下的行高才会看起来是一条线。
 */
internal val OptionRowHeight = 56.dp

/** 行内左右内边距，也是卡片内容的水平基准 */
internal val OptionRowPadding = 16.dp

/**
 * ESP32 页统一的行样式：`图标 + 标题 + 尾部内容`。
 *
 * 只有一行，**不带第二行说明文字** —— 说明文字会把行撑到 72dp 以上，同一张页面里
 * 一半行 56dp、一半行 80dp，视觉上就会显得参差不齐。需要解释的东西放到别处说。
 *
 * @param trailing 尾部内容：当前值文字、展开箭头、开关都往这里放，靠右自动对齐
 * @param onClick  null 表示这行本身不可点（例如只有右侧开关响应）
 */
@Composable
internal fun OptionRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    // 置灰统一走 alpha，避免每个调用点各自记一套禁用色
    val contentAlpha = if (enabled) 1f else 0.38f

    Row(
        modifier = modifier
            .fillMaxWidth()
            // 用 heightIn 而不是固定 height：系统字体放大时行高能跟着长，不会被裁字
            .heightIn(min = OptionRowHeight)
            .clip(MaterialTheme.shapes.large)
            .then(
                if (onClick != null) {
                    Modifier.clickable(enabled = enabled, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = OptionRowPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
            )
            Spacer(Modifier.width(12.dp))
        }

        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
            modifier = Modifier.weight(1f),
        )

        trailing()
    }
}
