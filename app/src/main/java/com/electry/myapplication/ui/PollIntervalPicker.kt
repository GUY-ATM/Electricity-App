package com.electry.myapplication.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import com.electry.myapplication.ble.BleProtocol
import com.sukisu.ultra.ui.component.material.OffsetAnchoredExpressiveMenu
import com.sukisu.ultra.ui.component.material.trackPressPosition

/** 弹层里可见的档位个数，其余靠滑动查看 */
private const val VISIBLE_ITEMS = 3

/** M3 可选中菜单项的最小高度（MenuTokens.ListItemContainerHeight 量级），仅作首次估算 */
private val DEFAULT_ITEM_HEIGHT = 44.dp

/** 把毫秒间隔显示成档位名：整小时 → "3 小时"，否则 → "5 分钟"（向上取整）。 */
fun pollIntervalLabel(ms: Long): String {
    val hour = 3_600_000L
    return if (ms >= hour && ms % hour == 0L) {
        "${ms / hour} 小时"
    } else {
        "${(ms + 59_999L) / 60_000L} 分钟"
    }
}

/**
 * 电量获取频率选择器：Material 3 下拉选项样式（与「设置 → 周期」同一套交互）。
 *
 * 一行"图标 + 标题 + 当前值 + 展开箭头"，高度与页内其他选项一致（[OptionRow]），
 * 点整行弹出档位菜单，选中一项立即下发。没有副标题：副标题会把行撑高，
 * 而这一页所有选项都要求同高。
 *
 * 弹层只露出 3 项（12 个档位全铺开会顶满半屏），其余上下滑动查看；
 * 打开时自动滚到当前选中项附近，不用从 1 小时一路划到 12 小时。
 * 为什么是档位而不是输入框：
 *  - 毫秒数对用户没有意义，也没法判断 3600000 和 7200000 差多少；
 *  - 手输任意数字会撞上固件的钳制范围（上限 12 小时），输了却没生效，很难察觉。
 *
 * 选中态取自固件回显（[selectedMs]）而不是本地点击——固件没执行时菜单里不会打勾。
 * 固件默认 1 小时并写进 NVS，所以首次连接就有选中项，改过之后断电重启依旧保持。
 *
 * @param selectedMs 固件当前生效的间隔（毫秒），null 表示还没拿到
 * @param enabled    未连接设备时置灰且不弹菜单
 * @param onSelect   选中档位回调，参数为该档位的毫秒值
 * @param title      行标题
 * @param icon       行首图标，null 则不留图标位
 */
@Composable
fun PollIntervalPicker(
    selectedMs: Long?,
    enabled: Boolean,
    onSelect: (Long) -> Unit,
    modifier: Modifier = Modifier,
    title: String = "获取频率",
    icon: ImageVector? = Icons.Rounded.Schedule,
) {
    val options = BleProtocol.POLL_INTERVAL_OPTIONS
    // -1 表示固件回显的不是档位值（旧固件/被钳制过），此时菜单不打勾，右侧显示"当前 X"
    val matchedIndex = options.indexOfFirst { selectedMs != null && it == selectedMs }

    val haptic = LocalHapticFeedback.current
    var expanded by remember { mutableStateOf(false) }
    var anchorOffset by remember { mutableStateOf(IntOffset.Zero) }

    val valueText = when {
        selectedMs == null -> "未同步"
        matchedIndex >= 0 -> pollIntervalLabel(options[matchedIndex])
        else -> "当前 ${pollIntervalLabel(selectedMs)}"
    }
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "pollArrow",
    )

    // ---- 弹层：只露出 3 项，其余上下滑动 ----
    // 项高先按 M3 菜单项最小高度（44dp）估，量到真实值后校正（跟随系统字体缩放）
    var itemHeightPx by remember { mutableIntStateOf(0) }
    val itemHeight = if (itemHeightPx > 0) {
        with(LocalDensity.current) { itemHeightPx.toDp() }
    } else {
        DEFAULT_ITEM_HEIGHT
    }
    val scrollState = rememberScrollState()
    // 打开时把选中项滚进可视区（上方留一项），避免"当前是 8 小时、一打开却只看见 1 小时"
    val scrollStartIndex = (matchedIndex - 1).coerceAtLeast(0)
    LaunchedEffect(expanded, itemHeightPx, scrollState.maxValue) {
        if (expanded && itemHeightPx > 0) {
            scrollState.scrollTo(scrollStartIndex * itemHeightPx)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .trackPressPosition { anchorOffset = it.round() },
    ) {
        OptionRow(
            title = title,
            icon = icon,
            enabled = enabled,
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                expanded = true
            },
            trailing = {
                Text(
                    valueText,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    },
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起选项" else "展开选项",
                    tint = if (enabled) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    },
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(arrowRotation),
                )
            },
        )

        OffsetAnchoredExpressiveMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            anchorOffset = anchorOffset,
            // 自己接管滚动：这里要限高成"只显示 3 项"，再让用户往下滑
            scrollable = false,
        ) {
            Column(
                modifier = Modifier
                    .heightIn(max = itemHeight * VISIBLE_ITEMS)
                    .verticalScroll(scrollState),
            ) {
                options.forEachIndexed { index, ms ->
                    SelectableDropdownMenuItem(
                        text = { Text(pollIntervalLabel(ms)) },
                        selected = index == matchedIndex,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                            onSelect(ms)
                            expanded = false
                        },
                        shapes = MenuDefaults.itemShape(index = index, count = options.size),
                        selectedLeadingIcon = {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(MenuDefaults.LeadingIconSize),
                            )
                        },
                        // 记下真实项高（用户放大字体时会比 44dp 高），按它算可视区高度
                        modifier = if (index == 0) {
                            Modifier.onSizeChanged { itemHeightPx = it.height }
                        } else {
                            Modifier
                        },
                    )
                }
            }
        }
    }
}
