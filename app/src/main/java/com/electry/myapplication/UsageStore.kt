package com.electry.myapplication

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

/**
 * 剩余电量采样：只用 ESP32 真实上报的度数，不编任何数据。
 *
 * 固件每帧 data 里带的是「宿舍剩余电量（度）」，这里把每次上报当作时间轴上的一个点
 * （ts + 当时还剩多少度）原样存下来。画图时按统计周期把时段内**最后一次**上报的读数
 * 取出来 —— 柱子高度表示「那个时刻宿舍还剩多少电」，不是这段时间用了多少。
 *
 * 只有 App 连着设备时才拿得到采样点，所以必然存在没采样的时段：
 * 这些时段的 [Bar.kwh] 是 null（没测到），而不是 0 —— 界面据此不画柱子，
 * 但时段标签照常显示（卡片一直在，不会整块消失）。
 */
object UsageStore {
    private const val PREFS_NAME = "dorm_usage_log"
    private const val KEY_SAMPLES = "samples"

    /** 采样节流：正常每 10 分钟留一个点就够了（日总量 = 首末之差，中间点多只影响细粒度） */
    private const val MIN_INTERVAL_MS = 10 * 60 * 1000L

    /** 读数突变阈值（度）：超过就立刻留点，避免充值/大额用电被 10 分钟节流吞掉 */
    private const val JUMP_KWH = 0.5f

    /** 只留 40 天样本：够"近一个月"用，再老的没有统计意义 */
    private const val MAX_AGE_MS = 40L * 24 * 60 * 60 * 1000
    private const val MAX_SAMPLES = 6000

    private const val WEEKDAY_CHARS = "一二三四五六日"

    private val MONTH_LABEL = DateTimeFormatter.ofPattern("M/d", Locale.US)

    /** 今天：每 3 小时一根，共 8 根 */
    private val DAY_LABELS = listOf("0时", "3时", "6时", "9时", "12时", "15时", "18时", "21时")

    /** 本周：周一 → 周日固定七根（DayOfWeek.value 从 1=周一 开始，顺序刚好） */
    private val WEEK_LABELS = WEEKDAY_CHARS.map { "周$it" }

    /** 一个上报采样点：什么时候、当时剩余多少度 */
    data class Sample(val ts: Long, val kwh: Float)

    /** 柱子：kwh = 该时段最后一次上报的剩余度数；null 表示这个时段没上报过，值未知（不是 0 度） */
    data class Bar(val label: String, val kwh: Float?)

    private var prefs: SharedPreferences? = null
    private val samples = ArrayList<Sample>()

    /**
     * 样本版本：每次写入 +1。
     * 用 StateFlow 而不是 Compose 的 mutableState —— record() 是在 BLE 回调线程上被调用的，
     * StateFlow 天然线程安全，界面 collectAsState() 后一定能收到通知。
     */
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        samples.clear()
        p.getString(KEY_SAMPLES, null)
            ?.split(';')
            ?.forEach { item ->
                val ts = item.substringBefore(':', "").toLongOrNull() ?: return@forEach
                val kwh = item.substringAfter(':', "").toFloatOrNull() ?: return@forEach
                if (kwh > 0f) samples.add(Sample(ts, kwh))
            }
        samples.sortBy { it.ts }
        prune(System.currentTimeMillis())
    }

    /**
     * 记录一帧上报的剩余电量。
     *
     * @param kwh 宿舍剩余电量（度）。<= 0 直接丢弃 —— 固件拉取失败时会报 0，
     *            那不是"电量耗尽"，收下会在图上砸出一根到底的柱子。
     *
     * 注：设备是"开机取一次电量就关 WiFi 休眠"，所以正常情况下一个上电周期
     * 只会来一帧，10 分钟节流基本不会命中；它保的是同一帧被重推多次
     * （每 5 秒补发一次）时不要重复留点。
     */
    @Synchronized
    fun record(kwh: Float, now: Long = System.currentTimeMillis()) {
        if (kwh <= 0f) return
        val last = samples.lastOrNull()
        if (last != null) {
            // 同一秒的重复帧（notify + 主动读混在一起）只留一个
            if (now - last.ts < 1000L) return
            // 数值没明显变化且间隔不到 10 分钟，跳过；有突变则立刻留点。
            if (now - last.ts < MIN_INTERVAL_MS && abs(kwh - last.kwh) < JUMP_KWH) return
        }
        samples.add(Sample(now, kwh))
        prune(now)
        persist()
        _revision.value = _revision.value + 1
    }

    /** 是否有任何可用的样本（用来区分"没数据"和"数据为 0"） */
    @Synchronized
    fun hasSamples(): Boolean = samples.isNotEmpty()

    /**
     * 某统计周期的时段标签（与 [bars] 用的是同一套规则：一天的 8 个三小时时段、
     * 本周周一到周日一天一根、近一个月五天一根）。
     *
     * 单独暴露出来是给演示模式用的：伪造的柱子和真实数据共用同一根坐标轴，
     * 切到演示不会出现标签对不上号。
     */
    @Synchronized
    fun labels(period: StatsPeriod): List<String> {
        val zone = ZoneId.systemDefault()
        return when (period) {
            StatsPeriod.DAY -> DAY_LABELS
            StatsPeriod.WEEK -> WEEK_LABELS
            StatsPeriod.MONTH -> recentDayLabels(zone, days = 30, groupSize = 5)
        }
    }

    /**
     * 按统计周期产出柱子：时段数固定（8 / 7 / 6）。
     * 每根柱子是该时段内最后一次上报的剩余电量，没上报过的时段 [Bar.kwh] 为 null。
     */
    @Synchronized
    fun bars(period: StatsPeriod): List<Bar> {
        val zone = ZoneId.systemDefault()
        // 始终返回完整的时段列表（标签照常显示），没采样的时段 kwh 为 null，
        // 由界面决定"不画柱子"，而不是把整块卡片藏掉。
        return when (period) {
            StatsPeriod.DAY -> todayHours(zone)
            StatsPeriod.WEEK -> currentWeek(zone)
            StatsPeriod.MONTH -> recentDays(zone, days = 30, groupSize = 5)
        }
    }

    // ── 分桶 ─────────────────────────────────────────────────────────────

    /** 今天：每 3 小时一根，共 8 根 */
    private fun todayHours(zone: ZoneId): List<Bar> {
        val today = LocalDate.now(zone)
        val labels = DAY_LABELS
        return aggregate(labels.size, labels) { ts ->
            val time = Instant.ofEpochMilli(ts).atZone(zone)
            if (time.toLocalDate() != today) -1 else time.hour / 3
        }
    }

    /**
     * 本周：**周一到周日固定七根**，横轴不会随今天是周几而"绕圈"。
     *
     * 今天之后的日子还没到，自然没有采样点 → kwh 为 null（不画柱子），
     * 所以周三打开时，周四周五那两根是空的，而不是把上周的读数搬过来。
     */
    private fun currentWeek(zone: ZoneId): List<Bar> {
        val today = LocalDate.now(zone)
        // 本周一：DayOfWeek.MONDAY.value = 1，往回退 (value - 1) 天
        val monday = today.minusDays((today.dayOfWeek.value - 1).toLong())
        val sunday = monday.plusDays(6)
        return aggregate(WEEK_LABELS.size, WEEK_LABELS) { ts ->
            val date = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
            if (date.isBefore(monday) || date.isAfter(sunday)) -1
            else date.dayOfWeek.value - 1
        }
    }

    /**
     * 最近 N 天按 groupSize 天一组：五天一根（近一个月 → 6 根）。
     * 标签取自真实日期，不是写死的"1-5 日 / 6-10 日"。
     */
    private fun recentDays(zone: ZoneId, days: Int, groupSize: Int): List<Bar> {
        val today = LocalDate.now(zone)
        val buckets = days / groupSize
        val labels = recentDayLabels(zone, days, groupSize)
        return aggregate(buckets, labels) { ts ->
            val date = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
            val daysAgo = ChronoUnit.DAYS.between(date, today)
            if (daysAgo < 0 || daysAgo >= days) -1
            else buckets - 1 - (daysAgo / groupSize).toInt()
        }
    }

    /**
     * 近一个月：5 天一根，标签取**这一桶的最后一天**——也就是柱子里那个读数所属的日子
     * （最后一根正好是今天，第一根是 5 天窗口的收尾日）。
     */
    private fun recentDayLabels(zone: ZoneId, days: Int, groupSize: Int): List<String> {
        val today = LocalDate.now(zone)
        val buckets = days / groupSize
        return (0 until buckets).map { i ->
            // 距今天多少天结束这一桶：最右一桶 = 今天（0），往左依次多 5 天
            val newestDaysAgo = (buckets - 1 - i) * groupSize
            MONTH_LABEL.format(today.minusDays(newestDaysAgo.toLong()))
        }
    }

    /**
     * 把采样点按 [indexOf] 归桶，每桶取**最后一次**上报的剩余电量。
     *
     * samples 已按时间升序，同一桶里后到的会覆盖先到的，循环结束时留下的就是桶内最新的读数，
     * 也就是「这个时段结束时宿舍还剩多少电」。
     * 桶内一个采样点都没有 → null（没测到，界面不画柱子），不是 0 度。
     */
    private fun aggregate(
        count: Int,
        labels: List<String>,
        indexOf: (Long) -> Int,
    ): List<Bar> {
        // NaN = 还没收到过这个桶的采样
        val remaining = FloatArray(count) { Float.NaN }

        for (s in samples) {
            val i = indexOf(s.ts)
            if (i in 0 until count) remaining[i] = s.kwh
        }

        return (0 until count).map { i ->
            Bar(labels[i], if (remaining[i].isNaN()) null else remaining[i])
        }
    }

    // ── 存取 ─────────────────────────────────────────────────────────────

    /** 丢掉超过 40 天的样本，并限制总量（防止长期使用后 prefs 无限膨胀） */
    private fun prune(now: Long) {
        samples.removeAll { now - it.ts > MAX_AGE_MS }
        while (samples.size > MAX_SAMPLES) samples.removeAt(0)
    }

    private fun persist() {
        val sb = StringBuilder(samples.size * 18)
        for (s in samples) {
            if (sb.isNotEmpty()) sb.append(';')
            sb.append(s.ts).append(':').append(String.format(Locale.US, "%.3f", s.kwh))
        }
        prefs?.edit()?.putString(KEY_SAMPLES, sb.toString())?.apply()
    }
}
