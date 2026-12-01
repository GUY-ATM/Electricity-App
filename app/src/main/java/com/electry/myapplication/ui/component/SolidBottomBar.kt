// 纯色滑块底部导航栏 —— 对标 SukiSU-Ultra 的非玻璃版本
// （manager/.../ui/component/bottombar/BottomBarMaterial.kt 里的 Surface + Row(SpaceBetween)
//  + FloatingNavItem）。
//
// 关键区别（之前那版做错了）：没有「一格宽」的固定滑块，而是**每个 tab 自己就是那块纯色底**。
//   - 未选中：底色 = 栏底色（看不见），只有图标，左右 padding 12dp
//   - 选中：底色变 primary，文字用 expandHorizontally 挤进来，左右 padding 变 16dp
//   - 整格套 animateContentSize()，所以块的宽度**跟着文字长度长出来**，两个邻居被顶开
//   - 底色用 animateColorAsState 过渡，不是硬切
//
// 因此「生长」是两个动作叠加的：块自己变宽 + 栏整体变宽（Surface 是 wrapContentWidth，
// 跟着 Row 的动画尺寸走）。没有任何玻璃、模糊、着色器。

package com.electry.myapplication.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 底栏的一项：文字 + 图标（选中态可换一个填充版图标） */
@Immutable
data class BottomBarItem(
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector = icon,
)

// ── 底栏尺寸：所有可调的数字都集中在这里，改观感只动这一段 ────────────────
// 数值取自 SukiSU 的 `BottomBarMaterial`（4 键版）：栏高 64dp、胶囊 48dp、
// 外壳左右内边距 8dp、未选中左右 12dp / 选中 16dp、图标 24dp、文字 labelLarge + Bold。
// 4 个键对 4 个键，所以这里是 1:1 照抄，没有再做比例换算。
val BottomBarHeight = 64.dp           // 栏的总高度 = 48dp 胶囊 + 上下各 8dp 内边距（垂直内边距由它决定）
val BottomBarVerticalPadding = 12.dp  // 栏与屏幕底/内容之间的上下留白，MainScreen 算占位高度时也要用
private val PillHeight = 48.dp         // 胶囊（选中色块 / 每个按钮的点击区）高度，48dp 是触摸热区下限
private val IconSize = 24.dp           // 图标边长；未选中时按钮宽 = 左右留白 + 它
private val ShellPadding = 8.dp        // 外壳左右内边距：选中色块的圆弧到外壳内沿的最小留白
private val TabPaddingIdle = 12.dp     // 未选中按钮的左右留白（只包住一个图标，所以是正方形观感）
private val TabPaddingActive = 16.dp   // 选中按钮的左右留白（图标 + 文字，比未选中更"胖"，撑开两侧）
private const val LABEL_SIZE = 14      // 标签字号，单位 sp；文字宽度也就是色块生长出来的宽度
private val LabelGap = 8.dp            // 图标与文字的间距（做进文字自身的 padding，收起时不会残留一条空缝）

/**
 * 浮岛底栏实际遮住的高度（栏高 + 上下留白 + 系统导航条）。
 *
 * 底栏是**浮在内容之上**的（不占 Scaffold 的 bottomBar 槽），所以每个页面的滚动列表
 * 必须自己预留这段底部空间，否则滑到最底时最后一项会被胶囊压住。
 * 由 MainScreen 统一提供，页面在 contentPadding 里读。
 */
val LocalBottomBarInset = compositionLocalOf { 0.dp }

/**
 * 纯色底栏。
 *
 * 栏撑满宽度（宽屏封顶 480dp），按钮按内容自适应宽度；
 * 每一格自己画底色块，所以「块」和「文字」是同一个东西长出来的，不会出现块比文字大一圈的观感。
 */
@Composable
fun SolidBottomBar(
    items: List<BottomBarItem>,
    selectedIndex: Int,
    onSelected: (index: Int) -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    accentContentColor: Color = MaterialTheme.colorScheme.onPrimary,
    inactiveContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    if (items.isEmpty()) return

    Surface(
        // 撑满可用宽度（宽屏封顶 480dp），和 SukiSU 一致：格子之间靠 Arrangement 均分留白，
        // 而不是让整条栏缩成一小坨挤在一起
        modifier = modifier.widthIn(max = 480.dp),
        shape = CircleShape,
        color = containerColor,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(BottomBarHeight)
                .padding(horizontal = ShellPadding)
                .selectableGroup(),
            // 与 SukiSU 一致：SpaceBetween，首尾两个键贴着外壳内边距，中间均分
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { index, item ->
                BottomBarTab(
                    item = item,
                    selected = index == selectedIndex,
                    pillColor = accentColor,
                    barColor = containerColor,
                    accentContentColor = accentContentColor,
                    inactiveContentColor = inactiveContentColor,
                    onClick = { if (index != selectedIndex) onSelected(index) },
                )
            }
        }
    }
}

/**
 * 单格 = 一块纯色胶囊 + 图标 + 会横向长出来的文字。
 *
 * 未选中时底色和栏同色（视觉上就是透明），只有图标；选中后底色过渡到主色，
 * `animateContentSize` 让整格宽度跟着文字一起长，相邻两格被自然顶开。
 */
@Composable
private fun BottomBarTab(
    item: BottomBarItem,
    selected: Boolean,
    pillColor: Color,
    barColor: Color,
    accentContentColor: Color,
    inactiveContentColor: Color,
    onClick: () -> Unit,
) {
    // 底色：未选中 = 栏底色（看不见），选中 = 主色
    val fillColor by animateColorAsState(
        targetValue = if (selected) pillColor else barColor,
        animationSpec = tween(durationMillis = 260),
        label = "tabFill",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) accentContentColor else inactiveContentColor,
        animationSpec = tween(durationMillis = 220),
        label = "tabContent",
    )

    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(stiffness = 800f),
        label = "tabPress",
    )

    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Row(
            modifier = Modifier
                .height(PillHeight)
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .clip(CircleShape)
                .background(fillColor)
                .selectable(
                    selected = selected,
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Tab,
                    onClick = onClick,
                )
                // 关键：整格尺寸跟着内容（就是文字宽度）弹簧生长
                .animateContentSize(
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
                )
                // 选中的那一格更"胖"一点，撑开两侧留白
                .padding(horizontal = if (selected) TabPaddingActive else TabPaddingIdle)
                .semantics { contentDescription = item.label },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (selected) item.selectedIcon else item.icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(IconSize),
            )

            // 文字横向长出来：宽度 0 → 实测宽度（有几个字就多宽），同时淡入
            AnimatedVisibility(
                visible = selected,
                enter = fadeIn(tween(durationMillis = 140)) +
                        expandHorizontally(
                            animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
                            expandFrom = Alignment.Start,
                        ),
                exit = fadeOut(tween(durationMillis = 90)) +
                        shrinkHorizontally(
                            animationSpec = tween(durationMillis = 150, easing = FastOutLinearInEasing),
                            shrinkTowards = Alignment.Start,
                        ),
            ) {
                Text(
                    text = item.label,
                    color = contentColor,
                    fontSize = LABEL_SIZE.sp,
                    // 与 SukiSU 相同：labelLarge + Bold
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Visible,
                    // 间距放进文字里，收起来时不会留下一条空缝
                    modifier = Modifier.padding(start = LabelGap),
                )
            }
        }
    }
}
