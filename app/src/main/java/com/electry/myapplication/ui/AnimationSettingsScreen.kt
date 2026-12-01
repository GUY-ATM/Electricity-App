package com.electry.myapplication.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.electry.myapplication.AnimEasing
import com.electry.myapplication.AnimationStore
import com.electry.myapplication.ui.component.LocalBottomBarInset
import com.sukisu.ultra.ui.component.material.ExpressiveScaffold
import com.sukisu.ultra.ui.component.material.SegmentedColumn
import com.sukisu.ultra.ui.component.material.SegmentedDropdownItem
import com.sukisu.ultra.ui.component.material.SegmentedSwitchItem
import com.sukisu.ultra.ui.component.material.TonalCard
import com.sukisu.ultra.ui.component.material.TopBarBackButton
import com.sukisu.ultra.ui.component.material.expressiveTopAppBarColors

/**
 * 动画调节界面：控制主页各动画的开关。
 * 头部结构与「主题」设置页保持一致（ExpressiveScaffold + LargeFlexibleTopAppBar + 返回按钮）。
 * 电池液面无限波浪动画永久保留，不受这里任何开关影响。
 */
@Composable
fun AnimationSettingsScreen(
    onBack: () -> Unit = {},
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    ExpressiveScaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                navigationIcon = {
                    TopBarBackButton(onClick = onBack)
                },
                title = { Text("动画") },
                colors = expressiveTopAppBarColors(),
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
    ) { paddingValues ->
        val navBars = WindowInsets.navigationBars.asPaddingValues()
        val captionBar = WindowInsets.captionBar.asPaddingValues()

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            // 浮岛底栏盖在内容上，列表底部要让出它的高度
            contentPadding = PaddingValues(bottom = LocalBottomBarInset.current + 16.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            item {
                // ① 动画类型放最上面：它决定"所有动画怎么动"，是先于"开不开"的全局手感。
                // 交互与「设置 → 周期」完全一致 —— 整行可点，从按下位置弹出菜单、选中打勾、
                // 右侧回显当前值（不做行内展开，那会把下面几项顶走，也不像"做了一次选择"）。
                //
                // 四个动画全关时它置灰、点不动：曲线是"怎么动"的参数，一个动画都不开的时候
                // 改了也看不出任何变化，留着可点只会让人以为设置坏了。
                // 判定用 anyOn（只要还开着任意一项就允许调），不是 allOn。
                SegmentedColumn(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    content = listOf(
                        {
                            val anyOn = AnimationStore.anyOn
                            SegmentedDropdownItem(
                                icon = Icons.Rounded.Speed,
                                title = "动画类型",
                                // 弹层里每项只能放一行文字，所以把当前曲线的说明留在标题下面，
                                // 选完能立刻知道它是什么手感（不改变时长，只改曲线形状）
                                summary = if (anyOn) {
                                    AnimationStore.easing.summary
                                } else {
                                    "全部动画已关闭，先开启任意一项再选"
                                },
                                items = AnimEasing.entries.map { it.label },
                                enabled = anyOn,
                                selectedIndex = AnimEasing.entries.indexOf(AnimationStore.easing),
                                onItemSelected = { index ->
                                    AnimationStore.setEasing(AnimEasing.entries[index])
                                },
                            )
                        },
                    ),
                )
            }

            item {
                // ② 动画速率：滑杆写法照搬「ESP32 → 屏幕亮度 / 颜色校准」（标签 + 数值 + Slider）。
                //
                // 关键点：这里改的是**一个整体倍数**，不是某几个动画的时长。
                // 主页所有时长都经 AnimationStore.scaledDuration() 除以它，
                // 先后关系、错峰间隔、收尾时刻一起等比缩放 ——
                // 所以无论滑到哪里，整页动画依旧同时开始、同时结束。
                //
                // 与「动画类型」同理：四项全关时置灰，一个动画都不开的时候调速看不出任何变化。
                val anyOn = AnimationStore.anyOn
                // 拖动过程只改本地草稿，松手才落到 store：
                // 逐帧写 SharedPreferences 没必要，而且主页那边每次落值都会重播入场，
                // 边拖边写会让动画一直重来（看起来像卡住）。
                var speedDraft by remember { mutableStateOf(AnimationStore.speed) }
                LaunchedEffect(AnimationStore.speed) { speedDraft = AnimationStore.speed }
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Timer,
                                contentDescription = null,
                                tint = if (anyOn) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                                },
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "动画速率",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    color = if (anyOn) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                    },
                                )
                                Text(
                                    "整页一起加快或放慢，先后顺序不变",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(
                                // 1.0× 是基准时长：数值越大越快
                                String.format(java.util.Locale.US, "%.1f×", speedDraft),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (anyOn) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                                },
                            )
                        }

                        Slider(
                            value = speedDraft,
                            onValueChange = { speedDraft = it },
                            onValueChangeFinished = { AnimationStore.setSpeed(speedDraft) },
                            valueRange = AnimationStore.SPEED_MIN..AnimationStore.SPEED_MAX,
                            // 0.5→2.0 每 0.1 一档：中间 15 个刻度值，去掉两个端点即 14 段间隔
                            steps = 14,
                            enabled = anyOn,
                        )

                        // 两端标注：Slider 只给位置不给语义，写清楚哪边快哪边慢
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "${String.format(java.util.Locale.US, "%.1f", AnimationStore.SPEED_MIN)}× 更慢",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                "${String.format(java.util.Locale.US, "%.1f", AnimationStore.SPEED_MAX)}× 更快",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item {
                // ③ 动画开关：原来独立成卡的「一键全开 / 一键全关」合并成第一行的「全开」开关，
                //    再和四个单项开关放进同一个容器。
                //    - 打开：四个全开（一项都不漏）；
                //    - 关闭：四个全关，之后用户自己勾想要的那几项（部分开启）。
                //    「全开」的状态由四个开关推导（AnimationStore.allOn），所以单独关掉某一项时
                //    它自动跳回关闭态，不会出现"全开却只开了三个"的矛盾状态。
                SegmentedColumn(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    content = listOf(
                        {
                            val allOn = AnimationStore.allOn
                            SegmentedSwitchItem(
                                icon = Icons.Rounded.PlayArrow,
                                title = "全开",
                                summary = when {
                                    allOn -> "四个动画全部开启；关掉后可单独选择"
                                    AnimationStore.anyOn -> "部分开启：只有打开的那几项在生效"
                                    else -> "全部动画已关闭；打开即全部开启"
                                },
                                checked = allOn,
                                onCheckedChange = { AnimationStore.setAll(it) },
                            )
                        },
                        {
                            SegmentedSwitchItem(
                                icon = Icons.Rounded.Bolt,
                                title = "电池生长动画",
                                summary = "进入主页时电量液体从零涨到目标值",
                                checked = AnimationStore.batteryFill,
                                onCheckedChange = { AnimationStore.setBatteryFill(it) }
                            )
                        },
                        {
                            SegmentedSwitchItem(
                                icon = Icons.Rounded.Bluetooth,
                                title = "设备状态徽标动画",
                                summary = "未连接是卡片右上角的浅色徽标，连接后旋转放大变绿并换成连接图标",
                                checked = AnimationStore.deviceRadiation,
                                onCheckedChange = { AnimationStore.setDeviceRadiation(it) }
                            )
                        },
                        {
                            SegmentedSwitchItem(
                                icon = Icons.Rounded.TrendingUp,
                                title = "数字增长动画",
                                summary = "剩余电量与预计可用数字从零滚动增长",
                                checked = AnimationStore.numberCount,
                                onCheckedChange = { AnimationStore.setNumberCount(it) }
                            )
                        },
                        {
                            SegmentedSwitchItem(
                                icon = Icons.Rounded.BarChart,
                                title = "柱状图生长动画",
                                summary = "用电统计柱子从底部向上生长",
                                checked = AnimationStore.barChart,
                                onCheckedChange = { AnimationStore.setBarChart(it) }
                            )
                        },
                    )
                )
            }

            item {
                Text(
                    text = "少量的动画有助于节省手机电池电量。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            item {
                Spacer(modifier = Modifier.height(16.dp + navBars.calculateBottomPadding() + captionBar.calculateBottomPadding()))
            }
        }
    }
}
