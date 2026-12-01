package com.electry.myapplication.feature.media

/**
 * 一句歌词：在歌曲的第 [atMs] 毫秒开始显示 [text]。
 *
 * [text] **允许为空**：LRC 里 `[02:10.00]` 后面什么都不写是"间奏/前奏"
 * 的标准写法。设备端拿到空串时选择"保留上一句"而不是清屏 —— 小屏上留白
 * 比闪一下歌名好看。
 */
internal data class LyricLine(val atMs: Long, val text: String)

/**
 * 整篇歌词（LRC）的解析与定位。**纯 Kotlin，不碰任何 Android 类**，
 * 所以可以脱离设备直接对拍/单测。
 *
 * ── 为什么要有这一层（2026-11-19）────────────────────────────────────────────
 * 以前设备屏上的"歌词"完全依赖播放器把**当前这一句**写进
 * `MediaMetadata.METADATA_KEY_TITLE`。这条路在部分国内播放器上确实走了很久，
 * 但它从来不是约定，只是巧合：
 *
 *   · 新版 QQ 音乐把**整篇 LRC** 放进自定义键 `android.media.metadata.LYRIC`，
 *     `TITLE` 回归成真正的歌名 → 屏上从此只剩一个固定歌名，一句也不滚。
 *   · 洛雪（LX Music）用 `android.media.metadata.LYRICS`（复数）；
 *     荣耀系用 `android.honor.media.metadata.LYRICS_WHOLE`。
 *
 * 键名各写各的，唯一稳定的共同点是**值本身是 LRC**。所以这里不去猜键名，
 * 而是由调用方遍历会话元数据的所有字符串值，用 [looksLikeLrc] 嗅出"哪一段
 * 是歌词"，再 [parse] 成时间轴，最后按播放进度 [lineAt] 取当前句。
 *
 * 这样做的好处不只是"能拿到"：歌词从**播放器推过来的事件**变成**本地按进度算**，
 * 暂停、拖动进度条、切歌回来都能立刻定位到正确的那一句，不用等播放器再推一次。
 */
internal object Lyrics {

    /**
     * LRC 时间标签：`[mm:ss]`、`[mm:ss.S]`、`[mm:ss.SS]`、`[mm:ss.SSS]`，
     * 也容忍 `[mm:ss:SS]`（少数播放器用冒号当小数分隔）。
     *
     * 分钟位放宽到 3 位：有声书/播客超过 99 分钟是常事。
     * `[ti:标题]`、`[ar:歌手]`、`[offset:500]` 这些元信息标签因为冒号前不是
     * 数字，天然不会被匹配到。
     */
    private val TIME_TAG = Regex("""\[\s*(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\s*]""")

    /** LRC 的全局偏移标签：正数 = 歌词整体延后显示 */
    private val OFFSET_TAG = Regex("""\[\s*offset\s*:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)

    /**
     * 逐字标签 `<0,300>`（QRC 等格式混进 LRC 字段时会出现）。
     *
     * 不剥掉的话屏上会直接显示 `字<0,300>` 这种乱码 —— 而整句的字其实都在，
     * 去掉标签正好能用。
     */
    private val WORD_TAG = Regex("""<\s*\d+\s*,\s*\d+\s*>""")

    /** 判定"这段字符串是歌词"至少需要的时间标签数：一句两三个标签太容易撞上，2 个起算稳妥 */
    private const val MIN_TAGS_TO_ACCEPT = 2

    /** 一首歌至少要解析出这么多句才算有效歌词，防止把别的东西误当歌词 */
    private const val MIN_LINES_TO_ACCEPT = 2

    /**
     * 这段字符串像不像 LRC？
     *
     * 只看**有没有时间标签**，不看内容：中英文、纯音乐、翻译混排都不影响。
     * 要求至少 [MIN_TAGS_TO_ACCEPT] 个标签 —— 单歌名里偶尔出现 `[00:00]` 的
     * 概率远低于整篇歌词，卡 2 个足够挡住误判。
     */
    fun looksLikeLrc(raw: String): Boolean {
        if (raw.length < 12 || raw.indexOf('[') < 0) return false
        var n = 0
        for (m in TIME_TAG.findAll(raw)) {
            if (++n >= MIN_TAGS_TO_ACCEPT) return true
        }
        return false
    }

    /**
     * 解析整篇 LRC，返回按时间升序排列的歌词行；不像歌词时返回空表。
     *
     * 处理了这几类真实世界里会遇到的东西：
     * · 一行多个时间标签（`[00:12.00][01:20.00]副歌`）→ 各生成一条；
     * · `[offset:±N]` 全局偏移；
     * · 逐字标签 `<0,300>` 剥离；
     * · **同时间戳的两行**（原文 + 翻译）只保留**先出现的**那一行。
     *   译文一般排在原文后面，而这块屏一行只放 5 个汉字，两行都显示不了；
     *   保留原文比保留译文更符合"我在听这首歌"的直觉。
     */
    fun parse(raw: String): List<LyricLine> {
        if (raw.isEmpty()) return emptyList()
        val offsetMs = OFFSET_TAG.find(raw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

        val out = ArrayList<LyricLine>(128)
        for (line in raw.lineSequence()) {
            val tags = TIME_TAG.findAll(line).take(8).toList()
            if (tags.isEmpty()) continue
            val text = WORD_TAG.replace(line.substring(tags.last().range.last + 1), "").trim()
            for (t in tags) {
                val at = msOf(t) + offsetMs
                if (at >= 0L) out.add(LyricLine(at, text))
            }
        }
        if (out.size < MIN_LINES_TO_ACCEPT) return emptyList()

        /* 稳定排序：同一毫秒的多条保持"文件里的先后"，下面的去重才有意义 */
        out.sortBy { it.atMs }
        val dedup = ArrayList<LyricLine>(out.size)
        var lastAt = Long.MIN_VALUE
        for (l in out) {
            if (l.atMs == lastAt) continue
            dedup.add(l)
            lastAt = l.atMs
        }
        return dedup
    }

    /**
     * 第 [posMs] 毫秒正在显示的那一行**下标**；还没到第一句（前奏）时返回 `-1`。
     *
     * 二分查找**最后一个起点 ≤ 当前进度**的行。逐句歌词一次最多几百行，
     * 线性扫也够用，但这个方法每秒会被调若干次（界面刷新 + 中继上报 +
     * 时间轴调度），而且逻辑上本来就是有序表的"前驱"查询，二分是恰当的实现。
     *
     * 之所以把下标暴露出来而不只是文本：调度器要拿它算"下一句什么时候开始"，
     * 而下一句的起点只能顺着列表往后找 —— 只拿到文本是找不回去的。
     */
    fun indexAt(lines: List<LyricLine>, posMs: Long): Int {
        if (lines.isEmpty() || posMs < 0L) return -1
        var lo = 0
        var hi = lines.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].atMs <= posMs) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }

    /**
     * 从 [posMs] 起**下一行**的下标；本曲已经最后一句（或列表为空）时返回 `-1`。
     *
     * 前奏（`indexAt` 得 `-1`）时返回 `0` —— 那正是"接下来要唱的第一句"。
     */
    fun nextIndexAfter(lines: List<LyricLine>, posMs: Long): Int {
        val i = indexAt(lines, posMs)
        return if (i + 1 < lines.size) i + 1 else -1
    }

    /**
     * 取第 [posMs] 毫秒该显示的那一句；还没到第一句（前奏）时返回空串。
     *
     * 调度器接管投递之后，这个函数只服务于**界面预览和事件行**，
     * 真正决定发哪一句的是 [indexAt] / [nextIndexAfter] 那一套。
     */
    fun lineAt(lines: List<LyricLine>, posMs: Long): String {
        val i = indexAt(lines, posMs)
        return if (i < 0) "" else lines[i].text
    }

    /** 把 `[mm:ss.xx]` 换算成毫秒。小数位 1 / 2 / 3 位分别代表 100 / 10 / 1 毫秒 */
    private fun msOf(m: MatchResult): Long {
        val min = m.groupValues[1].toLongOrNull() ?: 0L
        val sec = m.groupValues[2].toLongOrNull() ?: 0L
        val frac = m.groupValues[3]
        val ms = when (frac.length) {
            0 -> 0L
            1 -> frac.toLongOrNull()?.times(100L) ?: 0L
            2 -> frac.toLongOrNull()?.times(10L) ?: 0L
            else -> frac.take(3).toLongOrNull() ?: 0L
        }
        return (min * 60L + sec) * 1000L + ms
    }
}
