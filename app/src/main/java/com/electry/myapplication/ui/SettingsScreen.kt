package com.electry.myapplication.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.electry.myapplication.DemoModeStore
import com.electry.myapplication.DeviceScanStore
import com.electry.myapplication.StatsPeriod
import com.electry.myapplication.StatsPeriodStore
import com.electry.myapplication.ui.component.LocalBottomBarInset
import com.sukisu.ultra.ui.component.material.ExpressiveScaffold
import com.sukisu.ultra.ui.component.material.SegmentedColumn
import com.sukisu.ultra.ui.component.material.SegmentedDropdownItem
import com.sukisu.ultra.ui.component.material.SegmentedListItem
import com.sukisu.ultra.ui.component.material.SegmentedSwitchItem
import com.sukisu.ultra.ui.component.material.expressiveTopAppBarColors

/**
 * 设置主界面：照搬 SukiSU SettingsMaterial.kt 的结构与组件。
 * 仅保留 UI，不含真实功能；已裁剪 Root/KernelSU 相关业务项
 * （更新开关、Su Compat、Kernel Umount、SELinux Hide、SU Log、ADB Root、
 *  软重启、卸载、KPM、SuSFS、自动越狱等）。
 * 本项目另已移除：界面风格、语言、图标切换、发送日志。
 * 「主题」「动画调节」可点击进入对应子页面。
 */
@Composable
fun SettingsScreen(
    onOpenTheme: () -> Unit,
    onOpenAnimation: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenOpenSource: () -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    ExpressiveScaffold(
        topBar = {
            TopBar(scrollBehavior = scrollBehavior)
        },
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .padding(paddingValues)
                // 浮岛底栏盖在内容上，设置项底部要让出它的高度，最后一项才能滚到胶囊上方
                .padding(bottom = LocalBottomBarInset.current + 16.dp)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(rememberScrollState())
        ) {
            // 外观
            SegmentedColumn(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                content = listOf(
                    {
                        SegmentedDropdownItem(
                            icon = Icons.Rounded.DateRange,
                            title = "周期",
                            summary = "主页剩余电量统计的时间范围",
                            items = StatsPeriod.entries.map { it.label },
                            selectedIndex = StatsPeriod.entries.indexOf(StatsPeriodStore.period),
                            onItemSelected = { index ->
                                StatsPeriodStore.updatePeriod(StatsPeriod.entries[index])
                            }
                        )
                    },
                    {
                        SegmentedListItem(
                            onClick = onOpenTheme,
                            headlineContent = { Text("主题") },
                            supportingContent = { Text("调色板、颜色模式与页面缩放") },
                            leadingContent = { Icon(Icons.Filled.Palette, "主题") },
                            trailingContent = {
                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    null
                                )
                            }
                        )
                    },
                    {
                        SegmentedListItem(
                            onClick = onOpenAnimation,
                            headlineContent = { Text("动画") },
                            supportingContent = { Text("控制主页各动画的开关") },
                            leadingContent = { Icon(Icons.Rounded.Animation, "动画调节") },
                            trailingContent = {
                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    null
                                )
                            }
                        )
                    },
                    {
                        SegmentedSwitchItem(
                            icon = Icons.Rounded.BluetoothSearching,
                            title = "只看 ESP32",
                            summary = "设备列表仅显示 BATT 开头的目标设备",
                            checked = DeviceScanStore.onlyEsp32,
                            onCheckedChange = { DeviceScanStore.setOnlyEsp32(it) },
                        )
                    },
                    {
                        SegmentedSwitchItem(
                            icon = Icons.Rounded.Science,
                            title = "演示模式",
                            summary = "不连接设备，界面展示示例数据",
                            checked = DemoModeStore.enabled,
                            onCheckedChange = { DemoModeStore.setEnabled(it) },
                        )
                    },
                )
            )

            // 关于 / 开源
            SegmentedColumn(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                content = listOf(
                    {
                        SegmentedListItem(
                            onClick = onOpenAbout,
                            headlineContent = { Text("关于") },
                            supportingContent = { Text("版本、项目主页与反馈") },
                            leadingContent = {
                                Icon(
                                    Icons.Filled.Info,
                                    "关于"
                                )
                            },
                            trailingContent = {
                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    null
                                )
                            },
                        )
                    },
                    // 开源项目
                    {
                        SegmentedListItem(
                            onClick = onOpenOpenSource,
                            headlineContent = { Text("开源项目") },
                            supportingContent = { Text("第三方库与许可证") },
                            leadingContent = {
                                Icon(
                                    Icons.Rounded.Code,
                                    "开源项目"
                                )
                            },
                            trailingContent = {
                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    null
                                )
                            },
                        )
                    }
                )
            )



            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun TopBar(
    scrollBehavior: TopAppBarScrollBehavior? = null
) {
    LargeFlexibleTopAppBar(
        title = { Text("设置") },
        colors = expressiveTopAppBarColors(),
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        scrollBehavior = scrollBehavior
    )
}
