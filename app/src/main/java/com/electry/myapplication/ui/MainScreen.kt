package com.electry.myapplication.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults.flingBehavior
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.electry.myapplication.AnimationStore
import com.electry.myapplication.AppIntro
import com.electry.myapplication.Esp32SettingsStore
import com.electry.myapplication.R
import com.electry.myapplication.ble.BleConnectionState
import com.electry.myapplication.ble.BleManager
import com.electry.myapplication.ble.BleProtocol
import com.electry.myapplication.ui.component.BottomBarHeight
import com.electry.myapplication.ui.component.BottomBarItem
import com.electry.myapplication.ui.component.BottomBarVerticalPadding
import com.electry.myapplication.ui.component.LocalBottomBarInset
import com.electry.myapplication.ui.component.SolidBottomBar
import com.sukisu.ultra.ui.component.material.ExpressiveScaffold
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.springAnimateToPage


/**
 * 入场动画结束后，再等多久开始预组合其余三页（毫秒）。
 *
 * 这只能是**余量，不能是绝对时刻**：入场时长随「动画速率」变
 * （0.5× → 1800ms，2.0× → 450ms），写死一个绝对值就会在某个速率下正好砸进
 * 动画中间 —— 那是一次几百毫秒的主线程阻塞，期间所有 Compose 动画一起停摆，
 * 阻塞结束时时间早已越过终点，观感是"涨到九成、顿一下、直接跳终值"
 * （实测 0.5× + 写死 1100ms 时，99 度停在 88 度）。
 * 真正的起点在 LaunchedEffect 里用 AnimationStore.introDurationMs 现算。
 */
private const val PRE_COMPOSE_MARGIN_MS = 150L

/**
 * 「这一帧算流畅」的上限（毫秒）。
 *
 * 60Hz 正常帧间隔 16.7ms、120Hz 是 8.3ms，都在阈值内；而补一页的真实开销
 * （组合只占一成，其余是 Lazy 项的 subcompose + measure + 首次绘制）实测 120~400ms，
 * 紧跟其后的那一帧间隔必然远超 22ms —— 于是判定为不流畅、重新计数。
 * 也就是说预组合会自己退避到页面真的画稳了才补下一页，不再按固定节拍硬塞。
 */
private const val SMOOTH_FRAME_MS = 22L

/**
 * 连续多少帧都流畅，才认为主线程确实空了、可以再塞一页进去。
 *
 * 3 帧只有 50ms，手指点下去基本撞不上，体感仍是"一整个卡住"。
 * 6 帧 ≈ 100ms，四页全部补完多花 150ms 左右，但每两页之间真的有一个能被点中的窗口。
 */
private const val SMOOTH_FRAMES_REQUIRED = 6

/**
 * 挂起，直到连续 [frames] 帧的帧间隔都不超过阈值。
 *
 * 用帧回调的时间戳算「上一帧到这一帧隔了多久」——那正是主线程被占用的时长。
 * 刚组合完一页的那一帧间隔是几百毫秒，streak 当场清零，等于自动等它画稳。
 *
 * 阈值是**自适应**的：取本机出现过的最快帧间隔 × 1.5，但不低于 [maxFrameMs]。
 * 60Hz 机器基准 16.7ms → 实际阈值 25ms；120Hz → 25ms；30Hz 的省电机 →
 * 阈值跟着放宽到 49ms，不会被"必须 60fps"这个死标准卡住。
 * 调用方还会套一层超时兜底，防止极端情况下永远等不到。
 */
private suspend fun awaitSmoothFrames(
    frames: Int = SMOOTH_FRAMES_REQUIRED,
    maxFrameMs: Long = SMOOTH_FRAME_MS,
) {
    var streak = 0
    // 用「调用时刻」做基准，不能用 0。
    //
    // 原来的写法 last = 0，第一次 withFrameNanos 回调时 `last != 0L` 不成立，
    // 这一帧被直接丢弃 —— 而它恰好是**上一页组合造成的那次几百毫秒阻塞**
    // （add() 之后重组就发生在下一次回调里）。于是调用方每次都以为主线程很空、
    // 立刻补下一页，四页首尾相接，退避逻辑从来没真正生效过。
    var last = System.nanoTime()
    var fastest = Long.MAX_VALUE
    while (streak < frames) {
        var gap = 0L
        withFrameNanos { now ->
            gap = (now - last) / 1_000_000L
            // 只把「正常帧率范围内」的间隔当作基准：一次 400ms 的重组阻塞如果被
            // 记成最快帧，阈值会被抬到 600ms，退避就彻底失效了。
            // 上限放到 3 倍仍能容纳 30Hz 省电机（33ms），又不收异常值。
            if (gap in 1 until fastest && gap < maxFrameMs * 3) fastest = gap
            last = now
        }
        if (gap <= 0L) continue
        val limit = if (fastest == Long.MAX_VALUE) maxFrameMs
        else maxOf(maxFrameMs, fastest * 3 / 2)
        if (gap <= limit) streak++ else streak = 0
    }
}

private data class Destination(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
)

/**
 * 底栏高亮索引 —— 必须和 pager 的 `currentPage` 解耦。
 *
 * `currentPage` 是「离视口中心最近的那一页」。跨页跳转（主页 → 设置，跨了 3 页）时
 * pager 会真的滑过中间页，`currentPage` 于是在途中依次变成 1、2、3。
 * 如果底栏直接读它，这一次点击就会把底栏连着切换三次选中态，每格都在跑
 * `animateContentSize`（整条栏 measure + layout）、`expandHorizontally`、
 * `animateColorAsState` —— 三次连锁要在滚动帧里做三遍测量布局，
 * 表现就是「中间页的图标闪一下被激活」外加掉帧。
 *
 * 所以照 SukiSU 的 `MainPagerState` 自己维护 [selected]：
 *   - 点击：立刻把 [selected] 设成目标页，底栏只做一次动画就到终点
 *   - 跳转期间 [navigating] = true，屏蔽 `currentPage` 的回写（闪烁就来自这里）
 *   - 手指手势滑动（不在跳转中）时才跟随 `currentPage`，保持跟手
 */
private class BottomBarSelection(
    private val pagerState: PagerState,
    private val scope: CoroutineScope,
) {
    var selected by mutableIntStateOf(pagerState.currentPage)
        private set

    /** 正在执行「点击跳页」的滚动动画；此期间不许 currentPage 改写选中态 */
    private var navigating by mutableStateOf(false)
    private var navJob: Job? = null

    fun select(index: Int, animate: Boolean = true) {
        if (index == selected) return

        // 先把 navJob 置空再取消：旧协程的 finally 会因为 `navJob == myJob` 不成立
        // 而跳过回写，避免它把状态又拽回中途页（连点两个 tab 时尤其明显）
        val previous = navJob
        navJob = null
        previous?.cancel()

        selected = index
        navigating = true

        navJob = scope.launch {
            val myJob = coroutineContext.job
            try {
                // animate = false：跨页滑动会路过还没建内容的空页槽（一片空白），
                // 这种情况下直接落位更干净。只会发生在开场头几秒、页面还没铺满的时候。
                if (animate) pagerState.springAnimateToPage(index)
                else pagerState.scrollToPage(index)
            } finally {
                // 只有「最新那次跳转」才有资格收尾，被取消的旧协程不许改状态
                if (navJob == myJob) {
                    navigating = false
                    // 动画被手指打断时会停在别的页，以实际落点为准
                    if (pagerState.currentPage != index) selected = pagerState.currentPage
                }
            }
        }
    }

    /** 手势滑动时让底栏跟手；点击跳转进行中不跟随（否则又会逐个点亮中间页） */
    fun syncFromPager() {
        if (!navigating && selected != pagerState.currentPage) {
            selected = pagerState.currentPage
        }
    }
}

@Composable
fun MainScreen() {
    var openTheme by remember { mutableStateOf(false) }
    var openAnimation by remember { mutableStateOf(false) }
    var openAbout by remember { mutableStateOf(false) }
    var openOpenSource by remember { mutableStateOf(false) }
    // 屏幕屏保：挂在 ESP32 页内部的二级页面（屏保是设备屏幕的内容，不属于全局设置）
    var openWallpaper by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // 底栏五项。ESP32 用乐鑫的品牌 logo（`ic_espressif` 是 vector drawable，
    // 转成 ImageVector 后照样能被 Icon 的 tint 染成主题色，和另外三个键观感一致）。
    //
    // 「媒体」插在 ESP32S3 与设置之间：它是设备能力的一部分（经同一块 ESP32 中转），
    // 排在设置前面语义上更连贯，而且设置永远在最右，符合用户已有的肌肉记忆。
    val espressifIcon = ImageVector.vectorResource(R.drawable.ic_espressif)
    val destinations = remember(espressifIcon) {
        listOf(
            Destination("主页", Icons.Filled.Home, Icons.Outlined.Home),
            Destination("蓝牙", Icons.Filled.Bluetooth, Icons.Outlined.Bluetooth),
            Destination("ESP32S3", espressifIcon, espressifIcon),
            Destination("媒体", Icons.Filled.MusicNote, Icons.Outlined.MusicNote),
            Destination("设置", Icons.Filled.Settings, Icons.Outlined.Settings),
        )
    }

    // ── 电池配色跟随 App（可在 ESP32 设置里用开关关掉）──────────────────
    // 颜色只有一个来源：主页那颗电池的液体颜色。App 连上设备时下发一次，
    // 固件把 ear2（正极凸起）与 between（电量液柱）一起过渡到这个颜色。
    // 已连接状态下改了主题色也会立即重发，保证"App 是什么色，屏幕就是什么色"。
    // 开关关掉时改为下发固件默认白（= 没同步过颜色时的样子）—— 必须显式推一次，
    // 否则硬件会保留上一次同步过去的颜色（固件把配色存进 NVS，掉电保持）。
    val bleState by BleManager.connectionState.collectAsState()
    val colorSync = Esp32SettingsStore.colorSync
    val liquidColor = BatteryLiquidStyle.liquidColor(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.surfaceContainer,
    )
    val liquidHex = remember(liquidColor) { BleProtocol.rgbToHex(liquidColor.toArgb()) }
    val defaultColorHex = remember { BleProtocol.rgbToHex(BleProtocol.COLOR_DEFAULT) }
    LaunchedEffect(bleState, liquidHex, colorSync) {
        if (bleState != BleConnectionState.CONNECTED) return@LaunchedEffect
        // 服务发现刚结束、CCCD 订阅还在落定，稍等一拍再写指令更稳
        delay(600)
        BleManager.sendCommand(
            BleProtocol.ACTION_COLOR,
            if (colorSync) liquidHex else defaultColorHex,
        )
    }

    // ── 查询房间：连接时把 App 里设过的房间推给硬件 ──────────────────────
    // 只在用户确实在 App 里设过（roomConfigured）时才推：没设过就说明硬件自己
    // 的 NVS/编译期房间才是权威，App 不该用手上的默认值把人家覆盖掉。
    // 延后到配色之后（600ms + 300ms）：同一个特征连续写太密，GATT 会回"忙"。
    LaunchedEffect(bleState) {
        if (bleState != BleConnectionState.CONNECTED) return@LaunchedEffect
        if (!Esp32SettingsStore.roomConfigured) return@LaunchedEffect
        delay(900)
        // 注意下发的是原始楼栋号，接口侧的映射由固件做一次
        BleManager.sendRoom(Esp32SettingsStore.room)
    }

    // ── 氛围灯：连接时把 App 里记住的状态推给硬件 ────────────────────────
    // 这盏灯没有"必须从硬件读回来"的约束（不像屏幕亮度要盯着实体屏调），
    // App 就是唯一权威来源：本地存一份、连上推一次、固件也存 NVS。
    // 推的是 ambientEffectiveBright ——「播放音乐时开启氛围灯」关着时它等于 0，
    // 固件收到 0 会补一帧全黑后停发，等价于总开关，不需要额外的协议指令。
    // 排在配色(600)和房间(900)之后，避免同一个特征连续写太密被 GATT 回"忙"。
    LaunchedEffect(bleState) {
        if (bleState != BleConnectionState.CONNECTED) return@LaunchedEffect
        delay(1200)
        BleManager.sendCommand(
            BleProtocol.ACTION_AMBIENT_BRIGHT,
            Esp32SettingsStore.ambientEffectiveBright,
        )
    }

    // ── 氛围灯的流动参数：连接时补推一次 ────────────────────────────────
    // 四个值（强度 / 周期 / 色相 / 方向）都是"调到满意就再没动过"的类型，
    // 重刷固件或换手机后必须能自动回到上次的手感，否则又得重新调一遍。
    // 每条间隔 200ms：BLE 单包写入虽然快，但同一特征连写太密 GATT 会回"忙"，
    // 排在氛围灯亮度(1200)之后依次推。
    LaunchedEffect(bleState) {
        if (bleState != BleConnectionState.CONNECTED) return@LaunchedEffect
        delay(1500)
        BleManager.sendCommand(
            BleProtocol.ACTION_AMBIENT_FLOW_AMP,
            Esp32SettingsStore.ambientFlowAmp,
        )
        delay(200)
        BleManager.sendCommand(
            BleProtocol.ACTION_AMBIENT_FLOW_MS,
            Esp32SettingsStore.ambientFlowMs,
        )
        delay(200)
        BleManager.sendCommand(
            BleProtocol.ACTION_AMBIENT_HUE,
            Esp32SettingsStore.ambientHue,
        )
        delay(200)
        BleManager.sendCommand(
            BleProtocol.ACTION_AMBIENT_REVERSE,
            if (Esp32SettingsStore.ambientReverse) 1 else 0,
        )
    }

    // ── 宿舍容量上限：连接时把 App 里的额度同步给固件 ────────────────────
    // 设备屏幕上的百分比是固件自己按额度算的，App 现在也按同一个数算 ——
    // 两边不同步就会出现"主页 45%、屏幕 100%"。排在灯效参数(1500+600)之后，
    // 这条几乎只在重装 App / 换手机后才真的变化，不急。
    LaunchedEffect(bleState) {
        if (bleState != BleConnectionState.CONNECTED) return@LaunchedEffect
        delay(2300)
        BleManager.sendDormCapacity(Esp32SettingsStore.dormCapacityKwh)
    }

    // 照搬 SukiSU 的 HorizontalPager 左右滑动机制：
    // 用 pagerState 管理页面，底部栏点击时平滑滚动到对应页，手指也可左右滑动切换。
    val pagerState = rememberPagerState(initialPage = 0) { destinations.size }

    // 底栏选中态由它自己管，不直接吃 pagerState.currentPage（原因见 BottomBarSelection 注释）
    val barSelection = remember(pagerState, scope) { BottomBarSelection(pagerState, scope) }
    LaunchedEffect(pagerState.currentPage) { barSelection.syncFromPager() }

    // settledPage 用于判断"当前真正停留的页"，主页液体动画只在该页可见时运行。
    val settledPage = pagerState.settledPage

    // 页面内容的就绪集合：0 是当前页，一开始就有。
    //
    // 【为什么是集合，而不是原来的"预组合深度"】
    // 深度模型判定"就绪"的条件是 page <= depth，也就是必须从 0 往右一页页铺。
    // 可用户完全可能一进 App 就点「设置」——那时只需要建**第 4 页这一页**，
    // 深度模型却逼着 1、2、3 陪跑，四页在同一帧里全建，1 秒冻结就是这么来的。
    // 换成集合后，"要建哪一页"和"已经建了哪几页"解耦，点哪页就只建哪页。
    //
    // 【为什么仍然是"内容闸门"，而不是逐步加大 beyondViewportPageCount】
    // 照抄 SukiSU 的做法：pager 的 beyondViewportPageCount 一开始就给足（= lastIndex），
    // 用它把 4 个页槽一次性定好；真正"什么时候创建页面内容"由 readyPages 单独控制。
    // 两者分开的好处是 pager 的页槽布局和滚动范围全程不变 —— 早先的写法是
    // beyondViewportPageCount 跟着 0→1→2→3 变，每变一次 pager 都要重新测量一遍所有页槽，
    // 等于白付三次 relayout，而且改这个值正好落在滑动/吸附动画里时还会打断动画。
    val readyPages = remember { mutableStateListOf(0) }

    // 【时机：入场动画结束后，逐页补】把蓝牙 / ESP32 / 媒体 / 设置这四页第一次组合出来，
    // 是几百毫秒的纯主线程工作（Compose 的组合与测量既不能切片、也不能挪到子线程）。
    // 这份开销放在哪里就冻住哪里，三种位置都实测过：
    //   ① 启动窗期间 —— 撤窗判定挂在应用的那次绘制上，启动窗要多挂几百毫秒（已否）；
    //   ② 入场动画期间 —— 所有动画一起定格，解阻塞时时间已过终点，直接跳终值
    //      （0.5× 速率下 99 度停在 88 度，已否）；
    //   ③ 入场动画刚结束 —— 其余动画都收尾了，只剩液柱波浪还在流动，于是只有它顿一下。
    // 用户拍板选 ③：代价最小、只影响一处，且切页是立刻顺滑的（页面已经在树里）。
    // 起点用 AnimationStore.introDurationMs 现算，绝不写死时刻（见 PRE_COMPOSE_MARGIN_MS）。
    val introOpen = AppIntro.open
    LaunchedEffect(introOpen) {
        if (!introOpen) return@LaunchedEffect
        // 现算：入场时长随速率变，预组合必须排在它之后
        delay(AnimationStore.introDurationMs.toLong() + PRE_COMPOSE_MARGIN_MS)
        while (readyPages.size < destinations.size) {
            // 等主线程真空下来再补下一页：几百毫秒的阻塞就不再首尾相接，
            // 段与段之间留出能响应点击的空档。
            // 最多等 2 秒 —— 极端情况下（超低端机、系统在跑别的大任务）
            // 每一帧都超标，死等会让页面永远补不上，硬补一次反而更对。
            withTimeoutOrNull(2_000) { awaitSmoothFrames() }
            // 每次补「离用户当前页最近的那一页」：用户中途跳到别处时，
            // 先把他身边补齐，而不是照 1→2→3 的顺序慢慢磨
            val anchor = pagerState.currentPage
            val next = destinations.indices
                .filter { it !in readyPages }
                .minByOrNull { abs(it - anchor) }
                ?: break
            if (next !in readyPages) readyPages.add(next)
        }
    }

    // 主题/动画调节/ESP32 设置/关于/开源 都是"设置页内部的状态切换"（不是独立导航栈），
    // 打开它们时拦截系统返回键，逐层退回：开源项目 → 关于 → 设置，而不是直接退出 app。
    BackHandler(enabled = openTheme || openAnimation || openAbout || openOpenSource || openWallpaper) {
        when {
            // 先收最上面一层；从「关于」进来的开源页退回后 openAbout 仍为 true，
            // 于是落回关于页，而不是跳过它直接到设置。
            openWallpaper -> openWallpaper = false
            openOpenSource -> openOpenSource = false
            openAbout -> openAbout = false
            openAnimation -> openAnimation = false
            openTheme -> openTheme = false
        }
    }

    // 底栏用的数据项：只取文字 + 两个状态的图标
    val bottomBarItems = remember {
        destinations.map { BottomBarItem(it.label, it.unselectedIcon, it.selectedIcon) }
    }

    // 是否停在四个主界面之一。
    //
    // 二级页面（主题 / 动画 / 关于 / 开源 / 屏幕屏保）都是**整页替换**：自带
    // LargeFlexibleTopAppBar + 返回按钮，语义上是一个独立的视图层级，不是主界面的
    // 一部分。底栏留在那里既没有意义（点它会直接把子页面丢掉），又挡住内容
    // （浮岛盖在页面最底下）。所以这一层就不组合它 —— 不是 visibility 的隐藏，
    // 是压根不进组合树，子页面期间没有任何底栏的 measure / 逐项动画在跑。
    val onRootPage = !openTheme && !openAnimation && !openAbout &&
        !openOpenSource && !openWallpaper

    // 浮岛底栏占掉的垂直空间 = 栏高 + 上下留白 + 系统导航条。
    // 底栏不再放进 Scaffold 的 bottomBar 槽 —— 那样 Scaffold 会把内容区顶到栏的上沿，
    // 栏就变成一条贴底固定的窄条；改成盖在内容之上漂着以后，这段空间得由页面自己预留。
    //
    // 二级页面必须只让开系统导航条：inset 是全局 CompositionLocal，如果子页面也拿到
    // 「栏高 + 留白」，滚动列表底部会凭空多出一条 88dp 的空白（因为那儿根本没有栏）。
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomBarInset = if (onRootPage) {
        BottomBarHeight + BottomBarVerticalPadding * 2 + navBottom
    } else {
        navBottom
    }

    CompositionLocalProvider(LocalBottomBarInset provides bottomBarInset) {
        ExpressiveScaffold(
            // 底部 inset 交给浮岛自己处理：这里只避状态栏和左右挖孔，
            // 内容区因此能一直铺到屏幕最底下，被胶囊盖住的那部分由页面底部 padding 兜住。
            contentWindowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Top + WindowInsetsSides.Horizontal
            ),
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    // 外层 Scaffold 已经吃掉了状态栏 inset，标记为「已消费」，
                    // 避免设置页内层 Scaffold/TopAppBar 再叠加一次状态栏高度（导致界面整体下移）。
                    .consumeWindowInsets(padding),
            ) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    // 二级页面期间禁掉横滑：底栏都没了，再让手指一划就跑去别的 tab，
                    // 语义上是矛盾的（而且横滑不会触发底栏的 onSelected，子页面状态
                    // 不会被重置，滑回来还是那个子页面）。这里按标准 Android 做法，
                    // 子页面只能靠返回键退出。
                    userScrollEnabled = onRootPage,
                    // 页槽数量恒定为"全部"：pager 的布局与滚动范围全程不变，不再随预组合进度重排。
                    // 真正决定"页面内容建没建"的是下面的内容闸门（readyPages）。
                    beyondViewportPageCount = destinations.lastIndex,
                    // 与 SukiSU 一致：关闭拉伸回弹效果；手势滑动后的吸附动画同样用 miuix 的 spring 规格
                    overscrollEffect = null,
                    flingBehavior = flingBehavior(
                        state = pagerState,
                        snapAnimationSpec = PagerNavigationSpringSpec,
                    ),
                ) { page ->
                    val isCurrentPage = page == settledPage
                    // 内容闸门：只有"已经预组合过这一页"或"它正是当前停留页"时才真正组装内容。
                    // 未放开的页只占一个空页槽 —— 组合代价为零，但 pager 的布局已经就位，
                    // 所以放开时不需要让 pager 重新测量整个页槽序列。
                    if (page !in readyPages && !isCurrentPage) return@HorizontalPager
                    when (page) {
                        0 -> HomeScreen(isActive = isCurrentPage)
                        1 -> DevicesScreen(isActive = isCurrentPage)
                        2 -> {
                            if (openWallpaper) {
                                WallpaperScreen(onBack = { openWallpaper = false })
                            } else {
                                Esp32Screen(onOpenWallpaper = { openWallpaper = true })
                            }
                        }
                        3 -> MediaScreen(isActive = isCurrentPage)
                        4 -> {
                            when {
                                openTheme -> ThemeSettingsScreen(onBack = { openTheme = false })
                                openAnimation -> AnimationSettingsScreen(onBack = { openAnimation = false })
                                // 开源项目既可能从设置直接进，也可能叠在「关于」之上，
                                // 所以先判断它，再判断关于，返回时才能一层层退。
                                openOpenSource -> OpenSourceScreen(onBack = { openOpenSource = false })
                                openAbout -> AboutScreen(
                                    onBack = { openAbout = false },
                                    onOpenSource = { openOpenSource = true },
                                )
                                else -> SettingsScreen(
                                    onOpenTheme = { openTheme = true },
                                    onOpenAnimation = { openAnimation = true },
                                    onOpenAbout = { openAbout = true },
                                    onOpenOpenSource = { openOpenSource = true },
                                )
                            }
                        }
                    }
                }

                // 浮岛：盖在 pager 内容之上，四周留白 + 圆角 + 阴影，和 SukiSU 的
                // BottomBarMaterial 一致（insets 让开导航条，再留 24dp 横向、12dp 纵向）。
                //
                // 只在四个主界面组合它。进二级页面时这一支直接从组合树里消失，
                // 四个键的 animateColorAsState / animateContentSize / AnimatedVisibility
                // 一并释放，子页面滚动时不会有底栏在背后跟着重组。
                if (onRootPage) {
                    SolidBottomBar(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .windowInsetsPadding(WindowInsets.navigationBars)
                            .padding(
                                horizontal = 24.dp,
                                vertical = BottomBarVerticalPadding,
                            ),
                        items = bottomBarItems,
                        selectedIndex = barSelection.selected,
                        onSelected = { index ->
                            // 手快：目标页还没建就先建**它**——只建这一页。
                            // 旧写法是 preComposeDepth = lastIndex，把剩下几页在同一帧里全建，
                            // 那正是"入场结束后点哪儿都没反应"的来源。一页的代价约 150~300ms，
                            // 落在点击那一帧上，比 1 秒的连续冻结好一个数量级。
                            if (index !in readyPages) readyPages.add(index)
                            // 起点与终点之间还有没建好的页时，不做跨页滑动，直接切过去。
                            // 否则几张空白页会从眼前掠过去；一次硬切比"闪白 + 卡"干净得多。
                            // 全部就绪之后（开场 2~3 秒后）就永远走滑动这条路了。
                            val from = barSelection.selected
                            val crossSmooth = (minOf(from, index)..maxOf(from, index))
                                .all { it in readyPages }
                            // 走 barSelection 而不是直接 springAnimateToPage：它会先把选中态
                            // 一步设到目标页，并屏蔽跳转途中 currentPage 的逐页回写。
                            barSelection.select(index, animate = crossSmooth)
                            // 切换 tab 时收起设置页里打开的二级页面
                            openTheme = false
                            openAnimation = false
                            openAbout = false
                            openOpenSource = false
                            openWallpaper = false
                        },
                    )
                }
            }
        }
    }
}
