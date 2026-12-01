package com.electry.myapplication.feature.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.util.Log
import com.electry.myapplication.ble.BleConnectionState
import com.electry.myapplication.ble.BleManager
import com.electry.myapplication.ble.MediaGatt
import com.electry.myapplication.ble.MediaServiceHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 媒体中继的业务层：把"手机上正在放什么"翻译成"发给 ESP 的字节"，
 * 把"电脑发来的命令"翻译成"对播放器的操作"。
 *
 * ── 这一层为什么必须存在（而不是让 UI 直接收发）────────────────────────────
 * 中继要活着的是**进程**，不是界面：用户按 Home、切微信、锁屏，界面早就不组合了，
 * 但电脑按一下热键仍然得有人接。所以业务挂在单例上、由前台服务牵着走，
 * UI 只读 [NowPlayingBridge.state] 和这里的几个状态位（清单 D4：服务不解析业务）。
 *
 * ── 依赖方向 ──────────────────────────────────────────────────────────────
 * 这里 import 了 `ble/`（发字节、拿通道），但**没有 import `feature/battery/` 的任何东西**。
 * 电量与媒体唯一的共用点是 BleManager 那一条 GATT 连接，两边互不知道对方存在，
 * 任何一边出问题都能单独回滚。
 */
object MediaRepository {
    private const val TAG = "MediaRelay"

    /**
     * 封面边长。**必须与固件 `media_view.h` 的 `MV_BOX` 相等** ——
     * 固件按 1:1 贴图，尺寸不一致时多出来的部分会被裁掉、不够的部分留黑。
     *
     * 144 → 70 → 120 → **140**（2026-11-19 第三轮）：白色底座整块删掉了，
     * 封面就是唱片本体，固件的圆盘直径改成了 140（画布 148 里四周各留 4 px
     * 给唱臂的轴底座）。所以这里必须跟着到 140，否则固件会打一行
     * "封面 wxh 与布局 140x140 不符" 然后按 140 裁切。
     */
    private const val COVER_MAX_PX = 140

    /** 圆盘半径。与固件 `media_view.h` 的 `MV_DISC_R` 严格相等（见 encodeCoverCircular） */
    private const val COVER_DISC_R = 70f

    /** 单张封面允许的最大字节数（超过就降质量重编）。
     *  140×140 圆形 q80 实测 4~7 KB，给到 8 KB 留一档余量 ——
     *  别给太大：这张图是**每次换歌都要过 BLE** 的，多 1 KB 就多两三片。 */
    private const val COVER_MAX_BYTES = 8 * 1024

    /* --- 文字位图布局，必须与固件 media_view.h 的右区常量对齐 --- */
    private const val TEXT_CANVAS_X = 156      // MV_TEXT_X
    private const val TEXT_CANVAS_Y = 8        // MV_TEXT_Y
    private const val TEXT_CANVAS_W = 156      // MV_TEXT_MAX_W
    /** 右区最大高度，同时是"垂直居中"的基准高度。
     *  实际发出去的高度按内容裁（单行约 35，四行约 129），见 [renderTextBitmap]。 */
    private const val TEXT_CANVAS_H = 132      // MV_TEXT_MAX_H

    /**
     * 标题字号（px）。28 在 150 px 可用宽里放 5 个汉字，
     * 4 行共 20 个字 —— 绝大多数歌名能完整显示，且单行时也有分量。
     * 再大（30+）就只能排 3 行，长歌名会被截得更狠。
     */
    private const val TEXT_TITLE_PX = 28f
    private const val TEXT_LINE_GAP = 4f
    private const val TEXT_MAX_LINES = 4

    /** 片间间隔：给 ESP 的 flash 写入留一口气，太快会丢片 */
    private const val CHUNK_GAP_MS = 8L

    /**
     * 文字位图的片间节流。**现在是 0**（2026-11-21 改），真正的节流交给
     * [sendChunk] 的"忙则短探"。
     *
     * ── 为什么拿掉了固定间隔 ────────────────────────────────────────────────
     * 固定 5ms 是一个**假设**：假设上一片能在 5ms 内交给控制器。串口实测
     * （2026-11-21）一张 8034 字节的图 34 片走了 346ms = 9.9ms/片，而另一张
     * 只有 13 片的走了 330ms = 25ms/片 —— 间隔固定是解释不了这种波动的，
     * 波动来自"链路忙"：写被拒之后原来要等 `send()` 的首退避 20ms 才重试，
     * 那 20ms 纯粹是白等（ATT 槽位只到下一个连接事件，实测 9~11ms 就放行）。
     *
     * 所以改成：能写就立刻写（多片挤进同一个连接事件，吞吐上限由空口决定，
     * 不由我们的 sleep 决定）；被拒就 2ms 一探。合起来就是自适应节流 ——
     * 链路空闲时一片接一片，链路忙时自动退到"接近一个连接间隔一片"。
     *
     * 若 `_lastEvent` 里频繁出现「歌词发送中断（第 N 片）」，说明灌太快把
     * 固件的接收缓冲打爆了，把这里调回 5（改造前的值）。 */
    private const val TEXT_CHUNK_GAP_MS = 2L

    /**
     * 两次文字位图发送的最小间隔。
     *
     * 正常歌词 2~5 秒才换一行，这个值根本碰不到；它只是给"逐字歌词"兜底的 ——
     * 那种播放器会把 title 每 100~200ms 更新一次，没有下限就是连着发 44 片的位图，
     * 状态帧和封面全被挤到后面。
     *
     * **原来是 500ms，那是导致"丢歌词"的直接原因之一**：一张位图本身就要 0.4 秒，
     * 再白等 0.5 秒，两句歌词之间（3 秒）只够发 3 句。现在压到 120ms，
     * 发完基本立刻接下一句，屏上跟得上。
     */
    private const val TEXT_MIN_GAP_MS = 120L

    // ── 时间轴调度（2026-11-19：把"等轮询发现换句"换成"算准时刻提前发"）──────────

    /**
     * 歌词调度器的检查周期。
     *
     * 60ms ≈ 16Hz。它决定的是**提前量本身的误差**：调度器每次醒来重算
     * "现在该发哪一句"，所以实际发出时刻和理想时刻的偏差最多一个周期。
     * 再密（比如 20ms）只是让 CPU 多醒几次，BLE 那边的抖动本来就比这大；
     * 再疏（比如 200ms）就会退回到"半拍"的观感。
     *
     * 代价只有一次 `playbackState` 读取 + 一次二分，可以忽略。
     */
    private const val LYRIC_TICK_MS = 60L

    /**
     * 发一张文字位图的**固定开销**（START + END 两个包，加一点协议栈排队）。
     * 用来把"什么时候该开始发"反推出来 —— 见 [leadMsFor]。
     */
    private const val TEXT_SEND_BASE_MS = 14L

    /**
     * 每一片 DATA 的**实测**耗时（2026-11-20 用 ESP32 串口的「传输 XXms」校准）。
     *
     * 口径（4bpp / MTU 247 / 236 字节一片）：
     *   - 156×103 → 35 片，实测 301~480ms，典型 **346ms** → 9.9ms/片
     *   - 156×71  → 24 片，实测 241~498ms，典型 **272ms** → 11.3ms/片
     *
     * 11.2ms 恰好是 Android `CONNECTION_PRIORITY_HIGH` 的 11.25ms 连接间隔 ——
     * 也就是说**每个连接事件发不出几片**。这是 Android 侧的物理下限，固件接得
     * 再快也压不下去。
     *
     * ── 2026-11-21 改成 14 ────────────────────────────────────────────────────
     * 串口日志里同一张图出现过 9.9ms/片和 25ms/片两种数字，差的一头是链路被
     * 别的东西占住（WiFi 共存、另一条链路、推屏）。按 11 估，那些句子就必然
     * 晚 100~300ms，而这正是"快歌尤其不同步"的来源。
     * 这里按**偏坏的实测值**规划：多估只会让图早到一点（早到的部分由固件的
     * hold 吃掉），少估就是整句迟到 —— 两者代价不对称。
     */
    private const val TEXT_SEND_CHUNK_MS = 14L

    /**
     * 未命中缓存时，渲染一张位图的估计耗时。
     *
     * 156×132 的 ARGB 画布 + 逐像素量化，实测 15~30ms。调度器在"还剩这么久"
     * 的时候就把任务排进队列，渲染发生在 worker 里，正好和等待重叠。
     */
    private const val TEXT_RENDER_MS = 25L

    /** 预渲染缓存条数。只留最近两三句就够：调度器只提前准备**下一句**。 */
    private const val TEXT_CACHE_MAX = 6

    /**
     * 提前多久把下一句送到固件"预存"，让固件自己掐点上屏。
     *
     * ── 为什么还要这一步（2026-11-19 第二版）──────────────────────────────────
     * 只做"掐点开始发"时，换句那一刻仍要走完整个传输（4bpp 满块 44 片 280ms）。
     * BLE 的连接间隔、ATT 排队、重试退避都会让实际耗时比估算长 ——
     * 一次 BUSY 就多吃几十到几百毫秒，屏上立刻迟到。
     *
     * 现在改成提前发：手机算出"这一句该在 T 时刻上屏"，就在 T−280ms 时把整张
     * 图推给固件，并在 START 帧里写明"收到后等 X 毫秒再贴"。固件收齐、校验完
     * 之后自己计时 —— **传输提前完成，换句时刻只由固件本地时钟决定**。
     *
     * 280ms 这个值的取舍：
     *   · 够吸收一次 `send()` 重试（20/40/80/160/240 的累计约 300ms，取 280
     *     刚刚好能吃掉前三次）+ 一次连接间隔抖动；
     *   · 又不能太大 —— 用户在这 280ms 内按暂停，固件已经排好的那张仍会贴上，
     *     屏上就会跳到"还没唱到的词"。280ms 内的错贴人眼基本察觉不到。
     *
     * **暂停风险的另一半由 App 兜住**：暂停时 `lyricTick` 不再提前调度，
     * 恢复时位置插值重新对齐，最多错贴当前这一次。
     */
    private const val TEXT_HOLD_MS = 280L

    /**
     * `holdMs` 的协议上限，等于固件的 `MEDIA_TEXT_HOLD_MAX_MS`。
     *
     * 超了会被固件钳掉（`text_on_start` 里），所以 App 这边先钳，免得
     * "我算的是 2400、固件只等 2000"、白白晚 400ms 还查不出原因。
     * 2000 这个值本身也是"最长能提前多久"：再长，用户中途暂停/切歌，
     * 屏上那张已经排好的图就会贴在一首不对的歌上。
     */
    private const val TEXT_HOLD_LIMIT_MS = 2000L

    /**
     * 固件支持 [MediaProtocol.CAP_TEXT_DEADLINE] 时用的提前量（毫秒）。
     *
     * 这条路径完全不估算"发一张要多久"：提前这么久把整张图推过去，START 帧里
     * 带上 `hold = 剩余时间`，固件从 **START 到达那一刻**起算，到点才贴。
     * 于是传输 330ms 还是 480ms 都不影响换句时刻 —— 只要传得比这个提前量快。
     *
     * 为什么是 1200 而不是更小或更大：
     *   · 实测最坏一次传输 480ms（4bpp 四行 35 片，双链路在线），1200 留了 2.5 倍余量；
     *   · 又不能超过相邻两句的间隔 —— 图提前落地会占住固件的 ready 缓冲，
     *     把**上一句**顶掉（它可能还没到贴的时刻）。LRC 常见间隔 2~4 秒，
     *     取 1200 对 1.5 秒以上的句子都安全；更密的句子由 `aimFor` 自动收窄。
     *   · 固件侧上限 `MEDIA_TEXT_HOLD_MAX_MS = 2000`，1200 在其内。
     */
    private const val TEXT_LEAD_AHEAD_MS = 1200L

    /**
     * 提前量下限里的**安全余量**（毫秒），加在"传这一张要多久"之上。
     *
     * 这里原来是拍死的 `TEXT_LEAD_AHEAD_MIN_MS = 500`：room 小于 500 就干脆不提前。
     * 2026-11-21 改掉的理由是它**按最长的那种图一刀切** ——
     * 4 行满块 43 片要 480ms，确实不能比 500 更小；但**单行只要 14 片、约 170ms**，
     * 双行约 310ms。用 500 当门槛，等于把"间隔 600~700ms 的短句"全部赶回老路径，
     * 而那正是快歌里最常见的密度 —— 那些句子于是只能靠 `leadMsFor` 掐点发，
     * 传输抖多少就晚多少，这正是"越快的歌同步率越差"的来源。
     *
     * 改成按这一句自己的片数算下限（`leadMsFor` + 本余量）。
     * 余量取 80 是因为 `lyricLoop` 是 60ms 一拍：命中阈值的那一刻可能已经晚了
     * 最多 60ms，剩下的 20ms 留给排队与 START 的链路延迟。
     */
    private const val TEXT_LEAD_AHEAD_MARGIN_MS = 80L

    /**
     * 提前量和"上一句间隔"之间必须留的缝（毫秒）。
     *
     * 图提前落地会占住固件那块 ready 缓冲；上一句要是还没到贴的时刻，
     * 就被这一张顶掉了 —— 屏上直接少一句。所以提前量最多只能到
     * `间隔 − 这个值`。
     */
    private const val TEXT_LEAD_AHEAD_GAP_MS = 200L

    /** 封面缓存条数（按封面源指纹做 key，不含标题） */
    private const val COVER_CACHE_MAX = 20

    /**
     * 高连接优先级的空闲回落时间。
     *
     * 发图文前请求 HIGH（间隔压到 11.25~15ms），这么久没有新的图文就回 BALANCED。
     * 定 4 秒而不是"发完立刻回落"：逐句歌词的间隔常在 2~5 秒，来回切会让连接参数
     * 反复更新（Android 对此有限流），也容易在切换窗口里丢包。
     */
    private const val PRIORITY_IDLE_MS = 4_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loopJob: Job? = null

    /** 封面发送任务。只在**换曲/换图**时重建 —— 绝对不跟着歌词行变化重建，
     *  详见 [maybeSendArt] 的说明。 */
    private var coverJob: Job? = null

    /**
     * REPORT 通道的串行锁。封面和文字共用一条 WRITE_NR 通道（无响应、无重传），
     * 两边同时灌，ATT 发送队列一满就静默丢包，固件那边 seq 立刻断、整张图作废。
     * 拆成两个 job 之后，靠这把锁保证它们仍然排队发送。
     */
    private val sendMutex = Mutex()

    private val _running = MutableStateFlow(false)

    /** 中继是否在跑（前台服务在，就为 true） */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _lastEvent = MutableStateFlow("")
    /** 最近一条链路事件，直接显示在媒体页底部，方便判断"到底哪一段断了" */
    val lastEvent: StateFlow<String> = _lastEvent.asStateFlow()

    private val _lastCommand = MutableStateFlow("")
    /** 最近一条收到并执行的命令（来自电脑） */
    val lastCommand: StateFlow<String> = _lastCommand.asStateFlow()

    private val _reportCount = MutableStateFlow(0)
    /** 已上报帧数，用来区分"通路是通的但没变化"和"根本没在发" */
    val reportCount: StateFlow<Int> = _reportCount.asStateFlow()

    /**
     * 封面 LRU：同一张位图反复上报（电脑点单重发、重连后补发）时不重复压缩。
     *
     * **键必须带位图代次**（[NowPlayingState.artSerial]），不能只用源指纹：
     * 切歌瞬间取到的那张可能是上一首的图，一秒后复核换成真正的新图 ——
     * 指纹没变、只有位图变了。若还用纯指纹当键，这里会直接命中那张旧 JPEG，
     * 复核"修好"的 App 界面和屏上的图又分家了。
     */
    private val coverCache = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean =
            size > COVER_CACHE_MAX
    }

    private var seqCounter = 0
    private var lastReportAt = 0L

    /** 上一次上报时的"内容指纹"，用来判断"变了没有" */
    private var lastSignature = ""

    /**
     * 固件上报的能力位图，见 [MediaProtocol.CAP_TEXT_HOLD]。
     *
     * `0` = **这条链路上还没收到过能力帧**（旧固件、或 EVENT 通道还没订阅上）。
     * 此时一律不用新特性 —— 宁可退回"掐点发、立刻贴"，也不能让新 App 配旧固件
     * 时把歌词提前 280ms 贴出去（旧固件不认识 `holdMs` 字段，会立刻上屏）。
     *
     * ── 为什么不再是本地字段（2026-11-23）─────────────────────────────────────
     * 曾经是 `private var firmwareCaps = 0`，还在"链路连上"的 collect 里清零。
     * 那个 collect 属于 StateFlow，`startRelay()` 一跑就**重放当前 CONNECTED**，
     * 于是"连上→收到 caps→开中继→清零"必现；固件只在订阅时发一次帧，
     * 清零之后就再也拿不回来 —— 所有句子 `hold=0`，预存完全没生效。
     * 现在位图归 [MediaServiceHandler]（按链路存、`unbind()` 时清），
     * 这里只读。**别再往这个类里加会清零它的路径。**
     */
    private val firmwareCaps: Int get() = MediaServiceHandler.firmwareCaps.value

    /** 上一次已经用界面提示过的能力位图，避免每次订阅都刷一行事件 */
    private var announcedCaps = -1

    /**
     * 诊断用：最近一次排程算出的 `ahead` / `aim`（毫秒）。`-1` = 这次走的是
     * "没有时间轴"的兜底路径（[maybeSendText]）。
     *
     * 只喂 [MediaProtocol.encodeTextStart] 的尾巴，由固件打在
     * `文字 START hold=0` 那一行 —— 有它才能一眼分清"预存没开"的三种原因。
     */
    @Volatile private var dbgAheadMs = -1
    @Volatile private var dbgAimMs = -1

    /**
     * 诊断用：**[NowPlayingBridge.lyricDiag] 的快照**，随每次排程一起更新。
     *
     * 为什么不用"发帧时现取"：那是一次 Binder 调用（要读 `c.metadata`），
     * 不该出现在发图的关键路径上；而这份位图本来就是"排程那一刻的现场"，
     * 晚几毫秒取没有额外信息，反而可能取到下一句的状态。
     */
    @Volatile private var dbgDiag = 0

    /** 固件是否支持"预存位图"（收到 END 后延迟贴） */
    private val canHoldText: Boolean
        get() = firmwareCaps and MediaProtocol.CAP_TEXT_HOLD != 0

    /**
     * 固件是否按 **START** 起算 `holdMs`（见 [MediaProtocol.CAP_TEXT_DEADLINE]）。
     *
     * 有这一位就可以"提前一大截推图、固件自己掐点贴"，贴图时刻与传输耗时无关；
     * 没有就退回 [leadMsFor] 那套精确估算（多传多久就晚多久）。
     */
    private val canAimDeadline: Boolean
        get() = firmwareCaps and MediaProtocol.CAP_TEXT_DEADLINE != 0

    /**
     * 上一次发过的封面指纹，直接取 [NowPlayingState.artKey]。
     *
     * **不含标题** —— 标题在有些播放器里是逐句歌词，带进来会导致每句歌词都把
     * 封面重发一遍（2026-11-18 踩过）。也不再看位图对象的身份哈希：切歌时
     * 那玩意儿会先让"上一首的图"通过校验，Bitmap 被回收后新对象还可能复用
     * 同一个哈希，直接把旧 JPEG 从缓存里取出来发出去。
     */
    private var lastCoverKey = ""

    /**
     * **已经排进队列（或已上屏）**的那一句标题。变了就重贴右区那张位图。
     *
     * 注意它只负责"别重复投递"，**不代表屏上真的有这句**——
     * 真正确认上屏的是 [lastTextSentKey]。
     */
    private var lastTextKey = ""

    /**
     * 最近一次**确认上屏**的那一句。
     *
     * ── 为什么要和 [lastTextKey] 分开（2026-11-19 修的丢句）──────────────
     * 旧写法是"先记账、后发送"：`lastTextKey = title` 之后才投队列。只要那一次
     * 投递没走到屏上（`ready` 短暂为假、链路一直 BUSY、渲染返回 null），这一句
     * 就被永久标记成"已处理"：
     *   · 播放器那一句不会再说第二遍；
     *   · 每秒那次上报只推进 `lastSignature`，不会重发文字；
     *   · 于是屏上一直停在上一句，直到下一句歌词 —— 逐句歌词的歌就是
     *     "整首都不出词"，而歌名型的歌因为压根只变一次，反而看不出问题。
     * 现在只有 `sendTextFrames()` 返回 true 才推进这个值；没推进 = 欠账，
     * 每秒那次 `maybeSendText()` 会自己把最新那句补上。
     */
    private var lastTextSentKey = ""

    /**
     * 是否已经就"整篇歌词已接入"提示过一次。
     *
     * 只做**用户可见的正向反馈**：以前屏上只有歌名时根本分不清是"播放器没给歌词"
     * 还是"App 没接住"。接入整篇歌词后打一行事件，一眼就能确认这次是真的走通了。
     */
    private var lyricAnnounced = false

    /**
     * 上次给出"去播放器里打开歌词开关"提示的时刻。
     *
     * 用**时间**而不是"只提示一次"：事件行只有一行，提示很容易被紧跟着的
     * "已上屏"日志顶掉。一分钟再说一次，既不烦人，也保证用户总能看见。
     */
    private var lyricHintAt = 0L

    /** 已经提示过"正在联网取词"的那一首（`包名|歌名`）。切歌即换，每首只提示一次 */
    private var lyricLoadingFor = ""

    /**
     * 待发的歌词行。**CONFLATED**：只保留最新一行，新值直接覆盖还没被取走的旧值。
     *
     * ── 为什么用 Channel 而不是"Job + pendingText"（2026-11-18 修的 bug）──────
     * 旧写法有两个丢句的地方，而且都会**永久**丢：
     *
     * ① **退出竞态**：消费者取完 `pendingText` 拿到 null，正要退出 while 循环，
     *    此刻主线程来了新歌词 —— `textJob?.isActive` 还是 true（协程还没走完
     *    finally），于是把新行塞进 `pendingText` 就 return。消费者随后退出，
     *    这一行再没人取。而 `lastTextKey` 已被更新成这一行，同名歌词以后也不会
     *    再触发 —— 整句凭空消失，直到下一句变化。
     *
     * ② **固定等待吃掉中间句**：`TEXT_MIN_GAP_MS` 是 500ms，等待期间来的每一句
     *    都被 `pendingText = title` 覆盖。播一首 4 分钟的歌，正常丢十几句。
     *
     * Channel 没有"退出"这个动作 —— 消费者是常驻的 `for (t in textQueue)`，
     * 只要进过队列就一定会被取走；`CONFLATED` 保证不会堆一屏过时的歌词。
     */
    /**
     * 队列里的一项：要上屏的那一句、**最早可以开始发**的时刻，以及**发完后
     * 让固件等多久再贴**（预存）。
     *
     * ── 为什么要带时间（2026-11-19 的同步率改造）──────────────────────────────
     * 以前队列里只有一个 `String`，"什么时候发"完全由 worker 说了算 ——
     * 而 worker 只有在**轮询发现歌词变了之后**才可能拿到新值，于是屏上永远比
     * 声音晚半拍（publish 一秒一次，平均滞后 500ms，最坏 1 秒）。
     *
     * 现在 App 手里有整篇 LRC，**知道下一句在哪一毫秒开始**。调度器（[lyricLoop]）
     * 可以提前就把这一句排进队列，并写明"到点才发"：worker 拿到后会先等到那个
     * 时刻再推 —— 结果就是位图**正好**在换句的瞬间贴上，而不是晚半秒。
     *
     * `notBeforeMs = 0` 表示"立刻发"（没有时间轴的场景，比如播放器只给单句文本）。
     *
     * ── `holdMs` 是第二层（2026-11-19 晚）────────────────────────────────────
     * 光"掐点开始发"还不够：整张图 3~44 片要 30~280ms，只要 BLE 抖一下就迟到。
     * 带 `holdMs` 时，App 会**提前**发（`notBeforeMs` 更早），让固件把图收进
     * 缓冲、自己等 `holdMs` 再贴 —— 传输耗时彻底离开换句时刻的关键路径。
     * 详见 [TEXT_HOLD_MS]。
     *
     * ── `showAtMs` 是第三层（2026-11-21 看串口日志后加的）──────────────────────
     * `holdMs` 是**排程那一刻**算出来的"再等多久贴"，可它要经过 `notBeforeMs`
     * 等待、`TEXT_MIN_GAP_MS` 间隔、[sendMutex] 排队（换歌时前面还压着一张封面，
     * 实测 350~500ms）才真正写进 START 帧。排队期间过去的每一毫秒，都会原封不动
     * 变成"屏上晚这么久"—— 日志里 `hold=1` 却 `传输 346ms` 就是这么来的。
     *
     * `showAtMs` 是**绝对上屏时刻**（epoch millis）。真正写 START 之前才用
     * `showAtMs - now` 现算 `hold`，于是排队耗掉多少，`hold` 就自动缩掉多少 ——
     * 图一落地固件就贴，迟到量从此只剩"传输比剩余时间还长"那一段。
     */
    private data class TextTask(
        val text: String,
        val notBeforeMs: Long,
        val holdMs: Int = 0,
        val showAtMs: Long = 0L,
    )

    /**
     * 待发的歌词行。**CONFLATED**：只保留最新一行，新值直接覆盖还没被取走的旧值。
     *
     * ── 为什么用 Channel 而不是"Job + pendingText"（2026-11-18 修的 bug）──────
     * 旧写法有两个丢句的地方，而且都会**永久**丢：
     *
     * ① **退出竞态**：消费者取完 `pendingText` 拿到 null，正要退出 while 循环，
     *    此刻主线程来了新歌词 —— `textJob?.isActive` 还是 true（协程还没走完
     *    finally），于是把新行塞进 `pendingText` 就 return。消费者随后退出，
     *    这一行再没人取。而 `lastTextKey` 已被更新成这一行，同名歌词以后也不会
     *    再触发 —— 整句凭空消失，直到下一句变化。
     *
     * ② **固定等待吃掉中间句**：`TEXT_MIN_GAP_MS` 是 500ms，等待期间来的每一句
     *    都被 `pendingText = title` 覆盖。播一首 4 分钟的歌，正常丢十几句。
     *
     * Channel 没有"退出"这个动作 —— 消费者是常驻的 `for (t in textQueue)`，
     * 只要进过队列就一定会被取走；`CONFLATED` 保证不会堆一屏过时的歌词。
     * 顺带：它还天然解决"预约"的问题 —— 调度器排了一句"3 秒后发"，用户中途
     * 切歌，新的一句会直接覆盖这个槽位，预约自动作废，不需要额外取消逻辑。
     */
    private val textQueue = Channel<TextTask>(Channel.CONFLATED)

    /**
     * 预渲染好的文字位图，key = `"位深|文本"`。
     *
     * 为什么要缓存：一句歌词上屏要经过"渲染 15~30ms + 发送 15~190ms"，
     * 而人耳对"词比声音晚"极其敏感。提前把**下一句**渲染好，换句那一刻就只剩
     * 发送这一段，能把整体延迟压到几十毫秒。
     *
     * 只留 [TEXT_CACHE_MAX] 条：调度器一次只提前准备一句，多了纯属占内存
     * （一张 4bpp 的 156×130 是 10KB，这个缓存最多也就几十 KB）。
     * 用访问序 LRU：反复唱到的副歌会一直留在里面。
     *
     * 访问用 [synchronized] 而不是换成 ConcurrentHashMap：LinkedHashMap 按访问序
     * 淘汰的行为必须整体原子，读写频率也就几十毫秒一次，不值得上更重的东西。
     */
    private val textCache = object : LinkedHashMap<String, TextBitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TextBitmap>?) =
            size > TEXT_CACHE_MAX
    }

    /** 正在为哪一句做预渲染（避免同一句重复起协程） */
    private var prefetchingFor = ""

    /** 调度器上一次调度时的曲目键，用来判断"换歌了没有" */
    private var syncTrackKey = ""

    /** 调度器上一次按时间轴投递的那一句，避免同一句被反复排队 */
    private var syncSentKey = ""

    /** 已经提示过"有词无轴"的曲目键（每首歌只提示一次） */
    private var noTimelineFor = ""

    /**
     * 上一次调度时用的歌词字体。
     *
     * 用户换字体后，屏上那句还是旧字体画的，而 `syncSentKey` 没变 → 永远不会重发。
     * [lyricTick] 每次比对这一项，变了就作废记账，让当前句立刻用新字体重画一遍。
     */
    private var fontSeen = MediaSettingsStore.lyricFont

    private var lastTextSentAt = 0L

    /** 上一次发送失败、已经重投过的那一句。同一句绝不允许重投第二次（防链路死了空转） */
    private var textRetryTitle = ""

    /**
     * 图文（封面/歌词分片）正在占着 REPORT 通道。
     *
     * 状态帧也是走 REPORT 的一条写，一帧 200 字节插进 40 多片的序列里，很容易
     * 正好撞上"上一片还在途"的窗口拿 BUSY，然后被 `send()` 的重试白等几百毫秒。
     * 而状态帧晚一两秒完全无所谓（电脑端显示的位置会晚一点），所以它让路。
     * 注意：**只让状态帧本身让路**，[maybeSendArt] 照样执行 —— 否则歌词投递
     * 被自己挡住，就彻底不动了。
     */
    private var bulkBusy = false

    /** 当前是否已经请求过高连接优先级（防重复请求，避免参数更新风暴） */
    private var highPriority = false
    private var priorityJob: Job? = null

    /**
     * 本次发送里 `writeCharacteristic` 被拒的次数。只用来出诊断信息：
     * 事件行里那句「重试 N 次」能一眼分清"传输本身慢"和"链路一直在拒绝"。
     */
    private var sendRetries = 0

    /**
     * 常驻的文字发送循环。**永不退出**，所以不存在上面说的退出竞态。
     *
     * 放在 `init` 里而不是 `startRelay()`：中继停掉时队列里的残留由
     * [stopRelay] 清空，循环本身留着（一个挂在 Channel 上的协程几乎不占资源），
     * 省掉"重复启动/漏启动"的判断。
     *
     * 渲染放到 `Dispatchers.Default`：156×132 的位图 + 逐像素量化约 15~30ms，
     * 在主线程做会卡界面（`scope` 是 `Main.immediate`）。
     */
    init {
        scope.launch {
            for (head in textQueue) {
                if (!_running.value) continue

                val gap = TEXT_MIN_GAP_MS - (System.currentTimeMillis() - lastTextSentAt)
                if (gap > 0) delay(gap)

                /* 等待期间（最长 120ms）如果又推进了一句，就只发最新的那张 ——
                 * 逐字歌词场景下屏上才不会永远落后半句。CONFLATED 的槽位只有 1 个，
                 * 取一次就是最新值，不会把中间的行堆出来发。 */
                var task = textQueue.tryReceive().getOrNull() ?: head

                /* ── 等"到点"再发（2026-11-19 的同步率改造）───────────────────
                 * 调度器会把**下一句**提前排进来，并写明它的开始时刻。这里负责
                 * 老老实实等到那一刻 —— 于是位图正好在换句时贴上，而不是像以前
                 * 那样要等下一秒的轮询才发现"哦已经换句了"。
                 *
                 * 每 40ms 探一次队列：等待期间来的新任务（切歌、拖动进度、
                 * 下一句又到了）直接把这一项换掉，旧预约自动作废。
                 * 用"分段轮询"而不是"一次 delay 到点"，是因为 CONFLATED 队列
                 * 只在被取走时才更新，睡死过去就看不到插队了。 */
                while (true) {
                    val wait = task.notBeforeMs - System.currentTimeMillis()
                    if (wait <= 0L || !_running.value) break
                    delay(minOf(wait, 40L))
                    textQueue.tryReceive().getOrNull()?.let { task = it }
                }
                if (!_running.value) continue

                val title = task.text

                /* 先看预渲染缓存（调度器已经把"下一句"提前渲染好了）。
                 * 命中就省掉 15~30ms —— 这段正是"词比声音慢半拍"里唯一
                 * 还能由 App 单方面削掉的部分。 */
                /* 字体跟着每一句现取：用户切完字体，下一句立刻就是新字形，
                 * 不用等下一首歌（缓存键里也带字体，见 [cacheKey]）。 */
                val font = MediaSettingsStore.lyricFont
                val cached = runCatching {
                    withContext(Dispatchers.Default) { cachedText(title, font) }
                }.getOrNull()
                val bmp = cached ?: runCatching {
                    withContext(Dispatchers.Default) { renderTextBitmap(title, font) }
                }.getOrNull()?.also { putCachedText(title, font, it) }
                if (bmp == null) {
                    /* 渲染失败（标题只有空白、或位图分配失败）：**不能就这么把这一句
                     * 记成"已发"**，否则播放器再也不说第二遍。退回记账，等下一句或
                     * 下一秒收敛。整个循环也不能因为一句渲染炸掉就停摆。 */
                    if (lastTextKey == title) lastTextKey = ""
                    syncSentKey = ""
                    _lastEvent.value = "歌词为空，跳过这一句"
                    continue
                }
                val ok = sendMutex.withLock {
                    bulkBusy = true
                    try {
                        sendTextFrames(
                            bmp,
                            fromCache = cached != null,
                            holdMs = task.holdMs,
                            showAtMs = task.showAtMs,
                        )
                    } catch (t: Throwable) {
                        /* 单句发送异常不能把常驻循环带走 —— 那会让**整个中继从此没有歌词**，
                         * 而且表面上看不出任何症状（封面、状态帧都还正常）。 */
                        _lastEvent.value = "歌词发送异常：${t.message ?: t.javaClass.simpleName}"
                        false
                    } finally {
                        bulkBusy = false
                    }
                }
                lastTextSentAt = System.currentTimeMillis()

                /* 一个字都没上屏（START 就没送进去 / 中途断片导致整张作废）：
                 * ① 把"已排队"退回去 —— 只有它仍然等于这一句时才退，别把后面
                 *    已经排上的新句一起废掉；
                 * ② 塞回队列立刻再试一次（同一句只重投一次，[textRetryTitle] 记账，
                 *    否则链路真死了会 300ms 一轮空转）；
                 * ③ 真丢了也不要紧：每秒那次 [maybeSendText] / 调度器会把最新那句补上。 */
                if (ok) {
                    lastTextSentKey = title
                    textRetryTitle = ""
                    /* 收敛：发送这几十~两百毫秒里如果又推进了一句、而它因为
                     * "通道当时不可用"没被排进来，这里立刻补上，不用等下一秒。
                     *
                     * **只在没有时间轴时做**：有整篇歌词时，决定"该发哪一句"
                     * 的是调度器（它按毫秒算），这里再插一手只会把预约好的
                     * 下一句覆盖成"按上一秒的位置算出来的当前句"。 */
                    val latest = NowPlayingBridge.state.value.line
                    if (latest.isNotEmpty() && latest != title && latest != lastTextKey &&
                        NowPlayingBridge.currentLyricLines().isEmpty()
                    ) {
                        lastTextKey = latest
                        textQueue.trySend(TextTask(latest, 0L))
                    }
                } else {
                    if (lastTextKey == title) lastTextKey = ""
                    /* 让调度器下一轮重新判断一次 —— 它靠 [syncSentKey] 去重，
                     * 不清的话这一句就被当成"已排过"，再也不会重排。 */
                    syncSentKey = ""
                    if (_running.value &&
                        BleManager.connectionState.value == BleConnectionState.CONNECTED &&
                        textRetryTitle != title
                    ) {
                        textRetryTitle = title
                        textQueue.trySend(TextTask(title, 0L))
                    }
                }
            }
        }
    }

    init {
        // 命令通道是常驻的：中继没开时也收着，不会漏掉电脑发来的第一包。
        scope.launch {
            MediaServiceHandler.events.collect { bytes -> handleEvent(bytes) }
        }
    }

    fun init(context: Context) {
        MediaSettingsStore.init(context)
        /* 歌词字体（楷体/宋体在 assets 里）。必须在第一次渲染之前就绪，
         * 否则 createFromAsset 拿不到 Context，会静默回退到黑体。 */
        LyricTypeface.init(context)
        /* 封面/歌词的**磁盘**缓存。必须在跑任何一次上报之前就绪 ——
         * 它承担的是"暂停之后才开中继、播放器已经什么都不给"那个场景，
         * 冷启动时 [NowPlayingBridge.resolveArt] 会直接来这里捞图。 */
        MediaCache.init(context)
        NowPlayingBridge.init(context)
    }

    // ============================ 中继生命周期 ============================

    /**
     * 开中继：跟进会话 + 开始上报。
     *
     * 由 [MediaRelayService] 调用（用户点「开启中继」→ 服务起来 → 到这里）。
     * 幂等：服务被重复拉起时不会起两套上报循环。
     */
    fun startRelay() {
        if (_running.value) return
        _running.value = true
        // 中继是"第二个想要媒体数据的开关"：页面关掉之后它还在，所以不能走页面的生命周期
        NowPlayingBridge.setRelayActive(true)
        _lastEvent.value = "中继已开启"
        lastSignature = ""
        lastReportAt = 0L

        loopJob = scope.launch {
            // ① 状态一变就报（标题/歌手/播放态/时长），进度变化不触发 ——
            //    否则每一次位置更新都会发一帧，3 秒一次已经足够覆盖进度。
            launch {
                NowPlayingBridge.state.collect { s ->
                    /* 单帧异常**绝不能把这条流带走**：collect 里抛异常会让整个
                     * 协程结束，从此状态帧和歌词一起断（封面因为另有 job 还活着，
                     * 表面看着"封面正常、歌词没了"）。逐帧兜住，坏一帧只丢一帧。 */
                    runCatching {
                        /* 歌词**独立于状态帧**投递：这一步放在 report 之前，
                         * 既不受封面发送影响，也不受"状态帧因为链路忙被跳过"影响。
                         * 旧写法把文字塞在 maybeSendArt() 里、而 maybeSendArt 只在
                         * report() 走到最后才被调用 —— 一次上报被吞，那句歌词就跟着
                         * 一起消失了（见 [lastTextSentKey] 的说明）。 */
                        maybeSendText(s)
                        val sig = signatureOf(s)
                        /* 指纹只在**真的发出去**之后才记账。以前是先记后发：
                         * report() 开头 `if (!ready) return` 一挡（链路拥塞/抖动时会发生），
                         * 这次变化就被永久标记成"已处理"了，歌词直接少一句。
                         * 现在失败就不记，靠 ② 每秒那次 due 判断自然重试。 */
                        if (sig != lastSignature && report(frameSeq(), s)) {
                            lastSignature = sig
                        }
                    }.onFailure {
                        Log.w(TAG, "状态处理异常: ${it.message}")
                        _lastEvent.value = "状态处理异常：${it.message ?: it.javaClass.simpleName}"
                    }
                }
            }
            // ② 定时上报：清单 C7，防电脑端 UI 陈旧（用户可能直接用电脑上的按键）
            launch {
                while (isActive) {
                    delay(1_000L)
                    // 每秒推进一次位置，上报里的 pos 才是"现在"而不是"上次变化时"
                    NowPlayingBridge.publish()
                    /* **歌词兜底**：这一句是"屏上应该显示的那一句还没上屏"的
                     * 最后一道保险。不管中间是链路忙、通道短暂不可用还是渲染失败，
                     * 只要状态里那句和已上屏的不一致，这里就会重新排一次。
                     * 幂等（[lastTextKey] 拦着），正常情况下这一行什么也不做。 */
                    maybeSendText(NowPlayingBridge.state.value)
                    val due = System.currentTimeMillis() - lastReportAt >=
                        MediaSettingsStore.reportIntervalMs
                    if (due) report(frameSeq())
                }
            }
            /* ②b 音量变化 → 立刻补一帧。
             *
             * 2026-11-21 新增：电脑端现在从状态帧里读**绝对音量**（vol/vmax），
             * 不再只靠 adb。但 state 流里没有音量（那是 AudioManager 的实时值），
             * 音量变化不会触发 ①，只剩 ② 那 3 秒一次的周期上报 ——
             * 表现就是"电脑上滚轮滚了三格，托盘里的百分比半秒后才跳"。
             *
             * 250ms 探一次是廉价且够用的：`getStreamVolume` 只是一次轻量读取，
             * 真变化了才发帧（200 字节，一次），不动其他任何逻辑。
             * 手机自己按音量键、播放器内部调音量也走同一条路，电脑端会同步跟上。 */
            launch {
                var lastVol = NowPlayingBridge.volume
                var lastMax = NowPlayingBridge.maxVolume
                while (isActive) {
                    delay(250L)
                    val v = NowPlayingBridge.volume
                    val m = NowPlayingBridge.maxVolume
                    if (v != lastVol || m != lastMax) {
                        lastVol = v
                        lastMax = m
                        report(frameSeq())
                    }
                }
            }
            // ③ 链路重新连上：把上一轮的"已上报"记忆清掉。
            //    设备可能中途重启过，屏上那张封面早就没了；不清的话同一首歌会因为
            //    "缓存里还有这张图"而永远不再重发。签名清空则保证状态帧立刻补一帧。
            launch {
                BleManager.connectionState.collect { s ->
                    if (s == BleConnectionState.CONNECTED) {
                        coverCache.clear()
                        lastSignature = ""
                        lastReportAt = 0L
                        /* 指纹也要清：设备可能重启过，屏上那张封面早就没了。
                         * 只清 coverCache 不清指纹的话，同一首歌的指纹没变，
                         * maybeSendArt() 会直接 return，封面永远不再重发。
                         * 文字同理：屏上那张位图随设备重启一起没了，必须重贴。 */
                        lastCoverKey = ""
                        lastTextKey = ""
                        lastTextSentKey = ""
                        /* 调度器的记账也要清：设备刚重启过，屏上是黑的，
                         * 不清的话它会认为"这一句早就发过了"，要等到下一句才补。 */
                        syncTrackKey = ""
                        syncSentKey = ""
                        /* 能力位图**不在这里清**：它按链路存在
                         * [MediaServiceHandler] 里（`unbind()` 时清），
                         * 每次 `startRelay()` 都清零的话，这里会先把刚收到的那一帧
                         * 抹掉、之后再也没有补发 —— 见 [firmwareCaps] 的说明。 */
                        synchronized(textCache) { textCache.clear() }
                        prefetchingFor = ""
                        _lastEvent.value = "设备已连接，重新推送状态"
                    }
                }
            }
            /* ④ 时间轴调度：按 LRC 的毫秒数**准点**推歌词，并提前预渲染下一句。
             *    详见 [lyricLoop]。它和 ② 的每秒兜底并不冲突 —— 有时间轴时
             *    [maybeSendText] 只出提示、不投递。 */
            launch { lyricLoop() }
        }
    }

    fun stopRelay() {
        if (!_running.value) return
        /* **先跟设备说再见，再拆链路**（2026-11-19 用户要求）。
         *
         * 不发这一帧的话，设备只能靠保活超时发现"手机不在了"：12 秒无上行帧
         * + 4 秒确认 = 16 秒后才退出媒体页。用户点了停止却盯着屏上那张旧封面
         * 十几秒，会以为按钮没生效。
         *
         * 必须是**同步的一次写**：`stopRelay()` 之后 `MediaRelayService.onDestroy`
         * 会 `scope.cancel()` 并解绑 GATT，用协程发就来不及了。
         * 失败不做任何补救 —— 发丢了大不了走超时兜底，行为与改造前一样。 */
        runCatching { BleManager.sendMediaReport(MediaProtocol.encodeRelayOff()) }
        _running.value = false
        loopJob?.cancel()
        loopJob = null
        coverJob?.cancel()
        coverJob = null
        /* 高连接优先级是"为了发图文临时借的"，中继停了必须还回去，
         * 否则这条链路一直按 11~15ms 的间隔跑，白白费电。 */
        priorityJob?.cancel()
        priorityJob = null
        if (highPriority) {
            highPriority = false
            BleManager.requestBalancedPriority()
        }
        bulkBusy = false
        /* 文字循环本身不退出（见 textQueue 的说明），这里只清掉排着的残留，
         * 免得下次开中继时先把上一轮的歌词贴上去。 */
        while (textQueue.tryReceive().isSuccess) { /* drain */ }
        lastCoverKey = ""
        lastTextKey = ""
        lastTextSentKey = ""
        lastTextSentAt = 0L
        /* 调度器的记账和预渲染缓存都是"这一轮中继"的产物，一起清掉。
         * 留着的话下一次开中继会拿旧缓存去贴，而设备那边屏上是什么谁也不知道。 */
        syncTrackKey = ""
        syncSentKey = ""
        prefetchingFor = ""
        synchronized(textCache) { textCache.clear() }
        NowPlayingBridge.setRelayActive(false)
        _lastEvent.value = "中继已停止"
    }

    // ============================ 上行：状态 ============================

    private fun signatureOf(s: NowPlayingState): String {
        if (!s.hasSession) return "none"
        /* 末尾两项是**封面**的指纹：`artKey` 有值代表"这一首的图已就位"，
         * `artSerial` 代表"是哪一张位图"。不带它们的话，封面就位/复核换图
         * 都只改 flow 不改签名，`sig != lastSignature` 不成立 —— 这次变化
         * 就要等下一秒的定时上报才被处理（封面整整晚 1 秒，屏上先是一片旧图）。 */
        return "${s.packageName}|${s.title}|${s.artist}|${s.playing}|${s.buffering}|" +
            "${s.durationMs}|${s.artKey}|${s.artSerial}|${s.line}"
    }

    private fun frameSeq(): Int {
        seqCounter = (seqCounter + 1) and 0xFF
        return seqCounter
    }

    /**
     * 上报一帧状态。无会话时也照发（flags.bit3=1），电脑据此显示"当前没有正在播放"，
     * 而不是把"没收到"误判成链路断了。
     *
     * @return 状态帧是否真的交给了 BLE 栈。调用方据此决定要不要记"已上报"——
     *         失败还记账会让那一句歌词永久丢失（见 ① 处的注释）。
     */
    private fun report(seq: Int, state: NowPlayingState = NowPlayingBridge.state.value): Boolean {
        // 通道不可用时不去碰 BLE：没连设备时每秒一次无效写只会刷日志
        if (!MediaServiceHandler.ready.value) return false

        val hasSession = state.hasSession
        val st = when {
            !hasSession -> MediaProtocol.ST_STOPPED
            state.buffering -> MediaProtocol.ST_BUFFERING
            state.playing -> MediaProtocol.ST_PLAYING
            else -> MediaProtocol.ST_PAUSED
        }
        val flags = MediaProtocol.flagsOf(
            canNext = state.canNext,
            canPrev = state.canPrev,
            hasArt = state.art != null,
            noSession = !hasSession || !state.hasContent,
        )
        val bytes = MediaProtocol.encodeStateFrame(
            seq = seq,
            st = st,
            posSec = (state.positionMs / 1000L).toInt(),
            durSec = (state.durationMs / 1000L).toInt(),
            vol = NowPlayingBridge.volume,
            // 档位上限一起发：电脑端靠这两个数才能算出百分比（各机型上限不同）
            vmax = NowPlayingBridge.maxVolume,
            flags = flags,
            // 标题/歌手的字节预算交给协议层裁（那里才知道整帧的 200 字节上限）
            title = state.title,
            artist = state.artist,
        )
        /* 图文（40 多片）正在占通道时先不发状态帧：一帧 200 字节插进去很容易
         * 撞上"上一片还在途"的窗口，白等几百毫秒还可能把文字的节奏挤歪。
         * 状态帧晚一两秒完全无所谓（电脑端只是位置显示得晚一点），不记账，
         * 1 秒后那次定时上报会自然补上。 */
        val ok = if (bulkBusy) {
            false
        } else {
            BleManager.sendMediaReport(bytes)
        }
        if (ok) {
            lastReportAt = System.currentTimeMillis()
            _reportCount.value += 1
        } else if (!bulkBusy) {
            Log.d(TAG, "状态上报未受理（链路忙或未连接）")
        }

        // 封面按指纹推：换曲（或复核换图）才发一次
        maybeSendArt(state)
        return ok
    }

    // ============================ 上行：封面 ============================

    /**
     * 把封面推给设备。**只管封面**，标题走 [maybeSendText] 那条独立支路。
     *
     * ── 为什么必须拆（2026-11-18 实机发现）─────────────────────────────────
     * 有些播放器把**逐句歌词**写进 `METADATA_KEY_TITLE`，于是 `state.title`
     * 每 3~5 秒就变一次。原来的实现是"一个指纹 `title|artist|artHash` + 一个 job
     * 先发封面再发文字"，结果每换一句歌词都连带重发一次 6~9 KB 的封面：
     * 带宽被吃满、封面反复解码，进度帧和状态帧全跟着排队。
     *
     * 现在：
     *   · 封面指纹 = [NowPlayingState.artKey]（专辑+歌手+音轨+时长+URI，**不含 title**），
     *     且只在位图**真正属于当前这首**时才非空 —— 切歌瞬间它是空串，不发；
     *   · 标题指纹 = title 本身，变一次重贴一次（歌词滚动走的就是这条），
     *     由 startRelay 里的状态收集器直接驱动，**不再经过这里**。放在一起时，
     *     一次上报被吞就等于那一句歌词被吞（见 [lastTextSentKey]）。
     * 但 REPORT 仍是单条 WRITE_NR 通道，所以两边用 [sendMutex] 排队，不并发。
     *
     * cancel 掉正在发的封面是安全的：固件按 `seq` 连续性校验，断一片整张作废，
     * 不会把半张图贴到屏上；紧接着新封面会从 START 重来。
     */
    private fun maybeSendArt(state: NowPlayingState) {
        if (!state.hasContent) return
        /* 链路没 ready 时别往下走：这里一旦给 lastCoverKey 记了账、图却没发出去，
         * 这首歌就再也不会重发（每秒那次 report 也救不回来，因为它只看状态指纹）。 */
        if (!MediaServiceHandler.ready.value) return

        /* ---- 封面 ----
         * **只认 `state.artKey`** —— 它是"这张图属于哪一首"的身份证，由
         * NowPlayingBridge 在位图真正就位时才填。切歌的一瞬间 `state.art` 里还是
         * 上一首的图（为了界面不闪），那时 artKey 是空串，这里直接跳过。
         *
         * 以前这里算的是 `artist|时长|identityHashCode(art)`：artist 和时长在切歌
         * 那一刻就变了，于是**上一首的图被当成新歌封面立刻推了出去**，屏上就是
         * 新歌名配旧封面；而 Bitmap 被回收后新对象还可能复用同一个
         * identityHashCode，那一步甚至会直接命中 coverCache 发出旧 JPEG。 */
        val art = state.art
        val coverKey = state.artKey
        /* 重发判据 = 源指纹 **+ 位图代次**（[NowPlayingState.artSerial]）。
         * 只按指纹去重的老写法漏掉了这一类：切歌瞬间取到的是上一首的图，
         * 一秒后复核换成真正的新图 —— 此时源指纹没变、变的只有位图，
         * 于是"这张发过了"成立，屏上永远停在旧封面。代次一进键就不会漏。
         * 编码缓存也跟着用 sendKey：同一指纹、不同位图必须各自缓存，
         * 否则复核换图后会命中旧 JPEG（见 [coverCache]）。 */
        val sendKey = if (coverKey.isEmpty()) "" else "$coverKey#${state.artSerial}"
        if (art != null && sendKey.isNotEmpty() && sendKey != lastCoverKey) {
            lastCoverKey = sendKey
            coverJob?.cancel()
            coverJob = scope.launch {
                /* 编码（裁方 → 缩放 → 圆形蒙版 → JPEG 压缩）必须离开主线程。
                 * `scope` 是 Main.immediate，以前这一整段跑在主线程上：切歌那一刻
                 * 主线程被占 30~80ms，既卡界面，也会把 MediaSession 的
                 * onMetadataChanged 回调往后推 —— 而封面延迟正是从那一刻开始算的。
                 * 缓存仍在主线程写（LinkedHashMap 不是线程安全的）。 */
                var jpeg = coverCache[sendKey]
                if (jpeg == null) {
                    val encoded = withContext(Dispatchers.Default) { encodeCoverCircular(art) }
                    if (encoded != null) {
                        coverCache[sendKey] = encoded
                        jpeg = encoded
                        /* 顺手落盘（键用**不含 artSerial** 的 coverKey）。
                         *
                         * 这不是"多存一份"，而是"暂停之后才开中继"那条路的唯一出口：
                         * 那时播放器可能不再刷新通知、metadata 里也没有图，
                         * [NowPlayingBridge.resolveArt] 前三级全落空，只能靠这一份。
                         * 同一首歌的封面不该因为位图代次不同而分成两个文件 ——
                         * 否则冷启动时得靠猜代次才能命中。 */
                        MediaCache.putCover(coverKey, encoded)
                    }
                }
                if (jpeg == null) {
                    /* 编码失败（极少数图压缩后仍超上限）：把记账退回去，
                     * 下一次 report（最长 1 秒后）会再试一次，而不是"这首永远没封面"。 */
                    if (lastCoverKey == sendKey) lastCoverKey = ""
                    return@launch
                }
                /* **歌词先走**：一行字就几十片、两百毫秒；封面晚 250ms 没人看得出，
                 * 但歌词晚 250ms 就是"屏上那句已经过时了"。这里让一小步，
                 * 排队中的文字位图就能先拿到 [sendMutex]。
                 * 有上限（300ms）：文字那边真卡住时，封面不能无限期等下去。 */
                var waited = 0L
                while (waited < 300L && textPending()) {
                    delay(50L)
                    waited += 50L
                }
                /* ── 还要看"马上要上屏的那一句"（2026-11-21 按串口日志加的）────────
                 * `textPending()` 只看得见"已经排进队列"的文字，可日志里出现过
                 * 这种情况：封面 08.391 发完，下一句的 START 08.402 才发出去 ——
                 * 那一句本来 350ms 前就该动手了，只因为封面先抢到 [sendMutex]，
                 * 屏上晚了整整 345ms。也就是说"没排队"不等于"不着急"。
                 *
                 * 这里在**开工之前**再问一次时间轴：封面这一趟要占用通道
                 * `估计耗时`，如果下一句在这之前就该上屏，先让给它。
                 * 上限 450ms 且只在"确实有临近的句子"时才等 —— 换歌时前奏通常
                 * 好几秒，正常不会触发；真触发了也只是封面晚半秒，而换唱片
                 * 动画本身就有 580ms，看不出来。 */
                run {
                    val dueIn = nextLyricInMs()
                    if (dueIn in 0..600L) {
                        val est = (jpeg.size + MediaGatt.REPORT_CHUNK_MAX - 1) /
                            MediaGatt.REPORT_CHUNK_MAX * TEXT_SEND_CHUNK_MS + 60L
                        if (dueIn <= est + 200L) {
                            delay((dueIn + 150L).coerceAtMost(450L))
                        }
                    }
                }
                val ok = sendMutex.withLock {
                    bulkBusy = true
                    try {
                        sendCoverFrames(jpeg)
                    } finally {
                        bulkBusy = false
                    }
                }
                /* 中途断片（固件按 seq 连续性校验，整张作废）：同样退回记账。
                 * **必须确认"还是这张"才退** —— 这条 job 可能已经被下一次换曲
                 * cancel 掉了，那时代替它的新 job 已经记了新 key，清掉就把新封面
                 * 也一起废了（表现为"切歌越快越容易没有封面"）。 */
                if (!ok && lastCoverKey == sendKey) {
                    lastCoverKey = ""
                    _lastEvent.value = "封面未上屏，稍后自动重发"
                }
            }
        }
    }

    /**
     * 把"当前这一句标题"推到设备上（**幂等**）。
     *
     * 三个地方调它：状态一变（立刻）、每秒定时（兜底收敛）、换位深（强制）。
     * 判据只有一条：`state.title` 和"已排队的那句"不同才排。
     *
     * 为什么不再挂在 [maybeSendArt] 里：那条路径要求 `MediaServiceHandler.ready`
     * 且只在 `report()` 走到最后才执行 —— 一次上报被吞（链路忙、通道抖动），
     * 这一句就永久丢了，而播放器不会再说第二遍。歌词必须是独立的支路。
     */
    private fun maybeSendText(state: NowPlayingState) {
        if (!_running.value) return
        if (!state.hasContent) return
        /* 链路不可用时不排队：排了也发不出去，还会把 `lastTextKey` 记上。
         * 连接恢复时 ③ 会把两个指纹清空，下一秒这里自动补上当前这句。 */
        if (!MediaServiceHandler.ready.value) return

        /* **屏上要写的那一行**由 [NowPlayingState.line] 统一决定：
         * 拿到整篇歌词就是当前这句，没歌词/前奏/间奏就退回歌名。
         * 以前这里直接读 `state.title` —— 而新版播放器的 title 只是歌名，
         * 于是屏上永远一动不动（2026-11-19 用户报的"一个也获取不到"）。 */
        val line = state.line
        /* 连歌名都没有：不排队、也不记账。屏上保留上一句 ——
         * 清成空白反而像"卡住了"，而记账会让下一句因为"和已排队的一样"被跳过。 */
        if (line.isEmpty()) return
        /* 拿到歌词 = 屏上从此按进度滚。只提示一次，避免每秒刷屏。
         * 来源要写清楚：播放器给的 / App 联网从哪家接口找回来的 ——
         * 后者失败时该查网络，而不是去播放器里翻开关。 */
        if (state.hasLyric && !lyricAnnounced) {
            lyricAnnounced = true
            _lastEvent.value = if (state.lyricFrom.isEmpty()) {
                "已接入歌词，屏上按进度滚动"
            } else {
                "已接入歌词（${state.lyricFrom}），屏上按进度滚动"
            }
        }
        /* 播放器一个字段都没给、正在联网找：先说一句。
         * 接口往返 1~3 秒，这段空窗里屏上只有歌名 —— 不提示，用户会以为又坏了。 */
        if (!state.hasLyric && state.lyricLoading) {
            val k = "${state.packageName}|${state.title}"
            if (k != lyricLoadingFor) {
                lyricLoadingFor = k
                _lastEvent.value = "播放器没给歌词，正在联网取词…"
            }
        }
        /* 拿不到歌词：**按包名给出具体开关路径**，并说明已尝试联网。
         * 汽水音乐 / 酷狗概念版的"车载蓝牙歌词"默认是关的，关着就只有歌名；
         * 而它们的歌词本来就从自家私有接口取，播放器不给、App 只能自己找。 */
        if (!state.hasLyric) {
            val now = System.currentTimeMillis()
            if (now - lyricHintAt >= 60_000L) {
                lyricHintAt = now
                val guide = MusicAppGuide.lyricHint(state.packageName)
                _lastEvent.value = guide
                    ?: "没取到这首歌的歌词（屏上暂显歌名），已尝试联网取词"
            }
        }
        /* ── 有时间轴就把投递交给调度器（[lyricLoop]）────────────────────────
         * 调度器按毫秒算"现在该发哪一句、什么时候开始发"，比这里"按最近一次
         * 采样到的位置算当前句"准得多。两边同时投会互相覆盖 [lastTextKey]，
         * 症状是"某一句被跳过 / 下一句提前出现"。
         *
         * 这一段保留下来只做**事件提示**；同时也是没有时间轴时的唯一投递路径
         * （播放器只给单句文本、或干脆只给歌名的场景）。 */
        if (NowPlayingBridge.currentLyricLines().isNotEmpty()) return

        if (line == lastTextKey) return
        lastTextKey = line
        /* -1 = 这条路径没有时间轴，没必要算提前量（见 [dbgAheadMs]） */
        dbgAheadMs = -1
        dbgAimMs = -1
        dbgDiag = NowPlayingBridge.lyricDiag()
        scheduleTextSend(line)
    }

    /**
     * 队列里还有一句没确认上屏（屏上那句已经过时了）。
     *
     * 封面的发送循环用它给歌词让路，见 coverJob 里那段 300ms 的等待。
     */
    private fun textPending(): Boolean =
        lastTextKey.isNotEmpty() && lastTextKey != lastTextSentKey

    /**
     * 离**下一句**歌词上屏还有多久（毫秒）。没有时间轴 / 后面没有实句 →
     * [Long.MAX_VALUE]。
     *
     * 和 [textPending] 的区别很重要：那个问的是"有没有话还没说"，
     * 这个问的是"下一句什么时候该说"。换歌那一刻，下一句往往还没排进队列
     * （`lead` 之外的时间它不需要），但通道一旦被封面占住，等到它该发的
     * 时候就来不及了 —— 日志里那 345ms 就是这么丢的。
     */
    private fun nextLyricInMs(): Long {
        val lines = NowPlayingBridge.currentLyricLines()
        if (lines.isEmpty()) return Long.MAX_VALUE
        val pos = NowPlayingBridge.currentPositionMs()
        val next = lines.getOrNull(Lyrics.indexAt(lines, pos) + 1) ?: return Long.MAX_VALUE
        if (next.text.isEmpty()) return Long.MAX_VALUE
        return next.atMs - pos
    }

    /**
     * 排一次文字位图发送。
     *
     * **只投递，不等待，不 cancel**：`trySend` 在 CONFLATED 队列上永远成功
     * （满了就替换旧值），所以调用方（主线程 [maybeSendText]）不会阻塞。
     * 真正发送由 init 里那个常驻循环负责，同一时刻只有一张位图在发 ——
     * 这就是"发送中途绝不打断"的实现方式：新行安静地排队等它发完。
     *
     * @param notBeforeMs 最早可以开始发的时刻（`System.currentTimeMillis()` 口径）。
     *        传 0 表示立刻发 —— 没有时间轴时就是这个行为，和改造前一致。
     * @param holdMs 发完后让固件等这么久再贴（预存）。0 = 立刻贴。
     *        只在**旧固件**（不支持 [MediaProtocol.CAP_TEXT_DEADLINE]）或没有
     *        时间轴时才用得上 —— 新固件一律走 [showAtMs] 现算。
     * @param showAtMs 这张图**应该上屏的绝对时刻**（epoch millis）。0 = 没这个信息。
     *        真正写 START 帧之前才换算成 `hold`，排队耗掉多少就自动缩掉多少。
     */
    private fun scheduleTextSend(
        title: String,
        notBeforeMs: Long = 0L,
        holdMs: Int = 0,
        showAtMs: Long = 0L,
    ) {
        textQueue.trySend(TextTask(title, notBeforeMs, holdMs, showAtMs))
    }

    // ============================ 歌词时间轴调度 ============================

    /**
     * 按 LRC 的时间轴**准点**把歌词推上去（中继开着时一直跑）。
     *
     * ── 它到底解决了什么（2026-11-19 用户提的"预处理"）──────────────────────
     * 改造前，App 只能靠 `publish()` 每秒一次的轮询"发现"歌词变了：
     * 换句发生在两次轮询之间，平均滞后 500ms、最坏 1 秒，再加上渲染 15~30ms
     * 和分片发送 15~190ms，屏上的词总是比声音慢半拍甚至一拍。
     *
     * 但 App 手里其实有**整篇 LRC** —— 它明确写着"下一句在第 83.2 秒开始"。
     * 既然如此就不该等轮询：直接算出"现在离开这一句还有多久"，把这一句
     * **提前**排进队列（连同它的开始时刻），顺带把它**渲染好放进缓存**。
     * 到点那一刻 worker 一取即发，屏上就正好在换句时更新。
     *
     * ── 三个必须守住的边界 ────────────────────────────────────────────────────
     * 1. **只对"有时间轴"的歌生效**。播放器只给单句文本（或干脆只有歌名）时，
     *    这里什么都不做，投递仍由 [maybeSendText] 负责 —— 两套逻辑绝不能同时
     *    决定"该发哪一句"，否则会互相覆盖对方的指纹。
     * 2. **暂停时不重排**。位置插值在暂停时是常数，[Lyrics.indexAt] 的答案不变，
     *    自然就停住了，不需要额外判断 `playing`。
     * 3. **单次异常不能让它退出**。这个协程一死，歌词就永久停在最后一句，
     *    而且封面、状态帧全都正常 —— 用户只会觉得"歌词又坏了"。所以逐 tick
     *    兜住，坏一次只丢一个 tick。
     */
    private suspend fun lyricLoop() {
        while (true) {
            delay(LYRIC_TICK_MS)
            runCatching { lyricTick() }
                .onFailure { Log.w(TAG, "歌词调度异常: ${it.message}") }
        }
    }

    /**
     * 把 [NowPlayingBridge.lyricDiag] 的位图翻成人话，进事件行。
     *
     * 只回答一个问题：**"没有时间轴"是哪一环断的**。四种断法表现完全一样
     * （屏上照样出词、只是慢半拍），光看界面分不开：
     * · `无词`        —— 播放器一个歌词字段都没给，取词也没成功；
     * · `解析0句`     —— 有原文但不是 LRC（或全被标签过滤了）；
     * · `归属✗`       —— 有句子，但被判成"别的曲目的"（曲目键变化）；
     * · `取词N次`     —— 联网试了几次都没命中，问题在取词而不是预存。
     */
    private fun diagText(d: Int): String {
        val parts = ArrayList<String>(4)
        parts.add(if (d and 0x01 != 0) "有词" else "无词")
        parts.add(if (d and 0x02 != 0) "已解析" else "解析0句")
        parts.add(if (d and 0x04 != 0) "归属✓" else "归属✗")
        parts.add(if (d and 0x08 != 0) "取词命中" else "取词${d shr 4}次")
        return parts.joinToString("·")
    }

    /**
     * 一次调度判断：**现在该让屏上写哪一句**，以及要不要提前准备下一句。
     *
     * 提前量的算法见 [leadMsFor]：`发这一句要多久` 就是"提前多久开始发"，
     * 这样最后一片落地时正好是它的开始时刻。
     */
    private fun lyricTick() {
        if (!_running.value) return
        /* 换字体：屏上那句是旧字体画的，记账（`syncSentKey` / `lastTextKey`）不变
         * 就永远不会重发。这里主动作废 + 清掉预渲染缓存，让当前这句立刻重画。
         * 放在最前面，是因为「有时间轴」「追句」「无词」三条路径都从这里过。 */
        val fontNow = MediaSettingsStore.lyricFont
        if (fontNow != fontSeen) {
            fontSeen = fontNow
            syncSentKey = ""
            lastTextKey = ""
            prefetchingFor = ""
            synchronized(textCache) { textCache.clear() }
            _lastEvent.value = "歌词字体已换成${fontNow.label}，正在重画这一句"
        }
        /* 曲目键和歌词**一起取**：切歌瞬间 pass 里那对值可能还不同步，
         * 分开取会拿到"新曲目 + 上一首的词"，屏上就会闪一下离谱的句子。 */
        val (track, lines) = NowPlayingBridge.currentLyricSnapshot()
        if (lines.isEmpty()) {
            /* 没有时间轴：交给 [maybeSendText]。清掉记账，等下次拿到歌词重新开始 */
            /* 有词却无轴时要说明一句：这条路径上 `aimFor` 无从下手（没有"下一句
             * 在第几秒"），`hold` 永远是 0，屏上只能跟着播放器一句一句地追 ——
             * 表现就是"歌词总是慢半拍"。正因为没有串口/界面上的痕迹，用户很容易
             * 以为是预存坏了；每首歌提示一次，直接指明是歌词缺时间轴。 */
            val st = NowPlayingBridge.state.value
            if (st.hasLyric && track != noTimelineFor) {
                noTimelineFor = track
                /* 带上体检位：屏上的说法要能直接定位到是哪一环断的，
                 * 不用再去翻串口。见 [NowPlayingBridge.lyricDiag]。 */
                _lastEvent.value = "歌词没有时间轴，只能追句（${diagText(NowPlayingBridge.lyricDiag())}）"
            }
            if (syncTrackKey.isNotEmpty()) {
                syncTrackKey = ""
                syncSentKey = ""
            }
            return
        }

        /* 换歌：上一首的预渲染全是废图，清掉。 */
        if (track != syncTrackKey) {
            syncTrackKey = track
            syncSentKey = ""
            prefetchingFor = ""
            synchronized(textCache) { textCache.clear() }
        }

        val pos = NowPlayingBridge.currentPositionMs()
        /* `-1` = 还没到第一句（前奏）。此时 `idx + 1` 正好是 0，
         * 也就是"接下来要唱的第一句"，逻辑不用特殊分支。 */
        var idx = Lyrics.indexAt(lines, pos)

        /* ── 提前量：该不该抢在下一句到点之前就发它 ────────────────────────
         * 新固件（`canAimDeadline`）：提前 [TEXT_LEAD_AHEAD_MS] 就把图推过去，
         *   固件从 START 起算、自己掐点贴 —— 传输慢多少都不影响换句时刻。
         * 旧固件：只能按"发这一张要多久"精确估算，多传多久就晚多久。 */
        val next = lines.getOrNull(idx + 1)
        if (next != null && next.text.isNotEmpty() &&
            pos >= next.atMs - advanceFor(lines, idx + 1)) {
            idx += 1
        }

        /* 前奏 / 间奏：LRC 里空行是标准写法。**不投递**（屏上保留上一句，
         * 清成空白反而像卡住），但继续为后面那句做预渲染。 */
        val line = lines.getOrNull(idx)?.text.orEmpty()
        if (line.isNotEmpty() && line != syncSentKey) {
            /* `ahead` = 还有多久该上屏。 */
            val ahead = (lines[idx].atMs - pos).coerceIn(0L, 2_000L)
            val lead = leadMsFor(line)
            val aim = if (canAimDeadline) aimFor(lines, idx) else 0L
            /* 两条路走法不同：
             *   · aim > 0 → **现在就发**，上屏时刻写进 `showAtMs`，固件自己掐点。
             *   · 否则 → 老办法：掐着 `lead` 发、到了立刻贴。旧固件只认 `holdMs`，
             *     新固件同样用 `showAtMs`（比 `holdMs` 准：排队时间会被扣掉）。 */
            val sendDelay: Long
            val hold: Long
            val showAt: Long
            if (aim > 0) {
                sendDelay = 0L
                /* 直接就是"从现在到该贴还剩多久"。`ahead` 已按固件上限 2000 截过；
                 * 取 1 起步是因为 0 在协议里是"立刻贴"的另一种写法，没必要走。 */
                hold = ahead.coerceAtLeast(1L)
                showAt = System.currentTimeMillis() + ahead
            } else if (canAimDeadline) {
                /* 新固件：提前量被 `advanceFor` 收到"发这一张要多久"，所以这里
                 * 仍按老办法再往前挪 [TEXT_HOLD_MS] —— 图**落得比到期时刻早**，
                 * 才有余量吸收 BLE 抖动。差别只在 `hold` **不在这里拍死**：
                 * 排队耗掉多少，写 START 时就从 `showAtMs` 里扣掉多少。 */
                hold = 0L
                sendDelay = ahead - lead - TEXT_HOLD_MS
                showAt = System.currentTimeMillis() + ahead
            } else {
                hold = if (canHoldText) {
                    minOf(TEXT_HOLD_MS, (ahead - lead).coerceAtLeast(0L))
                } else {
                    0L
                }
                sendDelay = ahead - lead - hold
                showAt = 0L
            }
            syncSentKey = line
            if (line != lastTextKey) lastTextKey = line
            dbgAheadMs = ahead.toInt()
            dbgAimMs = aim.toInt()
            dbgDiag = NowPlayingBridge.lyricDiag()
            scheduleTextSend(
                line,
                System.currentTimeMillis() + sendDelay,
                hold.toInt(),
                showAt,
            )
        }

        /* 把**下一句**渲染好放着。命中的话，到点只需要分片发送。 */
        lines.getOrNull(idx + 1)?.text?.takeIf { it.isNotEmpty() }?.let { prefetch(it) }
    }

    /**
     * 发一句要多久（毫秒）→ 那就提前多久开始发。
     *
     * 缓存命中时只有分片开销；没命中还要加上渲染。故意留了一点点余量：
     * **早到几十毫秒几乎看不出来，晚到半秒却很扎眼**，所以宁可偏保守。
     *
     * 分片数按 `packGray` 的输出长度估：4bpp 是 `w*h/2` 字节，每片
     * [MediaGatt.REPORT_CHUNK_MAX] 字节。命中缓存时高度已经按内容裁过，
     * 所以实际片数比这个粗估少 —— 多算几片只是让开始时刻更早一点，不影响准时。
     */
    private fun leadMsFor(text: String): Long {
        /* 缓存命中时**片数是已知的**（`indices.size`），直接算准；
         * 没命中只能按满块估 —— 宁可多提前一点，也不要因为估小了而迟到。
         * 缓存键含字体，所以换成楷体/宋体后这里会算成"未命中"，
         * 也就是按满块估、并加上一次渲染时间：偏保守，不会迟到。 */
        val bmp = cachedText(text, MediaSettingsStore.lyricFont)
        val chunks = if (bmp != null) {
            (bmp.indices.size + MediaGatt.REPORT_CHUNK_MAX - 1) / MediaGatt.REPORT_CHUNK_MAX
        } else {
            val bytes = MediaProtocol.textByteSize(TEXT_CANVAS_W, TEXT_CANVAS_H)
            (bytes + MediaGatt.REPORT_CHUNK_MAX - 1) / MediaGatt.REPORT_CHUNK_MAX
        }
        val render = if (bmp != null) 0L else TEXT_RENDER_MS
        return TEXT_SEND_BASE_MS + maxOf(1, chunks) * TEXT_SEND_CHUNK_MS + render
    }

    /**
     * 离第 [index] 句上屏还有多久时就该动手（新固件用，见 [canAimDeadline]）。
     *
     * 正常情况下就是 [aimFor]；句子挨得太近、提前量被收到 0 时，退回
     * 精确的"发这一张要多久"—— 那种情况本来也不该提前推（会顶掉上一句）。
     */
    private fun advanceFor(lines: List<LyricLine>, index: Int): Long {
        if (canAimDeadline) {
            val aim = aimFor(lines, index)
            if (aim > 0L) return aim
        }
        return leadMsFor(lines.getOrNull(index)?.text.orEmpty())
    }

    /**
     * 第 [index] 句**能**提前多久推过去。`0` = 不提前，调用方退回精确 lead。
     *
     * 上限取三者最小：
     *   · [TEXT_LEAD_AHEAD_MS]：再大没意义，余量已经是实测最坏值的 2.5 倍；
     *   · `与上一句的间隔 − TEXT_LEAD_AHEAD_GAP_MS`：**硬约束**。图落地就会占住
     *     固件的 ready 缓冲，上一句要是还没到贴的时刻就被顶掉，屏上少一句；
     *   · 固件的 `MEDIA_TEXT_HOLD_MAX_MS`(2000)：START 里会被钳，这里不重复。
     *
     * 下限**按这一句自己的传输耗时算**（`leadMsFor` + [TEXT_LEAD_AHEAD_MARGIN_MS]），
     * 不再是一个拍死的常数 —— 理由见 [TEXT_LEAD_AHEAD_MARGIN_MS] 的注释。
     * 低于下限就返回 0，让调用方退回"精确 lead 掐点发"。
     */
    private fun aimFor(lines: List<LyricLine>, index: Int): Long {
        val text = lines.getOrNull(index)?.text.orEmpty()
        val at = lines.getOrNull(index)?.atMs ?: return 0L
        val prevAt = lines.getOrNull(index - 1)?.atMs
        val room = if (prevAt == null) {
            TEXT_LEAD_AHEAD_MS
        } else {
            minOf(TEXT_LEAD_AHEAD_MS, at - prevAt - TEXT_LEAD_AHEAD_GAP_MS)
        }
        /* `leadMsFor` 命中预渲染缓存时片数是精确的，所以这一条对
         * "单行 14 片 / 双行 26 片 / 四行 43 片"都能给出各自的下限。 */
        val floor = leadMsFor(text) + TEXT_LEAD_AHEAD_MARGIN_MS
        return if (room < floor) 0L else room
    }

    /** 后台把一句渲染好放进缓存。同一句不重复起协程 */
    private fun prefetch(text: String) {
        /* 字体在这里**取一次**，之后渲染和写缓存都用这个值：
         * 渲染期间用户切了字体，也不能把旧字体的图存进新字体的键里。 */
        val font = MediaSettingsStore.lyricFont
        val key = cacheKey(text, font)
        synchronized(textCache) { if (textCache.containsKey(key)) return }
        if (prefetchingFor == key) return
        prefetchingFor = key
        scope.launch(Dispatchers.Default) {
            runCatching {
                val bmp = renderTextBitmap(text, font) ?: return@launch
                putCachedText(text, font, bmp)
            }
        }
    }

    /**
     * 缓存 key = 字体 id + 那一句文本。
     *
     * 位深固定 4bpp 不用区分；但**字体必须进 key** —— 同一句话在三种字体下是
     * 三张不同的图，只按文本做键的话，切完字体会把旧字体的图当成命中，屏上不变。
     * 用 [LyricFont.id] 而不是枚举名，是为了和落盘偏好共用一套标识。
     */
    private fun cacheKey(text: String, font: LyricFont): String = "${font.id}|$text"

    /** 取缓存的位图（访问即刷新 LRU 顺序，副歌会一直留着） */
    private fun cachedText(text: String, font: LyricFont): TextBitmap? =
        synchronized(textCache) { textCache[cacheKey(text, font)] }

    private fun putCachedText(text: String, font: LyricFont, bmp: TextBitmap) {
        synchronized(textCache) { textCache[cacheKey(text, font)] = bmp }
    }

    /**
     * 把封面裁成圆形，圆外填纯黑，压成 JPEG。
     *
     * 为什么圆形裁切放在手机侧：固件那边要做圆形蒙版就得逐像素判断半径 +
     * 边缘抗锯齿；手机上这是一次 drawCircle 的事。
     * 圆外那圈黑**不上屏**：固件只在半径 70 的圆内做旋转采样（圆外是黑背景
     * 和唱臂），所以那圈黑只是给最近邻采样留的边界余量。
     *
     * **半径必须等于固件的 MV_DISC_R（70）**：固件按这个半径决定"哪些像素
     * 算唱片"，比它小就会在圆边留一圈黑。比它大也不行 —— 多出来的部分会
     * 露在黑背景上，形成一个不该有的方角。
     * 圆心 70 与固件逆映射中心（(140-1)/2 = 69.5）差 0.5px，看不出来。
     */
    private fun encodeCoverCircular(src: Bitmap): ByteArray? {
        val side = minOf(src.width, src.height)
        if (side <= 0) return null

        val square = runCatching {
            Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        }.getOrNull() ?: return null
        val scaled = runCatching {
            Bitmap.createScaledBitmap(square, COVER_MAX_PX, COVER_MAX_PX, true)
        }.getOrNull() ?: return null

        val out = Bitmap.createBitmap(COVER_MAX_PX, COVER_MAX_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(COVER_MAX_PX / 2f, COVER_MAX_PX / 2f, COVER_DISC_R, paint)

        try {
            var quality = 80
            while (quality >= 40) {
                val bos = ByteArrayOutputStream()
                out.compress(Bitmap.CompressFormat.JPEG, quality, bos)
                val bytes = bos.toByteArray()
                if (bytes.size <= COVER_MAX_BYTES) return bytes
                quality -= 10
            }
            return null
        } finally {
            /* 只回收自己造出来的中间产物。src 是播放器给的，动不得 ——
             * 回收了下一帧元数据刷新时就会崩在 libhwui 里。 */
            out.recycle()
            if (scaled !== square) scaled.recycle()
            if (square !== src) square.recycle()
        }
    }

    /**
     * 一张待发的文字位图：像素数据 + 它该贴在屏上的什么位置。
     *
     * 尺寸**跟着内容走**（不再是固定的整块右区），所以位置也必须在渲染时一起算好 ——
     * 固件只照位图头里的 x/y/w/h 贴，它不知道"右区"这个概念。
     */
    private data class TextBitmap(
        val indices: ByteArray,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
    )

    /**
     * 把标题画成位图，再量化成 4bpp 索引图（16 级灰，见 `MediaProtocol.TEXT_BPP`）。
     * **右侧整块区域只放标题**，不再画歌手。
     *
     * 为什么要走图片这条路而不是在固件里存字库：中文用字无法预测，
     * 子集化必然踩到生僻字。手机直接用系统字体渲染，抗锯齿、粗体、
     * 字号全都免费，固件只要会贴图就行 —— 一个字库都不用装。
     *
     * 排版：28 px 粗体、5 字/行、最多 4 行（156×132 的右区最多能放这么多），
     * 整块文字**在 132 高的右区里垂直居中** —— 一行时不贴顶，四行时刚好铺满。
     *
     * 但**发出去的不是 132 高**：画布先按 132 画好，再按实际块高裁一条，
     * 只传有字的那些行（见下面的说明）。
     *
     * 字体由 [font] **显式传入**、不在这里读设置：渲染跑在 Default 线程上要几十毫秒，
     * 期间用户可能切了字体，那样画出来的图和 `cacheKey` 里的字体就对不上，
     * 一张错配的图会一直躺在 LRU 里。
     *
     * 字体只经由 `fontMetrics` + `padBottom` 影响块高，实测各字体单行 30~44 高
     * （约 1~2 片 / 6~15ms 的差别，见 [LyricFont] 的表）。
     * **折行行数在所有字体上完全一致**（都是全角 1em），所以换字体不会改变同步率档位。
     */
    private fun renderTextBitmap(
        title: String,
        font: LyricFont = MediaSettingsStore.lyricFont,
    ): TextBitmap? {
        val text = title.trim()
        if (text.isEmpty()) return null

        val w = TEXT_CANVAS_W
        val bmp = Bitmap.createBitmap(w, TEXT_CANVAS_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = TEXT_TITLE_PX
            typeface = LyricTypeface.of(font)
        }

        /* 行距按字号的固定步长走，块的视觉高度用 fontMetrics 算 ——
         * 直接用 TEXT_TITLE_PX 当行高会让块比视觉重心偏低几个像素。
         *
         * 书法类字体（马善政）的字形会越出 em 框，`padLeft`/`padBottom` 是补出来的
         * 余量，见 [LyricFont]。可用宽度也要跟着减 —— 否则补了左边、右边就越界。 */
        val lines = layoutLines(text, paint, w - 6f - font.padLeft, TEXT_MAX_LINES)
        if (lines.isEmpty()) { bmp.recycle(); return null }

        val fm = paint.fontMetrics
        val lineH = TEXT_TITLE_PX + TEXT_LINE_GAP
        val blockH = (lines.size - 1) * lineH + (fm.descent - fm.ascent) +
                font.padTop + font.padBottom

        /* ── 只发真正有字的行 ────────────────────────────────────────────────
         * 画布固定的是右区整块高，于是单行歌词有七八成像素是黑边，
         * 整块发出去大半时间在传空气。现在按实际块高裁：
         * 4bpp 下单行 156×35 是 11 片约 70ms，四行 156×130 是 44 片约 280ms。
         *
         * 上下各留 1px 给抗锯齿（h = blockH + 2）：字形的笔画边缘会溢到
         * ascent/descent 之外半像素，裁到分毫不差时顶/底那一行会缺一条。
         *
         * **高度变了，y 必须跟着居中**：固件按位图头里的 x/y 直接贴，
         * 它自己不知道整块右区是 132 高。不居中的话单行歌词会贴到顶上。 */
        val h = (blockH + 2f).toInt().coerceIn(16, TEXT_CANVAS_H)
        val y = TEXT_CANVAS_Y + (TEXT_CANVAS_H - h) / 2
        val top = (h - blockH) / 2f
        lines.forEachIndexed { i, line ->
            canvas.drawText(line, 2f + font.padLeft, top + font.padTop + i * lineH - fm.ascent, paint)
        }

        /* 只取亮度：屏上就是白字黑底，彩色信息没有意义。
         * 亮度权重用 Rec.601，和 Android 自己渲染灰度时的观感最接近。 */
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val lum = ByteArray(w * h)
        for (i in px.indices) {
            val p = px[i]
            val v = ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
            lum[i] = v.toByte()
        }
        bmp.recycle()

        return TextBitmap(MediaProtocol.packGray(lum, w, h), TEXT_CANVAS_X, y, w, h)
    }

    /**
     * 按像素宽度折行，超出 [maxLines] 时最后一行加省略号。
     *
     * 不按空格断词：中文歌名本来就没有空格，按字符宽度累加是唯一的通用做法。
     * 代价是英文单词可能被拆到两行 —— 但这块屏一行只放得下 6 个汉字，
     * 长英文歌名无论如何都要截断，拆词反而无所谓。
     */
    private fun layoutLines(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || maxLines <= 0) return emptyList()

        val lines = mutableListOf<String>()
        var rest = trimmed
        while (rest.isNotEmpty() && lines.size < maxLines) {
            var n = 0
            while (n < rest.length && paint.measureText(rest, 0, n + 1) <= maxWidth) n++
            if (n == 0) n = 1

            if (lines.size == maxLines - 1 && n < rest.length) {
                var m = n
                while (m > 1 && paint.measureText(rest.substring(0, m) + "…") > maxWidth) m--
                lines.add(rest.substring(0, m) + "…")
                return lines
            }
            lines.add(rest.substring(0, n))
            rest = rest.substring(n)
        }
        return lines
    }

    /**
     * 发一张封面：START → DATA×N → END。
     *
     * 整段串行、片间留 [CHUNK_GAP_MS]：REPORT 是无响应写，协议栈不会告诉我们
     * "对端没收到"。连发太快时 ESP 侧的 flash 写会积压，最后 CRC 不通过、
     * 屏上是半张图 —— 这个 8ms 就是拿速度换成功率。
     */
    /**
     * 把一张封面整张推完。
     *
     * @return 是否**完整**交出去（START + 所有 DATA + END 都进了 BLE 栈）。
     *         false 时调用方会退回"已发"记账，下一次上报自动重发 ——
     *         固件按 seq 连续性校验，中途断片整张作废，不重发就永远是空的。
     */
    private suspend fun sendCoverFrames(jpeg: ByteArray): Boolean {
        bumpPriority()
        /* 计时和重试计数是**诊断用**的：用户 2026-11-18 报过"切歌后封面偶尔晚
         * 18 秒才换"，但当时事件行只有片数、没有耗时，分不清是取图慢还是传输慢。
         * 现在这行能直接读出来：
         *   · 片数正常、ms 很小 → 传输没问题，慢在取图（NowPlayingBridge 那边）
         *   · ms 巨大、重试次数很高 → 链路一直在拒绝写，是节奏/参数问题 */
        val t0 = System.currentTimeMillis()
        sendRetries = 0

        val crc = MediaProtocol.crc32(jpeg)
        if (!send(MediaProtocol.encodeCoverStart(jpeg.size, COVER_MAX_PX, COVER_MAX_PX, crc))) {
            _lastEvent.value = "封面发送失败（链路忙 / 重试 $sendRetries 次）"
            return false
        }
        var seq = 0
        var offset = 0
        while (offset < jpeg.size) {
            val len = minOf(MediaGatt.REPORT_CHUNK_MAX, jpeg.size - offset)
            if (!send(MediaProtocol.encodeCoverData(seq, jpeg, offset, len))) {
                _lastEvent.value = "封面发送中断（第 $seq 片 / 重试 $sendRetries 次）"
                return false
            }
            offset += len
            seq++
            delay(CHUNK_GAP_MS)
        }
        if (!send(MediaProtocol.encodeCoverEnd(crc))) return false
        val ms = System.currentTimeMillis() - t0
        _lastEvent.value = "已推送封面 ${jpeg.size} 字节 / $seq 片 / ${ms}ms" +
            if (sendRetries > 0) " / 重试 $sendRetries 次" else ""
        return true
    }

    /**
     * 发一张文字位图：START（含 16 色调色板 + 预存时长）→ DATA×N → END。
     *
     * @param holdMs 固件收齐后**再等这么多毫秒**才贴到屏幕。0 = 立刻贴。
     *        非 0 时这张图是"预存"：传输提前完成，上屏时刻由固件本地时钟决定，
     *        BLE 抖动因此完全不影响换句的准时性。
     * @param showAtMs 绝对上屏时刻（epoch millis）。给了就以它为准，`holdMs` 只当
     *        旧固件的兜底 —— 见 [TextTask.showAtMs] 里"为什么不能提前算"的说明。
     * @return 整张是否完整上屏。false 时调用方会把这一句塞回队列重投 ——
     *         固件按 seq 连续性校验，中途断片整张作废，屏上仍是上一句，
     *         所以重发整张是唯一的补救方式。
     */
    private suspend fun sendTextFrames(
        bmp: TextBitmap,
        fromCache: Boolean = false,
        holdMs: Int = 0,
        showAtMs: Long = 0L,
    ): Boolean {
        bumpPriority()
        val t0 = System.currentTimeMillis()
        /* ── 关键时刻：`hold` 在这里**现算**，不在排程时算 ────────────────────
         * 串口日志（2026-11-21）出现过 `预存 1ms 后贴 / 传输 346ms`：App 在
         * 排程那一刻算的是 1ms，可这张图在队列里等了小半秒才发出去，固件按
         * START+1ms 算截止，于是屏上必然晚 345ms。
         * 现在 `hold` = 目标时刻 − 现在，排队耗掉多少就自动扣掉多少；
         * 图一落地固件就贴，迟到量只剩"传输比剩余时间还长"的那一段。 */
        val hold = if (showAtMs > 0L) {
            (showAtMs - System.currentTimeMillis())
                .coerceIn(0L, TEXT_HOLD_LIMIT_MS)
                .toInt()
        } else {
            holdMs
        }
        val data = bmp.indices
        val crc = MediaProtocol.crc32(data)
        val start = MediaProtocol.encodeTextStart(
            totalLen = data.size,
            x = bmp.x,
            y = bmp.y,
            width = bmp.w,
            height = bmp.h,
            palette565 = MediaProtocol.textPalette(),
            holdMs = hold,
            /* 诊断尾巴：`hold` 为什么会是 0，让固件打在串口上。
             * 见 [MediaProtocol.TEXT_START_DBG_LEN]，不参与任何逻辑。 */
            dbgCaps = firmwareCaps,
            dbgAheadMs = dbgAheadMs,
            dbgAimMs = dbgAimMs,
            dbgDiag = dbgDiag,
        )
        if (!send(start)) {
            _lastEvent.value = "歌词发送失败（链路忙）"
            return false
        }
        var seq = 0
        var offset = 0
        while (offset < data.size) {
            val len = minOf(MediaGatt.REPORT_CHUNK_MAX, data.size - offset)
            if (!sendChunk(MediaProtocol.encodeTextData(seq, data, offset, len))) {
                _lastEvent.value = "歌词发送中断（第 $seq 片）"
                return false
            }
            offset += len
            seq++
            delay(TEXT_CHUNK_GAP_MS)
        }
        if (!send(MediaProtocol.encodeTextEnd(crc))) {
            _lastEvent.value = "歌词尾帧丢失（屏上不更新）"
            return false
        }
        val ms = System.currentTimeMillis() - t0
        /* 事件行带上"预渲染"和"预存"：这是同步率改造唯一可见的证据 ——
         * · 预渲染 = 图是提前画好的（省 15~30ms）
         * · 预存   = 发完先躺在固件里，由它掐点上屏（传输抖动不影响准时）
         * · 偏差   = 目标时刻已经过去/还没到多少（负数 = 还有富余）
         *   **这一项是判断"到底准不准"的唯一读数**：以前只能看串口。 */
        val skew = if (showAtMs > 0L) {
            val d = System.currentTimeMillis() - showAtMs
            if (d >= 0) " / 晚 ${d}ms" else " / 富余 ${-d}ms"
        } else {
            ""
        }
        _lastEvent.value = "歌词已上屏（${bmp.w}×${bmp.h} / ${data.size} 字节 / $seq 片 / ${ms}ms" +
            (if (fromCache) " / 预渲染" else "") +
            (if (hold > 0) " / 预存 ${hold}ms" else "") + skew + "）"
        return true
    }

    /**
     * 写一帧，失败就递增退避重试。
     *
     * ── 退避窗口为什么必须是 300ms 而不是 60ms（2026-11-18 实机现象）──────
     * 原来只有 20/40/60 三次、累计 60ms。**静默一段时间之后**（歌词不变，只有
     * 3 秒一帧的状态帧在跑），Android 把连接间隔放大到 30~50ms，此时一个
     * no-response 写要等一个连接事件才释放 GATT 槽位 —— 三次重试全落在同一个
     * 连接事件里，必然全 BUSY，整句歌词被吃掉。这就是"安静一会儿再变化就报
     * 链路忙"的成因。
     *
     * 现在 20/40/80/160/240，尝试时刻约 0 / 20 / 60 / 140 / 300ms，够跨两三个
     * 连接事件。正常情况第一次就成功，不增加任何延迟。
     */
    private suspend fun send(bytes: ByteArray): Boolean {
        var backoff = 20L
        repeat(5) {
            if (BleManager.sendMediaReport(bytes)) return true
            sendRetries++
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(240L)
        }
        return false
    }

    /**
     * 发一片文字数据。**退避策略和普通帧不同**，这是同步率的第二个大头。
     *
     * `send()` 的 20/40/80/160/240 是为"单帧"设计的：安静一阵之后连接间隔会被
     * Android 放大到 30~50ms，一次写要等一个连接事件才释放 ATT 槽位，所以要能
     * 跨过好几个事件。但**分片是流水线**：一张 8KB 图 34 片，每片都按 20ms 起步
     * 退避，白扔的时间就是 700ms —— 比整张图的传输还长。
     *
     * ATT 槽位的"忙"实际只持续到下一个连接事件（实测 9~11ms），所以这里
     * 2ms 探一次、最多 6 次（≈12ms）就能挤进去；真的挤不进去（链路被别的
     * 连接/WiFi 占住）才交给 `send()` 的长退避兜底。
     */
    private suspend fun sendChunk(bytes: ByteArray): Boolean {
        if (BleManager.sendMediaReport(bytes)) return true
        repeat(6) {
            delay(2L)
            if (BleManager.sendMediaReport(bytes)) return true
        }
        return send(bytes)
    }

    /**
     * 把连接间隔压到最小，并把"空闲回落"的计时重置。
     *
     * 每次要发图文时调一遍：连续歌词时它不断把回落计时往后推，链路始终保持
     * 高优先级；停下来 4 秒才回 BALANCED。`highPriority` 标志保证两次回落之间
     * 只请求一次参数更新。
     */
    private fun bumpPriority() {
        if (!highPriority) {
            highPriority = true
            BleManager.requestHighPriority()
        }
        priorityJob?.cancel()
        priorityJob = scope.launch {
            delay(PRIORITY_IDLE_MS)
            if (highPriority) {
                highPriority = false
                BleManager.requestBalancedPriority()
            }
        }
    }

    // ============================ 下行：命令 ============================

    /**
     * 处理电脑发来的一条命令（清单 C2）。
     *
     * 只做"翻译 + 执行 + 立刻回一帧状态"。**不做缓存重放**：
     * 命令是即时意图，断线期间攒下来的"下一曲"在重连后一起执行只会让人莫名其妙
     * （清单 C4 的结论，这里照做）。
     */
    private fun handleEvent(bytes: ByteArray) {
        val cmd = MediaProtocol.decodeCmd(bytes)
        if (cmd == null) {
            _lastEvent.value = "丢弃无法识别的命令帧（${bytes.size} 字节）"
            return
        }
        /* 固件能力通告：只记下来，**不回执、不占事件行**。
         * 它每次订阅 EVENT 都会来一帧，回报状态是纯浪费；
         * 而"收到过能力帧"本身就是新固件的证据，见 [canHoldText]。
         * 位图本身在 [MediaServiceHandler] 收字节时就存好了，这里只管提示。 */
        if (cmd.opcode == MediaProtocol.OP_CAPS) {
            val caps = MediaServiceHandler.firmwareCaps.value
            /* 只在能力**变化**时说一句：这帧每次订阅 EVENT 都会来，
             * 每次都报会把真正有用的"已上屏"日志顶掉。 */
            if (caps != announcedCaps) {
                announcedCaps = caps
                _lastEvent.value = if (canHoldText) {
                    "固件支持歌词预存，换句由设备本地触发"
                } else {
                    "固件未上报预存能力，歌词按原方式推送"
                }
            }
            return
        }
        val ok = when (cmd.opcode) {
            MediaProtocol.OP_PLAY_PAUSE -> NowPlayingBridge.togglePlayPause()
            MediaProtocol.OP_NEXT -> NowPlayingBridge.next()
            MediaProtocol.OP_PREV -> NowPlayingBridge.previous()
            MediaProtocol.OP_VOLUME_UP -> NowPlayingBridge.volumeUp()
            MediaProtocol.OP_VOLUME_DOWN -> NowPlayingBridge.volumeDown()
            MediaProtocol.OP_STOP -> NowPlayingBridge.stopPlayback()
            MediaProtocol.OP_MUTE -> NowPlayingBridge.setMute(cmd.muteOn)
            MediaProtocol.OP_SEEK_TO -> NowPlayingBridge.seekTo(cmd.seekMs)
            MediaProtocol.OP_REQUEST_STATE -> true
            MediaProtocol.OP_RESEND_ART -> {
                // 固件那边上一张封面没接住（通常是开机时 TLS 占满内部堆）。只清封面
                // 指纹让它重发一次；**不动标题指纹** —— 文字位图没丢，别跟着白传 10 KB。
                // 封面缓存的 JPEG 保留，重发不必再编一遍。
                lastCoverKey = ""
                maybeSendArt(NowPlayingBridge.state.value)
                true
            }
            else -> false
        }
        _lastCommand.value = "${cmd.label()}${if (ok) "" else "（未执行）"} seq=${cmd.seq}"
        Log.d(TAG, "命令 ${cmd.label()} ok=$ok")

        // 回执：用**同一条 seq** 回一帧，电脑端靠它对上"这条命令生效了"。
        // 播放器的状态回调可能晚几帧，所以先按当前状态回，稍后状态变化还会再补一帧。
        report(cmd.seq)
    }
}
