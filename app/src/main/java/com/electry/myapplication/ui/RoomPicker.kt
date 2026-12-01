package com.electry.myapplication.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import com.electry.myapplication.ble.BleProtocol
import com.electry.myapplication.ble.RoomConfig
import com.sukisu.ultra.ui.component.material.ExpressiveDialog
import com.sukisu.ultra.ui.component.material.OffsetAnchoredExpressiveMenu
import com.sukisu.ultra.ui.component.material.trackPressPosition

/** 弹层里可见的项数，其余滑动（与频率选择器一致，避免长菜单顶满半屏） */
private const val ROOM_VISIBLE_ITEMS = 4

/** M3 可选中菜单项最小高度，仅首次估算，量到真实值后校正 */
private val DEFAULT_ITEM_HEIGHT = 44.dp

/** 展开后子项相对卡片左边多缩进的距离：让子项标题与父行标题（图标 24 + 间距 12）对齐 */
private val CHILD_INDENT = 36.dp

/**
 * 「查询房间」卡片：楼栋 / 编号 / 房间号，改了立刻下发。
 *
 * **默认收起**：这三个值合起来就是一间具体的宿舍，宿舍里屏幕经常亮着给旁人看，
 * 所以收起态只显示同步状态，点标题行才展开选择器。
 *
 * 收起态占用一行标准高度（[OptionRow]，56dp），与页内「获取频率」「同步电池配色」
 * 「屏幕屏保」完全同高，不会有哪一行突然高出半截。
 *
 * 界面只给用户看得懂的楼号、编号、门牌号，
 * 接口那边楼栋可能带固定偏移（见 [BleProtocol.mapBuilding]），但这层对应关系由固件负责，
 * App 既不展示也不参与计算，下发永远是原始楼栋号。
 *
 * 注意中间那位是**编号**，不是楼层（详见 [RoomConfig.code]）。
 *
 * @param room     当前显示值（未连接时来自本地缓存，连接后以固件回显为准）
 * @param hardware 固件回显的房间，null 表示还没拿到 / 旧固件不支持
 * @param enabled  未连接时整块置灰，不能改（改了也发不出去）
 * @param onApply  用户选了新值后回调，由调用方下发
 */
@Composable
fun RoomSettingCard(
    room: RoomConfig,
    hardware: RoomConfig?,
    enabled: Boolean,
    onApply: (RoomConfig) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 已同步判定：三个字段完全一致
    val inSync = hardware == room

    var numberDialog by remember { mutableStateOf(false) }

    // 默认收起：宿舍里屏幕经常是亮给别人看的，楼栋 / 编号 / 房间号不该主动摊在界面上。
    // 收起态只说"已同步 / 待同步 / 未同步"，点标题行才展开三个选择器 —— 要看就自己点开。
    var expanded by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        OptionRow(
            title = "查询房间",
            icon = Icons.Rounded.MeetingRoom,
            onClick = { expanded = !expanded },
            trailing = {
                Text(
                    when {
                        hardware == null -> "未同步"
                        inSync -> "已同步"
                        else -> "待同步"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起房间设置" else "展开房间设置",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(if (expanded) 180f else 0f),
                )
            },
        )

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = CHILD_INDENT, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // 楼栋：只显示楼号，选项范围见 ROOM_BUILDING_OPTIONS
                SelectRow(
                    title = "楼栋",
                    valueText = "${room.building} 号楼",
                    options = BleProtocol.ROOM_BUILDING_OPTIONS,
                    selectedIndex = BleProtocol.ROOM_BUILDING_OPTIONS.indexOf(room.building),
                    optionLabel = { "$it 号楼" },
                    enabled = enabled,
                    onSelect = { raw -> onApply(room.copy(building = raw)) },
                )

                // 编号：协议三个参数里的中间那一位，**不是楼层**。
                // 取值 1~12 只是它的取值范围，恰好和楼层数重合，早期误标成"楼层"。
                SelectRow(
                    title = "编号",
                    valueText = "${room.code}",
                    options = BleProtocol.ROOM_CODE_OPTIONS,
                    selectedIndex = BleProtocol.ROOM_CODE_OPTIONS.indexOf(room.code),
                    optionLabel = { "$it" },
                    enabled = enabled,
                    onSelect = { onApply(room.copy(code = it)) },
                )

                // 房间号是三位/四位数，每层几十个房间，用输入框更省事；确认后才下发
                SelectRow(
                    title = "房间号",
                    valueText = "${room.room} 室",
                    options = emptyList(),
                    selectedIndex = -1,
                    optionLabel = { "" },
                    enabled = enabled,
                    onSelect = null,
                    onClick = { if (enabled) numberDialog = true },
                )
            }
        }
    }

    if (numberDialog) {
        NumberInputDialog(
            title = "房间号",
            label = "门牌号，如 101",
            initial = room.room,
            range = BleProtocol.ROOM_NUMBER_MIN..BleProtocol.ROOM_NUMBER_MAX,
            maxDigits = 4,
            onDismiss = { numberDialog = false },
            onConfirm = {
                numberDialog = false
                onApply(room.copy(room = it))
            },
        )
    }
}

/* ============================ 单行控件 ============================ */

/**
 * 一行"标题 + 当前值 + 箭头"，与页内其他行同高（[OptionRow]）。
 *
 * [options] 非空时点开弹菜单（限高 [ROOM_VISIBLE_ITEMS] 项，其余滑动）；
 * 为空时走 [onClick]（房间号用的是输入对话框）。
 *
 * 不再铺 `surfaceContainerHigh` 底色：它比卡片底色深一档，深色主题下看起来
 * 就像卡片里嵌了一个黑框。箭头 + 水波纹已经足够说明这行能点。
 */
@Composable
private fun SelectRow(
    title: String,
    valueText: String,
    options: List<Int>,
    selectedIndex: Int,
    optionLabel: (Int) -> String,
    enabled: Boolean,
    onSelect: ((Int) -> Unit)?,
    onClick: (() -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    var expanded by remember { mutableStateOf(false) }
    var anchorOffset by remember { mutableStateOf(IntOffset.Zero) }

    // 弹层项高：先按 44dp 估，量到真实值再校正（跟随系统字体缩放）
    var itemHeightPx by remember { mutableIntStateOf(0) }
    val itemHeight = if (itemHeightPx > 0) {
        with(LocalDensity.current) { itemHeightPx.toDp() }
    } else {
        DEFAULT_ITEM_HEIGHT
    }
    val scrollState = rememberScrollState()
    val scrollStartIndex = (selectedIndex - 1).coerceAtLeast(0)
    LaunchedEffect(expanded, itemHeightPx, scrollState.maxValue) {
        if (expanded && itemHeightPx > 0 && options.isNotEmpty()) {
            scrollState.scrollTo(scrollStartIndex * itemHeightPx)
        }
    }

    val hasMenu = options.isNotEmpty() && onSelect != null

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .trackPressPosition { anchorOffset = it.round() },
    ) {
        OptionRow(
            title = title,
            enabled = enabled,
            onClick = {
                if (hasMenu) {
                    haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                    expanded = true
                } else {
                    onClick?.invoke()
                }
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
                    if (hasMenu) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.ChevronRight,
                    contentDescription = if (!hasMenu) null else if (expanded) "收起选项" else "展开选项",
                    tint = if (enabled) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    },
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(if (hasMenu && expanded) 180f else 0f),
                )
            },
        )

        if (hasMenu) {
            OffsetAnchoredExpressiveMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                anchorOffset = anchorOffset,
                // 自己接管滚动（要限高成 4 项）
                scrollable = false,
            ) {
                Column(
                    modifier = Modifier
                        .heightIn(max = itemHeight * ROOM_VISIBLE_ITEMS)
                        .verticalScroll(scrollState),
                ) {
                    options.forEachIndexed { index, value ->
                        SelectableDropdownMenuItem(
                            text = { Text(optionLabel(value)) },
                            selected = index == selectedIndex,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                onSelect(value)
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
}

/**
 * 数字输入对话框。只接受数字，超范围时"确定"置灰。
 *
 * 为什么房间号不用下拉：三位数、每层几十个房间，列出来既长又容易点歪，
 * 直接填手上那个门牌号最省事。ESP32 页的「宿舍电量上限」也复用它：
 * 额度是个精确数字，敲比拖准。
 */
@Composable
internal fun NumberInputDialog(
    title: String,
    label: String,
    initial: Int,
    range: IntRange,
    maxDigits: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var text by remember { mutableStateOf(if (initial > 0) initial.toString() else "") }
    val parsed = text.toIntOrNull()
    val valid = parsed != null && parsed in range

    ExpressiveDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { input ->
                    // 只留数字，位数超出的直接丢弃（而不是提交后报错）
                    text = input.filter { it.isDigit() }.take(maxDigits)
                },
                singleLine = true,
                isError = text.isNotEmpty() && !valid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                label = { Text(label) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
        confirmButton = {
            TextButton(
                onClick = { parsed?.let(onConfirm) },
                enabled = valid,
            ) { Text("确定") }
        },
    )
}
