package com.electry.myapplication.feature.media

import com.electry.myapplication.ble.MediaGatt
import java.util.zip.CRC32

/**
 * 媒体中继的帧格式（清单附录 A）。**全部是纯函数，不碰任何 Android API**，
 * 所以能直接在 JVM 单测里跑 —— 这也是这一层单独成文件的原因。
 *
 * ── 下行命令（电脑 → ESP → 手机）────────────────────────────────────────────
 * ```
 * byte 0  opcode
 * byte 1  seq（0-255 递增，用于回执匹配）
 * byte 2+ 可选载荷（只有 SEEK_TO 有：uint32 毫秒，小端）
 * ```
 * 清单附录 A.1 里 SEEK_TO 那段写的是 `[byte1..4]`，与"byte 1 是 seq"矛盾。
 * 这里按 **seq 恒定占 byte 1** 实现，毫秒从 byte 2 起 —— 否则 seq 与位置
 * 低字节会挤在同一格，回执永远对不上。电脑端照这个写即可。
 *
 * ── 上行状态（手机 → ESP → 电脑）──────────────────────────────────────────
 * 单包 JSON，**整个报文必须 < 200 字节**（ESP 的解码缓冲就那么大）。
 * 中文一个字 3 字节，所以标题/歌手要按字节裁剪，见 [encodeStateFrame]。
 *
 * ── 封面分片 ──────────────────────────────────────────────────────────────
 * ```
 * START  [0x81, 0x00, totalLen:u32, w:u16, h:u16, crc32:u32]
 * DATA   [0x81, 0x01, seq:u16, payload...]     每片最多 236 字节
 * END    [0x81, 0x02, crc32:u32]
 * ```
 * 三段的 crc32 都是**整张图**的 CRC（不是分片的），固件收满后一次性比对。
 */
object MediaProtocol {

    /* ======================== 命令 opcode ======================== */
    const val OP_PLAY_PAUSE = 0x01
    const val OP_NEXT = 0x02
    const val OP_PREV = 0x03
    const val OP_VOLUME_UP = 0x04
    const val OP_VOLUME_DOWN = 0x05
    const val OP_STOP = 0x06
    const val OP_SEEK_TO = 0x07

    /**
     * 绝对静音（`[0x08, seq, on]`，`on` = 1 静音 / 0 取消）。
     *
     * 2026-11-21 新增。以前电脑端只有 adb 能静音（KEYCODE_MUTE），
     * 走 BLE 时要么按钮禁用、要么点了报"未连接"。既然现在电脑端能从状态帧
     * 读到绝对音量，静音也该跟上 —— 否则「音量」页在只连屏幕时是有缺口的一页。
     *
     * 为什么带 `on` 而不是"切换"：电脑端和手机端都能改静音状态，
     * "切换"一旦不同步就会点两次才生效。明确"要静音/要取消"没有这个问题。
     */
    const val OP_MUTE = 0x08
    const val OP_REQUEST_STATE = 0x10

    /**
     * 固件主动下发：上一张封面/文字因为固件侧内存不足被整帧丢掉了，请重发。
     *
     * 这条命令**不是电脑发来的**，是 ESP 自己往 EVENT 通道写的（方向仍然是
     * 下行，走同一条通道）。之所以需要它：App 这边按 "歌名|歌手" 缓存已发过的
     * 封面与文字，同一首歌不会重复渲染；固件那边一旦没接住，就只能等下一首歌。
     * 而丢帧的原因往往是开机那几秒的 TLS 握手占用，过一会儿就恢复了。
     */
    const val OP_RESEND_ART = 0x11

    /**
     * 固件能力通告（**固件 → 手机**，走 EVENT 通道）。
     *
     * ── 为什么需要它（2026-11-19 晚）──────────────────────────────────────────
     * 文字帧的"预存时长"（`holdMs`，见 [TEXT_START_LEN]）是新增字段。
     * 如果 App 单方面开始提前 280ms 发送，而固件并不认识这个字段（还是旧版），
     * 它会把图**立刻**贴上 —— 屏上的词就比声音早四分之一秒，反而更难看。
     *
     * 所以由固件主动举手：手机上订阅 EVENT 时它回一帧本消息。App 只有明确
     * 收到"支持预存"才启用提前量，否则一律传 0（退回"掐点发、立刻贴"）。
     * 这样新 App + 旧固件不会退化，旧 App + 新固件也照样能跑（固件把缺失的
     * 字段当 0）。
     *
     * 帧格式：`[0x12, seq, caps]`。`caps` 的 bit0 = 支持文字预存。
     */
    const val OP_CAPS = 0x12

    /** [OP_CAPS] 的能力位：固件支持"收到 END 后延迟 holdMs 再贴" */
    const val CAP_TEXT_HOLD = 1

    /**
     * [OP_CAPS] 的能力位：holdMs 的计时起点是 **START 到达**，不是 END。
     *
     * 只有固件置了这一位，才可以"提前很远把图推过去、让固件自己掐点贴"：
     * 贴图时刻变成 `START + hold`，传输耗时（实测 4bpp 四行 392ms）被完全吸收。
     * 没这一位的旧固件按 `END + hold` 算，提前量会被传输时间吃回去，
     * 那就只能退回"精确估 lead"的老办法。
     */
    const val CAP_TEXT_DEADLINE = 2

    /* ======================== 上行 opcode ======================== */
    const val OP_STATE = 0x80
    const val OP_COVER = 0x81
    /** 文字位图：手机把标题画成索引图发下来，固件端零字库 */
    const val OP_TEXT = 0x82

    /**
     * **"我要下线了"**：用户主动停止中继时发一次，2 字节 `[0x83, 0x00]`。
     *
     * 设备收到会**立刻**退回电池界面，而不是等保活超时（12 秒无帧 + 4 秒确认
     * = 16 秒）。那个超时逻辑仍然保留，但只用来兜"App 被系统杀掉 / 手机走远 /
     * 蓝牙关掉"这些**来不及说再见**的场景 —— 用户明明点了停止，屏幕却十几秒
     * 没反应，看起来就像按钮坏了。
     */
    const val OP_RELAY_OFF = 0x83
    const val COVER_SUB_START = 0x00
    const val COVER_SUB_DATA = 0x01
    const val COVER_SUB_END = 0x02

    /* ======================== 文字位图 ======================== */
    /**
     * 文字位图的位深，**固定 16 级灰**（2026-11-19 定稿）。
     *
     * 曾经有 1bpp（纯黑白 / 2.6KB）和 2bpp（4 级灰 / 5KB）两档，靠设置项
     * 「歌词画质」切换。加上时间轴调度和固件预存之后，传输耗时已经不是瓶颈
     * （整张提前送到设备缓存里，换句只由本地时钟触发），4bpp 的 10KB 代价
     * 换来抗锯齿的笔画质量，实测"歌词完全对上、边缘也干净" —— 那两档失去了
     * 存在理由，2026-11-19 整块删除。
     *
     * 现在 `bpp` 只是协议里的一个字段（固件据此校验字节数），恒为 4。
     * **固件与新 App 必须一起更新**：旧 App 发 1bpp 会被新固件拒收。
     */
    const val TEXT_BPP = 4
    const val TEXT_PAL_COLORS = 16

    /**
     * START 帧长度：op/sub(2) + total(4) + x(2) + y(2) + w(2) + h(2) + bpp(1)
     * + pal(32) + **holdMs(2)**。
     * 必须与固件 `media_relay.cpp` 里 `text_on_start()` 的下标逐个对上。
     *
     * `holdMs`（2026-11-19 新增）：这张位图**收到之后再过多少毫秒才贴到屏幕**，
     * 0 = 立刻贴。固件把它当成"预存"用 —— 手机可以提前把下一句送过去，
     * 固件自己掐时间上屏。传输的抖动因此彻底移出换句时刻的关键路径：
     * 早到晚到都无所谓，只要在 `holdMs` 到期前收齐。
     *
     * **向后兼容**：旧固件只认前 47 字节（`n < 47` 才拒绝），多出来的两字节
     * 会被忽略；新固件在 `n >= 49` 时才读这个字段，旧 App 发的 47 字节帧
     * 照样按"立刻贴"处理。两端不必同时更新。
     */
    const val TEXT_START_LEN = 2 + 4 + 2 + 2 + 2 + 2 + 1 + TEXT_PAL_COLORS * 2 + 2

    /**
     * START 帧**可选**的诊断尾巴长度（2026-11-23）。
     *
     * 四个字节：`[caps] [ahead/10] [aim/10] [lyricDiag]`，`ahead` / `aim` 为 `0xFF`
     * 表示"这次没有这个信息"（无时间轴路径）。
     * 只为回答一个问题：**`hold` 为什么是 0** —— 是 App 没拿到能力位图（caps=0）、
     * 这句没有时间轴（aim=n/a）、还是 `aimFor` 被"与前句间隔"挤成了 0。
     * 固件把它打在 `文字 START hold=0` 那一行，不用再猜。
     *
     * 第四条（2026-11-23 加）是**歌词链路的体检位图**，见
     * [NowPlayingBridge.lyricDiag]：有原文 / 解析出句子 / 曲目键匹配 / 联网命中，
     * 另加 4 位取词次数。`aim=n/a` 只说明"调度器看不到时间轴"，而看不到的原因
     * 有四五种，靠这一个字节才分得开。
     *
     * 不参与任何逻辑，旧固件只读前 [TEXT_START_LEN] 字节，多出来的直接忽略；
     * 老 App 不发尾巴，帧长就等于 [TEXT_START_LEN]。
     */
    const val TEXT_START_DBG_LEN = 4

    /**
     * `holdMs` 的上限。固件侧按 2 秒设防，超出的值一律当 2 秒处理 ——
     * 再长的预约已经跨过好几句歌词，一定是算错了。
     */
    const val TEXT_HOLD_MAX_MS = 2000

    /* ======================== 播放态 st ======================== */
    const val ST_STOPPED = 0
    const val ST_PLAYING = 1
    const val ST_PAUSED = 2
    const val ST_BUFFERING = 3

    /* ======================== flags 位 ======================== */
    const val FLAG_CAN_NEXT = 1
    const val FLAG_CAN_PREV = 1 shl 1
    const val FLAG_HAS_ART = 1 shl 2
    const val FLAG_NO_SESSION = 1 shl 3

    /** 状态帧总长上限（含 JSON 花括号），超过 ESP 会截断 */
    const val STATE_FRAME_MAX_BYTES = 200

    /** 一条解码后的命令 */
    data class Cmd(
        val opcode: Int,
        val seq: Int,
        /** 只有 [OP_SEEK_TO] 有值 */
        val seekMs: Long = 0L,
        /** 只有 [OP_CAPS] 有值：固件能力位图，见 [CAP_TEXT_HOLD] */
        val caps: Int = 0,
        /** 只有 [OP_MUTE] 有值：true = 要静音，false = 要取消静音 */
        val muteOn: Boolean = false,
    ) {
        /** 中文动作名，日志与调试用 */
        fun label(): String = when (opcode) {
            OP_PLAY_PAUSE -> "播放/暂停"
            OP_NEXT -> "下一曲"
            OP_PREV -> "上一曲"
            OP_VOLUME_UP -> "音量+"
            OP_VOLUME_DOWN -> "音量-"
            OP_STOP -> "停止"
            OP_SEEK_TO -> "跳转 ${seekMs}ms"
            OP_MUTE -> if (muteOn) "静音" else "取消静音"
            OP_REQUEST_STATE -> "请求状态"
            OP_RESEND_ART -> "固件请求重发封面"
            OP_CAPS -> "固件能力 caps=0x%02X".format(caps)
            else -> "未知(0x%02X)".format(opcode)
        }
    }

    // ============================ 解码 ============================

    /**
     * 解析下行命令。长度不足或 opcode 不认识都返回 null（不抛异常）。
     *
     * 为什么宽容：ESP 会在"对端槽位缺失"时丢弃整包，但不保证不会把两包粘一起
     * 转发给我们。抛异常会让一条脏包打断整条命令链，返回 null 只是忽略它。
     */
    fun decodeCmd(bytes: ByteArray): Cmd? {
        if (bytes.size < 2) return null
        val opcode = bytes[0].toInt() and 0xFF
        val seq = bytes[1].toInt() and 0xFF
        /* 能力帧单独先处理：它的第三字节才是载荷，而且**老固件根本不会发**，
         * 所以它出现本身就是"对面是新固件"的证据。 */
        if (opcode == OP_CAPS) {
            val caps = if (bytes.size >= 3) bytes[2].toInt() and 0xFF else 0
            return Cmd(opcode, seq, caps = caps)
        }
        val known = opcode in OP_PLAY_PAUSE..OP_MUTE ||
            opcode == OP_REQUEST_STATE || opcode == OP_RESEND_ART
        if (!known) return null
        if (opcode == OP_SEEK_TO) {
            if (bytes.size < 6) return null
            val ms = (bytes[2].toLong() and 0xFF) or
                ((bytes[3].toLong() and 0xFF) shl 8) or
                ((bytes[4].toLong() and 0xFF) shl 16) or
                ((bytes[5].toLong() and 0xFF) shl 24)
            return Cmd(opcode, seq, ms)
        }
        /* 静音帧：第三字节是目标状态。缺省（只有 2 字节）按"要静音"处理 ——
         * 老电脑端不会发这一帧，能收到就是新版本，没必要为不存在的情况兜底太多。 */
        if (opcode == OP_MUTE) {
            val on = if (bytes.size >= 3) (bytes[2].toInt() and 0xFF) != 0 else true
            return Cmd(opcode, seq, muteOn = on)
        }
        return Cmd(opcode, seq)
    }

    // ============================ 上行状态 ============================

    /**
     * 组一帧状态 JSON。
     *
     * ── 为什么手写字符串而不用 org.json.JSONObject ─────────────────────────
     * ① 这一层承诺"纯函数、可 JVM 单测"，而 android.jar 里的 org.json 在单测
     *    环境是抛 "not mocked" 的桩，一用就没法测；
     * ② 字段固定就这几个，JSONObject 的 Map + 反射换来的只是额外分配；
     * ③ 手写才能在**分配之前**就量出真实字节数，便于按 200 字节预算裁剪。
     * 转义自己实现，见 [escape]。
     *
     * 字段顺序固定（title/artist 在最后），这样标题被裁剪时前半段永远完整 ——
     * 电脑端即使收到的是被截断的帧，也还能从里面读出播放态与进度。
     *
     * [posSec] / [durSec] 单位是**秒**（附录 A.2 的示例里 pos=120 指的是秒），
     * 换算在调用方做，这里不收毫秒，避免两处各乘一次 1000。
     *
     * [vol] 是媒体音量的**档位**（0..vmax），不是百分比 —— Android 的档位上限
     * 因机型而异（常见 15，有的 25/30）。所以 [vmax] 必须一起发，否则电脑端
     * 拿到 7 无从判断是"一半"还是"四分之一"。两者都放进 JSON 头部（不参与
     * 标题裁剪），体积代价约 10 字节，永远是完整的一对。
     */
    fun encodeStateFrame(
        seq: Int,
        st: Int,
        posSec: Int,
        durSec: Int,
        vol: Int,
        vmax: Int,
        flags: Int,
        title: String,
        artist: String,
    ): ByteArray {
        val head = buildString(72) {
            append("{\"op\":").append(OP_STATE)
            append(",\"seq\":").append(seq and 0xFF)
            append(",\"st\":").append(st)
            append(",\"pos\":").append(posSec.coerceAtLeast(0))
            append(",\"dur\":").append(durSec.coerceAtLeast(0))
            append(",\"vol\":").append(vol)
            append(",\"vmax\":").append(vmax.coerceAtLeast(0))
            append(",\"flags\":").append(flags)
        }

        // 从"不裁"开始逐级收紧，第一个塞得下的就是结果。
        // 为什么不预先算准每个字段的字节数：标题转义后长度会变（`"` 变 `\"`），
        // 算出来的预算只是近似值；直接量真实字节数最省事，也最不会出错。
        for (limit in NAME_LIMITS) {
            val t = if (limit == Int.MAX_VALUE) title else fit(title, limit)
            val a = if (limit == Int.MAX_VALUE) artist else fit(artist, limit)
            val sb = StringBuilder(head.length + 64)
            sb.append(head)
            if (t.isNotEmpty()) sb.append(",\"title\":\"").append(escape(t)).append('"')
            if (a.isNotEmpty()) sb.append(",\"artist\":\"").append(escape(a)).append('"')
            sb.append('}')
            val bytes = sb.toString().toByteArray(Charsets.UTF_8)
            if (bytes.size <= STATE_FRAME_MAX_BYTES) return bytes
        }
        // 兜底：连名字都放不下就只发裸字段（正常走不到，纯粹防越界）
        return "$head}".toByteArray(Charsets.UTF_8)
    }

    /** 标题/歌手逐级收紧的字节预算；[Int.MAX_VALUE] = 不裁 */
    private val NAME_LIMITS = intArrayOf(Int.MAX_VALUE, 120, 60, 30, 0)

    /**
     * 最小 JSON 字符串转义。
     *
     * 只处理会让 JSON 解不出来的字符：反斜杠、双引号、以及 0x20 以下的控制符
     * （有的播放器会在标题里塞换行/制表符）。**不**转义 `<` `>` `&` ——
     * 那是 HTML 上下文的顾虑，电脑端用 JSON 解析器读，转了反而把原文改了。
     */
    private fun escape(text: String): String {
        if (text.none { it == '"' || it == '\\' || it.code < 0x20 }) return text
        val sb = StringBuilder(text.length + 8)
        for (ch in text) {
            when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch.code < 0x20 -> sb.append(' ')   // 其余控制符直接换成空格，别让整帧非法
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * 按 UTF-8 **字节数**截断字符串，不切坏多字节字符，且**截断后总长不超过 maxBytes**。
     *
     * 不能用 `take(n)`：那是按 char 切，一个中文字在 UTF-8 里占 3 字节，
     * 按字数砍依然可能超长；反过来按字节砍又可能把一个汉字劈成两半。
     * 这里逐字符累加字节数，停在放得下的最后一个完整字符上；
     * 省略号自己占 3 字节，所以内容预算是 `maxBytes - 3`，否则截完还是超。
     */
    fun fit(text: String, maxBytes: Int): String {
        if (text.isEmpty() || maxBytes <= 0) return ""
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
        val budget = (maxBytes - 3).coerceAtLeast(0)
        var used = 0
        val sb = StringBuilder()
        for (ch in text) {
            val size = when {
                ch.code < 0x80 -> 1
                ch.code < 0x800 -> 2
                else -> 3
            }
            if (used + size > budget) break
            used += size
            sb.append(ch)
        }
        return if (sb.isEmpty()) "" else sb.append('…').toString()
    }

    /** 由播放快照算 flags 位掩码（清单 2.3 / 附录 A.2） */
    fun flagsOf(canNext: Boolean, canPrev: Boolean, hasArt: Boolean, noSession: Boolean): Int {
        var f = 0
        if (canNext) f = f or FLAG_CAN_NEXT
        if (canPrev) f = f or FLAG_CAN_PREV
        if (hasArt) f = f or FLAG_HAS_ART
        if (noSession) f = f or FLAG_NO_SESSION
        return f
    }

    // ============================ 封面分片 ============================

    /** 整张封面图的 CRC32（与固件的 0xEDB88320 一致） */
    fun crc32(data: ByteArray): Long {
        val c = CRC32()
        c.update(data)
        return c.value and 0xFFFFFFFFL
    }

    /** START：告知固件总量、尺寸与校验值，让它先分配缓冲 */
    fun encodeCoverStart(totalLen: Int, width: Int, height: Int, crc: Long): ByteArray {
        val b = ByteArray(14)
        b[0] = OP_COVER.toByte()
        b[1] = COVER_SUB_START.toByte()
        putU32(b, 2, totalLen.toLong())
        putU16(b, 6, width)
        putU16(b, 8, height)
        putU32(b, 10, crc)
        return b
    }

    /** DATA：seq 是该分片自身的序号（0 起），固件按 seq 连续落 buffer */
    fun encodeCoverData(seq: Int, payload: ByteArray, offset: Int, length: Int): ByteArray {
        val n = length.coerceAtMost(MediaGatt.REPORT_CHUNK_MAX).coerceAtLeast(0)
        val b = ByteArray(4 + n)
        b[0] = OP_COVER.toByte()
        b[1] = COVER_SUB_DATA.toByte()
        putU16(b, 2, seq)
        System.arraycopy(payload, offset, b, 4, n)
        return b
    }

    /** END：再报一次整图 CRC，固件比对通过才落盘 */
    fun encodeCoverEnd(crc: Long): ByteArray {
        val b = ByteArray(6)
        b[0] = OP_COVER.toByte()
        b[1] = COVER_SUB_END.toByte()
        putU32(b, 2, crc)
        return b
    }

    /** 一张图切成几片（不含 START / END） */
    fun coverChunkCount(totalLen: Int): Int =
        if (totalLen <= 0) 0 else (totalLen + MediaGatt.REPORT_CHUNK_MAX - 1) / MediaGatt.REPORT_CHUNK_MAX

    // ============================ 文字位图分片 ============================

    /**
     * START：告诉固件「这有一张 w×h 的索引图，贴到画布的 (x,y)」，
     * 并把 16 色 RGB565 调色板一起带上。
     *
     * `bpp` 字节恒为 [`TEXT_BPP`]（4）。字段保留是因为固件要靠它反推字节数
     * 做越界校验，但 App 侧已经没有别的取值了。
     *
     * 为什么调色板跟着帧走而不是写死在固件里：将来想给「正在播放」标染主题色，
     * 只改这 32 字节就行，不用碰固件。
     *
     * 为什么是 4bpp：这块屏只有 172x320，右区整块 156x132 的 RGB565 要 40 KB
     * （170 片、一秒多），4bpp 只要 10 KB。文字只有"黑→白"这一段色阶，
     * 16 级灰刚好够抗锯齿。
     */
    fun encodeTextStart(
        totalLen: Int,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        palette565: ShortArray,
        holdMs: Int = 0,
        /**
         * 诊断尾巴。传负数 = 不带（默认，帧长就是 [TEXT_START_LEN]）。
         * 生产代码一律带，见 [TEXT_START_DBG_LEN] 的说明 —— 它只喂固件的日志。
         */
        dbgCaps: Int = -1,
        dbgAheadMs: Int = 0,
        dbgAimMs: Int = 0,
        /** 歌词链路体检位图，见 [NowPlayingBridge.lyricDiag] */
        dbgDiag: Int = 0,
    ): ByteArray {
        require(palette565.size == TEXT_PAL_COLORS) {
            "调色板必须是 $TEXT_PAL_COLORS 项"
        }
        val withDbg = dbgCaps >= 0
        val b = ByteArray(TEXT_START_LEN + if (withDbg) TEXT_START_DBG_LEN else 0)
        b[0] = OP_TEXT.toByte()
        b[1] = COVER_SUB_START.toByte()
        putU32(b, 2, totalLen.toLong())
        putU16(b, 6, x)
        putU16(b, 8, y)
        putU16(b, 10, width)
        putU16(b, 12, height)
        b[14] = TEXT_BPP.toByte()
        for (i in 0 until TEXT_PAL_COLORS) {
            putU16(b, 15 + i * 2, palette565[i].toInt() and 0xFFFF)
        }
        /* 预存时长：固件收到 END 后等这么久才贴。0 = 立刻（默认，语义与旧版一致） */
        putU16(b, 15 + TEXT_PAL_COLORS * 2, holdMs.coerceIn(0, TEXT_HOLD_MAX_MS))
        if (withDbg) {
            /* 毫秒 → 10ms 一格：ahead/aim 都不会超过 2000，一格够用。
             * 负数（无时间轴路径）编成 0xFF，固件那边认它是 n/a。 */
            fun enc(ms: Int): Byte =
                if (ms < 0) 0xFF.toByte() else ((ms.coerceAtMost(2_550)) / 10).toByte()
            b[TEXT_START_LEN] = (dbgCaps and 0xFF).toByte()
            b[TEXT_START_LEN + 1] = enc(dbgAheadMs)
            b[TEXT_START_LEN + 2] = enc(dbgAimMs)
            b[TEXT_START_LEN + 3] = (dbgDiag and 0xFF).toByte()
        }
        return b
    }

    /**
     * 停止中继时发给设备的"再见"帧。
     *
     * 只有 2 字节，不走 [send] 那套重试 —— 调用方是 [MediaRepository.stopRelay]，
     * 紧接着链路就要拆了，重试既没时间也没意义。发丢了就退回超时兜底（无害）。
     */
    fun encodeRelayOff(): ByteArray = byteArrayOf(OP_RELAY_OFF.toByte(), 0x00)

    /** DATA：seq 是该分片自身序号（0 起），固件严格按序落 buffer */
    fun encodeTextData(seq: Int, payload: ByteArray, offset: Int, length: Int): ByteArray {
        val n = length.coerceAtMost(MediaGatt.REPORT_CHUNK_MAX).coerceAtLeast(0)
        val b = ByteArray(4 + n)
        b[0] = OP_TEXT.toByte()
        b[1] = COVER_SUB_DATA.toByte()
        putU16(b, 2, seq)
        System.arraycopy(payload, offset, b, 4, n)
        return b
    }

    /** END：整图 CRC32，固件比对通过才换到屏上 */
    fun encodeTextEnd(crc: Long): ByteArray {
        val b = ByteArray(6)
        b[0] = OP_TEXT.toByte()
        b[1] = COVER_SUB_END.toByte()
        putU32(b, 2, crc)
        return b
    }

    /** 4bpp 索引图占多少字节：行长按 2 取整（156 → 78 字节/行），末字节不足补 0 */
    fun textByteSize(width: Int, height: Int): Int = ((width + 1) / 2) * height

    /**
     * 把"每像素亮度 0..255"打成 4bpp 索引图。
     *
     * 位深固定 4（见 [TEXT_BPP]）：曾经还有 1bpp / 2bpp 两档，加了时间轴调度和
     * 固件预存之后传输耗时不再是瓶颈，那两档连同设置项一起删了。
     */
    fun packGray(lum: ByteArray, width: Int, height: Int): ByteArray =
        packGray4bpp(lum, width, height)

    /**
     * 把"每像素亮度 0..255"打成 4bpp 索引。
     *
     * 调色板固定为 16 级等距灰：索引 i 对应亮度 i*17。
     * 这样量化就是一次除法，不需要中位切分/八叉树那种真彩色量化 ——
     * 屏幕上只有白字和黑底，中间那些灰全是抗锯齿的边缘像素。
     *
     * @return 索引数据（stride = (w+1)/2，**高半字节是左边像素**）
     */
    fun packGray4bpp(lum: ByteArray, width: Int, height: Int): ByteArray {
        val stride = (width + 1) / 2
        val out = ByteArray(stride * height)
        for (y in 0 until height) {
            val row = y * width
            val dst = y * stride
            var x = 0
            while (x < width) {
                val hi = (lum[row + x].toInt() and 0xFF) * 15 / 255
                var byte = hi shl 4
                if (x + 1 < width) {
                    byte = byte or ((lum[row + x + 1].toInt() and 0xFF) * 15 / 255)
                }
                out[dst + (x shr 1)] = byte.toByte()
                x += 2
            }
        }
        return out
    }

    /** 16 级灰的 RGB565 调色板：索引 i → 亮度 i*17 */
    fun grayPalette565(): ShortArray = ShortArray(TEXT_PAL_COLORS) { i ->
        val v = i * 17
        val r = (v shr 3) and 0x1F
        val g = (v shr 2) and 0x3F
        val b = (v shr 3) and 0x1F
        (((r shl 11) or (g shl 5) or b) and 0xFFFF).toShort()
    }

    /** 文字位图固定用的调色板：16 级等距灰（索引 i → 亮度 i*17） */
    fun textPalette(): ShortArray = grayPalette565()

    // ============================ 小端写入 ============================

    private fun putU16(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xFF).toByte()
        b[at + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun putU32(b: ByteArray, at: Int, v: Long) {
        b[at] = (v and 0xFF).toByte()
        b[at + 1] = ((v shr 8) and 0xFF).toByte()
        b[at + 2] = ((v shr 16) and 0xFF).toByte()
        b[at + 3] = ((v shr 24) and 0xFF).toByte()
    }
}
