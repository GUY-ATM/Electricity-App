package com.electry.myapplication.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.sukisu.ultra.ui.component.material.ExpressiveDialog
import com.electry.myapplication.ui.component.LocalBottomBarInset
import com.sukisu.ultra.ui.component.material.ExpressiveScaffold
import com.sukisu.ultra.ui.component.material.SegmentedColumn
import com.sukisu.ultra.ui.component.material.SegmentedListItem
import com.sukisu.ultra.ui.component.material.TopBarBackButton
import com.sukisu.ultra.ui.component.material.expressiveTopAppBarColors

/**
 * 开源项目页：一条平铺清单，行尾就是许可证名。
 *
 * 对齐 SukiSU 的许可证页 —— 列表只回答"用了谁、什么协议"，细节（用途/版权/主页）
 * 放到点击后的弹窗里，不再按端分组、不再写项目简介，避免一屏全是文字。
 */
@Composable
fun OpenSourceScreen(
    onBack: () -> Unit = {},
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val context = LocalContext.current
    var selected by remember { mutableStateOf<LicenseItem?>(null) }
    var copied by remember { mutableStateOf(false) }

    ExpressiveScaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                navigationIcon = { TopBarBackButton(onClick = onBack) },
                title = { Text("开源项目") },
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
                SegmentedColumn(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    content = licenses.map { lib ->
                        {
                            SegmentedListItem(
                                onClick = {
                                    copied = false
                                    selected = lib
                                },
                                headlineContent = { Text(lib.name) },
                                trailingContent = {
                                    Text(
                                        lib.license,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                },
                            )
                        }
                    },
                )
            }

            item {
                Spacer(
                    modifier = Modifier.height(
                        16.dp + navBars.calculateBottomPadding() + captionBar.calculateBottomPadding()
                    )
                )
            }
        }
    }

    selected?.let { lib ->
        ExpressiveDialog(
            onDismissRequest = { selected = null },
            title = { Text(lib.name) },
            text = {
                Column {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            lib.license,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    DialogLine("用途", lib.usage)
                    DialogLine("版权", lib.copyright)
                    DialogLine("主页", lib.homepage)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    copyToClipboard(context, lib.homepage)
                    copied = true
                    Toast.makeText(context, "已复制主页地址", Toast.LENGTH_SHORT).show()
                }) {
                    Text(if (copied) "已复制" else "复制主页")
                }
            },
            confirmButton = {
                TextButton(onClick = { selected = null }) { Text("关闭") }
            },
        )
    }
}

/* ============================ 数据 ============================ */

private data class LicenseItem(
    val name: String,
    val license: String,
    val usage: String,
    val copyright: String,
    val homepage: String,
)

private val licenses = listOf(
    LicenseItem(
        "Jetpack Compose",
        "Apache-2.0",
        "声明式 UI 框架",
        "Copyright (C) The Android Open Source Project",
        "https://developer.android.com/jetpack/compose",
    ),
    LicenseItem(
        "Material 3 Expressive",
        "Apache-2.0",
        "设计系统与组件",
        "Copyright (C) The Android Open Source Project",
        "https://m3.material.io/",
    ),
    LicenseItem(
        "miuix (miuix-kmp)",
        "Apache-2.0",
        "列表弹性滚动与页面转场",
        "Copyright (C) miuix / Yukonga",
        "https://github.com/miuix-kotlin-multiplatform/miuix",
    ),
    LicenseItem(
        "Kotlin & Coroutines",
        "Apache-2.0",
        "语言与异步/Flow",
        "Copyright (C) JetBrains s.r.o. and Kotlin contributors",
        "https://kotlinlang.org/",
    ),
    LicenseItem(
        "Material Kolor",
        "Apache-2.0",
        "动态取色",
        "Copyright (C) Material Kolor contributors",
        "https://github.com/jordond/materialkolor",
    ),
    LicenseItem(
        "SukiSU Ultra",
        "GPL-3.0",
        "界面结构与组件的参考实现",
        "Copyright (C) SukiSU-Ultra contributors",
        "https://github.com/SukiSU-Ultra/SukiSU-Ultra",
    ),
    LicenseItem(
        "LVGL",
        "MIT",
        "屏幕图形库 9.x",
        "Copyright (C) LVGL Kft.",
        "https://lvgl.io/",
    ),
    LicenseItem(
        "TFT_eSPI",
        "MIT",
        "TFT 屏幕驱动",
        "Copyright (C) Bodmer",
        "https://github.com/Bodmer/TFT_eSPI",
    ),
    LicenseItem(
        "ArduinoJson",
        "MIT",
        "JSON 解析",
        "Copyright (C) Benoit Blanchon",
        "https://arduinojson.org/",
    ),
    LicenseItem(
        "ESP32 Arduino Core",
        "LGPL-2.1",
        "ESP32-S3 运行时 / BLE / LEDC",
        "Copyright (C) Espressif Systems",
        "https://github.com/espressif/arduino-esp32",
    ),
    LicenseItem(
        "Bluetooth GATT",
        "SIG 规范",
        "BLE 服务与通知机制",
        "Bluetooth SIG, Inc.",
        "https://www.bluetooth.com/specifications/gatt/",
    ),
)

/* ============================ 组件 / 工具 ============================ */

@Composable
private fun DialogLine(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(44.dp),
        )
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("homepage", text))
}
