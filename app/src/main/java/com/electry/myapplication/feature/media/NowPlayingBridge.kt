package com.electry.myapplication.feature.media

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/**
 * 一次"正在播放"的完整快照。
 *
 * 所有字段都是**当下这一刻**的值，由 [NowPlayingBridge.publish] 统一产出。
 * 界面和上报都只读这一个对象，不要再各自去问 MediaController —— 那会让
 * "界面显示暂停、上报出去是播放"这种不一致反复出现。
 */
@Immutable
data class NowPlayingState(
    /** 是否抓到了可用的媒体会话 */
    val hasSession: Boolean = false,
    /** 会话所属应用包名 */
    val packageName: String = "",
    /** 该应用对用户显示的名字（QQ音乐 / 网易云音乐 …） */
    val appLabel: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    /**
     * **当前这一句歌词**（由整篇 LRC + 播放进度在本地算出，见 [Lyrics]）。
     *
     * 空串有两种含义：① 本曲没拿到整篇歌词（[hasLyric] = false）；
     * ② 拿到了，但当前正处在**前奏/间奏**（那一行本来就是空的）。
     * 调用方用 [hasLyric] 区分，不要只看空串。
     */
    val lyric: String = "",
    /**
     * 本曲是否拿到了**整篇带时间轴**的歌词。
     *
     * 这是 2026-11-19 那次修复的核心：以前"屏上有没有歌词"完全取决于播放器
     * 是否把当前句写进 `METADATA_KEY_TITLE`；新版 QQ 音乐等改成把整篇 LRC 放进
     * 自定义字段（`android.media.metadata.LYRIC`），`TITLE` 只是歌名 ——
     * 于是屏上永远是一行固定歌名。现在改成"自己读整篇 + 自己按进度取句"，
     * 播放器给什么键名都不影响。
     */
    val hasLyric: Boolean = false,
    /**
     * 这行歌词的**来源**：`""` 没有 / `"播放器"` / `"汽水"` / `"酷狗"`。
     *
     * 只给事件行用：用户需要一眼分清"是播放器自己给的"还是"App 联网找回来的" ——
     * 后者一旦失败，最该做的事是检查网络，而不是去播放器里翻开关。
     */
    val lyricFrom: String = "",
    /**
     * 是否正在为**这一首**联网找歌词。
     *
     * 它不是"状态"而是"进度提示"：接口往返 1~3 秒，这段空窗里屏上只有歌名，
     * 不告诉用户就会以为坏了。见 `MediaRepository.maybeSendText` 的提示逻辑。
     */
    val lyricLoading: Boolean = false,
    /** 总时长，0 = 未知（直播/播客常见） */
    val durationMs: Long = 0L,
    /** 播放位置，已按 playbackSpeed 插值到"现在" */
    val positionMs: Long = 0L,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val canPlayPause: Boolean = false,
    val canNext: Boolean = false,
    val canPrev: Boolean = false,
    val canSeek: Boolean = false,
    /** 封面位图；null = 三级兜底全落空，界面显示占位图 */
    val art: Bitmap? = null,
    /**
     * 这张 [art] 属于哪一首的指纹（**不含标题**，见 [NowPlayingBridge.artSourceKeyOf]）。
     *
     * **空串 = 这张图不是当前这首的**：切歌瞬间新图还在后台解码，[art] 里仍是上一首，
     * 那是为了让界面不闪成占位图才留着的。中继端只认非空 [artKey]，
     * 绝不会把上一首的封面当新歌推给设备 —— 这是「切歌时屏上还是旧封面」的修复点。
     */
    val artKey: String = "",
    /**
     * 封面位图的**代次**：[art] 每换成一个新的 Bitmap 对象就 +1（同曲内也会变）。
     *
     * 为什么 [artKey] 不够：切歌瞬间取到的图可能是上一首的，一秒后复核拿到
     * 真正的新图，这时**源指纹（artKey）并没有变**——变的只是位图本身。
     * 中继端若只按 artKey 去重，就会认定"这张已经发过"，屏上永远停在旧图。
     * 把代次拼进去，图一换就必然重发。0 = 当前这张不是"就位"的封面。
     */
    val artSerial: Int = 0,
    val updatedAt: Long = 0L,
) {
    /**
     * 有会话、也有可展示的内容（只报个"在播放"但没标题的也算没内容）。
     *
     * `hasLyric` 也算内容：极少数播放器只给歌词、标题和歌手都空着 ——
     * 这时"没有标题"不代表屏幕上没东西可写。
     */
    val hasContent: Boolean
        get() = hasSession && (title.isNotEmpty() || artist.isNotEmpty() || hasLyric)

    /**
     * **设备屏上该显示的那一行**：有歌词就用当前句，否则退回标题。
     *
     * 这是唯一被允许决定"屏上写什么"的地方 —— 中继、界面预览、日志都读它，
     * 别再各自 `if (lyric.isNotEmpty()) ... else title` 地拼一遍：
     * 那种写法一定会有一处忘记处理"间奏返回空串"，于是间奏时屏上突然跳回歌名。
     *
     * **[lyric] 为空但 [hasLyric] 为真**（前奏/间奏那一行本来就是空的）时同样回落到
     * 标题，而不是留空。留空有两个后果，都很难看：
     *   · 切歌后前奏的十几秒里，屏上挂着**上一首最后一句**（内容完全是错的）；
     *   · 间奏时段屏幕一片黑，像是链路断了。
     * 显示歌名至少是"这首歌正在放"，信息永远正确。
     */
    val line: String get() = if (hasLyric && lyric.isNotEmpty()) lyric else title

    /** 进度比例 0~1，时长未知时给 0 */
    val progress: Float
        get() = if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

/** 供"媒体来源"下拉选择用的一条记录 */
@Immutable
data class MediaAppEntry(
    val packageName: String,
    val label: String,
    val playing: Boolean,
)

/**
 * 全局媒体桥：读任意播放器的会话、控制它、拿封面。
 *
 * ── 设计要点 ───────────────────────────────────────────────────────────────
 * 1. **单一数据源**：对外只暴露 [state] 一个 StateFlow。会话变化 → 读一次 →
 *    产出快照。界面、上报、前台服务全读它，互不重复查询。
 * 2. **自动选会话**：手机上常同时存在多个会话（微信语音条、系统媒体、音乐 App）。
 *    每次刷新都挑"正在播放的那个"，其次挑"有 metadata 的那个"，最后取列表第一个。
 *    没有"锁定某个 App"的选项（曾经的 `pinnedPackage` 已删除）。
 * 3. **封面三级兜底**（清单第四块 A3）：
 *    ① ART / ALBUM_ART 位图 → ② ART_URI / ALBUM_ART_URI 从 ContentResolver 解码
 *    → ③ 通知的 largeIcon（[NowPlayingListenerService] 缓存）。
 *    解码在后台单线程做，绝不阻塞主线程（一张 3000×3000 的封面够卡两帧）。
 * 4. **进度要自己插值**：PlaybackState 只带"上一次更新时的位置"，不随时间走。
 *    不插值的话进度条会一秒跳一次或者干脆不动。见 [positionOf]。
 */
object NowPlayingBridge {
    private const val TAG = "NowPlayingBridge"

    /** 封面解码上限（像素）。屏上最大显示约 200dp 见方，512 足够且只占 1MB 内存 */
    private const val ART_MAX_PX = 512

    /** 解码失败后多久允许再试。既不放弃"播放器晚一点才给图"，也不每秒解一张大图 */
    private const val ART_RETRY_MS = 3_000L

    /**
     * 文本兜底：同一首歌里至少见过几个**不同**的候选才认它是歌词。
     *
     * 3 是个有依据的下限：静态文案（歌名 / `歌名 - 歌手` / "正在播放"）在一首歌里
     * 只会有 1~2 种取值，永远攒不到 3；而正常歌词在 10~20 秒内就能攒够。
     */
    private const val TEXT_MIN_DISTINCT = 3

    /**
     * 从任意字符串里捞"曲目 id"（`track_id=123...` / `trackId=123...`）。
     *
     * 有的播放器把分享链接或自定义串塞进语义不明的字段，直接当 id 用会请求失败；
     * 捞一次再校验长度，比全量当 id 试要稳。
     */
    private val ID_IN_TEXT = Regex("""(?:track_id|trackId|trackid|songid|song_id)[=:](\d{15,20})""")

    /**
     * "整值就是一个曲目 id"的三种形态：纯数字（汽水/网易云/酷我）、32 位 hash（酷狗）、
     * 14 位 songmid（QQ，恒以 `00` 开头）。
     *
     * 刻意收紧成这三个形状而不是"任意字母数字串"：英文歌名本身就是一串字母，
     * 放宽会把歌名当成 id 发出去，白白多一次请求。
     */
    private val ID_SHAPE = Regex("""(?:\d{5,24}|[0-9a-fA-F]{32}|00[0-9A-Za-z]{12})""")

    /** 时间码 / 播放进度：`01:23`、`1:23:45` 这类，一定不是歌词 */
    private val TIME_CODE = Regex("""\d{1,3}:\d{2}""")

    /**
     * 在途标志的**看门狗**上限，不是重试间隔。
     *
     * 正常解码 50~300ms 就会回调把 [artInFlight] 清掉；超过这个时长还没回来，
     * 说明那次请求丢了（线程池异常 / 进程被冻结），强制放行允许重发。
     *
     * **它曾经被当成"重试间隔"用**（`now - artRequestAt < ART_INFLIGHT_MS`），
     * 于是每次失败都要干等 5 秒，切歌后失败 3~4 次就是 18 秒 —— 见 2026-11-18 的修复。
     */
    private const val ART_INFLIGHT_MS = 5_000L

    /**
     * 判断"通知里的大图标是不是这一首的"时给的宽容量。
     *
     * 播放器刷新通知和更新 mediaSession 的先后顺序并不统一：有的先换通知再换
     * metadata。留 1.5 秒的余地，既容得下这个顺序差，又能把"几分钟前那张通知的图"
     * 明确判成上一首的 —— 那正是切歌后封面迟迟不换的另一个来源。
     */
    private const val ART_ICON_SLACK_MS = 1_500L

    /**
     * 切歌后允许**沿用上一首封面**的时长上限。
     *
     * 切歌瞬间新图还在解码，界面沿用旧图比闪成占位图好（见 [publish]）。
     * 但"沿用"必须有时限：如果播放器一直不给新图，界面就会长时间**理直气壮地
     * 显示错误封面** —— 用户 2026-11-19 报的"多次切歌后 App 封面还是错的"，
     * 观感上就是这一条。超过这个时长仍没取到，就退回占位图，宁缺毋滥。
     */
    private const val ART_CARRY_MAX_MS = 2_500L

    /**
     * 切歌后要复核几次。
     *
     * 播放器换曲的顺序并不统一：常见的是**先更新标题、几百毫秒后才换 ART 位图**。
     * 我们在 `onMetadataChanged` 一响就取图，拿到的往往是上一首那张，而
     * `artReadyKey` 已经记成新曲目 —— 于是这张错图被当成"已就位"永久锁定，
     * 后面每次 `ensureArt` 都在第一道判断就返回，**整首歌都不会再取图**。
     *
     * 复核就是给这个窗口留的退路：**发现图没变**时再解 4 次，节奏
     * 550 / 1450 / 2350 / 3250ms —— 有的播放器换图要两三秒，且换完不再发
     * onMetadataChanged，只能靠这几趟定时复核撞上。
     * 代价：每首歌最多多解 4 次图（几十毫秒/次，后台线程），无额外传输。
     */
    private const val ART_VERIFY_TRIES = 4

    private lateinit var appContext: Context
    private var initialized = false

    private val handler = Handler(Looper.getMainLooper())
    private val artExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "nowplaying-art").apply { isDaemon = true }
    }

    private var sessionManager: MediaSessionManager? = null
    private var audioManager: AudioManager? = null

    // ---- 对外状态 ----
    private val _state = MutableStateFlow(NowPlayingState())
    val state: StateFlow<NowPlayingState> = _state.asStateFlow()

    /** 当前所有活动会话（给"媒体来源"下拉用） */
    private val _apps = MutableStateFlow<List<MediaAppEntry>>(emptyList())
    val apps: StateFlow<List<MediaAppEntry>> = _apps.asStateFlow()

    /** 通知使用权是否已授予。false 时 getActiveSessions 会抛 SecurityException */
    private val _accessGranted = MutableStateFlow(false)
    val accessGranted: StateFlow<Boolean> = _accessGranted.asStateFlow()

    /** 会话列表本身失败的原因（空串 = 正常），只用于界面提示 */
    private val _error = MutableStateFlow("")
    val error: StateFlow<String> = _error.asStateFlow()

    /** 当前选中的会话；由 [pickTarget] 每次刷新时自动挑，不支持锁定 */
    private var current: MediaController? = null

    /** 上次主动重选的时刻（`elapsedRealtime` 口径），见 [maybeRecheckTarget] */
    @Volatile private var lastRecheckAt = 0L

    /** 正在重选，用来切断 refresh → publish → refresh 的回路 */
    @Volatile private var rechecking = false

    /**
     * 主动重选的间隔。1.5 秒是"人按完播放键到屏上出字"的耐心上限：
     * 再长用户会以为又卡住了，再短只是多问系统几次。
     */
    private val RECHECK_INTERVAL_MS = 1_500L
    private var listening = false

    /* ── 两个"想不想要"的开关，必须分开记 ────────────────────────────────────
     * 会想要媒体数据的场景有两个，彼此独立：
     *   ① 用户正在看着媒体页（离开页面就不需要了，省电）；
     *   ② 中继服务在跑（页面关掉了照样要，否则锁屏后电脑按热键没反应）。
     * 早先只有一个开关，结果是"从媒体页切走 → 中继当场失聪"。
     * 现在两个都置 false 才真正停，见 [reconcile]。 */
    private var uiVisible = false
    private var relayActive = false

    /** 封面加载的代际号：切换歌曲后，晚到的旧图不许覆盖新图 */
    private var artGeneration = 0

    /**
     * 正在请求 / 已就位的封面**源指纹**（不含标题）。
     *
     * 以前这里只有一个 `artKey` 字符串当"上次读过的曲目"，加载完成后再靠
     * `s.title != title` 判断这张图还配不配 —— 但很多播放器把**逐句歌词**写进
     * title，解码那 100~300ms 里歌词一变，整张新封面就被丢弃，而 artKey 已经记下，
     * 于是**整首歌都停在上一首的封面上**。现在拆成三个量，各管一件事。
     */
    private var artSourceKey: String? = null

    /** 已就位的封面位图，以及它对应的源指纹（两者必须成对更新） */
    private var artBitmap: Bitmap? = null
    private var artReadyKey: String = ""

    /**
     * 位图代次：每成功换成一张新位图就 +1（见 [NowPlayingState.artSerial]）。
     * **故意不在 [clearArt] 里归零** —— 归零会让中继端 "key#serial" 的去重键
     * 倒回用过的值，那张图就再也发不出去了。
     */
    private var artSerial = 0

    /**
     * 切歌后的复核额度（[ART_VERIFY_TRIES] 起算，用一次减一）。
     *
     * 存在的唯一原因：播放器"先换标题、后换封面"的那几百毫秒里，我们会把
     * 上一首的图当成新歌的图锁死。复核让 `artReadyKey == key` 不再是"永远
     * 不再取图"的铁律 —— 详见 [ensureArt]。
     */
    private var artVerifyLeft = 0

    /** 下一次复核的最早时刻（切歌后 550ms / 900ms），避免三次连发把线程占满 */
    private var artVerifyAt = 0L

    /** 上次发起解码的时刻（只用于日志里算耗时） */
    private var artRequestAt = 0L

    /**
     * 是否**真的**还在解码。
     *
     * 以前没有这个标志，`ensureArt` 用 `now - artRequestAt < ART_INFLIGHT_MS(5s)`
     * 代替"在途判断"—— 但解码通常几十到几百毫秒就结束，失败之后这个条件仍在
     * 生效，于是**每次失败都要干等 5 秒**才重试。切歌后连着失败 3 次就是 18 秒，
     * 正是用户 2026-11-18 报的"封面偶尔晚 18 秒才换"。
     */
    private var artInFlight = false

    /** 上次解码失败的指纹与时刻：失败后 [artRetryDelayMs] 内不重试，免得每秒解一张大图 */
    private var artFailKey: String = ""
    private var artFailAt = 0L

    /**
     * 连续失败次数。**切歌后的头两次要抢时间**（屏上正停在上一首的封面），
     * 间隔 400ms / 1.2s，之后才退回 3 秒的常规退避。
     */
    private var artFailCount = 0

    /** 曲目切换的时刻。用来判断"通知里的大图标是不是换歌之后才发的" */
    private var artKeyChangedAt = 0L

    // ── 整篇歌词（见 [Lyrics]）─────────────────────────────────────────────
    /** 上次嗅到的 LRC 原文。原样比较，变了才重新解析 —— publish 每秒都会跑 */
    private var lyricRaw: String = ""
    /**
     * 解析结果（按时间升序，已去重）。空表 = 这首歌拿不到整篇歌词。
     *
     * `@Volatile`：写发生在主线程的 [publish]，读却来自中继的调度协程
     * （见 `MediaRepository.lyricLoop`）。不加的话那边可能读到"旧的表 +
     * 新的曲目键"，调度器就会拿着上一首的歌词去找时间点。
     */
    @Volatile
    private var lyricLines: List<LyricLine> = emptyList()

    /**
     * [lyricLines] 属于哪一首（见 [trackKeyOf]）。
     *
     * ── 为什么必须记这个（2026-11-19）────────────────────────────────────────
     * 调度器每 60ms 读一次"曲目键 + 歌词"，而 `publish()` 只在播放器回调时
     * 才更新歌词。切歌那一刻两者会短暂不同步：曲目键已经是新的、歌词还是上一首的
     * —— 调度器拿新歌的进度去查上一首的时间轴，就会把上一首某一句贴到新歌开头，
     * 然后才被下一轮纠正。屏幕上就是"切歌时闪一下莫名其妙的词"。
     *
     * 有了这个对照，[currentLyricSnapshot] 在不一致时直接返回空表：
     * 宁可这一个 tick 不发，也不要发错。
     */
    @Volatile
    private var lyricLinesTrack: String = ""

    private val labelCache = HashMap<String, String>()

    fun init(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        sessionManager = runCatching {
            appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        }.getOrNull()
        audioManager = runCatching {
            appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull()
        _accessGranted.value = checkAccess()
        initialized = true
    }

    // ============================ 权限 ============================

    /** 系统里"通知使用权"是否给了本应用（API 27+ 直接可查，不用反射） */
    fun checkAccess(): Boolean {
        if (!::appContext.isInitialized) return false
        return runCatching {
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE)
                as? android.app.NotificationManager ?: return@runCatching false
            nm.isNotificationListenerAccessGranted(NowPlayingListenerService.componentName(appContext))
        }.getOrDefault(false)
    }

    /** 跳系统「通知使用权」列表页。用户手动授权后回到界面 [start] 会自动接上 */
    fun openAccessSettings() {
        if (!::appContext.isInitialized) return
        runCatching {
            appContext.startActivity(
                android.content.Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure { Log.w(TAG, "打不开通知使用权设置: ${it.message}") }
    }

    /** 服务连接/断开、或界面从设置页返回时调，重新探测一次授权状态 */
    fun onAccessMaybeChanged() {
        if (!::appContext.isInitialized) return
        val granted = checkAccess()
        if (granted == _accessGranted.value) {
            // 权限没变，但会话可能刚被系统重建过，顺手刷一次
            refresh()
            return
        }
        _accessGranted.value = granted
        if (granted) reconcile() else stopListening()
    }

    // ============================ 生命周期 ============================

    /** 媒体页是否可见。页面 onDispose（或切走）时传 false */
    fun setUiVisible(visible: Boolean) {
        if (uiVisible == visible) return
        uiVisible = visible
        reconcile()
    }

    /** 中继是否在跑。由 [MediaRepository] 在中继启停时调 */
    fun setRelayActive(active: Boolean) {
        if (relayActive == active) return
        relayActive = active
        reconcile()
    }

    /** 两个开关任一为真就开始跟进；都关掉才停 */
    private fun reconcile() {
        if (uiVisible || relayActive) startListening() else stopListening()
    }

    /**
     * 开始跟进会话（内部实现，只由 [reconcile] 调）。
     *
     * 幂等：重复调用不会重复注册监听。
     */
    private fun startListening() {
        if (!::appContext.isInitialized) return
        if (!checkAccess()) {
            _accessGranted.value = false
            return
        }
        _accessGranted.value = true
        val sm = sessionManager ?: return
        if (!listening) {
            // 系统在会话增减时回调。传 handler 是为了统一在主线程处理，
            // 否则回调可能落在 binder 线程，而下面要写 StateFlow + 碰 Bitmap。
            runCatching {
                sm.addOnActiveSessionsChangedListener(activeListener, NowPlayingListenerService.componentName(appContext), handler)
                listening = true
            }.onFailure {
                Log.w(TAG, "注册会话监听失败: ${it.message}")
                _error.value = "会话监听注册失败：${it.message ?: "未知"}"
            }
        }
        refresh()
    }

    /** 停止跟进：注销监听、断开当前会话回调，状态清空（界面据此回到空态） */
    private fun stopListening() {
        val sm = sessionManager
        if (listening && sm != null) {
            runCatching { sm.removeOnActiveSessionsChangedListener(activeListener) }
            listening = false
        }
        detachCurrent()
        current = null
        artGeneration++
        clearArt()
        _apps.value = emptyList()
        _state.value = NowPlayingState()
        _error.value = ""
    }

    /** 供界面直接查"现在该不该开始跟"（不改变状态） */
    val wantedByUiOrRelay: Boolean get() = uiVisible || relayActive

    // ============================ 会话跟进 ============================

    private val activeListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        applySessions(controllers.orEmpty())
    }

    /** 主动重读一次会话列表（不依赖系统回调） */
    fun refresh() {
        if (!::appContext.isInitialized) return
        if (!checkAccess()) {
            _accessGranted.value = false
            return
        }
        _accessGranted.value = true
        val sm = sessionManager ?: return
        val list = runCatching {
            sm.getActiveSessions(NowPlayingListenerService.componentName(appContext))
        }.onFailure {
            Log.w(TAG, "读取活动会话失败: ${it.message}")
            _error.value = "读取播放会话失败：${it.message ?: "未知"}"
            _accessGranted.value = false
        }.getOrNull() ?: return
        _error.value = ""
        applySessions(list)
    }

    /**
     * 会话列表变了：重建下拉列表 → 选目标 → 挂回调 → 出快照。
     *
     * 注意 `getActiveSessions` 返回的顺序本身就是"系统认为的优先级"（最近活跃在前），
     * 但那个顺序在部分 ROM 上并不稳定，所以自动模式还是自己判一次"谁在播放"。
     */
    private fun applySessions(list: List<MediaController>) {
        /* 系统交给我们的都是**媒体会话**，所以这一批包名就是权威的"这是播放器"名单。
         * 转给通知监听那边，让它放行这些应用的通知（并且补扫一次已挂的通知）——
         * 这是白名单之外唯一的放行路径，不认识的播放器全靠这里学会。
         * 见 NowPlayingListenerService.isKnownMediaPackage 的说明。 */
        for (c in list) NowPlayingListenerService.noteMediaPackage(c.packageName)

        val entries = list.map {
            MediaAppEntry(
                packageName = it.packageName,
                label = labelOf(it.packageName),
                playing = it.playbackState?.state == PlaybackState.STATE_PLAYING,
            )
        }.distinctBy { it.packageName }
        _apps.value = entries

        val target = pickTarget(list)
        if (target?.sessionToken != current?.sessionToken) {
            detachCurrent()
            current = target
            attachCurrent()
        }
        publish()
    }

    private fun pickTarget(list: List<MediaController>): MediaController? {
        if (list.isEmpty()) return null
        /* 只做自动挑选，优先级三层：
         * ① 正在播放的 —— 唯一"用户正听着"的判据；
         * ② **还没轮到谁播放时，停在当前这个**。不加这一层，暂停态下会按
         *    "有 metadata 的第一个"去挑，而 `getActiveSessions` 的顺序在部分 ROM
         *    上每次都不一样 —— 两个播放器都暂停时，画面就会在它们之间来回跳。
         *    暂停也是一种状态，不该因为"列表顺序变了"就换台。
         * ③ 兜底：有 metadata 的 > 第一个。
         *
         * 曾经的"锁死某个 App"（`pinnedPackage`）2026-11-23 删除 —— 多会话时
         * 锁死的那个一旦暂停，人就会以为中继坏了。 */
        list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?.let { return it }
        val cur = current
        if (cur != null) {
            list.firstOrNull { it.sessionToken == cur.sessionToken }?.let { return it }
        }
        return list.firstOrNull { it.metadata != null }
            ?: list.first()
    }

    /**
     * 主动重选会话 —— 系统回调覆盖不到的那一种情况（2026-11-23 用户报的 bug）。
     *
     * [activeListener] 只在**活动会话列表**变化时触发。而"另一个播放器从暂停变
     * 播放"根本不改这个列表，于是：
     *
     *   汽水播放 → 暂停汽水 → 酷狗播另一首（列表变了，切到酷狗）→ 暂停酷狗 →
     *   回汽水按播放：**一次回调都没有**，`current` 还停在酷狗上。酷狗是暂停态，
     *   于是状态帧、封面、歌词全是酷狗最后那一刻的 —— 屏幕就一直写着酷狗那句。
     *
     * 只能主动问系统。为了不烧电，只在下面两条同时成立时才问：
     * ① 当前会话**不是**正在播放（正在播时屏上内容不会错，没必要问）；
     * ② 距上次问超过 [RECHECK_INTERVAL_MS]。
     *
     * 正常放歌时这里只花一次 `playbackState` 读取。
     */
    private fun maybeRecheckTarget() {
        if (!wantedByUiOrRelay) return
        /* refresh() 会绕回 publish()，没有这个闸就是无限递归 */
        if (rechecking) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRecheckAt < RECHECK_INTERVAL_MS) return
        lastRecheckAt = now
        /* 正在播就认为目标没错：真两个播放器同时出声时 pickTarget 也只会挑列表里
         * 第一个 PLAYING，每 1.5 秒重选一次只会让画面来回跳。 */
        val playing = runCatching { current?.playbackState?.state }.getOrNull() ==
            PlaybackState.STATE_PLAYING
        if (playing) return
        rechecking = true
        try {
            refresh()
        } finally {
            rechecking = false
        }
    }

    private fun attachCurrent() {
        val c = current ?: return
        runCatching { c.registerCallback(controllerCallback, handler) }
            .onFailure { Log.w(TAG, "注册会话回调失败: ${it.message}") }
    }

    private fun detachCurrent() {
        val c = current ?: return
        runCatching { c.unregisterCallback(controllerCallback) }
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()

        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()

        override fun onSessionDestroyed() {
            // 会话没了（播放器退出/被系统回收）：重新挑一个，别停在旧数据上
            refresh()
        }
    }

    // ============================ 出快照 ============================

    /**
     * 读一遍当前会话，产出快照。
     *
     * 每 500ms 由界面 ticker 调一次，让进度条走得平滑；会话/元数据变化时也调。
     * 便宜是硬要求：这里只读内存里的字段，唯一的重活（封面解码）走后台。
     */
    fun publish() {
        /* 先确认"跟的还是该跟的那个会话"。开销在正常播放时只有一次状态读取，
         * 详见 [maybeRecheckTarget] —— 不放在这里的后果是切回上一个播放器时
         * 屏上永远停在被切走的那个上。 */
        maybeRecheckTarget()
        val c = current
        if (c == null) {
            _state.value = NowPlayingState()
            return
        }
        val md = runCatching { c.metadata }.getOrNull()
        val pb = runCatching { c.playbackState }.getOrNull()

        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val album = md?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val duration = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val actions = pb?.actions ?: 0L

        val srcKey = artSourceKeyOf(c.packageName, md, title, artist, album, duration)
        ensureArt(md, c.packageName, srcKey)

        /* 位置必须**先算一次**：歌词取句和进度条用的是同一个"现在"。
         * 分两处各算一次的话，歌词会比进度条慢半拍（几百毫秒的抖动很常见）。 */
        val posMs = positionOf(pb, duration)

        /* ── 整篇歌词 ────────────────────────────────────────────────────────
         * 键名各家各写：`android.media.metadata.LYRIC`（QQ 音乐）、
         * `...LYRICS`（洛雪）、`...LYRICS_WHOLE`（荣耀）……所以不认键、只认内容，
         * 见 [collectLyricRaw]。原文没变就复用上次的解析结果 —— 每秒一次的
         * publish 不能每次都重解几百行。 */
        /* 会话 extras 只读一次，歌词嗅探和文本兜底共用：两次调用之间播放器可能
         * 又更新了一次，读两遍会得到两份不同的数据，判断就自相矛盾了。 */
        val sessionExtras = runCatching { c.extras }.getOrNull()
        val playerLyric = collectLyricRaw(
            md,
            sessionExtras,
            runCatching { pb?.extras }.getOrNull(),
        )
        /* 播放器给了整篇就不用联网；一个字段都没给才用**先前取回来的**那一篇。
         * 曲目键必须对得上 —— 切歌之后，上一首的歌词绝不能顶上来。 */
        val trackKey = trackKeyOf(c.packageName, title, artist, duration)
        val rawLyric = playerLyric.ifEmpty {
            if (sameTrack(onlineKey, trackKey)) onlineLrc else ""
        }
        if (rawLyric != lyricRaw ||
            (lyricLines.isNotEmpty() && trackIdentity(trackKey) != trackIdentity(lyricLinesTrack))
        ) {
            lyricRaw = rawLyric
            lyricLines = Lyrics.parse(rawLyric)
            /* 歌词和曲目键必须成对更新 —— 调度器靠这一对判断"这份词是不是当前这首的" */
            lyricLinesTrack = trackKey
        }
        /* 来源只影响事件行措辞，不参与判重；播放器给的永远优先 */
        lyricSrc = when {
            playerLyric.isNotEmpty() -> "播放器"
            rawLyric.isNotEmpty() -> onlineSource
            else -> ""
        }
        /* ── 归属校验：这套句子必须是**这一首**的 ─────────────────────────────
         * 上面那段只在"原文变了"或"归属不同"时才重算，绝大多数情况下够用。
         * 但切回上一个播放器时有条窄缝：`rawLyric` 恰好等于上一次的原串时不会
         * 重算，`lyricLines` 就还是**上一位**的句子表 —— 拿它按新曲目的进度取句，
         * 屏上会写出另一首歌的词（用户 2026-11-23 报的"回汽水后歌词卡在酷狗"，
         * 会话没切回来是主因，这里是第二道闸）。
         * 对不上就一律当"没有整篇"，退到文本兜底并重新取词 —— 顶多慢一秒，
         * 绝不会写错词。 */
        val ownLines = if (trackIdentity(trackKey) == trackIdentity(lyricLinesTrack)) {
            lyricLines
        } else {
            emptyList()
        }
        if (ownLines.isEmpty()) {
            maybeRequestOnline(trackKey, c.packageName, title, artist, duration, md, sessionExtras)
        }
        val lyricNow = Lyrics.lineAt(ownLines, posMs)
        /* 整篇歌词拿不到时才看文本候选（二级兜底，见 [pickTextLine]）。
         * 候选**不限于通知**：汽水音乐 / 酷狗系开了"车载蓝牙歌词"之后，有的版本
         * 改写的是显示字段（DISPLAY_TITLE / DISPLAY_SUBTITLE）而不是 TITLE。 */
        val textNow = if (ownLines.isEmpty()) {
            pickTextLine(
                textCandidates(md, sessionExtras, c.packageName),
                title, artist, album, srcKey,
            )
        } else {
            ""
        }

        val prev = _state.value
        /* 封面就位了吗？"就位"的判据是**位图与源指纹成对匹配**，不是猜。
         * 只有就位时才填 artKey —— 中继端据此决定推不推，所以
         * "新歌名 + 上一首封面"这种半成品状态绝不会被推给设备。 */
        val currentArt = artBitmap.takeIf { artReadyKey.isNotEmpty() && artReadyKey == srcKey }
        /* 没就位时 art 仍给上一张：界面不要闪成占位图；
         * 但换了 App 就必须清掉 —— 那已经不是同一首歌的封面了，留着是误导。
         *
         * **沿用有时限**（[ART_CARRY_MAX_MS]）：切歌后 2.5 秒还拿不到新图，
         * 就退回占位图。不加这道闸的话，"播放器始终不给新图"会让界面一直
         * 挂着一张属于**别的歌**的封面 —— 它看起来完全正常，所以最难发现，
         * 用户只能靠"这歌我听过、封面不对"来察觉。宁缺毋滥。 */
        val carryOk = prev.packageName == c.packageName &&
            (artKeyChangedAt <= 0L || System.currentTimeMillis() - artKeyChangedAt <= ART_CARRY_MAX_MS)
        val carriedArt = prev.art.takeIf { carryOk }

        _state.value = NowPlayingState(
            hasSession = true,
            packageName = c.packageName,
            appLabel = labelOf(c.packageName),
            title = title,
            artist = artist,
            album = album,
            durationMs = duration.coerceAtLeast(0L),
            positionMs = posMs,
            lyric = if (ownLines.isNotEmpty()) lyricNow else textNow,
            hasLyric = ownLines.isNotEmpty() || textNow.isNotEmpty(),
            lyricFrom = when {
                ownLines.isNotEmpty() -> lyricSrc
                textNow.isNotEmpty() -> "播放器"
                else -> ""
            },
            lyricLoading = sameTrack(onlineInFlightKey, trackKey) && !sameTrack(onlineKey, trackKey),
            playing = pb?.state == PlaybackState.STATE_PLAYING,
            buffering = pb?.state == PlaybackState.STATE_BUFFERING,
            canPlayPause = actions and PlaybackState.ACTION_PLAY_PAUSE != 0L ||
                actions and PlaybackState.ACTION_PLAY != 0L,
            canNext = actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L,
            canPrev = actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L,
            canSeek = actions and PlaybackState.ACTION_SEEK_TO != 0L && duration > 0L,
            art = currentArt ?: carriedArt,
            artKey = if (currentArt != null) srcKey else "",
            /* 只有"就位"的图才有代次；沿用的旧图不算（中继端据此不推） */
            artSerial = if (currentArt != null) artSerial else 0,
            updatedAt = System.currentTimeMillis(),
        )
    }

    /**
     * 位置插值。
     *
     * `PlaybackState.getPosition()` 是"上一次状态更新那一刻的位置"，之后不会自己增长。
     * 但 `getLastPositionUpdateTime()` 用的是 `SystemClock.elapsedRealtime()` 时基，
     * 所以只要按 playbackSpeed 补上这段时间差，就能得到"现在"的真实位置。
     * 不补的话：暂停/恢复、切歌、seek 之后进度条会明显错位。
     */
    private fun positionOf(pb: PlaybackState?, durationMs: Long): Long {
        if (pb == null) return 0L
        var pos = pb.position
        val speed = pb.playbackSpeed
        if (pb.state == PlaybackState.STATE_PLAYING && speed > 0f) {
            val delta = SystemClock.elapsedRealtime() - pb.lastPositionUpdateTime
            if (delta in 1..86_400_000L) pos += (delta * speed).toLong()
        }
        if (durationMs > 0L) pos = pos.coerceIn(0L, durationMs)
        return pos.coerceAtLeast(0L)
    }

    /**
     * 曲目身份键：换歌、换 App、同名不同版本（时长差 1 秒以上）都会变。
     *
     * 抽成一个函数是因为现在有**两处**要用：`publish` 里决定"要不要用缓存回来的
     * 联网歌词"，以及调度器判断"要不要清预渲染缓存"。两处各拼一遍字符串，
     * 改字段时必然漏掉一处，症状是切歌后缓存清不掉、屏上闪过上一首的词。
     */
    private fun trackKeyOf(pkg: String, title: String, artist: String, durationMs: Long): String =
        "$pkg|$title|$artist|${durationMs / 1000L}"

    /**
     * 曲目键的**身份部分**：去掉末尾的时长。
     *
     * ── 为什么归属判断要忽略时长（2026-11-23）──────────────────────────────
     * 归属键（[lyricLinesTrack]）原先整串比较，而它只在**歌词原文变化**时才刷新。
     * 播放器把 `METADATA_KEY_DURATION` 从 0 补成真实值（很常见：先发元数据、
     * 几百毫秒后才填时长）时，曲目键就变了 —— 原文没变，于是归属键永远停在旧值，
     * [currentLyricSnapshot] 从那一刻起**永久**认为"这份歌词不是当前曲目的"。
     *
     * 后果不是"少一句"，而是**整首歌都退回追句路径**：调度器看不到时间轴，
     * `hold` 恒为 0，预存完全失效，而屏上歌词却因为 `state.lyric` 走的是
     * [lyricLines] 直接取句，看起来完全正常 —— 这正是"所有歌词都不提前"的样子。
     *
     * 时长的差异已经在 [OnlineLyrics] 取词时校验过（±8 秒），这里只需要认
     * "是不是同一首歌"：包名 + 歌名 + 歌手，够了。
     */
    private fun trackIdentity(key: String): String = key.substringBeforeLast('|')

    /** 两个曲目键是不是同一首歌（忽略时长，见 [trackIdentity]）。任一为空则 false */
    private fun sameTrack(a: String, b: String): Boolean =
        a.isNotEmpty() && b.isNotEmpty() && trackIdentity(a) == trackIdentity(b)

    /**
     * 歌词链路体检位图，进 START 帧的诊断尾巴（见 `MediaProtocol.TEXT_START_DBG_LEN`）。
     *
     * `aim=n/a` 只说明"调度器拿到的歌词表是空的"，而空的原因有四五种，
     * 光看串口分不开。这一个字节把中间环节全暴露出来：
     *
     * | 位 | 含义 |
     * |----|------|
     * | 0  | 手里有歌词原文（`lyricRaw` 非空） |
     * | 1  | 原文解析出了句子（`Lyrics.parse` 非空） |
     * | 2  | 这份歌词算**当前曲目**的（归属键匹配） |
     * | 3  | 联网取回的那篇就是当前这首（`onlineKey` 命中） |
     * | 4-7| 本曲已尝试联网取词的次数（0~15） |
     *
     * 典型读数：
     * · `0x00` —— 一个字段都没拿到，取词也没成功；
     * · `0x01` —— 有原文但解析 0 句：**格式**问题（不是 LRC / 全是被过滤的标签）；
     * · `0x03` —— 有句子但归属不匹配：就是上面那个时长坑；
     * · `0x07` —— 一切正常，那 `aim=n/a` 只剩"还没轮到"这一种解释。
     */
    internal fun lyricDiag(): Int {
        val key = currentTrackKey()
        var v = 0
        if (lyricRaw.isNotEmpty()) v = v or 0x01
        if (lyricLines.isNotEmpty()) v = v or 0x02
        if (key.isNotEmpty() && trackIdentity(key) == trackIdentity(lyricLinesTrack)) v = v or 0x04
        if (sameTrack(key, onlineKey)) v = v or 0x08
        return v or (onlineTries.coerceIn(0, 15) shl 4)
    }

    // ── 给时间轴调度用的实时读数 ─────────────────────────────────────────────

    /**
     * 当下**精确**的播放位置（毫秒，含按 playbackSpeed 的插值）。
     *
     * 与 [NowPlayingState.positionMs] 唯一的区别是"新鲜程度"：后者是最近一次
     * [publish] 算出来的，最多可能差一秒（定时器每秒才跑一趟）。歌词调度需要
     * "就是现在"，所以每次自己重算。读一次 `playbackState` 只是本地 Binder 调用，
     * 60ms 一次的开销可以忽略。
     */
    fun currentPositionMs(): Long {
        val c = current ?: return 0L
        val pb = runCatching { c.playbackState }.getOrNull() ?: return 0L
        val dur = runCatching {
            c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)
        }.getOrNull() ?: 0L
        return positionOf(pb, dur)
    }

    /**
     * 当前曲目的整篇歌词（只读快照，按时间升序）。
     *
     * 空表 = 这首歌没有时间轴：可能是播放器没给、联网也没找到，或者只拿到
     * 一句句的文本。那种情况屏上写什么交给 [NowPlayingState.line] 那套兜底。
     */
    internal fun currentLyricLines(): List<LyricLine> = currentLyricSnapshot().second

    /**
     * 曲目键 + **属于这个曲目**的歌词，一次取出。
     *
     * 比"分别调 `currentTrackKey()` 和 `currentLyricLines()`"多一道归属校验：
     * 切歌瞬间 `publish()` 可能还没跑完，直接取会拿到"新曲目键 + 上一首的歌词"，
     * 调度器据此算出来的就是上一首某一句。不一致时这里给空表。
     */
    internal fun currentLyricSnapshot(): Pair<String, List<LyricLine>> {
        val key = currentTrackKey()
        /* 按**身份**比较（包名+歌名+歌手），不按时长：播放器把时长从 0 补成真实值
         * 时曲目键会变，而歌词原文没变 —— 整串比较会把这份歌词判给"上一首"，
         * 于是整首歌都退回追句路径。见 [trackIdentity]。 */
        val lines = if (key.isNotEmpty() && trackIdentity(key) == trackIdentity(lyricLinesTrack)) {
            lyricLines
        } else {
            emptyList()
        }
        return key to lines
    }

    /** 当前曲目键，见 [trackKeyOf]。没有会话时是空串 */
    fun currentTrackKey(): String {
        val c = current ?: return ""
        val md = runCatching { c.metadata }.getOrNull() ?: return ""
        return trackKeyOf(
            c.packageName,
            md.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            md.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            md.getLong(MediaMetadata.METADATA_KEY_DURATION),
        )
    }

    /**
     * 从会话里找出**整篇歌词**的原文（没有则返回空串）。
     *
     * ── 为什么不按固定键名取 ───────────────────────────────────────────────────
     * 因为没有统一键名。实测/社区已知至少有三种写法：
     *   · `android.media.metadata.LYRIC`       —— QQ 音乐（值是标准 LRC）
     *   · `android.media.metadata.LYRICS`      —— 洛雪音乐（需开"显示完整歌词"）
     *   · `android.honor.media.metadata.LYRICS_WHOLE` —— 荣耀系
     * 再加上 `MediaSession` 的 extras 里也可能塞一份（酷我等）。
     * 只要认键名，就等于给每个播放器写一条适配；换个版本号就又断了。
     *
     * 所以这里反过来：**把元数据里所有字符串值都过一遍，看哪一段本身长得像 LRC**
     * （见 [Lyrics.looksLikeLrc]），取最长的那个。键名随便改，内容不会变。
     *
     * 成本：一次 keySet 遍历 + 几次长度/字符预筛。`publish()` 每秒跑一两趟，
     * 常规播放器的元数据只有十几个键，可以忽略；真正做正则全扫的只有
     * **含 `[` 且足够长**的那几个值，通常就一个。
     */
    private fun collectLyricRaw(md: MediaMetadata?, vararg extras: android.os.Bundle?): String {
        var best = ""
        /* 只有一个候选时直接返回它，省掉逐条比较；同时保证"最长"这个选择
         * 不会因为遍历顺序不同而抖动（同一份数据每秒算出两个不同结果会让
         * 下游的指纹反复变化，白重发状态帧）。 */
        fun consider(s: String?) {
            if (s == null || s.length <= best.length) return
            if (!Lyrics.looksLikeLrc(s)) return
            best = s
        }
        if (md != null) {
            for (k in md.keySet()) {
                /* getString 在"键存在但值不是 String"时返回 null（或抛），逐个兜住：
                 * 元数据里还有 Bitmap / Rating / Long，不能让一个键把整趟扫描打断。 */
                consider(runCatching { md.getString(k) }.getOrNull())
            }
        }
        for (b in extras) {
            if (b == null) continue
            for (k in b.keySet()) {
                consider(runCatching { b.getString(k) }.getOrNull())
            }
        }
        return best
    }

    /**
     * 拼出"可能是歌词"的文本候选（按可信度排）。
     *
     * 顺序（见 [pickTextLine] 只取第一条通过过滤的）：
     *   ① `METADATA_KEY_DISPLAY_TITLE` / `DISPLAY_SUBTITLE` —— 播放器主动声明的"展示用"字段；
     *   ② 会话 extras 里的**短文本**（自定义键，汽水 / 酷狗系可能用这种）；
     *   ③ 通知的 `BIG_TEXT / TEXT / SUB_TEXT / TITLE`。
     *
     * 为什么三条都收：酷狗概念版（`com.kugou.android.lite`）和汽水音乐
     * （`com.luna.music`）的"车载蓝牙歌词"在不同版本上改写的位置并不一致 ——
     * 有的写 TITLE，有的写显示字段，有的只更新通知正文或自定义 extras。
     * **三条路同时留着**，用户那边只要任一条通了，屏上就有词，
     * 不需要我们按版本号去猜。
     */
    private fun textCandidates(md: MediaMetadata?, extras: android.os.Bundle?, pkg: String): List<String> {
        val out = ArrayList<String>(12)
        md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.let { out.add(it) }
        md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)?.let { out.add(it) }
        md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION)?.let { out.add(it) }

        /* 会话 extras 与元数据里的**所有**字符串值都收进来，不再按 key 名白名单。
         *
         * 为什么敢全收：真正的判据不是"这条像不像歌词"，而是**它会不会变**
         * （见 [pickTextLine]）—— 歌名、歌手、专辑、session 标识一辈子不变，
         * 永远选不上。再加上 [looksLikeLine] 挡掉纯数字/时间码/URL/JSON，
         * "播放位置每几秒变一次"这类字段也进不来。
         *
         * 之前按 `lyric`/`lrc` 白名单筛，问题就出在这里：汽水和酷狗的字段名
         * 根本不叫这个，白名单等于把两条可能的路都堵死了。 */
        if (extras != null) {
            for (k in extras.keySet().sorted()) {
                out.add(runCatching { extras.getString(k) }.getOrNull().orEmpty())
            }
        }
        if (md != null) {
            for (k in md.keySet().sorted()) {
                out.add(runCatching { md.getString(k) }.getOrNull().orEmpty())
            }
        }

        out.addAll(NowPlayingListenerService.notificationTexts(pkg))
        return out
    }

    // ── 文本兜底（第二级）─────────────────────────────────────────────────────

    /** 当前会话的键。换歌/换 App 时必须清空累计，见 [pickTextLine] */
    private var textSrcKey = ""

    /** 本会话里见过的、**可能是歌词**的文本候选。攒够 [TEXT_MIN_DISTINCT] 个才认 */
    private val textSeen = LinkedHashSet<String>()

    /** 最近一次判定为"当前句"的文本 */
    private var textLine = ""

    /** 上一版候选的全集。用来判断"这一版里哪一条**刚刚变过**" */
    private val textPrev = LinkedHashSet<String>()

    // ── 联网取词（见 [OnlineLyrics]）──────────────────────────────────────────

    /** 已经取回来的整篇 LRC */
    private var onlineLrc = ""

    /** 它属于哪一首（曲目键）。键不匹配就绝不能拿来用 */
    private var onlineKey = ""

    /** 它来自哪个接口，用于事件行（"汽水" / "酷狗"） */
    private var onlineSource = ""

    /** 正在为哪一首取词 / 取过几次 / 上次什么时候取的（失败退避） */
    private var onlineAskKey = ""
    private var onlineTries = 0
    private var onlineAskAt = 0L

    /**
     * **正在飞的那次请求属于哪一首**（空 = 没有在飞）。
     *
     * ── 原来是一个 `Boolean`，这是个真 bug（2026-11-19 用户报的"切歌后
     * 标题卡五秒才出歌词"）─────────────────────────────────────────────────
     * 旧写法 `if (onlineKey == trackKey || onlineInFlight) return`：
     * `onlineInFlight` 是**全局**的，上一首的请求还没回来时，新歌的取词请求
     * 直接被这行挡掉 —— 而上一首的请求可能正卡在"连接 4s + 读 5s"里，
     * `resolve()` 还会串行试好几家接口。等它彻底返回，下一轮 `publish()`
     * 才重新发起新歌的请求，再花 1~3 秒才有词。两个延迟叠起来正是那五秒。
     *
     * 现在按曲目键记账：**只有"同一首已经在飞"才跳过**，切歌立刻发起新的。
     */
    private var onlineInFlightKey = ""

    /** 这一行歌词的来源："播放器" / "汽水" / "酷狗"（空 = 没有歌词） */
    private var lyricSrc = ""

    /**
     * 播放器一个字段都没给时，去公开接口把整篇歌词找回来。
     *
     * ── 为什么要联网（2026-11-19）────────────────────────────────────────────
     * 汽水音乐 / 酷狗概念版的歌词开关默认关着，而且它们的歌词本来就从
     * **自己的私有接口**取 —— 指望它们写进系统媒体信息是碰运气。用户最初能
     * 看到歌词，只是那几首歌恰好走的是"当前句塞进 TITLE"的老路。
     * 现在补齐最后一环：**拿屏上已有的歌名+歌手+时长，自己把歌词找回来**。
     *
     * 约束：
     * · 每首歌最多两次（第一次可能是网络抖动），失败退避 8 秒；
     * · 只有"播放器没给整篇歌词"才会走这里 —— 播放器给了就一直用播放器的；
     * · 结果必须自证身份（歌名/歌手/时长三项校验，见 OnlineLyrics.sameSong），
     *   绝不把别的歌的歌词贴上来；
     * · **磁盘优先**：同名同歌手同时长的曲目以前取回过，就直接用磁盘上那一份，
     *   一次请求都不发（见 [MediaCache]）—— 暂停之后才开中继时网络往往根本不通。
     */
    private fun maybeRequestOnline(
        trackKey: String,
        pkg: String,
        title: String,
        artist: String,
        durationMs: Long,
        md: MediaMetadata?,
        extras: android.os.Bundle?,
    ) {
        /* 没有歌名无从查起。
         *
         * **没有歌手不再在这里挡掉**：磁盘缓存不需要歌手也能命中（那是上一轮
         * 已经校验过的成品），而"没歌手就不联网"这条判断由 [OnlineLyrics.fetch]
         * 在磁盘未命中之后执行 —— 两头都挡住的话，暂停后开中继这条路就没有出口。 */
        if (title.isEmpty()) return
        /* **只有同一首已经在飞才跳过** —— 旧写法用的是全局布尔，切歌后新曲目
         * 会被上一首那个卡住的请求挡住，见 [onlineInFlightKey]。 */
        if (sameTrack(onlineKey, trackKey) || sameTrack(onlineInFlightKey, trackKey)) return

        /* 换歌就把次数和退避一起清零：上一首的失败既不该连累这一首，
         * 更不该让这一首**等上一首的 8 秒退避走完**（那又是一处几秒的空窗）。 */
        if (!sameTrack(trackKey, onlineAskKey)) {
            onlineAskKey = trackKey
            onlineTries = 0
            onlineAskAt = 0L
        }
        if (onlineTries >= 2) return
        val now = System.currentTimeMillis()
        if (now - onlineAskAt < 8_000L) return
        onlineTries++
        onlineAskAt = now
        onlineInFlightKey = trackKey

        val ids = if (pkg == OnlineLyrics.PKG_SODA) idCandidates(md, extras) else emptyList()
        OnlineLyrics.fetch(ids, pkg, title, artist, durationMs) { hit ->
            handler.post {
                /* 只清"自己这次"的标志：期间可能已经有别的曲目在飞了，
                 * 无条件清空会让那一首的重复请求又发一遍 */
                if (sameTrack(onlineInFlightKey, trackKey)) onlineInFlightKey = ""
                /* 结果回来时可能已经切歌了：只认**发请求时那一首** */
                if (hit != null && sameTrack(onlineAskKey, trackKey)) {
                    onlineLrc = hit.lrc
                    onlineKey = trackKey
                    onlineSource = hit.source
                }
                publish()
            }
        }
    }

    /**
     * 收集"可能是曲目 id"的 15~20 位纯数字。
     *
     * 汽水的 SEO 接口只要 track_id，而系统媒体信息里唯一可能带它的地方是
     * `METADATA_KEY_MEDIA_ID`（各家播放器习惯填自己的曲目 id）；找不到就退回
     * 酷狗按歌名匹配 —— 所以**找不到 id 也不会没有歌词**，不必为此报错。
     */
    private fun idCandidates(md: MediaMetadata?, extras: android.os.Bundle?): List<String> {
        if (md == null && extras == null) return emptyList()
        val out = LinkedHashSet<String>(3)
        fun add(raw: String?) {
            if (out.size >= 4) return
            val t = raw?.trim().orEmpty()
            if (t.isEmpty() || t.length > 64) return
            /* ① 整个值就是一个 id 形态的 token（MEDIA_ID 绝大多数情况如此） */
            if (ID_SHAPE.matches(t)) {
                out.add(t)
                return
            }
            /* ② 藏在链接/自定义串里：`track_id=123…` 之类 */
            ID_IN_TEXT.find(t)?.let { out.add(it.groupValues[1]) }
        }
        add(md?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID))
        if (md != null) {
            for (k in md.keySet()) add(runCatching { md.getString(k) }.getOrNull())
        }
        if (extras != null) {
            for (k in extras.keySet()) add(runCatching { extras.getString(k) }.getOrNull())
        }
        return out.toList()
    }

    /**
     * 从"一堆候选文本"里猜出当前这一句（**只在拿不到整篇歌词时**才会被调用）。
     *
     * ── 为什么要这一级 ─────────────────────────────────────────────────────
     * 播放器给歌词的方式有三种，我们已经按可靠性从高到低铺了两条：
     *   ① 整篇 LRC（`LYRIC`/`LYRICS`/extras）→ 本地按进度算，最准；
     *   ② 当前句写进 `METADATA_KEY_TITLE` → 直接显示；
     *   ③ **当前句只写进别的地方**（通知文本、`DISPLAY_TITLE` 等）。
     * 少了 ③，"某些播放器一句歌词都没有"这类问题还会再出现一次。
     *
     * 候选范围是**调用方拼好的**，不限于通知 —— 汽水音乐、酷狗系在开了
     * "车载蓝牙歌词"后可能改写 metadata 的显示字段而不是 TITLE，
     * 所以 `DISPLAY_TITLE` / `DISPLAY_SUBTITLE` 也一并参与（见 publish）。
     *
     * ── 怎么避免把歌名当歌词 ────────────────────────────────────────────────
     * 光比字符串不够（通知标题常写成 `歌名 - 歌手`，跟 title 不相等）。所以加一道
     * **动态性判据**：同一首歌里必须见过 [TEXT_MIN_DISTINCT] 个不同的候选才启用。
     * 静态文案（歌名、`歌名 - 歌手`、"正在播放"）一首歌里只会出现一两次，
     * 攒不到 3 个；而歌词每几秒一句，十几秒就能过线。
     *
     * 代价是真·靠这条兜底的播放器上，**每首歌开头要等两三句**才出词 ——
     * 换来的是"绝不会把歌名滚动式地贴在屏上"。这个取舍是故意的：
     * 显示错误内容的成本，比晚十秒显示正确内容高得多。
     *
     * 会话键里带着曲目指纹，切歌即清空，所以上一首攒的候选不会漏到下一首。
     */
    private fun pickTextLine(
        candidates: List<String>,
        title: String,
        artist: String,
        album: String,
        sessionKey: String,
    ): String {
        if (sessionKey != textSrcKey) {
            textSrcKey = sessionKey
            textSeen.clear()
            textLine = ""
            /* 基线：这一版只记账、不参选。否则一上来"所有值都是新的"，
             * 会把某个静态文案（比如"Hi-Res"角标）当成第一句歌词。 */
            textPrev.clear()
            textPrev.addAll(candidates)
            return ""
        }
        if (candidates.isEmpty()) return textLine

        /* **只看"这一版里刚刚变过"的那几条**。
         *
         * 以前的写法是"按顺序取第一条通过过滤的候选"，只要第一个字段是一个
         * 静态非空文本（`DISPLAY_SUBTITLE` 常写"歌手 · 专辑"），它就会永远
         * 排在最前、永远被选中、永远不变化 —— 后面真正在滚的歌词一辈子
         * 轮不到。这就是"别的都正常、歌词永远是歌名"的直接原因。
         *
         * 改成按"变化"选：静止的文案永远选不上，滚动的那个会自己浮出来。 */
        val fresh = candidates.filter { it.isNotEmpty() && it !in textPrev }
        textPrev.clear()
        textPrev.addAll(candidates)

        for (raw in fresh) {
            val s = raw.trim()
            if (isIdentity(s, title, artist, album)) continue
            if (!looksLikeLine(s)) continue
            textLine = s
            /* 上限兜底：一首纯音乐可能几十分钟都在变，别让它无限涨 */
            if (textSeen.size < 64) textSeen.add(s)
            break
        }
        return if (textSeen.size >= TEXT_MIN_DISTINCT) textLine else ""
    }

    /** 和"这首歌的身份字段"相同、或是常见的 `歌名 - 歌手` 组合：一定不是歌词 */
    private fun isIdentity(s: String, title: String, artist: String, album: String): Boolean {
        if (s == title || s == artist || s == album) return true
        if (title.isEmpty() || artist.isEmpty()) return false
        return s == "$title - $artist" || s == "$artist - $title" ||
            s == "$title-$artist" || s == "$artist-$title" ||
            s == "$title/$artist" || s == "$artist/$title"
    }

    /**
     * 这条短文本像不像"一句歌词"。
     *
     * 这是"全量候选"能安全存在的前提 —— 会话 extras 里塞着播放位置、时间戳、
     * 码率、session 标识，它们同样**每几秒变一次**，光靠"会不会变"区分不了。
     * 规则里最有用的是两条：**必须含字母或汉字**（挡掉 `01:23`、`54%`、`123456`），
     * 以及**不能是时间码**。
     */
    private fun looksLikeLine(s: String): Boolean {
        if (s.length !in 2..60) return false
        if (s.indexOf('\n') >= 0) return false
        if (s.any { it.code < 0x20 }) return false
        if (s.startsWith("{") || s.startsWith("[") || s.startsWith("http")) return false
        if (s.none { it.isLetter() }) return false
        if (TIME_CODE.containsMatchIn(s)) return false
        return true
    }

    // ============================ 封面 ============================

    /**
     * 封面源指纹：判断"这张图属于哪一首"的唯一依据。
     *
     * 刻意**不含标题** —— 国内播放器常把当前这句歌词塞进 METADATA_KEY_TITLE，
     * 每 3~5 秒变一次。拿 title 当键等于每句歌词都判成"新歌"，封面会被反复
     * 重新解码、反复重发。
     *
     * 优先用 `METADATA_KEY_MEDIA_ID`（QQ音乐 / 网易云 / 酷狗都填，通常是歌曲
     * 唯一 id）—— 它比"专辑+歌手+时长"这组启发式字段可靠得多。**同专辑连播**
     * 是启发式的死穴：album / artist / 专辑封面 URI 三项全同，只要播放器不给
     * 音轨号、时长又恰好相同（直播流、整轨专辑则恒为 0），指纹就撞在一起，
     * 第二首开始 `ensureArt` 会在"已就位"那一行直接返回，**整首歌永远沿用
     * 第一首的封面** —— 这正是"多次切歌后 App 封面还是错的"的一大来源。
     *
     * mediaId 会做一次稳定性筛选：太长、带空白（有的播放器塞进一整个 URL 或
     * 带时间戳的 session 串）就不用，免得每句歌词都判成新歌、反复重解。
     */
    private fun artSourceKeyOf(
        pkg: String,
        md: MediaMetadata?,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
    ): String {
        val uri = md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: ""
        val track = md?.getLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER) ?: 0L
        val mediaId = md?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
            ?.takeIf { it.isNotEmpty() && it.length <= 96 && it.none { ch -> ch.isWhitespace() } }
            .orEmpty()
        val robust = mediaId.isNotEmpty() || album.isNotEmpty() || artist.isNotEmpty() ||
            uri.isNotEmpty() || durationMs > 0L
        return if (robust) {
            "$pkg|$mediaId|$album|$artist|$track|$durationMs|$uri"
        } else {
            "$pkg|title:$title"
        }
    }

    /**
     * 保证"当前这一首"的封面最终会就位。四个入口都走这里：
     *   · 曲目指纹变了（切歌 / 换 App）→ 立刻重解，并留一次 1.8s 保底复核；
     *   · 已就位但切歌后的复核额度还没用完 → 再解一次（见 [ART_VERIFY_TRIES]）；
     *   · 同一首还没图、上次失败且已过 [artRetryDelayMs] → 重试；
     *   · 还在解码（[artInFlight]）→ 什么都不做，别把线程占了。
     */
    private fun ensureArt(md: MediaMetadata?, pkg: String, key: String) {
        val now = System.currentTimeMillis()
        if (key != artSourceKey) {
            /* 只有"从一首歌换到另一首"才算切歌。首次加载（artSourceKey 还是 null）
             * 不能记这个时刻 —— 否则 minIconAt 会变成"刚刚"，几分钟前那条通知里的
             * 封面就被判成过期，刚开中继时永远取不到图。 */
            if (artSourceKey != null) artKeyChangedAt = now
            artSourceKey = key
            artFailKey = ""
            artFailAt = 0L
            artFailCount = 0
            /* 上一首的在途请求此刻已经作废（代际号会把它挡掉），标志必须跟着清，
             * 否则新歌的第一次重试会被这条旧标志挡住 5 秒。 */
            artInFlight = false
            /* 切歌：除了立刻取图，再留**一次保底复核**（1.8 秒后）。
             * 有些播放器换 ART 位图比换标题晚一秒多，且**不会再发一次
             * onMetadataChanged**，光靠回调永远等不到。这一趟是最后的兜底：
             * 图真没变就走"与当前一致"分支，不替换、不重发，纯解码开销。 */
            artVerifyLeft = 1
            artVerifyAt = now + 1_800L
        } else {
            if (artReadyKey == key) {
                /* 已就位 —— 但对**刚切的歌**来说，"就位"可能是假的：那几百毫秒里
                 * metadata 已经换成新歌、ART 位图还是上一首的，我们把它解出来、
                 * 标成新 key、然后永远不再取。复核额度就是给这个窗口留的退路。
                 * 这是全文件唯一允许"已就位还重解"的地方，别在别处放开。 */
                if (artVerifyLeft <= 0 || now < artVerifyAt || artInFlight) return
                artVerifyLeft--
                artVerifyAt = now + 900L
                Log.d(TAG, "封面复核（剩 $artVerifyLeft 次）: $key")
                requestArt(md, pkg)
                return
            }
            if (artInFlight) {
                /* 看门狗：正常情况下 handler.post 一定会回来清掉这个标志。
                 * 万一进程被冻结、线程池异常导致它卡住，超过 [ART_INFLIGHT_MS]
                 * 就强制放行，绝不让人被一个残留标志永久卡死。 */
                if (now - artRequestAt < ART_INFLIGHT_MS) return
                artInFlight = false
            }
            if (artFailKey == key && now - artFailAt < artRetryDelayMs()) return
        }
        requestArt(md, pkg)
    }

    /**
     * 失败后隔多久重试。
     *
     * 切歌那一刻屏上还停在上一首的封面，每多等一秒都是肉眼可见的错。
     * 所以头两次用 400ms / 1.2s 抢，抢不到再退回 3 秒的常规退避
     * （有些播放器的封面要等它自己从网络拉回来，急也没用）。
     *
     * 注意 [artFailCount] 是**已经失败的次数**（失败后自增），所以这里
     * 1 表示"刚失败一次"。
     */
    private fun artRetryDelayMs(): Long = when {
        artFailCount <= 1 -> 400L
        artFailCount == 2 -> 1_200L
        else -> ART_RETRY_MS
    }

    private fun requestArt(md: MediaMetadata?, pkg: String) {
        val key = artSourceKey ?: return
        artRequestAt = System.currentTimeMillis()
        artInFlight = true
        val gen = ++artGeneration
        /* 换歌之后才发的通知，里面的大图标才可能是新歌的。首次加载（还没切过歌）
         * 不限时间 —— 否则刚开中继时会永远取不到通知里那张图。 */
        val minIconAt = if (artKeyChangedAt <= 0L) 0L else artKeyChangedAt - ART_ICON_SLACK_MS

        artExecutor.execute {
            val pick = runCatching { resolveArt(md, pkg, minIconAt, key) }.getOrNull()
            handler.post {
                /* 只按代际号和指纹判断这张图还配不配，**绝不看 title**。
                 * 以前这里比的是 `s.title != title`，而 title 是逐句歌词，
                 * 解码那几百毫秒里一变，新封面就被整张丢弃 —— 屏上永远停在旧图。 */
                if (gen != artGeneration) return@post
                artInFlight = false
                if (key != artSourceKey) return@post
                val cost = System.currentTimeMillis() - artRequestAt
                if (pick == null) {
                    artFailKey = key
                    artFailAt = System.currentTimeMillis()
                    artFailCount++
                    val retry = artRetryDelayMs()
                    Log.d(
                        TAG,
                        "封面未取到（第 $artFailCount 次 / ${cost}ms），${retry}ms 后重试: $key",
                    )
                    /* 按退避时刻**精确**排一次，不等下一个 tick：
                     * 每秒那趟 publish 是 1 秒粒度的，400ms 的抢图节奏会被拖成一秒。 */
                    handler.postDelayed({ publish() }, retry)
                } else {
                    val bmp = pick.bmp
                    val prevBmp = artBitmap
                    val firstForThisKey = artReadyKey != key
                    /* 解出来的图与手上那张**像素完全相同**吗？
                     * 切歌后的第一张极易如此 —— 播放器先换标题、几百毫秒后才换
                     * ART 位图，我们在这中间就取图了。这种情况仍然接受它（不接受
                     * 就得在界面上闪一次占位图），但要用满复核额度。
                     * 同一张专辑连播时这个判断会误报，代价只是多解两次，无害。 */
                    val sameAsPrev = prevBmp != null && prevBmp !== bmp &&
                        runCatching { prevBmp.sameAs(bmp) }.getOrDefault(false)
                    if (sameAsPrev) {
                        /* 像素一样：**不换位图**（省一次内存波动和一次无谓重组），
                         * 只把 artReadyKey 推进到当前曲目 —— 界面与屏上本来就是这个画面。 */
                        if (firstForThisKey) {
                            artVerifyLeft = ART_VERIFY_TRIES
                            artVerifyAt = System.currentTimeMillis() + 550L
                            Log.d(TAG, "封面与上一首像素相同，疑似播放器还没换图，550ms 后复核: $key")
                        } else {
                            /* 复核结果仍是同一张 —— **不要在这里清零额度**。
                             * 有几家播放器换 ART 位图要一秒多，而且换完**不再发
                             * onMetadataChanged**，只能靠定时复核撞上。额度是
                             * 550 / 1450 / 2350ms 三次，走完才算"确认就是这张"。 */
                            Log.d(TAG, "封面复核：与当前一致，等待下一次复核: $key")
                        }
                    } else {
                        artBitmap = bmp
                        artSerial++
                        /* 拿到一张不同的图 = 已经是最新，复核到此结束 */
                        artVerifyLeft = 0
                    }
                    artReadyKey = key
                    artFailKey = ""
                    artFailAt = 0L
                    artFailCount = 0
                    Log.d(
                        TAG,
                        "封面就位 ${bmp.width}x${bmp.height} / ${cost}ms / 来源=${pick.source}" +
                            "${if (sameAsPrev) "（与上一张相同）" else ""}: $key",
                    )
                }
                publish()
            }
        }
    }

    /** 停止跟进时把封面状态整体清空（位图本身由 GC 收，这里只断引用） */
    private fun clearArt() {
        artSourceKey = null
        artBitmap = null
        artReadyKey = ""
        artRequestAt = 0L
        artFailKey = ""
        artFailAt = 0L
        artFailCount = 0
        artInFlight = false
        artVerifyLeft = 0
        artVerifyAt = 0L
        artKeyChangedAt = 0L
    }

    /**
     * 通知刷新了某个包的封面 → 值得再解一次。
     *
     * 很多播放器只把封面放在通知里，metadata 干净得很。切歌瞬间通知还没刷新，
     * 这一趟拿到的是上一首的图（会被 [resolveArt] 的时间戳挡掉）；等通知真正
     * 刷新之后，这条回调才把新图捞出来。
     */
    fun onNotificationIcon(packageName: String) {
        if (packageName != current?.packageName) return
        val key = artSourceKey ?: return
        if (artReadyKey == key) return
        handler.post {
            /* **不能按时间节流**：切歌时通知刷新往往就发生在首次取图后几十毫秒
             * （播放器先发通知、再更 metadata 的顺序很常见）。以前这里卡
             * `now - artRequestAt < 300ms` 就直接丢掉，而那次首取可能正拿到旧图，
             * 于是这一次现成的机会被白白错过，只能等下一轮 400ms/1.2s 退避。
             * 真正的节流条件是 `artInFlight`（还在解码就等它回来），不是时间。 */
            if (artInFlight) return@post
            artFailKey = ""
            artFailAt = 0L
            /* 通知刷新说明有新线索，把退避计数清零 —— 重新用 400ms 的抢图节奏 */
            artFailCount = 0
            requestArt(runCatching { current?.metadata }.getOrNull(), packageName)
        }
    }

    /**
     * 一次取图的结果：位图 + 它来自哪一级兜底。
     *
     * `source` 只进日志，但它很关键：`metadata位图` 这一级**没有任何时间戳**，
     * 是"切歌瞬间拿到上一首封面"的唯一入口；`通知图标` 那一级有 [IconEntry]
     * 的时间戳，早就被判过了。出问题时先看日志里是哪一级。
     */
    private class ArtPick(val bmp: Bitmap, val source: String)

    @Suppress("DEPRECATION")
    private fun resolveArt(md: MediaMetadata?, pkg: String, minIconAt: Long, key: String): ArtPick? {
        if (md != null) {
            // ① metadata 直接带位图
            val raw = md.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            if (raw != null && raw.width > 0) return ArtPick(scaleDown(raw), "metadata位图")

            // ② metadata 只给 URI（本地文件 / content:// / 少数给 http）
            val uriText = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?: md.getString(MediaMetadata.METADATA_KEY_ART_URI)
            if (!uriText.isNullOrBlank()) {
                decodeUri(uriText)?.let { return ArtPick(scaleDown(it), "URI") }
            }
        }
        // ③ 通知的 largeIcon。**必须晚于换歌时刻**，否则拿到的就是上一首那张
        NowPlayingListenerService.largeIconFor(pkg, minIconAt)
            ?.let { return ArtPick(scaleDown(it), "通知图标") }
        /* ④ 磁盘缓存 —— 唯一既不依赖播放器、也不依赖网络的一级。
         *
         * 典型场景：用户**先暂停了某一首**，之后才打开中继。播放器这时往往不再
         * 刷新通知（有的干脆把 largeIcon 收回），metadata 里也可能是空 URI。
         * 但上一轮中继放这首歌时，[MediaRepository] 已经把裁好的封面落盘了
         * （见 [MediaCache.putCover]）—— 直接捞回来，界面和 ESP 屏上都不会退回占位图。
         *
         * 尺寸是 140×140（就是发给设备的那张）。比 512 小一点，在界面大图上
         * 会略软 —— 但这是"播放器什么都不给"时的兜底，有图远好过没图。
         * 运行在 `artExecutor` 单线程里，读文件不会卡主线程。 */
        if (key.isNotEmpty()) {
            MediaCache.loadCover(key)?.let { return ArtPick(it, "磁盘缓存") }
        }
        return null
    }

    /** 按上下限解码 content:// / file:// 的封面，避免 4K 图直接把内存吃穿 */
    private fun decodeUri(text: String): Bitmap? {
        val uri = runCatching { Uri.parse(text) }.getOrNull() ?: return null
        return runCatching {
            // 第一遍只读尺寸
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            appContext.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

            var sample = 1
            while (bounds.outWidth / (sample * 2) >= ART_MAX_PX &&
                bounds.outHeight / (sample * 2) >= ART_MAX_PX
            ) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            appContext.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        }.getOrNull()
    }

    /** 把封面压到 [ART_MAX_PX] 以内；已经够小就原样返回 */
    private fun scaleDown(src: Bitmap): Bitmap {
        val long = maxOf(src.width, src.height)
        if (long <= ART_MAX_PX) return src
        val ratio = ART_MAX_PX.toFloat() / long
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(src, w, h, true) }.getOrDefault(src)
    }

    private fun labelOf(pkg: String): String {
        labelCache[pkg]?.let { return it }
        val label = runCatching {
            val pm = appContext.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)).toString()
        }.getOrDefault(pkg)
        labelCache[pkg] = label
        return label
    }

    // ============================ 控制 ============================

    /** 播放 / 暂停。返回 false = 没有会话或对端不支持 */
    fun togglePlayPause(): Boolean {
        val c = current ?: return false
        val t = c.transportControls ?: return false
        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        return runCatching {
            if (playing) t.pause() else t.play()
            true
        }.getOrDefault(false).also { if (it) scheduleSoftRefresh() }
    }

    fun next(): Boolean {
        val t = current?.transportControls ?: return false
        return runCatching { t.skipToNext(); true }.getOrDefault(false).also { if (it) scheduleSoftRefresh() }
    }

    fun previous(): Boolean {
        val t = current?.transportControls ?: return false
        return runCatching { t.skipToPrevious(); true }.getOrDefault(false).also { if (it) scheduleSoftRefresh() }
    }

    /** 停止播放（很多播放器会退到"已停止"而不是退出） */
    fun stopPlayback(): Boolean {
        val t = current?.transportControls ?: return false
        return runCatching { t.stop(); true }.getOrDefault(false).also { if (it) scheduleSoftRefresh() }
    }

    fun seekTo(positionMs: Long): Boolean {
        val t = current?.transportControls ?: return false
        return runCatching { t.seekTo(positionMs.coerceAtLeast(0L)); true }
            .getOrDefault(false)
            .also { if (it) scheduleSoftRefresh() }
    }

    /**
     * 下发命令后稍等一帧再读状态。
     *
     * 播放器的回调（onPlaybackStateChanged）不一定立刻回来，有些要等几帧。
     * 先把本地状态摆正，界面按键才有即时反馈，不至于"点了像没反应"。
     */
    private fun scheduleSoftRefresh() {
        handler.postDelayed({ publish() }, 160L)
        handler.postDelayed({ publish() }, 520L)
    }

    // ============================ 音量 ============================

    /** 媒体音量当前档位（0..max） */
    val volume: Int
        get() = runCatching {
            audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
        }.getOrDefault(0)

    val maxVolume: Int
        get() = runCatching {
            audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 1
        }.getOrDefault(1).coerceAtLeast(1)

    /**
     * 调媒体音量（清单 C5）。
     *
     * 为什么不用 setStreamVolume：那需要通知策略上的"不打扰"豁免，在部分 ROM 上
     * 会被静默忽略。adjustStreamVolume 是"按一下音量键"的等价操作，行为最稳，
     * 也天然不越过静音/勿扰。
     */
    fun volumeUp(): Boolean = adjustVolume(AudioManager.ADJUST_RAISE)

    fun volumeDown(): Boolean = adjustVolume(AudioManager.ADJUST_LOWER)

    /**
     * 绝对静音 / 取消静音（电脑端 `OP_MUTE` 走这里）。
     *
     * 用 ADJUST_MUTE / ADJUST_UNMUTE 而不是 `setStreamVolume(0)`：后者会把档位
     * 存成 0，"取消静音"时不知道该恢复到多少；前者是系统级的静音标志，
     * 取消后自动回到静音前的档位，和按手机音量键的行为一致。
     */
    fun setMute(on: Boolean): Boolean = runCatching {
        val am = audioManager ?: return false
        am.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (on) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
            0,
        )
        true
    }.getOrDefault(false)

    private fun adjustVolume(direction: Int): Boolean = runCatching {
        val am = audioManager ?: return false
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        true
    }.getOrDefault(false)
}
