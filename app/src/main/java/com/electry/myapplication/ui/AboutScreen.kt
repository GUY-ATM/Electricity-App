package com.electry.myapplication.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.electry.myapplication.R
import com.electry.myapplication.ui.component.LocalBottomBarInset
import com.sukisu.ultra.ui.component.material.ExpressiveScaffold
import com.sukisu.ultra.ui.component.material.SegmentedColumn
import com.sukisu.ultra.ui.component.material.SegmentedListItem
import com.sukisu.ultra.ui.component.material.TopBarBackButton
import com.sukisu.ultra.ui.component.material.expressiveTopAppBarColors

/** 项目主页（对外的唯一入口，问题反馈挂在它的 issues 下） */
private const val PROJECT_HOME = "https://github.com/GUY-ATM/Electricity-App"
private const val PROJECT_ISSUES = "$PROJECT_HOME/issues"

/**
 * 关于页：只放"我是谁、版本多少、去哪儿找我"这几件事。
 *
 * 结构对齐 SukiSU 的关于页 —— 一张身份卡 + 一组链接 + 一行版权，
 * 不再罗列包名、最低系统、技术栈、GATT 特征号那些实现细节（那些属于文档，不属于关于页）。
 */
@Composable
fun AboutScreen(
    onBack: () -> Unit = {},
    onOpenSource: () -> Unit = {},
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val context = LocalContext.current
    val version = remember(context) { readVersionName(context.packageName, context) }

    ExpressiveScaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                navigationIcon = { TopBarBackButton(onClick = onBack) },
                title = { Text("关于") },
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
            item { IdentityCard(version = version) }

            item {
                SegmentedColumn(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    content = listOf(
                        {
                            SegmentedListItem(
                                onClick = { openUrl(context, PROJECT_HOME) },
                                headlineContent = { Text("项目主页") },
                                leadingContent = { Icon(Icons.Rounded.Public, "项目主页") },
                                trailingContent = {
                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null)
                                },
                            )
                        },
                        {
                            SegmentedListItem(
                                onClick = { openUrl(context, PROJECT_ISSUES) },
                                headlineContent = { Text("问题反馈") },
                                leadingContent = { Icon(Icons.Rounded.BugReport, "问题反馈") },
                                trailingContent = {
                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null)
                                },
                            )
                        },
                        {
                            SegmentedListItem(
                                onClick = onOpenSource,
                                headlineContent = { Text("开源项目") },
                                leadingContent = { Icon(Icons.Rounded.Code, "开源项目") },
                                trailingContent = {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                                },
                            )
                        },
                    ),
                )
            }

            item {
                Text(
                    "© 2026 electry · 仅用于查看本人宿舍电量",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 4.dp),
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
}

/* ============================ 组件 ============================ */

/**
 * 关于页顶部的身份卡。
 *
 * **配色照搬 SukiSU 关于页那张**（它是整页唯一的彩色块，辨识度就来自这三样）：
 *   1. 整卡铺 `primary` 实色，文字一律 `onPrimary` —— 不是浅色 tonal 卡；
 *   2. 图标单独坐在一个**白色**圆角方块里：logo 是深墨 + 红，只有白底压得住，
 *      直接铺在 primary 上会糊掉；
 *   3. 版本号用等宽字体（Monospace），小而方，跟应用名拉开层级。
 *
 * **布局改成居中**：SukiSU 那张是左对齐、图标左上 + 名称左下，靠
 * `heightIn(min = 240.dp)` + `SpaceBetween` 把两端撑开。这里不需要那么高，
 * 也不用左对齐 —— 图标、名称、副标题、版本号沿中轴依次排下来，
 * 高度由内容决定，卡片更紧凑。
 */
@Composable
private fun IdentityCard(version: String) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(28.dp),
        color = scheme.primary,
        contentColor = scheme.onPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.White),
                contentAlignment = Alignment.Center,
            ) {
                // 应用自有 logo（四格电池），矢量已裁掉启动画布留白，
                // 所以这里给多大高度，电池就占多大高度。
                // 颜色在 ic_app_logo.xml 里固定为深墨 + 红 —— 因为它只贴在这个白块上。
                Image(
                    painter = painterResource(R.drawable.ic_app_logo),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.height(42.dp),
                )
            }
            Spacer(Modifier.height(18.dp))
            Text(
                "宿舍电量管家",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "ESP32-S3 · 蓝牙电量监控",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onPrimary.copy(alpha = 0.78f),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Surface(
                shape = CircleShape,
                color = scheme.onPrimary.copy(alpha = 0.16f),
                contentColor = scheme.onPrimary,
            ) {
                Text(
                    "v$version",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/* ============================ 工具 ============================ */

private fun readVersionName(packageName: String, context: Context): String =
    runCatching {
        context.packageManager
            .getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            .versionName
    }.getOrNull().orEmpty().ifEmpty { "1.0" }

/** 用系统浏览器打开链接；没有可用浏览器时给个提示，不让点击"没反应" */
private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.onFailure {
        Toast.makeText(context, "没有可打开该链接的应用", Toast.LENGTH_SHORT).show()
    }
}
