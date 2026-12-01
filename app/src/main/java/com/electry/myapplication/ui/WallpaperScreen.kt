package com.electry.myapplication.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Preview
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.electry.myapplication.ble.BleConnectionState
import com.electry.myapplication.ble.BleManager
import com.electry.myapplication.ui.component.LocalBottomBarInset
import com.electry.myapplication.wallpaper.WP_FPS_OPTIONS
import com.electry.myapplication.wallpaper.WP_SCREEN_H
import com.electry.myapplication.wallpaper.WP_SCREEN_W
import com.electry.myapplication.wallpaper.WallpaperEncoder
import com.electry.myapplication.wallpaper.WallpaperHistory
import com.electry.myapplication.wallpaper.WallpaperHistoryEntry
import com.electry.myapplication.wallpaper.WallpaperOrientation
import com.electry.myapplication.wallpaper.WallpaperPackage
import com.electry.myapplication.wallpaper.WallpaperQuality
import com.electry.myapplication.wallpaper.WallpaperSource
import com.electry.myapplication.wallpaper.WallpaperTransform
import com.electry.myapplication.wallpaper.WallpaperUploader
import com.sukisu.ultra.ui.component.material.ExpressiveScaffold
import com.sukisu.ultra.ui.component.material.SegmentedColumn
import com.sukisu.ultra.ui.component.material.SegmentedDropdownItem
import com.sukisu.ultra.ui.component.material.SegmentedSwitchItem
import com.sukisu.ultra.ui.component.material.TonalCard
import com.sukisu.ultra.ui.component.material.TopBarBackButton
import com.sukisu.ultra.ui.component.material.expressiveTopAppBarColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/* 预览屏的圆角。两页共用这一个值 —— 想调大调小只改这里，
 * 不会出现"左边编辑屏圆角 24、右边成品屏还是 12"的错位。 */
private val WP_SCREEN_CORNER = 36.dp

/**
 * 生成时右屏那个形变加载器**至少**要转满一圈，才允许成品出现。
 *
 * 4666 ms 不是估的：M3 Expressive 的 `LoadingIndicator` 里写死了
 * `GlobalRotationDurationMillis = 4666`（形变间隔 650 ms）—— 在屏幕上
 * "看它转一圈"就是这么长。
 *
 * 为什么需要：无损档编码只要 48 ms，动画刚起个头就被成品替换掉，
 * 等于没画。这一行是**刻意的等待**，只在编码比一圈更快时补足差额；
 * 本身就慢的档位（256 色加抖动约 3 秒）也还是会补到一圈，
 * 因为用户要的是"看清它转完"，不是"尽快出图"。
 *
 * 想缩短就改这一个数字：1500 大约半圈，2333 约半圈偏多。
 */
private const val WP_GENERATE_MIN_SPIN_MS = 4666L

/**
 * 「清空最近上传」之后留在页面上的撤销窗口（2026-11-12 用户要求）。
 *
 * 清空走的是 `WallpaperHistory.clearStaged()`：整目录改名到 `.trash`，一个字节都没删，
 * 所以这里只要记住**清空那一刻的界面状态**就能一步还原。非 null = 还有反悔机会。
 *
 * 记 [pkg] / [currentId] / [builtMs] 是为了"撤销之后屏上还是刚才那一屏"：
 * 只把列表恢复回来的话，预览屏会空着，用户得自己再点一次缩略图才回到原样 ——
 * 那不叫撤销，叫重做。
 *
 * 窗口什么时候关：用户再点「生成」（他要往前走了，见 `build()`），
 * 或者页面重建（`remember` 没了，按钮也就不存在了，此时由 `LaunchedEffect(Unit)` 清掉暂存）。
 */
private data class UndoClear(
    /** 被清掉的条数，只用于文案 */
    val count: Int,
    val pkg: WallpaperPackage?,
    val currentId: String?,
    val builtMs: Long?,
    val stale: Boolean,
    /** 清空那一刻选中的素材 URI。撤销时若用户已经换过文件，成品就不该复原 ——
     * 旧包配新素材，按钮亮着传上去的却是另一张图。 */
    val uri: String?,
)

/* 屏保素材分静态图和动图两类，但**两类都不让用户选**：选完文件后看它自己是不是动图。
 *
 * 为什么取消"静态 / 动态"两个页签（2026-11-10 用户要求）：
 *   · 用户不可能知道自己的 GIF 会被算成哪一类，选错只会在生成阶段被弹回来；
 *   · "这个文件是不是动图"是客观事实，`WallpaperSource.load()` 里已经判过了
 *     （Movie 能解出多帧就是动图），拿它当唯一依据比让用户猜可靠得多。
 * 现在只保留一个派生的 `animated`，用来决定"给画质/帧率，还是说明固定无损"。 */

/**
 * 屏幕屏保自定义界面（2026-11-10）。
 *
 * 设计要点：
 *  1. **预览就是成品**。预览用的矩阵和编码用的矩阵是同一个函数
 *     （`WallpaperEncoder.coverMatrix`），所以用户在这里拖到哪里、放到多大，
 *     发到设备上就是那个样子，不存在"预览偏了"。
 *  2. **缩放/位移全部烘进像素**，固件收到的永远是 172×320 整屏数据，
 *     不需要知道图片原本多大、放在哪 —— 固件侧只剩"收数据 + 推屏"。
 *  3. **格式自动识别**：静态走整屏 RGB565 无损，动图走 16 / 256 / 65536 色 + 条带 RLE。
 *     用户只需选一个文件，不需要先声明"我要传哪种"。
 *
 * 上传走固件的 b474（无响应写）+ b475（进度通知）通道，见 [WallpaperUploader]。
 * 设备上还有一个 GPIO1 按键能在电池界面和屏保之间本地切换，
 * 所以本页顶部的"当前屏幕"下拉只是**显示设备实际状态**，不假设自己说了算。
 */
@Composable
fun WallpaperScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)

    /* 提到最前面：下面 [history] 的初始值要在首帧就同步读出来，晚一行都拿不到。 */
    val context = androidx.compose.ui.platform.LocalContext.current

    var source by remember { mutableStateOf<WallpaperSource?>(null) }
    /* 素材是不是动图：由文件本身决定（load 时已判定），不给用户选 */
    val animated = source?.animated == true
    var transform by remember { mutableStateOf(WallpaperTransform.Default) }
    /* 构图朝向（2026-11-24 用户要求）：点「屏幕预览」卡头上的旋转按钮切换。
     *
     * 只影响**构图**：画布从 172×320 变成 320×172，方便排横着的图（16:9 照片塞进
     * 竖屏画布时按 cover 要裁掉约七成宽度，几乎没法用）。
     * 发出去的包**仍是竖屏 172×320** —— 编码时把整幅横屏画面转 90° 烘进去，
     * 固件一行都不用改。原理与代价见 [WallpaperOrientation]。 */
    var landscape by remember { mutableStateOf(false) }
    val orient = if (landscape) WallpaperOrientation.LANDSCAPE else WallpaperOrientation.PORTRAIT
    var fps by remember { mutableIntStateOf(10) }
    var quality by remember { mutableStateOf(WallpaperQuality.HIGH) }
    var dither by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    /* `busy` 是"这一页有活干"的粗粒度状态：选文件、读历史、生成都算。
     * 成品屏上那个形变加载器只该在**编码**时出现，所以单独记一个更窄的状态 ——
     * 否则选文件时右屏也会写着"正在生成"，实际在解码原图。 */
    var generating by remember { mutableStateOf(false) }
    var pkg by remember { mutableStateOf<WallpaperPackage?>(null) }
    /* 成品「过期」：右屏那份还在，但已经和当前参数对不上了。
     *
     * 为什么不再一改参数就 pkg = null：用户看到一张满意的效果，回头改画质想比一比，
     * 结果旧画面**先**消失、要等下一次编码才回来 —— 中间那段空白很难看，
     * 而且他失去了"改完再对照"的参照物。现在旧成品一直摆着，
     * 直到他按下「生成」的那一刻才让位（见 build() 的 pkg = null）。
     *
     * 但不能只是"不清空"就完事：这份包的画质/帧率/位置已经是旧的，
     * 若用户改完参数直接点「上传」，传上去的是旧包、界面上标的却是新参数。
     * 所以拿这个标记挡住上传入口，并把「数据量」卡标成待更新。 */
    var stale by remember { mutableStateOf(false) }
    /* 本次编码实际花了多少毫秒。只在「这一包是刚编出来的」时有值：
     * 从历史载入的包是上次编好的，没有本次耗时可言，保持 null 就不显示那一行。
     * 数据量卡的占位文案一直写着"体积与耗时"，但之前只有体积 —— 这里补上。 */
    var builtMs by remember { mutableStateOf<Long?>(null) }

    /* ---- 上传历史 ----
     * 存的是**编码后的成品包**（见 [WallpaperHistory]），不是原图。所以"再传一次"
     * 既不用重新选文件、也不用重新解码 60 帧 GIF 再量化一遍 —— 点一下就把上次那份
     * 字节流原样重发，内容和设备里现在跑的那份逐字节相同。
     * 顺带解决"原文件被删了就再也传不回去"的问题。 */
    /* 首帧就同步读一次 index.json（几 KB，远不到一毫秒）。
     * 若先给空列表再异步补，「最近上传」这张卡是后插进来的，会把预览卡连同下面
     * 所有内容整体往下推一截 —— 用户看到的就是"进页面那一瞬间闪了一下"。 */
    var history by remember { mutableStateOf(WallpaperHistory.listBlocking(context)) }
    var historyThumbs by remember { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }
    var currentHistoryId by remember { mutableStateOf<String?>(null) }
    /* 哪一条历史正在展开（其余缩略图收起）。null = 全部平铺。
     * 与 [currentHistoryId] 分开：载入过的那条会一直标着"已载入"，
     * 但用户可以收起详情去看别的，两者不是同一件事。 */
    var expandedHistoryId by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<WallpaperHistoryEntry?>(null) }
    var pendingClear by remember { mutableStateOf(false) }
    /* 清空后的撤销窗口，非 null 时「最近上传」的空态里会出现一个「撤销」。
     * 见 [UndoClear] —— 它连同磁盘上的暂存目录一起构成"手滑了还能救回来"。 */
    var undoClear by remember { mutableStateOf<UndoClear?>(null) }
    /* 最近一次素材的名字与 URI：
     * 从历史载入而原文件已经不在时 source 是 null，标题仍要显示当初那个文件名，
     * 否则会退回"选择文件"，看起来像没载入。 */
    var pickedName by remember { mutableStateOf<String?>(null) }
    var pickedUri by remember { mutableStateOf<String?>(null) }

    /* 「设备实际显示效果」的逐帧循环，见 [DevicePreview]。
     *
     * 这里**不再**用页面级别的 state 存当前帧：那个写法让每帧都会把整个页面
     * （包括 Pager 的两页）重组一遍，一卡就整块停住不动；更糟的是一旦协程里
     * 任何一次解码抛异常，循环直接结束，画面永远停在第一帧 —— 表现就是
     * "点了生成之后 GIF 不动了"。现在把播放器收进一个独立 composable，
     * state 只影响它自己。 */


    /* 「编辑 / 实际显示」两屏轮流居中展示：横向翻页，一次只定住一屏，
     * 左右滑切换，松手自动吸附到正中。点「生成」的瞬间就翻到右屏。
     *
     * 为什么不是并排：两块并排时每屏只有 172dp 宽，编辑时手指一压就盖掉半屏，
     * 也看不出缩放后的细节；一次看一屏、每屏大一圈，翻一下就能对照。 */
    val pagerState = rememberPagerState(pageCount = { 2 })
    val listState = rememberLazyListState()

    /**
     * 「把视线送到右屏」的请求计数。
     *
     * 用计数而不是直接调 suspend 函数，是因为翻页必须发生在**布局更新之后**：
     * 点「生成」会让 pkg 变 null、数据量卡换形态，列表要重新测量一遍，
     * 这时读到的 offset 才作数。LaunchedEffect 天然在下一帧、重组之后执行。
     *
     * 也不用 pkg 做 key —— 那会把"编码完成"也当成翻页信号，
     * 而无损档 48 ms 就编完了，正好在 300 ms 的翻页动画中途再发一次，
     * 前一次被取消、位置回弹，看起来像"翻到一半抽了一下"。
     */
    var revealTick by remember { mutableStateOf(0) }

    /**
     * 把视线送到右屏（成品 / 加载器所在的那一页）。
     *
     * 两件事必须都做到，否则"翻过去了"是假的：
     *   1. 列表可能停在下半部分，预览卡整个在屏幕外 —— 这时只翻页等于什么也没发生，
     *      卡片还在视口下方；所以先判断可见性，不可见才带上去（已在视野里就别乱动）。
     *   2. 翻页本身。已经停在右屏时不再动画，免得手动来回滑之后又被拽回去。
     *
     * 两个动画并行而不是串行：串行时"滚列表"要吃掉两三百毫秒，用户点完会先看到
     * 一段什么都没动的画面。并行只按较慢的那个计，视觉上是一路直取目标。
     */
    suspend fun revealActual() {
        /* 预览卡固定是列表第 1 项。
         *
         * 第 0 项恒为「最近上传」卡 —— 没有历史时它也留着，用一行提示占位
         * （就是为了让首次上传后高度不变、下面的内容不被顶下去）。
         * 早先按 `if (history.isEmpty()) 0 else 1` 推算会滚到上面那张卡去。 */
        val previewIndex = 1
        val li = listState.layoutInfo
        val info = li.visibleItemsInfo.firstOrNull { it.index == previewIndex }
        /* 判"看得全"，不是判"露了一点"。
         *
         * 早先只要卡片在视口里出现过就不滚，但预览卡有 390dp 高，用户滚到「生成」
         * 按钮时它常常只剩下边缘 —— 那时翻过去看到的是一块被裁剩半截的黑屏。
         * 现在要求上下边都落在视口内才算够用，差一点就补齐。 */
        val fullyVisible = info != null &&
            info.offset >= li.viewportStartOffset &&
            info.offset + info.size <= li.viewportEndOffset
        coroutineScope {
            // 已经停在右屏时不再重复动画
            launch { if (pagerState.currentPage != 1) pagerState.animateScrollToPage(1) }
            launch { if (!fullyVisible) listState.animateScrollToItem(previewIndex) }
        }
    }

    /* 不再监听 pkg 变化来翻页：翻页只在「点生成」的那一刻发起（见 build()），
     * 这里只负责执行请求。谁发起、谁负责，天然没有重复触发。
     *
     * 载入历史**不**走这里 —— 那条路径刻意不移动视线，理由见 loadHistory()。 */
    LaunchedEffect(revealTick) {
        if (revealTick > 0) revealActual()
    }
    /* 换了素材（成品同时作废）就回编辑那一页：否则用户点完文件名想调位置，
     * 眼前还是那页"生成后在这里查看实际效果"，得自己先滑回去。 */
    LaunchedEffect(source) {
        if (source != null && pkg == null && pagerState.currentPage != 0) {
            pagerState.animateScrollToPage(0)
        }
    }

    /* 上传状态：进度直接订阅固件的 b475 通知，不自己估算 ——
     * 自己算出来的百分比在丢片回退时会对不上，反而让人以为卡住了。 */
    var uploading by remember { mutableStateOf(false) }
    val wpProgress by BleManager.wpProgress.collectAsState()
    val connection by BleManager.connectionState.collectAsState()
    val connected = connection == BleConnectionState.CONNECTED

    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    /* 本页**不放任何底部提示条**（2026-11-12 用户要求）。
     *
     * 原来这里是 `SnackbarHostState` + `LaunchedEffect(message)` 的统一提示通道：
     * 生成完一条、命中历史一条、载入历史一条、上传回执一条、读不出文件又一条，
     * 每条都要从底边滑出来再自己缩回去。用户的操作节奏被它一直打断，
     * 而且这些内容本来就都能在界面上看出来 —— 成品出现在右屏、「数据量」卡
     * 报体积与耗时、上传进度在按钮上方、按钮能不能点亮着。所以整条通道拆掉，
     * 页面里不再有 message 这个状态。 */

    /* 渲染缩略图墙上那张「原始画质」的预览（2026-11-12）。
     *
     * 为什么不直接把编码结果的 preview 存下来当缩略图：那是**量化后**的 172×320，
     * 墙上最大要画到 120 dp（3x 屏约 360 px），等于放大两倍多，还带着调色板色带 ——
     * 用户的原话是"比在系统文件夹里看要糊很多"。这里按 344×640 重新画一遍，
     * 颜色一路 ARGB 原样，只有缩放/位移/裁切，构图与设备上一致。
     *
     * 抽成局部函数是为了三条路径共用：真编码完写进新记录、复用老记录时补写、
     * 进页面后给还没有原图预览的老条目补齐。 */
    suspend fun renderOriginPreview(
        src: WallpaperSource,
        t: WallpaperTransform,
        horizontal: Boolean,
    ): Bitmap? = withContext(Dispatchers.Default) {
        /* 缩略图要画成**用户设计的那幅画**，不是"躺倒的设备缓冲"：
         * 横屏条目出 640×344，竖屏照旧 344×640。 */
        runCatching {
            WallpaperEncoder.renderOrigin(
                source = src,
                transform = t,
                width = if (horizontal) WP_SCREEN_H * 2 else WP_SCREEN_W * 2,
                height = if (horizontal) WP_SCREEN_W * 2 else WP_SCREEN_H * 2,
                orientation = if (horizontal) WallpaperOrientation.LANDSCAPE
                else WallpaperOrientation.PORTRAIT,
            )
        }.getOrNull()
    }

    /* 历史列表 + 缩略图。缩略图一次性解出来常驻（最多 12 张 344×640，每张 ARGB
     * 约 880 KB，合起来约 10 MB），换来列表滚动、翻页时不反复解码、不闪。
     *
     * 这个内存账 2026-11-12 涨了 8 倍，是**故意**的：原来存的是编码后的 172×320，
     * 墙上最大画到 120 dp（3x 屏 360 px）等于放大两倍多，用户明确说过
     * "缩略图比在系统文件夹里看糊很多"。现在存的是未量化的 orig.jpg。
     * 若真遇到低内存机型被系统杀，先降 [WP_ORIGIN_PREVIEW_W] 而不是回到量化图。 */
    suspend fun reloadHistory() {
        val entries = WallpaperHistory.list(context)
        val thumbs = withContext(Dispatchers.IO) {
            entries.mapNotNull { e -> WallpaperHistory.thumbnail(context, e)?.let { e.id to it } }.toMap()
        }
        /* 内容没变就别赋值：赋一个新 List 实例会让整张列表重组一遍，
         * 而在首帧后立刻重组正是"闪一下"的另一种成因。 */
        if (history != entries) history = entries
        if (historyThumbs != thumbs) historyThumbs = thumbs
        if (currentHistoryId != null && entries.none { it.id == currentHistoryId }) {
            currentHistoryId = null
        }
        /* 展开中的那条被删掉了 —— 收起，否则卡片会停在一个空白详情上。 */
        if (expandedHistoryId != null && entries.none { it.id == expandedHistoryId }) {
            expandedHistoryId = null
        }
    }

    /* 进页面时顺手丢掉上次遗留的暂存目录（清空后没撤销、直接离开页面或进程被杀留下的）。
     * 撤销窗口只在"清空之后、人还在这页上"有效：页面一旦重建，[undoClear] 这个
     * remember 状态跟着就没了，按钮不可能再出现，那这份暂存就是纯占地方的垃圾。 */
    LaunchedEffect(Unit) {
        WallpaperHistory.dropStaged(context)
        /* 旧版构图算法留下的数据：横屏包烘反了 180°、orig.jpg 少乘了一次输出倍数。
         * 一次性收拾干净（详见 [WallpaperHistory.purgeLegacyLayout]），否则缩略图
         * 会一直是旧的错图，横屏条目还会被一键重传回设备。 */
        WallpaperHistory.purgeLegacyLayout(context)
        reloadHistory()
    }

    /* 给本次更新之前记下的老条目补一张原画质预览（2026-11-12）。
     *
     * 那些条目目录里只有编码后的 thumb.png（172×320、已量化），墙上放大两倍多画出去
     * 就是用户说的"糊"。补的办法只有一个：拿记录里的原文件 URI 重新解一次码、
     * 按当时的摆放重新渲染 —— 所以**原文件已经被删掉的老条目补不了**，只能继续糊着。
     *
     * 串行、逐条、每张之间让出一次线程：12 条一起解会把 IO 和堆一起打满，
     * 而这件事一点都不急（用户在看别的卡）。补完统一刷一次列表。
     * 只补一次就结束 —— 写盘不改变 index.json，[history] 不会再变，不会自激。 */
    LaunchedEffect(history) {
        val missing = history.filter { it.uri != null && !WallpaperHistory.hasOrigin(context, it.id) }
        if (missing.isEmpty()) return@LaunchedEffect
        delay(400)          // 让首帧和缩略图解码先跑完，别抢
        var filled = false
        for (e in missing) {
            if (busy || generating) break          // 用户开始操作了，让路
            val uriText = e.uri ?: continue
            val src = withContext(Dispatchers.IO) {
                runCatching { WallpaperSource.load(context, android.net.Uri.parse(uriText)) }.getOrNull()
            } ?: continue
            val bmp = renderOriginPreview(src, WallpaperTransform(e.scale, e.offsetX, e.offsetY), e.landscape)
            if (bmp != null) {
                WallpaperHistory.writeOrigin(context, e.id, bmp)
                filled = true
            }
            withContext(Dispatchers.IO) { src.recycle() }
            delay(120)
        }
        if (filled) reloadHistory()
    }

    /* 用系统的**文件管理器**（SAF / DocumentsUI）而不是相册选图器。
     *
     * 为什么不继续用 PickVisualMedia：那是"照片选择器"，只索引媒体库里的图片，
     * 用户从微信/QQ 下载到 Download 目录、或者放在某个自定义文件夹里的 GIF
     * 在相册里根本看不见（媒体库没扫描到/被 .nomedia 挡掉），等于"我的文件明明在，
     * 但选不到"。ACTION_OPEN_DOCUMENT 是文件系统的浏览方式，任意目录都能进。
     *
     * mime 仍限制在 image 大类：GIF 在系统里就是 image/gif，能被匹配到；
     * 若放开成任意类型，用户选个 PDF 进来只会得到"读不出来"，不如一开始就过滤掉。 */
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        /* 尽量把读权限持久化：读文件是在下面这个协程里做的，中间若发生旋转/重建，
         * 临时授权可能已经失效。拿不到就算了（不影响正常路径）。 */
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        busy = true
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { WallpaperSource.load(context, uri) }
            busy = false
            if (loaded == null) return@launch
            source = loaded
            transform = WallpaperTransform.Default
            pkg = null
            stale = false          // 换素材了，没有"旧成品"可言
            pickedName = loaded.displayName
            pickedUri = uri.toString()
            currentHistoryId = null
            /* 不再弹"已识别为动图/静态图"：识别结果在「数据量」卡里看得见
             * （帧数 > 1 就是动的），用不着每次都从底边滑一句话出来。 */
        }
    }

    fun pick() {
        picker.launch(arrayOf("image/*"))
    }

    fun build() {
        val src = source ?: return
        /* 用户按下「生成」= 他往前走了，撤销窗口到此为止，暂存的那份真删（2026-11-12）。
         * 这正是用户要的口径：**没点撤销、而是又生成了一次，才算真正清空**。
         * 放在编码之前 —— 紧接着 record() 就会重建主目录，那时候再删暂存就只是在拖时间。 */
        if (undoClear != null) {
            undoClear = null
            scope.launch { WallpaperHistory.dropStaged(context) }
        }
        busy = true
        generating = true
        /* 翻页就发生在这**一瞬间**，不等编码跑完。
         *
         * 用户按下「生成」= 他觉得当前摆放已经可以了，接下来想看的是实际效果；
         * 右屏的形变加载器立刻在正中亮相，编码结束时原地换成成品，
         * 全程不需要第二次跳转。反过来如果等编码结束才翻页，那几百毫秒到三秒里
         * 屏幕还停在左屏、一点反馈都没有，用户会以为没点着。
         *
         * 只递增计数、不在这里起协程：真正的动画由 LaunchedEffect(revealTick)
         * 在下一帧执行，那时 generating 已是 true、右屏已经是加载器。 */
        revealTick++
        scope.launch {
            /* 参数在**这一刻**全部定格。
             *
             * 编码要跑几十毫秒到三秒，而滑杆和下拉这期间并没有被 busy 挡住 ——
             * 用户完全可以边等边把画质从 16 色改成 256 色。拿定格值编码、拿定格值
             * 记历史，编码结束时再跟当前值比一次，不一致就标过期；
             * 否则会出现"界面标着 256 色、包里是 16 色、上传按钮还是亮的"。 */
            val snapTransform = transform
            val snapQuality = quality
            val snapDither = dither
            val snapFps = fps
            val snapUri = pickedUri
            /* 朝向也要定格：编码跑几十毫秒到三秒，这段时间用户完全可能按一下旋转。
             * 拿定格值编码、拿定格值记历史，否则会出现"包里是横屏、界面标着竖屏"。 */
            val snapLandscape = landscape
            val snapOrient = if (snapLandscape) WallpaperOrientation.LANDSCAPE
            else WallpaperOrientation.PORTRAIT

            val startedAt = System.nanoTime()
            // 与编码器的降级规则对齐：静态图恒用无损、恒不抖动
            val useAnim = src.animated && src.durationMs > 0
            val effQuality = if (useAnim) snapQuality else WallpaperQuality.LOSSLESS
            val effDither = snapDither && effQuality.supportsDither
            val effFps = if (useAnim) snapFps else 0

            /* ① 这份素材 + 这套参数是不是已经编过了？
             *    命中就不必重新编码，直接取上次那份字节流（省的是真几秒 CPU，
             *    但**加载动画照样走满一圈**，观感上和真编码一次没有区别）。 */
            val reusable = withContext(Dispatchers.IO) {
                WallpaperHistory.findReusable(
                    context = context,
                    name = src.displayName,
                    srcWidth = src.srcWidth,
                    srcHeight = src.srcHeight,
                    durationMs = src.durationMs,
                    quality = effQuality,
                    dither = effDither,
                    requestedFps = effFps,
                    transform = snapTransform,
                    orientation = snapOrient,
                )
            }
            if (reusable != null) {
                val cached = WallpaperHistory.loadPackage(context, reusable)
                if (cached != null) {
                    /* 命中缓存也照样把加载动画走满一圈，再换成成品。
                     *
                     * 上一版这里是"直接出图、一秒都不想多等"，看着很高效，实际观感很乱：
                     * 同一颗按钮，有时转 4.6 秒、有时点下去就闪出结果，用户分不清是
                     * 点漏了还是点重了。现在每次点「生成」都是同一套过程 ——
                     * 转一圈 → 成品出现，节奏恒定（原来还会额外弹一句"这次是恢复出来的"，
                     * 已随底部提示通道一起去掉）。 */
                    val cachedMs = (System.nanoTime() - startedAt) / 1_000_000
                    val remainMs = WP_GENERATE_MIN_SPIN_MS - cachedMs
                    if (remainMs > 0) delay(remainMs)
                    busy = false
                    generating = false
                    pkg = cached
                    /* 这几秒里用户同样可能改过参数，判断与编码分支一致：
                     * 不一致就标过期，免得"界面标新档、包里旧档、上传按钮还亮着"。 */
                    stale = quality != snapQuality || dither != snapDither ||
                        fps != snapFps || transform != snapTransform || landscape != snapLandscape
                    builtMs = null          // 没编码，耗时那行就没得显示
                    currentHistoryId = reusable.id
                    /* 复用也算"用过它"：刷新时间戳，让它在缩略图墙里排到最前。
                     * 否则用户刚点完生成，墙上顺序纹丝不动，会以为没生效。 */
                    WallpaperHistory.touch(context, reusable.id)
                    /* 本次更新之前记下的老条目只有编码后的 thumb.png（172×320）。
                     * 复用它的这一刻顺手补一张原画质预览，否则那张缩略图会一直糊着 ——
                     * 用户不会为了"缩略图变清晰"特意去改参数重新编码一次。 */
                    if (!WallpaperHistory.hasOrigin(context, reusable.id)) {
                        renderOriginPreview(src, snapTransform, snapLandscape)?.let { origin ->
                            WallpaperHistory.writeOrigin(context, reusable.id, origin)
                        }
                    }
                    reloadHistory()
                    return@launch
                }
            }

            /* ② 没命中才真编 */
            val result = withContext(Dispatchers.Default) {
                WallpaperEncoder.encode(
                    source = src,
                    transform = snapTransform,
                    animated = useAnim,
                    fps = snapFps,
                    quality = snapQuality,
                    dither = snapDither,
                    orientation = snapOrient,
                )
            }
            /* 编码耗时先记下来 —— 数据量卡要报的是"编码花了多久"，
             * 后面补的那段等待是为了让人看见动画，不能算进这个数字里。 */
            val encodeMs = (System.nanoTime() - startedAt) / 1_000_000
            /* 编码快过一圈时，把差额等满再切成品。
             *
             * 无损档 48 ms 就编完了，不补这段时间的话右屏的形变加载器
             * 连第一次形变都做不完就被成品替换，用户完全看不到它 ——
             * 那还不如不放这个动画。这里"等"是功能，不是性能问题。 */
            val remainMs = WP_GENERATE_MIN_SPIN_MS - encodeMs
            if (remainMs > 0) delay(remainMs)
            busy = false
            generating = false
            pkg = result
            /* 编码期间动过任何一个参数，这份包就不是"当前设置"了 */
            stale = quality != snapQuality || dither != snapDither ||
                fps != snapFps || transform != snapTransform || landscape != snapLandscape
            builtMs = encodeMs
            currentHistoryId = null   // 重新生成过，就不再是历史里那一条了
            /* 源是动图却只编出 1 帧：说明 `Movie.duration()` 读不到时长
             * （部分 GIF 没有时长元数据），编码端只能退化成静态单帧。
             * 这种情况不再弹说明，「数据量」卡里的帧数会显示 1。 */
            /* ③ 生成完就记进历史，不必等上传成功 —— 这正是"同素材同参数再来一次
             *    可以直接复用"的前提。写几 MB 到私有目录放到后台，
             *    不挡成品出现，也不挡用户马上点上传。
             *
             *    [origin] 是墙上那张缩略图用的未量化预览（344×640）。
             *    没有它，墙上只能拿 172×320 的量化图放大来画，一眼糊。 */
            val origin = renderOriginPreview(src, snapTransform, snapLandscape)
            WallpaperHistory.record(
                context = context,
                pkg = result,
                transform = snapTransform,
                name = src.displayName,
                uri = snapUri,
                srcWidth = src.srcWidth,
                srcHeight = src.srcHeight,
                durationMs = src.durationMs,
                requestedFps = effFps,
                origin = origin,
                landscape = snapLandscape,
            )
            reloadHistory()
            /* 不再弹"生成成功"：成品直接出现在预览卡右边那屏，
             * 生成后自动翻页，体积数字在「数据量」卡里。 */
        }
    }

    /* 从历史载入：立即可上传。
     *
     * 包文件是现成的（上次编码的原样），所以不用重新编码；但**原文件还在的话**
     * 顺手把 [WallpaperSource] 也接回来 —— 那样位置、画质、帧率都还能继续调，
     * 和"刚选完文件"完全一样。文件被删/被移走就只能只读上传，界面会说明。 */
    fun loadHistory(entry: WallpaperHistoryEntry) {
        if (busy) return
        busy = true
        scope.launch {
            val p = WallpaperHistory.loadPackage(context, entry)
            val src = entry.uri?.let { s ->
                withContext(Dispatchers.IO) {
                    runCatching { WallpaperSource.load(context, android.net.Uri.parse(s)) }.getOrNull()
                }
            }
            busy = false
            if (p == null) {
                reloadHistory()
                return@launch
            }
            pkg = p
            /* 这一包是上次编好的，本次没花时间 —— 别把上一轮的耗时当成这次显示出来。 */
            builtMs = null
            stale = false          // 刚载入，参数与这一包严格对应
            source = src
            pickedName = entry.name
            pickedUri = if (src != null) entry.uri else null
            currentHistoryId = entry.id
            transform = WallpaperTransform(entry.scale, entry.offsetX, entry.offsetY)
            /* 摆位是**画布像素**，横屏画布和竖屏画布不是同一个坐标系 ——
             * 不还原朝向的话，这条记录的构图会被按竖屏重算一遍，预览和成品对不上。 */
            landscape = entry.landscape
            quality = runCatching { WallpaperQuality.valueOf(entry.qualityName) }
                .getOrDefault(WallpaperQuality.LOSSLESS)
            if (entry.fps > 0) fps = entry.fps
            dither = entry.dither
            /* 不再弹"已载入 xx"：详情行会打上"已载入"的圆点、缩略图有描边，
             * 预览卡里的画面也换成了它 —— 这些比一句话更直接。
             * 原文件不在了这件事同样看得出来：位置/缩放那几行会消失。 */
            /* 这里**不发翻页 / 不滚列表**（2026-11-11 用户要求）。
             *
             * 之前为了"载入就是想看它"顺手调了 revealActual()：列表滚到预览卡、
             * Pager 翻到右屏。效果是整个页面猛地往上蹿三百多 dp ——
             * 用户点的明明就在眼前（缩略图在列表第 0 项），却没来由地被拽走，
             * 观感就是"点一下整个界面弹一下"。
             *
             * 现在视线留在原地：详情就在缩略图右侧展开，预览卡在下面，
             * 想看效果自己往下滑即可。用户的原话是"视觉重心正常停着就行，
             * 不需要刻意把屏幕预览送到中间"。 */
        }
    }

    /* 历史行右侧的 ↑：不解码、不进编辑区，直接把这条成品重发一遍。 */
    fun reuploadHistory(entry: WallpaperHistoryEntry) {
        if (uploading || busy) return
        /* 未连接只是兜底：详情里的 ↑ 早按 `canUpload = connected && !busy` 置灰了，
         * 正常走不到这儿。不再从底边弹一句"设备未连接" —— 那个按钮本来就是灰的。 */
        if (!connected) return
        uploading = true
        scope.launch {
            val p = WallpaperHistory.loadPackage(context, entry)
            if (p == null) {
                uploading = false
                reloadHistory()
                return@launch
            }
            val result = if (p.animated) {
                WallpaperUploader.uploadAnimated(p)
            } else {
                WallpaperUploader.uploadStatic(p)
            }
            uploading = false
            if (result.ok) reloadHistory()   // 刷新 usedAt，这条会浮到最前
        }
    }

    /* 撤销清空：把暂存目录改名回来，并把清空那一刻的界面状态一并复原。
     *
     * 复原 [UndoClear.pkg] 是关键 —— 只把列表找回来的话，右边的成品屏还空着，
     * 用户得自己再点一次缩略图才回到刚才那一屏，那不叫撤销。
     * 先清 `undoClear` 再干活：按钮在这几百毫秒里不该还能被点第二下。 */
    fun undoClearNow() {
        val u = undoClear ?: return
        undoClear = null
        scope.launch {
            WallpaperHistory.restoreStaged(context)
            /* 只有"素材仍是清空那一刻那一份"才复原成品。中途换过文件的话，
             * 旧包配新素材传上去就是错的内容，让列表回来就够了。 */
            if (u.pkg != null && u.uri == pickedUri) {
                pkg = u.pkg
                stale = u.stale
                builtMs = u.builtMs
                currentHistoryId = u.currentId
            }
            reloadHistory()
        }
    }

    /**
     * 切换构图朝向。**只改构图，不改包格式**（见 [WallpaperOrientation]）。
     *
     * 三件事必须一起做，少一件都会留下"看起来没生效"的假象：
     *   1. 摆位重置 —— scale/offset 是画布像素，画布尺寸变了，旧值指向别处；
     *   2. 成品作废（而不是标"过期"）—— 过期会让右屏继续摆着上一套构图，
     *      用户会以为按钮没反应；
     *   3. 清掉本次耗时 —— 那一行属于"刚编出来的这一包"，包没了它也不该在。
     */
    fun rotateCanvas() {
        if (busy || uploading) return
        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        landscape = !landscape
        transform = WallpaperTransform.Default
        pkg = null
        stale = false
        builtMs = null
        /* 视线回编辑屏：旋转改的是"怎么构图"，下一步一定是在编辑区摆图。
         * 停在成品屏的话，那一屏此刻是空的（包已作废），看着像出了故障。 */
        scope.launch {
            if (pagerState.currentPage != 0) pagerState.animateScrollToPage(0)
        }
    }

    ExpressiveScaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                navigationIcon = { TopBarBackButton(onClick = onBack) },
                title = { Text("屏幕屏保") },
                colors = expressiveTopAppBarColors(),
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
    ) { paddingValues ->
        Column(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 13.dp,
                    bottom = LocalBottomBarInset.current + 16.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                /* ① 「当前屏幕」那张下拉卡已删（2026-11-11 用户要求）：
                 * 它本质是一句"设备现在显示什么"的提示 + 一个切换入口，
                 * 而屏幕内容本来就能按设备上的 GPIO1 按键切，App 里这一项是重复的。
                 * 现在页面第一屏就是「屏幕预览」，少一张卡。 */

                /* ② 原来的「选择文件」整行已删除：入口合并到「屏幕预览」卡片里 ——
                 * 空态直接点画布选文件，已选时点卡片右上角的文件名 / 文件夹图标重新选。
                 * 一个页面只留一个选文件的入口，不再有两处做同一件事。 */

                /* ②' 最近上传：**整页的视觉重心**，缩略图尽可能大。
                 *
                 * 为什么是缩略图条（2026-11-11 用户要求）：用户认"哪张是上次那个"
                 * 靠的是**画面**，不是那串 `IMG_20261110_212530.gif`。所以默认态只摆图，
                 * 名称/帧数/体积/时间全部藏起来，点中一个才展开它的详情。
                 * 尺寸按条数均分可用宽度（见 [HistoryStrip]），一条时能到 120dp 宽
                 * —— 页面里最大的东西就是它。
                 * 没有任何历史时这张卡也保留，用一行提示占位：卡片恒定存在，
                 * 首次上传后高度变化不会把下面的内容整体上推。 */
                item {
                    TonalCard {
                        Column(modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "最近上传",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(top = 14.dp),
                                )
                                Spacer(Modifier.weight(1f))
                                /* 展开时把「清空」藏起来：那时候手指就在下方几像素处，
                                 * 一个误触会删掉全部缓存。没有历史时也没什么可清的。 */
                                AnimatedVisibility(
                                    visible = expandedHistoryId == null && history.isNotEmpty(),
                                    enter = fadeIn(tween(160)),
                                    exit = fadeOut(tween(90)),
                                ) {
                                    TextButton(onClick = { pendingClear = true }) { Text("清空") }
                                }
                            }
                            if (uploading) {
                                val pr = wpProgress
                                if (pr != null) {
                                    LinearProgressIndicator(
                                        progress = { pr.fraction },
                                        modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                                    )
                                    Text(
                                        "${pr.received / 1024} / ${pr.total / 1024} KB" +
                                            "（${(pr.fraction * 100).roundToInt()}%）",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 4.dp, bottom = 6.dp, end = 8.dp),
                                    )
                                }
                            }
                            if (history.isEmpty()) {
                                /* 空态这一行兼作"刚清完"的落脚点：右边挂一个小的「撤销」。
                                 *
                                 * 为什么放这儿而不是弹个对话框：清空是用户自己点的，
                                 * 再拿一个弹窗拦住他反而烦人。把反悔入口摆在
                                 * "刚刚没了的那个位置"最自然 —— 他一眼就看得见，
                                 * 也不会挡住别的操作。 */
                                val pendingUndo = undoClear
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 10.dp, bottom = 16.dp, end = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = if (pendingUndo != null) {
                                            "已清空 ${pendingUndo.count} 条本机缓存"
                                        } else {
                                            /* 说的是"生成过的"而不是"上传过的"：从这里往后，
                                             * 只要点过一次「生成」就会留一条，不必真传上设备。 */
                                            "生成过的屏保会留在这里，同参数再点一次直接复用"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (pendingUndo != null) {
                                        /* 不用 TextButton：M3 的按钮组件有 48dp 的
                                         * 最小触摸目标，套在这行 14sp 的小字旁边会
                                         * 把整行顶高一截。这里要的就是"小"。 */
                                        Text(
                                            "撤销",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { undoClearNow() }
                                                .padding(horizontal = 10.dp, vertical = 5.dp),
                                        )
                                    }
                                }
                            } else {
                                HistoryStrip(
                                    entries = history,
                                    thumbs = historyThumbs,
                                    expandedId = expandedHistoryId,
                                    loadedId = currentHistoryId,
                                    uploading = uploading,
                                    canUpload = connected && !busy,
                                    onSelect = { entry ->
                                        expandedHistoryId = entry.id
                                        loadHistory(entry)
                                    },
                                    onCollapse = { expandedHistoryId = null },
                                    onUpload = { reuploadHistory(it) },
                                    onDelete = { pendingDelete = it },
                                )
                                Spacer(Modifier.height(14.dp))
                            }
                        }
                    }
                }

                // ② 屏幕预览：172×320 等比，可拖动 / 双指缩放
                item {
                    TonalCard {
                        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "屏幕预览",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.weight(1f))
                                /* 旋转：竖屏构图 172×320 ↔ 横屏构图 320×172。
                                 * 放在卡头而不是顶部工具栏，是因为它改的就是这张卡里的画布，
                                 * 手指和结果在同一处。开启时图标变主色，一眼看出当前是横的。 */
                                IconButton(
                                    onClick = { rotateCanvas() },
                                    enabled = !busy && !uploading,
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.ScreenRotation,
                                        contentDescription = if (landscape) {
                                            "切换回竖屏构图"
                                        } else {
                                            "切换为横屏构图"
                                        },
                                        tint = if (landscape) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                                Spacer(Modifier.width(2.dp))
                                val fileName = source?.displayName ?: pickedName
                                if (fileName == null) {
                                    Text(
                                        orient.sizeText,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                } else {
                                    /* 有文件时这里兼作"换一个"的入口：文件名 + 文件夹图标，
                                     * 点一下回系统文件管理器。所以页面上不再单独占一行「选择文件」。 */
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable(enabled = !busy) { pick() }
                                            .padding(horizontal = 6.dp, vertical = 3.dp),
                                    ) {
                                        Text(
                                            fileName,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                            modifier = Modifier.widthIn(max = 148.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            Icons.Rounded.FolderOpen,
                                            contentDescription = "更换文件",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                /* 一页一屏、屏居中。
                                 *
                                 * 页宽铺满卡片（不加 contentPadding / pageSpacing），屏在页里居中 ——
                                 * 这样静止时只看得到当前这一屏，旁边不会露出下一屏的一条边。
                                 * 之前 contentPadding 比两侧留白小了 12dp，边上就会漏出邻页一溜溜，
                                 * 看着像"这里还有半张图被裁掉了"。 */
                                /* 竖屏：宽度受限（68%，上限 210dp —— 再往上一屏就有 390dp 高，
                                 * 整张卡会把页面拉得很长，生成按钮被顶到屏幕外），
                                 * 手机上通常先撞到这个上限。
                                 * 横屏：横着铺满卡片（上限 340dp），高度只有一半多一点，
                                 * 整张卡比竖屏时还矮，页面不会为它额外拉长。 */
                                val screenW = if (orient.isLandscape) {
                                    minOf(maxWidth, 340.dp)
                                } else {
                                    minOf(maxWidth * 0.68f, 210.dp)
                                }
                                val screenH = screenW * (orient.canvasH.toFloat() / orient.canvasW)

                                HorizontalPager(
                                    state = pagerState,
                                    modifier = Modifier.fillMaxWidth().height(screenH),
                                ) { page ->
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (page == 0) {
                                            // 左页：编辑。单指拖动 / 双指缩放调整位置与大小
                                            WallpaperPreview(
                                                source = source,
                                                transform = transform,
                                                /* 一直播：生成过程也是几百毫秒到几秒，中途停住会让人
                                                 * 以为"点了生成动画就没了"。重绘一帧 Canvas 的开销
                                                 * 远小于编码线程，不需要为省这点算力把画面冻住。 */
                                                playing = true,
                                                /* 拖动/缩放同样让成品过期：位置变了，
                                                 * 右屏那份还是旧摆位。这里不清 pkg，
                                                 * 只做标记（拖动是高频回调，赋值幂等）。 */
                                                onTransformChange = {
                                                    if (it != transform) {
                                                        transform = it
                                                        stale = pkg != null
                                                    }
                                                },
                                                onPick = { pick() },
                                                canvasW = orient.canvasW,
                                                canvasH = orient.canvasH,
                                                modifier = Modifier.size(width = screenW, height = screenH),
                                            )
                                        } else {
                                            /* 右页：编码后的成品，即设备真正会显示的那一屏。
                                             * 底色恒为黑 —— 那台设备的屏本身就是黑的，
                                             * 换成主题色会像"还没加载出来"。 */
                                            val p = pkg
                                            Box(
                                                modifier = Modifier
                                                    .size(width = screenW, height = screenH)
                                                    .clip(RoundedCornerShape(WP_SCREEN_CORNER))
                                                    .background(Color.Black),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                if (p == null) {
                                                    /* 生成中：这一页就是"结果要出现的地方"，
                                                     * 把加载器放这儿比放在按钮里那 22dp 更有说服力 ——
                                                     * 同一个组件、同一处位置，转完直接变成成品，
                                                     * 中间不需要任何跳转感。
                                                     *
                                                     * 用户一按「生成」就会被带到这里（见 build()），
                                                     * 所以那段形变过程他一定看得到，不会白转。 */
                                                    if (generating) {
                                                        /* 纯展示那个会变形的加载动画本身。
                                                         *
                                                         * 去掉胶囊容器：黑屏上再套一个半透明圆角块，
                                                         * 变成"动画装在胶囊里"，两层的边界互相打架，
                                                         * 屏本来就该是一块纯黑的面板。改用无容器的
                                                         * LoadingIndicator，只画形变块，底色就是这一页的黑。
                                                         *
                                                         * 去掉「正在生成…」：编码通常几十毫秒到一秒，
                                                         * 一句话还没读完就没了，反而在画面下方多出一行
                                                         * 抖动的东西。这一段的意义是"机器在动"，不是"读字"。
                                                         *
                                                         * 尺寸从 64×30dp 放大到 84dp 见方：这一页有
                                                         * 210×390dp，原来那点动画压在黑底里几乎看不见，
                                                         * 而生成快到只剩这一眼，得让它撑得住场。 */
                                                        LoadingIndicator(
                                                            modifier = Modifier.size(84.dp),
                                                            color = Color.White.copy(alpha = 0.90f),
                                                        )
                                                    } else {
                                                    /* 一句提示 + 一个图标，说明这一页是干什么的。
                                                     * 仍然不是入口：不加 clickable、不做按钮样式，
                                                     * 图标透明度和文字压得一样低（0.30 / 0.40），
                                                     * 看起来是"说明"而不是"控件"。
                                                     * 选 Preview（方框里一只眼睛）：这一页就是
                                                     * "看生成结果"，比手机形状更贴切。 */
                                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                        Icon(
                                                            Icons.Rounded.Preview,
                                                            contentDescription = null,
                                                            tint = Color.White.copy(alpha = 0.30f),
                                                            modifier = Modifier.size(28.dp),
                                                        )
                                                        Spacer(Modifier.height(8.dp))
                                                        Text(
                                                            "实际运行效果展示",
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = Color.White.copy(alpha = 0.40f),
                                                            textAlign = TextAlign.Center,
                                                            modifier = Modifier.padding(horizontal = 16.dp),
                                                        )
                                                    }
                                                    }
                                                } else {
                                                    /* 成品屏由 [DevicePreview] 自己循环播放：
                                                     * 解码走的是和固件同一条路径（帧表 → 调色板 →
                                                     * 条带 RLE），所以这就是设备真正在推的那一屏。 */
                                                    /* 横屏构图时，包里存的是"躺倒"的竖屏缓冲，
                                                     * [DevicePreview] 会在绘制阶段顺时针转 90° 立回来，
                                                     * 所以这里只要给它一块和画布同比例的框，
                                                     * 不要再套 graphicsLayer（那会在旋转前先裁一次）。 */
                                                    DevicePreview(
                                                        pkg = p,
                                                        landscape = orient.isLandscape,
                                                        modifier = Modifier.fillMaxSize(),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // ③ 精细控制：滑杆 + 重置
                //    只在有原始像素时才出现 —— 从历史载入而原文件已不在时，
                //    整块滑杆都会是灰的，留着只会让人以为坏了。
                if (source != null) {
                item {
                    TonalCard {
                        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Rounded.RestartAlt,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("缩放", style = MaterialTheme.typography.bodyMedium)
                                Spacer(Modifier.weight(1f))
                                Text(
                                    "${"%.2f".format(transform.scale)}×",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Slider(
                                value = transform.scale,
                                onValueChange = { v ->
                                    val src = source
                                    val next = if (src != null) {
                                        WallpaperEncoder.clamp(
                                            src.srcWidth, src.srcHeight,
                                            transform.copy(scale = v),
                                            orient.canvasW, orient.canvasH,
                                        )
                                    } else {
                                        transform.copy(scale = v)
                                    }
                                    if (next != transform) {
                                        transform = next
                                        stale = pkg != null
                                    }
                                },
                                valueRange = 0.2f..3f,
                                enabled = source != null,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        source?.let {
                                            val reset = WallpaperEncoder.clamp(
                                                it.srcWidth, it.srcHeight,
                                                WallpaperTransform.Default,
                                                orient.canvasW, orient.canvasH,
                                            )
                                            if (reset != transform) {
                                                transform = reset
                                                stale = pkg != null
                                            }
                                        }
                                    },
                                    enabled = source != null,
                                    modifier = Modifier.weight(1f),
                                ) { Text("铺满居中") }
                                OutlinedButton(
                                    onClick = { pkg = null; build() },
                                    enabled = source != null && !busy,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (busy) {
                                        /* M3 Expressive 的形变加载器（和 KernelSU 模块列表
                                         * 下拉刷新里那个是同一个组件）。
                                         *
                                         * 容器透明、只留主色的形变块：按钮本身已经是个圆角
                                         * 描边容器了，再套一层胶囊会变成"胶囊套胶囊"，
                                         * 看起来像个双层的怪东西。
                                         *
                                         * 相比原来的 16dp 圆环，它是"形状在换"而不是
                                         * "一条弧在绕圈"，静止看也不会显得像一个残破的圈。 */
                                        ContainedLoadingIndicator(
                                            containerColor = Color.Transparent,
                                            indicatorColor = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    } else {
                                        Text("生成")
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "缩小后露出的区域填黑底。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                }

                // ④ 动图才有的参数：画质 → 帧率 → 抖动
                //    画质放第一是因为它决定"看起来有多差"，帧率只决定"顺不顺"。
                //    没选文件时这一整块不出现（静态图没有可调项，动图参数也还无从谈起）。
                if (animated) {
                    item {
                        val rows = mutableListOf<@Composable () -> Unit>(
                            {
                                SegmentedDropdownItem(
                                    icon = Icons.Rounded.HighQuality,
                                    title = "画质",
                                    summary = quality.hint,
                                    items = WallpaperQuality.entries.map { it.label },
                                    selectedIndex = quality.ordinal,
                                    onItemSelected = { index ->
                                        val next = WallpaperQuality.entries[index]
                                        /* 只在真的换了档才标过期 —— 重选当前项不该
                                         * 把上传按钮按灰。pkg 为空时也不用标：
                                         * 那时按钮本来就说"先生成再上传"。 */
                                        if (next != quality) {
                                            quality = next
                                            stale = pkg != null
                                        }
                                    },
                                )
                            },
                            {
                                SegmentedDropdownItem(
                                    icon = Icons.Rounded.Animation,
                                    title = "帧率",
                                    summary = "越高越流畅，数据量也越大",
                                    items = WP_FPS_OPTIONS.map { "$it fps" },
                                    selectedIndex = WP_FPS_OPTIONS.indexOf(fps).coerceAtLeast(0),
                                    onItemSelected = { index ->
                                        val next = WP_FPS_OPTIONS[index]
                                        if (next != fps) {
                                            fps = next
                                            stale = pkg != null
                                        }
                                    },
                                )
                            },
                        )
                        if (quality.supportsDither) {
                            rows += {
                                SegmentedSwitchItem(
                                    icon = Icons.Rounded.Grain,
                                    title = "减弱色带",
                                    summary = "低色数下减少色阶，体积略增",
                                    checked = dither,
                                    onCheckedChange = {
                                        if (it != dither) {
                                            dither = it
                                            stale = pkg != null
                                        }
                                    },
                                )
                            }
                        }
                        SegmentedColumn(content = rows)
                    }
                } else if (source != null) {
                    // 静态图不给画质选项：只有一帧，省下的几百 KB 换不来任何好处。
                    // 但必须说明一句，否则用户会以为是漏做了。
                    item {
                        TonalCard {
                            Row(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                                Icon(
                                    Icons.Rounded.HighQuality,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(
                                        "静态图固定无损",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        "单帧按 65536 色整屏保存，不做量化。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                /* ⑤ 数据量与传输预估
                 * 选完文件就挂出来（不是等生成）：卡片在"有没有"之间反复切换会让
                 * 它下面的内容整体上下跳 —— 生成前给一行提示把高度撑住，
                 * 生成后原地换成明细，位置不动。 */
                if (source != null || pkg != null) {
                    item {
                        TonalCard {
                            Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Rounded.Info,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("数据量", style = MaterialTheme.typography.bodyMedium)
                                    /* 旧成品还在右屏放着，但下面这些数字是旧参数的 ——
                                     * 不标一下，用户会拿它当改完之后的体积。 */
                                    if (stale && pkg != null) {
                                        Spacer(Modifier.weight(1f))
                                        Text(
                                            "待更新",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                val built = pkg
                                if (built == null) {
                                    Text(
                                        "点「生成」后显示体积与耗时",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    InfoRow("画质", built.quality.label + if (built.dither) " · 抖动" else "")
                                    InfoRow("帧数", if (built.animated) "${built.frames} 帧 @ ${built.fps}fps" else "单帧")
                                    InfoRow("单帧", "%.1f KB".format(built.frameBytes / 1024f))
                                    InfoRow("总计", "%.1f KB".format(built.sizeKb))
                                    InfoRow("传输预估", "%.0f 秒（@50 KB/s）".format(built.secondsAt(50 * 1024)))
                                    /* 耗时：占位文案早就写着"体积与耗时"，但之前只有体积。
                                     * 分帧给出"每帧 xx ms"，是为了让"快"这件事有据可查 ——
                                     * 静态图只有一帧，本来就只有几十毫秒。 */
                                    builtMs?.let { ms ->
                                        val perFrame = if (built.animated && built.frames > 0) ms / built.frames else null
                                        InfoRow(
                                            "耗时",
                                            if (perFrame != null) "$ms ms · 每帧 $perFrame ms" else "$ms ms",
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                /* ⑥ 原来的「设备实际显示效果」整张卡已并入上面的「屏幕预览」：
                 * 左边编辑、右边实际显示，两个屏幕同尺寸并排，省掉一整张卡的高度。 */

                // ⑦ 上传
                item {
                    Column {
                        val progress = wpProgress
                        if (uploading && progress != null) {
                            /* 进度条用固件回报的"已连续写入 flash 的字节数"，
                             * 不是 App 自己算的"发了多少" —— 丢片回退时后者会对不上，
                             * 看起来像卡在 90% 不动。 */
                            LinearProgressIndicator(
                                progress = { progress.fraction },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "${progress.received / 1024} / ${progress.total / 1024} KB" +
                                    "（${(progress.fraction * 100).roundToInt()}%）" +
                                    if (progress.state == "rx") "" else " · ${progress.state}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                        }

                        Button(
                            onClick = {
                                val p = pkg ?: return@Button
                                uploading = true
                                scope.launch {
                                    val result = if (p.animated) {
                                        WallpaperUploader.uploadAnimated(p)
                                    } else {
                                        WallpaperUploader.uploadStatic(p)
                                    }
                                    uploading = false
                                    /* 只有真传成功了才记一笔：传一半断掉的那份在设备上
                                     * 也不成立（固件没写 commit），记下来只会误导用户。 */
                                    if (result.ok) {
                                        WallpaperHistory.record(
                                            context = context,
                                            pkg = p,
                                            transform = transform,
                                            name = source?.displayName ?: pickedName,
                                            uri = pickedUri,
                                            srcWidth = source?.srcWidth ?: 0,
                                            srcHeight = source?.srcHeight ?: 0,
                                            durationMs = source?.durationMs ?: 0,
                                            /* 生成时已经记过档位了，这里传当前值只是兜底：
                                             * 老记录（没有 reqFps）趁上传补上。 */
                                            requestedFps = if (p.animated) fps else 0,
                                        )
                                        reloadHistory()
                                    }
                                }
                            },
                            /* stale 时不给上传：右屏摆着的那份是旧参数的包，
                             * 传上去和界面上标的画质/帧率/位置并不一致。 */
                            enabled = pkg != null && !stale && !busy && !uploading && connected,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (uploading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(Icons.Rounded.CloudUpload, contentDescription = null)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                when {
                                    uploading -> "正在上传，不要离开此页"
                                    pkg == null -> "先生成再上传"
                                    stale -> "参数已改，先重新生成"
                                    !connected -> "设备未连接"
                                    else -> "上传到设备"
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    /* 删除/清空都要确认：删掉的是打包好的成品，重建一次可能要几十秒（动图要重新编码）。 */
    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除这条记录？") },
            text = {
                Text(
                    "只删除本机这份缓存（" + "%.0f".format(entry.bytes / 1024f) + " KB）。" +
                        "设备里已经上传的屏保不受影响，只是以后想再传这张，得重新选文件生成。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        scope.launch {
                            WallpaperHistory.delete(context, entry.id)
                            if (currentHistoryId == entry.id) currentHistoryId = null
                            reloadHistory()
                        }
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }

    if (pendingClear) {
        AlertDialog(
            onDismissRequest = { pendingClear = false },
            title = { Text("清空上传记录？") },
            text = {
                /* 明说"可以撤销"，用户才敢点 —— 而且撤销窗口的结束条件（再生成一次）
                 * 也写在弹窗里，不用等他自己试出来。 */
                Text(
                    "将移出全部 ${history.size} 条本机缓存，设备里的屏保不受影响。\n" +
                        "清空后还能撤销，直到你再点一次「生成」。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingClear = false
                        scope.launch {
                            /* 先把"清空前那一屏"记下来，再动磁盘 ——
                             * 撤销要能把预览屏和"已载入"状态一起放回去。 */
                            val snapshot = UndoClear(
                                count = history.size,
                                pkg = pkg,
                                currentId = currentHistoryId,
                                builtMs = builtMs,
                                stale = stale,
                                uri = pickedUri,
                            )
                            /* 整目录改名到 `.trash`，包文件一个字节都不删。
                             * 返回 null 说明改名失败、已经按老路真删了，那就没有撤销可言。 */
                            val staged = WallpaperHistory.clearStaged(context)
                            undoClear = snapshot.takeIf { staged != null && staged > 0 }
                            currentHistoryId = null
                            /* 清空缓存要连屏上那份成品一起撤掉（2026-11-12 用户要求）。
                             *
                             * 只清磁盘的话会自相矛盾：右边的预览屏还摆着一张画，
                             * 上传按钮还亮着，可它的包文件已经随记录一起被删了 ——
                             * 点上传才发现没了。用户点"清空"的意思是这一块归零，
                             * 那就把内存里的成品、它的耗时数字、过期标记一并清掉，
                             * 预览屏回到"生成后在这里查看实际效果"，上传按钮自动置灰。
                             *
                             * `source` 不动：清的是"上传记录"，不是"我手上选的素材"。
                             * 素材还在，用户随时可以再点一次「生成」。 */
                            pkg = null
                            stale = false
                            builtMs = null
                            reloadHistory()
                        }
                    },
                ) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { pendingClear = false }) { Text("取消") }
            },
        )
    }
}

/**
 * 最近上传的缩略图条。
 *
 * 收起态：**一页 4 张、最多 3 页**（对应历史保留 12 条），左右横滑换页，
 * 页码用下面三个白点指示。每张只有画面、没有任何文字 —— 用户认的是图，
 * 不是 `IMG_20261110_212530.gif`。一页固定 4 张的好处是缩略图尺寸**与总条数无关**，
 * 多存几条只是多一页，不会把每张挤成一条窄缝。
 *
 * 展开态：只留用户点中的那张，同页其余向左侧收走（`shrinkHorizontally` + 淡出），
 * 让出来的横向空间就地换成这一条的详情 —— 位置正是其他缩略图刚腾出来的地方，
 * 所以视觉上是"照片墙变成这一张的特写"。展开期间横滑被锁住
 * （详情已经吃掉了整页宽度，翻过去只剩空档）。
 *
 * 关键约束：展开时整行会长高（详情要装下放大文件名 + 四行信息 + 底部按钮），
 * 但**只有用户自己点开某一张时才变**，走 280ms 缓动；进页面、删条目、切标签
 * 这些"用户没在操作"的时刻，高度恒等于收起态的缩略图高度，不会有位移。
 */
@Composable
private fun HistoryStrip(
    entries: List<WallpaperHistoryEntry>,
    thumbs: Map<String, Bitmap>,
    expandedId: String?,
    loadedId: String?,
    uploading: Boolean,
    canUpload: Boolean,
    onSelect: (WallpaperHistoryEntry) -> Unit,
    onCollapse: () -> Unit,
    onUpload: (WallpaperHistoryEntry) -> Unit,
    onDelete: (WallpaperHistoryEntry) -> Unit,
) {
    val expanded = entries.firstOrNull { it.id == expandedId }
    val gap = 8.dp

    /* 一页 4 张、**恒定 3 页** —— 与 `WallpaperHistory.MAX_ENTRIES = 12` 对齐。
     * 12 张全塞一行时每张只剩 45dp，根本认不出画面；分页后每张 80dp 上下，
     * 卡片本身占地不变，多出来的用横滑换。
     *
     * 页数**不跟着条数伸缩**（2026-11-11 用户要求）：只有 5 条时照样 3 页，
     * 第 2、3 页就是空的。这样下面三个白点是固定的三颗"位置刻度"，
     * 条数从 3 涨到 12 的过程中指示器不会 1→2→3 地跳，用户也不用重新学。 */
    val perPage = 4
    val groups = entries.chunked(perPage)
    val pageCount = 3
    /* 有内容的页数（至少 1）。删条目删到当前页越界时只退到这里；
     * 再往后的空白页仍然保留，留给用户自己滑过去看那句提示。 */
    val contentPages = groups.size.coerceIn(1, pageCount)
    val pager = rememberPagerState(pageCount = { pageCount })

    LaunchedEffect(contentPages) {
        if (pager.currentPage > contentPages - 1) pager.scrollToPage(contentPages - 1)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        /* 宽度按「一页 4 张」等分，**与总条数无关**：条数变多只是多出几页，
         * 缩略图不会被越挤越小。120dp 是绝对上限（再大就把下面那张预览卡
         * 挤出首屏），26dp 是极窄屏兜底。
         *
         * 不足 4 条时按实际条数均分 —— 只有 1、2 张还硬按 4 等分，
         * 每张只剩四分之一宽，右侧一大片空白，观感很差。 */
        val cols = minOf(perPage, entries.size.coerceAtLeast(1))
        /* 扣掉 **cols 个 gap** 而不是 cols-1 个：页内 cols-1 个间隔，外加页尾一个。
         * 页尾那个是给"下一页第一张"用的 —— Pager 相邻页是硬贴在一起的，
         * 没有它第 4 张和第 5 张在交界处就严丝合缝地挨上（页内每两张都有 8dp，
         * 唯独跨页那一处粘住）。本页尾部留 gap + 下页从页起点开始 = 正好一个 gap。 */
        val perCount = (maxWidth - gap * cols) / cols
        val thumbW = perCount.coerceIn(26.dp, 120.dp)
        val thumbH = thumbW * (WP_SCREEN_H.toFloat() / WP_SCREEN_W)
        val thumbCorner = if (thumbW >= 60.dp) 10.dp else 6.dp

        /* 展开后这块要装下：放大两行的文件名 + 四行信息 + 底部一排按钮，
         * 收起态那点高度（六条时只有 87dp）根本不够，所以整行跟着长高。
         *
         * 长高是有意的，不是又回到"纵向位移"那个坑：进页面、删卡片、切页
         * 都不会碰这个值，只有用户自己点开某一张时才变，而且走 280ms 缓动。
         * 硬要高度不变的话，信息就只能压成一行省略号 —— 那正是这次要改掉的。
         *
         * 目标高度跟着系统字号走：固定 196dp 在 1.3 倍字号下装不完内容，
         * 而下面已经把行高锁死成这个动画值（内容不再参与撑高），不放大就会被裁。 */
        val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        val detailMinH = 196.dp * fontScale.coerceAtLeast(1f)
        val targetH = if (expanded != null) maxOf(thumbH, detailMinH) else thumbH
        val rowH by animateDpAsState(
            targetValue = targetH,
            animationSpec = tween(280, easing = FastOutSlowInEasing),
            label = "historyRowHeight",
        )

        /* 展开时被选中的那张按行高等比放大（宽度由高度反算），视觉重心还是留给画面。
         * 上限 40% 可用宽度：六条时右边的详情列不能被挤成一条缝。
         *
         * 注意这里读的是**动画中的** rowH 而不是 targetH —— 展开的一瞬间 rowH 还等于
         * 收起态高度，反算出来正好等于 thumbW，所以尺寸从原样连续长起来，
         * 不会先跳一下再变大。 */
        val focusW = if (expanded != null) {
            (rowH / (WP_SCREEN_H.toFloat() / WP_SCREEN_W))
                .coerceAtMost(maxWidth * 0.40f)
                .coerceAtLeast(thumbW)
        } else {
            thumbW
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalPager(
                state = pager,
                /* 展开态锁住横滑：详情已经把这一页的宽度吃掉了，
                 * 翻过去只会看到"行高还是展开高度、内容却是四张缩略图"的空档。
                 * 收起后立刻恢复，不需要额外按钮。 */
                userScrollEnabled = expandedId == null,
                /* 行高**只由 rowH 决定**，内容一律不参与撑高 —— 这是修"涨一下又缩回去"的关键。
                 *
                 * 原来是 heightIn(min = rowH)：行高 = max(rowH 动画值, 详情自然高度)。
                 * 而详情里文件名是 maxLines = 2、行数随宽度变：展开初期缩略图还在长大、
                 * 别的还在收缩，详情列被挤成一条窄缝，名字要占两行；等缩略图让完位、
                 * 列变宽，名字回到一行，内容高度掉了约 28dp。
                 * 于是行高先被内容顶到 210dp（点下去瞬间就跳高了），等 rowH 的缓动追上
                 * 再落回目标值 —— 肉眼看就是"弹了一下"、两段动画。
                 *
                 * 现在行高恒等于 rowH 那一条 tween 曲线，内容在最底下用 SpaceBetween 贴边，
                 * 完全不参与测量。字号放大时靠上面的 detailMinH * fontScale 把目标抬上去，
                 * 而不是让内容把行撑开。clipToBounds 防止极端字号下内容溢出画到下一张卡片上。 */
                modifier = Modifier
                    .fillMaxWidth()
                    .height(rowH)
                    .clipToBounds(),
            ) { page ->
                val pageEntries = groups.getOrNull(page).orEmpty()

                /* 空页：历史不够 3 页时后面那一两页什么都没有。
                 * 页面本身不删（删了就滑不过去、白点也成摆设），只放一句说明 ——
                 * 否则用户滑过来看到的是一片和背景同色的黑洞，会以为界面卡死了。 */
                if (pageEntries.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "没有更早的历史啦",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    return@HorizontalPager
                }

                Row(
                    /* 页尾留一个 gap —— 见上面 perCount 的注释。这是跨页间距的唯一来源，
                     * 所以**必须和页内 spacing 用同一个 gap 变量**，两者一旦不等，
                     * 交界处的缝就会时宽时窄。 */
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(end = gap),
                    verticalAlignment = Alignment.CenterVertically,
                    /* 间距交给 spacedBy，不在每张后面挂 Spacer ——
                     * 4 张刚好等分可用宽度，再各挂一个 gap 就多出 32dp、整行溢出。 */
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    pageEntries.forEach { entry ->
                        val isExpanded = entry.id == expandedId
                        AnimatedVisibility(
                            visible = expandedId == null || isExpanded,
                            /* 收起比展开快一点：手指点下去之后，主反应是"别的那几张让位"，
                             * 拖沓会让人觉得卡。进入时给一点延迟，让让位的动画先走起来。 */
                            enter = fadeIn(tween(200, delayMillis = 90)) +
                                expandHorizontally(tween(260), expandFrom = Alignment.Start),
                            exit = fadeOut(tween(110)) +
                                shrinkHorizontally(tween(210, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Start),
                        ) {
                            val w = if (isExpanded) focusW else thumbW
                            val h = if (isExpanded) rowH else thumbH
                            HistoryThumb(
                                thumb = thumbs[entry.id],
                                width = w,
                                height = h,
                                corner = if (w >= 60.dp) 10.dp else thumbCorner,
                                expanded = isExpanded,
                                loaded = loadedId == entry.id,
                                onClick = { if (isExpanded) onCollapse() else onSelect(entry) },
                                onLongClick = { onDelete(entry) },
                            )
                        }
                    }

                    /* 详情块用 weight 吃掉"其余缩略图腾出来的全部宽度"。
                     * 它不做宽度动画 —— 左边缩略图收缩时它的左边界自然被推过去，
                     * 再叠一层宽度动画反而会和收缩打架。只补一个延迟淡入。
                     *
                     * visible 多判一次"展开项在本页"：展开时虽然锁了横滑，
                     * 但预组合的邻页不该也长出一份详情。 */
                    AnimatedVisibility(
                        visible = expanded != null && pageEntries.any { it.id == expanded.id },
                        enter = fadeIn(tween(240, delayMillis = 150)),
                        exit = fadeOut(tween(80)),
                        modifier = Modifier.weight(1f),
                    ) {
                        if (expanded != null) {
                            HistoryInfo(
                                entry = expanded,
                                loaded = loadedId == expanded.id,
                                uploading = uploading,
                                canUpload = canUpload,
                                onUpload = { onUpload(expanded) },
                                onDelete = { onDelete(expanded) },
                                onCollapse = onCollapse,
                            )
                        }
                    }
                }
            }

            /* 页面指示：**恒定三个白点**（2026-11-11 用户要求），翻到哪一页点亮哪个。
             *
             * 不按实际有内容的页数增减：这三颗点是固定的"位置刻度"，1 条历史时
             * 第 2、3 颗对应的就是那两句"没有更早的历史啦"。要是一直按页数画，
             * 用户每生成一条就看见指示器多一个点，还得重新认一遍位置。
             * 点本身不可点：横滑才是入口，让它可点会和缩略图的点击抢手势。 */
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(pageCount) { i ->
                    val on = pager.currentPage == i
                    val dotAlpha by animateFloatAsState(
                        targetValue = if (on) 1f else 0.30f,
                        animationSpec = tween(200),
                        label = "dotAlpha",
                    )
                    val dotSize by animateDpAsState(
                        targetValue = if (on) 7.dp else 5.dp,
                        animationSpec = tween(200),
                        label = "dotSize",
                    )
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .size(dotSize)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = dotAlpha)),
                    )
                }
            }
        }
    }
}

/**
 * 一张缩略图 = **设备真实会显示的那一屏**（172×320 等比）。
 *
 * 为什么只有画面没有名字：用户认的是画面，`IMG_20261110_212530.gif` 这种串
 * 六条排在一起完全区分不出来。名字放到展开后的详情里。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryThumb(
    thumb: Bitmap?,
    width: Dp,
    height: Dp,
    corner: Dp,
    expanded: Boolean,
    loaded: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    /* 展开 = 粗描边；已载入 = 角上一个点。两种状态分开表达：
     * "我正在看它"和"它就是当前素材"不是一回事。 */
    val ring by animateColorAsState(
        targetValue = if (expanded) primary else Color.Transparent,
        animationSpec = tween(200),
        label = "thumbRing",
    )
    val ringWidth = if (width >= 60.dp) 3.dp else 2.dp
    /* 画面往里退「描边宽 + 2dp」，描边贴在外框、缝里露出底色。
     *
     * 原来是描边直接压在画面边缘上：壁纸本身是紫色系或深蓝系时，primary 描边
     * 会和画面融成一片，"选中"就看不出来了。留这条缝才有层次 ——
     * 外 3dp 描边、2dp 空、再是画面。 */
    val sealGap = 3.dp
    val inset by animateDpAsState(
        targetValue = if (expanded) ringWidth + sealGap else 0.dp,
        animationSpec = tween(200),
        label = "thumbInset",
    )
    /* 选中瞬间 0.97 → 1.0 的回弹。
     *
     * ripple 被 clip 裁在圆角里、又压在深色画面上，几乎看不见，所以按压反馈交给缩放：
     * 先 snapTo 0.97（"按下去"）再弹回 1.0（"浮起来"），比单纯淡入淡出有实感。 */
    val press = remember { Animatable(1f) }
    LaunchedEffect(expanded) {
        if (expanded) {
            press.snapTo(0.97f)
            press.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        } else {
            /* 快速点开又收起时动画会被取消、停在 0.99 之类的中间值。
             * 收尾归位，别让下一次展开从歪的尺寸起步。 */
            press.snapTo(1f)
        }
    }
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .graphicsLayer {
                scaleX = press.value
                scaleY = press.value
            }
            .clip(RoundedCornerShape(corner))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .border(ringWidth, ring, RoundedCornerShape(corner)),
        contentAlignment = Alignment.Center,
    ) {
        /* 画面单独一层：内缩后自己按小一圈的圆角裁剪，
         * 免得内圆角比外圆角还大、四个角露出锯齿。 */
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(inset)
                .clip(RoundedCornerShape((corner - inset).coerceAtLeast(2.dp))),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                androidx.compose.foundation.Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = null,
                    /* Fit 而不是 Crop：横屏条目的缩略图是 640×344，
                     * 塞进这个竖着的格子里只会被裁成中间一条，认不出画面。
                     * 竖向条目本身就和格子同比例，Fit 与 Crop 结果完全一样。 */
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    Icons.Rounded.Image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(if (width >= 60.dp) 26.dp else 16.dp),
                )
            }
        }
        if (loaded) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    /* 跟着画面一起退：不退的话这个点在选中态会正好压在那 3dp 描边上。 */
                    .padding(3.dp + inset)
                    .size(if (width >= 60.dp) 8.dp else 5.dp)
                    .clip(CircleShape)
                    .background(primary),
            )
        }
    }
}

/**
 * 展开后的详情。
 *
 * 版式按用户的阅读顺序自上而下排，不再把三件事挤在一行小字里：
 *
 * ```
 * ┌─────────────────────────────┐
 * │ 沙滩日落.gif                 │  ← 文件名，放大加粗，最多两行
 * │ 画质  高清 · 256 色 · 抖动    │
 * │ 类型  动图 · 20 帧 · 15 fps   │  ← 逐行排列，横向空间全部给值
 * │ 体积  1.24 MB                │
 * │ 时间  3 分钟前                │
 * │ [ 上传 ]            [删除][取消] │  ← 动作贴底
 * └─────────────────────────────┘
 * ```
 *
 * 名字独占一行是这次改动的重点：之前 filename 和 "动图 · 20 帧 · 512 KB"
 * 共处一行小字，长文件名被省略号砍掉，用户根本认不出自己选的是哪个文件。
 */
@Composable
private fun HistoryInfo(
    entry: WallpaperHistoryEntry,
    loaded: Boolean,
    uploading: Boolean,
    canUpload: Boolean,
    onUpload: () -> Unit,
    onDelete: () -> Unit,
    onCollapse: () -> Unit,
) {
    Column(
        /* fillMaxHeight 而不是 heightIn(min = ...)：外层 Row 已经是固定高度（= rowH 动画值），
         * 这里只要撑满它，不能反过来把行撑高 —— 那正是"弹一下"的来源。 */
        modifier = Modifier
            .fillMaxHeight()
            .padding(end = 6.dp),
        /* SpaceBetween 而不是 weight 的 Spacer：内容再长（超大字号、两行文件名）
         * 也只是把间距压成 0，不会把按钮顶出卡片、更不会裁掉。 */
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Text(
                entry.name,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (loaded) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                /* minLines = 2：名字长短不再改变这块的高度。
                 * 短名字在宽列里本来只占一行，展开动画中途列宽从窄变宽时，
                 * 内容高度会跟着掉一行 —— 现在锁死两行，高度恒定。 */
                minLines = 2,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            HistoryInfoLine("画质", qualityText(entry))
            HistoryInfoLine(
                "类型",
                if (entry.animated) {
                    "动图 · ${entry.frames} 帧 · ${entry.fps} fps"
                } else {
                    "静态图"
                },
            )
            HistoryInfoLine("体积", "%.0f KB".format(entry.bytes / 1024f))
            HistoryInfoLine("时间", friendlyAgo(entry.usedAt))
        }
        /* 底下一排：上传是主操作（撑满剩余宽度），删除和取消都是图标，
         * 免得在只有 200dp 宽的列里放三个带文字的按钮。 */
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Button(
                onClick = onUpload,
                enabled = canUpload && !uploading,
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp),
                contentPadding = PaddingValues(horizontal = 10.dp),
            ) {
                if (uploading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Icon(
                        Icons.Rounded.CloudUpload,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("上传", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Rounded.Delete,
                    contentDescription = "删除这条记录",
                    modifier = Modifier.size(19.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            /* 「取消选中」：点错了不用再去点那张缩略图才能退出，也不用手忙脚乱地
             * 点空白处。它和「删除」并排放，一个是退出、一个是毁掉，位置固定，
             * 图标 + 悬停语意分开（垃圾桶 / 叉）。 */
            IconButton(onClick = onCollapse, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "取消选中，回到缩略图",
                    modifier = Modifier.size(19.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 详情里的一行：左侧固定宽度的标签，右侧值吃满剩余宽度（不截断优先）。 */
@Composable
private fun HistoryInfoLine(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.60f),
            modifier = Modifier.width(28.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 画质那一行。旧记录可能带着已经不存在的枚举名，别让整个详情崩掉。 */
private fun qualityText(entry: WallpaperHistoryEntry): String {
    val q = runCatching { WallpaperQuality.valueOf(entry.qualityName) }.getOrNull()
    return buildString {
        append(q?.label ?: "未知画质")
        if (entry.dither) append(" · 抖动")
    }
}

/** 相对时间：只求"一眼认出是哪次传的"，不需要精确到秒。 */
private fun friendlyAgo(ms: Long): String {
    if (ms <= 0L) return "—"
    val diff = System.currentTimeMillis() - ms
    if (diff < 0) return "刚刚"
    val min = diff / 60_000L
    return when {
        min < 1 -> "刚刚"
        min < 60 -> "$min 分钟前"
        min < 60 * 24 -> "${min / 60} 小时前"
        min < 60 * 24 * 7 -> "${min / (60 * 24)} 天前"
        else -> {
            val cal = java.util.Calendar.getInstance().apply { timeInMillis = ms }
            "%d月%d日".format(cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH))
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * 成品屏的播放器：按 [WallpaperPackage.fps] 逐帧从编码字节里解出来换着放。
 *
 * 为什么单独做成一个 composable：
 *   · 帧切换只重画这一块 Canvas，不会带着整页（Pager 两页 + LazyColumn 的项）一起走；
 *   · 解码包在 `runCatching` 里 —— 以前写在页面级的 `LaunchedEffect` 里，
 *     任何一次解码抛异常都会让整个协程结束，画面永远停在第一帧，
 *     表现就是"点了生成之后 GIF 不动了"。现在失败只跳过这一帧。
 *
 * 不预解全部帧：172×320 ARGB 每帧 220 KB，60 帧要 13 MB，低端机直接 OOM。
 * 每次只留一帧，旧的交给 GC。
 */
@Composable
private fun DevicePreview(
    pkg: WallpaperPackage,
    landscape: Boolean,
    modifier: Modifier = Modifier,
) {
    /* 初值用 `pkg.preview`（第一帧，已经过量化和抖动），
     * 这样从"待生成"切到"成品"的瞬间不会先黑一下。 */
    val frame by produceState<Bitmap?>(initialValue = pkg.preview, key1 = pkg) {
        if (pkg.frames <= 1) {
            value = pkg.preview
            return@produceState
        }
        val period = (1000L / pkg.fps.coerceAtLeast(1)).coerceIn(40L, 500L)
        var i = 0
        while (true) {
            val decoded = runCatching {
                withContext(Dispatchers.Default) { WallpaperEncoder.decodeFrame(pkg, i) }
            }.getOrNull()
            if (decoded != null) value = decoded
            i = (i + 1) % pkg.frames
            delay(period)
        }
    }

    /* 自己在绘制阶段做旋转，而不是 Image + graphicsLayer：
     *
     * graphicsLayer 的旋转发生在**布局与裁切之后**。Image 的 contentScale = Crop
     * 会先按"还没转的那个宽框"把竖着的 172×320 缓冲裁一遍 —— 横屏时宽框是
     * 320×172，等于把缓冲上下各切掉一大截，转回来就是画面左右被切掉、只剩中间一条。
     * 这正是"横屏预览左右直接被剪切"的成因。
     *
     * 换成 Canvas 手动变换：先按缓冲原始长宽比等比缩放，再旋转，整幅 320×172
     * 一个像素都不丢；动图换帧只是重画一次，不额外分配位图。 */
    val paint = remember {
        android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    }
    Canvas(modifier) {
        val bmp = frame ?: pkg.preview
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        drawIntoCanvas { canvas ->
            val nc = canvas.nativeCanvas
            val save = nc.save()
            nc.translate(size.width / 2f, size.height / 2f)
            if (landscape) {
                /* 缓冲里躺着的是一幅 320×172 的横屏画面，顺时针转 90° 立回来。
                 * 转完占 bh×bw（= 320×172），按这个比例铺满预览框。 */
                val k = maxOf(size.width / bh, size.height / bw)
                nc.rotate(90f)
                nc.scale(k, k)
            } else {
                val k = maxOf(size.width / bw, size.height / bh)
                nc.scale(k, k)
            }
            nc.translate(-bw / 2f, -bh / 2f)
            nc.drawBitmap(bmp, 0f, 0f, paint)
            nc.restoreToCount(save)
        }
    }
}

/**
 * 等比预览画布，尺寸由 [canvasW] × [canvasH] 决定（竖屏 172×320 / 横屏 320×172）。
 *
 * 绘制分两步：先用 `scale(s, s)` 把坐标系换成"画布像素"，
 * 之后所有计算（矩阵、描边矩形）都能直接用画布坐标，
 * 和编码端完全一致 —— 这是"预览即成品"的实现基础。
 *
 * 横屏时这里**直接横着画**，不做任何旋转：旋转只发生在编码那一步
 * （把横着的这幅画转进竖屏缓冲），所以用户在编辑区看到的构图就是最终构图。
 */
@Composable
private fun WallpaperPreview(
    source: WallpaperSource?,
    transform: WallpaperTransform,
    playing: Boolean,
    onTransformChange: (WallpaperTransform) -> Unit,
    onPick: () -> Unit,
    canvasW: Int,
    canvasH: Int,
    modifier: Modifier = Modifier,
) {
    var displayWidth by remember { mutableFloatStateOf(1f) }
    var playTime by remember { mutableIntStateOf(0) }

    // 手势 lambda 只创建一次，直接读 transform 会一直是首次组合时的旧值
    val currentTransform by rememberUpdatedState(transform)
    val currentSource by rememberUpdatedState(source)
    val onTransform by rememberUpdatedState(onTransformChange)

    LaunchedEffect(source, playing) {
        playTime = 0
        val src = source ?: return@LaunchedEffect
        if (!src.animated || !playing) return@LaunchedEffect
        val step = 90
        while (true) {
            delay(step.toLong())
            playTime = (playTime + step) % src.durationMs.coerceAtLeast(1)
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(WP_SCREEN_CORNER))
            .background(Color.Black)
            /* 空态整块画布就是入口：点一下直接开文件管理器。
             * 有图时不加 clickable —— 那里要留给拖动 / 双指缩放。 */
            .then(if (source == null) Modifier.clickable { onPick() } else Modifier)
            .onSizeChanged { displayWidth = it.width.toFloat().coerceAtLeast(1f) },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                /* 这块屏是**编辑区**，单指拖动 = 挪画面、双指 = 缩放，全部归它。
                 *
                 * 曾经试过"单指且 scale == 1 时放行给 Pager 翻页"，结果就是用户
                 * 上传完发现单指拖不动画面了 —— 因为刚上传时 scale 正好是 1。
                 * 屏幕占满整页的可视宽度，把主手势让给翻页，等于把编辑废掉。
                 * 翻页改走下面那排可点的「编辑 / 实际显示」标签，另外在屏幕两侧的
                 * 空白处、以及右页（没有手势）上直接滑也照样能翻。 */
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        while (true) {
                            val event = awaitPointerEvent()
                            // 外层已经接手这次拖动（比如从屏外空白起手的翻页），就别再抢
                            if (event.changes.any { it.isConsumed }) break
                            val src = currentSource ?: break
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val t = currentTransform
                            if (zoom != 1f || pan != Offset.Zero) {
                                val scaleFactor = size.width / canvasW.toFloat()
                                val next = t.copy(
                                    scale = (t.scale * zoom).coerceIn(0.2f, 6f),
                                    offsetX = t.offsetX + pan.x / scaleFactor,
                                    offsetY = t.offsetY + pan.y / scaleFactor,
                                )
                                onTransform(
                                    WallpaperEncoder.clamp(
                                        src.srcWidth, src.srcHeight, next, canvasW, canvasH,
                                    )
                                )
                                event.changes.forEach { it.consume() }
                            }
                            if (event.changes.none { it.pressed }) break
                        }
                    }
                },
        ) {
            drawRect(Color.Black)
            val src = source
            if (src == null) return@Canvas

            val s = size.width / canvasW.toFloat()
            drawIntoCanvas { canvas ->
                val nc = canvas.nativeCanvas
                val save = nc.save()
                nc.scale(s, s)
                src.renderFrame(
                    canvas = nc,
                    matrix = WallpaperEncoder.coverMatrix(
                        src.srcWidth, src.srcHeight, transform, canvasW, canvasH,
                    ),
                    timeMs = playTime,
                )
                nc.restoreToCount(save)
            }

            // 图片边界描边：让"位置和大小"看得见，尤其是缩小后周围露黑底时
            val r = WallpaperEncoder.imageRect(
                src.srcWidth, src.srcHeight, transform, canvasW, canvasH,
            )
            drawRect(
                color = Color.White.copy(alpha = 0.30f),
                topLeft = Offset(r.left * s, r.top * s),
                size = Size(r.width() * s, r.height() * s),
                style = Stroke(width = 1.dp.toPx()),
            )
        }

        if (source == null) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 14.dp),
            ) {
                Icon(
                    Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.size(30.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "上传动态 / 静态图片",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.75f),
                    textAlign = TextAlign.Center,
                )
            }
        }

        // 缩放比例角标：拖动时不用去翻下面的滑杆
        if (source != null && displayWidth > 0f) {
            Text(
                "${"%.2f".format(transform.scale)}×",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.75f),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp),
            )
        }
    }
}
