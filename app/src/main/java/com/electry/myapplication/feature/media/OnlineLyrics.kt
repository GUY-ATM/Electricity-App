package com.electry.myapplication.feature.media

import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * 联网取歌词：**按包名走各平台自己的歌词接口**（App 里唯一一处联网）。
 *
 * ── 为什么非联网不可（2026-11-19）──────────────────────────────────────────
 * 汽水音乐、酷狗概念版的歌词开关默认关着；就算打开，它们的歌词本来也是从
 * **自家私有接口**取的。指望播放器把歌词写进系统媒体信息纯属碰运气 ——
 * 用户最初能看到歌词，只是那几首歌恰好走了"当前句塞进 TITLE"的老路。
 *
 * 所以这一层不再等播放器给：拿**屏上已有的歌名 + 歌手 + 时长**（以及会话里的
 * 曲目 id）去接口把整篇 LRC 找回来，交给 [Lyrics] 按播放进度取句。
 *
 * ── 对接依据 ───────────────────────────────────────────────────────────────
 * 参考 `go-music-api` / `music-lib` 与 `libresoda` 两个工程的取词实现，
 * 全部实测**免登录、免签名**：
 *
 * | 包名                          | 平台   | 主路径（用曲目 id）                          |
 * |-------------------------------|--------|----------------------------------------------|
 * | `com.luna.music`              | 汽水   | `beta-luna.douyin.com/luna/h5/seo_track`     |
 * | `com.kugou.android(.lite)`    | 酷狗   | `krcs.kugou.com` → `lyrics.kugou.com`        |
 * | `com.netease.cloudmusic`      | 网易云 | `music.163.com/api/song/lyric`               |
 * | `com.kuwo.music`              | 酷我   | `m.kuwo.cn/newh5/singles/songinfoandlrc`     |
 * | `com.tencent.qqmusic`         | QQ     | `c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg` |
 *
 * 曲目 id 走 `METADATA_KEY_MEDIA_ID`（各家播放器普遍填自己的曲目 id：
 * 酷狗是 32 位 hash、汽水/网易云/酷我是纯数字、QQ 是 songmid）。
 * id 对不上或没给，**按顺序退回三家按名搜索**：酷狗（曲库最大）→ QQ（独家
 * 版权多）→ 网易云（翻唱多，排最后）。三条都做"歌名+歌手+时长"自证。
 *
 * ── 安全边界 ───────────────────────────────────────────────────────────────
 * · 全是只读 GET，不带账号信息、不写任何东西；
 * · 只在"播放器一个字段都没给"时触发，每首歌最多 2 次，失败退避 8 秒；
 * · 能自证的必须自证（歌名/歌手/时长三项校验），不能自证的只在**曲目 id 精确
 *   命中**时才采用 —— 宁可没歌词，也不能把别的歌的歌词贴到屏上；
 * · 结果在内存里留 12 首（LRU），重听同一首不再请求。
 */
internal object OnlineLyrics {

    private const val TAG = "OnlineLyrics"

    /* ── 包名 ─────────────────────────────────────────────────────────────── */
    const val PKG_SODA = "com.luna.music"
    private const val PKG_KUGOU = "com.kugou.android"
    private const val PKG_KUGOU_LITE = "com.kugou.android.lite"
    private const val PKG_NETEASE = "com.netease.cloudmusic"
    private const val PKG_KUWO = "com.kuwo.music"
    private const val PKG_QQ = "com.tencent.qqmusic"

    /** 浏览器 UA：汽水 SEO 页与 QQ 的 y.qq.com 接口都按 UA 分流 */
    private const val UA_BROWSER =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    /** 酷狗系对移动 UA 更友好（返回的候选里带完整时长，便于挑版本） */
    private const val UA_MOBILE =
        "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    /**
     * 取回的一篇歌词。
     *
     * @param lrc    标准 LRC 文本（已过 [Lyrics.looksLikeLrc]）
     * @param source 给用户看的来源名（"汽水" / "酷狗" / "网易云" …），进事件行
     */
    class Hit(val lrc: String, val source: String)

    /**
     * 取词线程池。
     *
     * ── 为什么是 2 个而不是 1 个（2026-11-19 修的 5 秒空窗）────────────────────
     * 原来是 `newSingleThreadExecutor`，注释写的是"切歌瞬间可能连排两首，
     * 没必要并发打接口"。这个判断错了：**上一首的请求一旦卡住（连接超时 4s +
     * 读超时 5s，`resolve()` 还要串行试多个 provider），下一首就得排队干等** ——
     * 用户看到的是"切歌后屏上一直是歌名，五秒后才出歌词"。
     *
     * 两个线程足够：正常情况一次只有一首在飞；快切歌时最多两首重叠，
     * 第三首排队（那本来也是用户的连续操作，等一会儿无所谓）。
     */
    private val exec = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "online-lyrics").apply { isDaemon = true }
    }

    /** 已取回的歌词（LRU 12 首），key 见 [cacheKey] */
    private val cache = object : LinkedHashMap<String, Hit>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Hit>?): Boolean =
            size > 12
    }

    /**
     * 异步取词。回调在**工作线程**上执行，调用方自己切回主线程。
     *
     * ── 三级：内存 → 磁盘 → 网络（2026-11-21）─────────────────────────────────
     * 前两级都**不发任何请求**。这不是优化，是必须：
     * 用户「先暂停某一首、之后才打开中继」时，播放器多半已经不再给整篇歌词，
     * 而手机此时可能连着 ESP 自己的热点、根本没有外网。此时唯一可用的，
     * 就是上一轮取回歌词时留在磁盘上的那一份（见 [MediaCache]）。
     *
     * 网络仍然排在最后一级 —— 磁盘命中就立刻返回，绝不为了"再确认一次"而联网。
     *
     * @param ids 曲目 id 候选（来自会话元数据；各家格式不同，见 [NowPlayingBridge]）
     */
    fun fetch(
        ids: List<String>,
        pkg: String,
        title: String,
        artist: String,
        durationMs: Long,
        onDone: (Hit?) -> Unit,
    ) {
        if (title.isEmpty()) {
            onDone(null)
            return
        }
        val key = cacheKey(title, artist, durationMs)
        synchronized(cache) { cache[key] }?.let {
            onDone(it)
            return
        }

        exec.execute {
            /* 磁盘命中：回填内存（这次运行里后面的复核都走内存）后直接交差。
             * 整个判断在同一根取词线程里做，所以"磁盘"和"网络"天然串行，
             * 不会出现"磁盘还没读完网络已经发出去了"的竞态。 */
            val disk = runCatching { MediaCache.loadLyric(key) }.getOrNull()
            if (disk != null) {
                val hit = Hit(disk.lrc, disk.source)
                synchronized(cache) { cache[key] = hit }
                Log.d(TAG, "歌词命中磁盘缓存（${disk.source.ifEmpty { "来源未知" }}）: $title")
                onDone(hit)
                return@execute
            }

            /* 没有歌手就不联网：同名翻唱/伴奏太多，靠歌名搜出来的东西不可信。
             * 这一条只挡网络 —— 上面的磁盘缓存**不需要**歌手也能命中。 */
            if (artist.isEmpty()) {
                onDone(null)
                return@execute
            }

            val hit = runCatching { resolve(ids, pkg, title, artist, durationMs) }
                .onFailure { Log.w(TAG, "取词异常: ${it.message}") }
                .getOrNull()
            if (hit != null) {
                synchronized(cache) { cache[key] = hit }
                /* 落盘：让"下次冷启动 + 播放器不肯给词"这条路有东西可用 */
                MediaCache.putLyric(key, hit.lrc, hit.source)
            }
            onDone(hit)
        }
    }

    /**
     * 先走"本平台 + 曲目 id"（精确），失败再走**三家按名搜索**（通用）。
     *
     * 顺序不能反：按名搜索会有同名翻唱/升调版/伴奏，哪怕加了时长校验也只是
     * "大概率对"；而曲目 id 是播放器自己给的，几乎不会错。
     */
    private fun resolve(
        ids: List<String>,
        pkg: String,
        title: String,
        artist: String,
        durationMs: Long,
    ): Hit? {
        val hit = when (pkg) {
            PKG_SODA -> ids.firstNotNullOfOrNull { soda(it, title, artist, durationMs) }
            PKG_KUGOU, PKG_KUGOU_LITE -> ids.firstNotNullOfOrNull { kugouByHash(it, durationMs) }
            PKG_NETEASE -> ids.firstNotNullOfOrNull { netease(it) }
            PKG_KUWO -> ids.firstNotNullOfOrNull { kuwo(it) }
            PKG_QQ -> ids.firstNotNullOfOrNull { qq(it) } ?: qqSearch(title, artist, durationMs)
            else -> null
        }
        if (hit != null) return hit
        /* ── 通用兜底：**三家按名搜索**，按命中率排 ──────────────────────────
         * 酷狗曲库最大 → QQ（独家版权多：周杰伦、五月天等网易云干脆没有）
         * → 网易云（翻唱/remix 多，只认三项全对的）。三家都用"歌名+歌手+时长"
         * 自证，谁先对上算谁；全都对不上就返回 null（宁可没词也不贴错歌）。
         *
         * 这条链是从 `guohuiyuan/music-lib` 的设计里取的：它给每个平台都写了
         * "搜索 → 拿自家 id → 取词"的完整路径，**没有一处用系统 MEDIA_ID**。
         * 我们的 MEDIA_ID 只在汽水那边可靠（见 [idCandidates] 的调用条件），
         * 所以真正的覆盖面应该来自"多源按名兜底"，而不是更多 id 接口。 */
        if (pkg == PKG_QQ) {
            /* 上面已经试过 QQ 按名搜索，别重复打一次接口 */
            return kugouSearch(title, artist, durationMs) ?: neteaseSearch(title, artist, durationMs)
        }
        /* 用户就在网易云里放歌时先问它自己 —— 一次请求就能命中，不必先绕酷狗、
         * 再绕 QQ（那两条都可能白跑 9 秒超时）。 */
        if (pkg == PKG_NETEASE) {
            return neteaseSearch(title, artist, durationMs)
                ?: kugouSearch(title, artist, durationMs)
                ?: qqSearch(title, artist, durationMs)
        }
        return kugouSearch(title, artist, durationMs)
            ?: qqSearch(title, artist, durationMs)
            ?: neteaseSearch(title, artist, durationMs)
    }

    /** 缓存键：歌名+歌手（去标点空格）+ 时长的 5 秒粒度 */
    private fun cacheKey(title: String, artist: String, durationMs: Long): String =
        "${norm(title)}|${norm(artist)}|${durationMs / 5000}"

    // ============================ 汽水 ============================

    /**
     * 汽水：网页分享页的 SEO 接口，只要 track_id。
     *
     * 返回体同时带 `seo_track.track`（歌名/歌手/时长）和 `lyric.content`
     * （`[起始毫秒,时长]内容<逐字起始,时长,0>` 的私有格式），**能自证身份**：
     * 歌名、歌手、时长对不上就整条丢弃。比官方 `pc/track_v2` 好在
     * **不需要 Cookie**（那个接口未登录会返回空 body）。
     */
    private fun soda(trackId: String, title: String, artist: String, durationMs: Long): Hit? {
        if (!ID_DIGITS.matches(trackId)) return null
        val url = "https://beta-luna.douyin.com/luna/h5/seo_track" +
            "?track_id=$trackId&device_platform=web"
        val root = json(get(url) ?: return null) ?: return null
        val track = root.optJSONObject("seo_track")?.optJSONObject("track") ?: return null

        val name = track.optString("name")
        val duration = track.optLong("duration")
        val artists = ArrayList<String>(2)
        track.optJSONArray("artists")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.optString("name")?.let { artists.add(it) }
            }
        }
        if (!sameSong(title, artist, durationMs, name, artists, duration)) return null

        val lrc = LyricFormats.sodaToLrc(root.optJSONObject("lyric")?.optString("content").orEmpty())
        if (!Lyrics.looksLikeLrc(lrc)) return null
        return Hit(lrc, "汽水")
    }

    // ============================ 酷狗 ============================

    /**
     * 酷狗：用**音频 hash**（播放器给的 `MEDIA_ID` 通常就是它）换歌词。
     *
     * `krcs.kugou.com/search` 的 `duration` 既是筛选条件也是返回值的一部分，
     * 传 0 也能出候选 —— 所以这里先只带 hash，再在候选里按时长挑最近的那条。
     */
    private fun kugouByHash(hash: String, durationMs: Long): Hit? {
        if (!ID_HEX32.matches(hash)) return null
        val krc = json(
            get(
                "https://krcs.kugou.com/search?ver=1&man=yes&client=mobi" +
                    "&keyword=&duration=${durationMs / 1000}&hash=$hash&album_id=&lrcx=1",
                UA_MOBILE,
            ) ?: return null,
        ) ?: return null
        val cands = krc.optJSONArray("candidates") ?: return null
        if (cands.length() == 0) return null

        var id = ""
        var accessKey = ""
        var bestDiff = Long.MAX_VALUE
        for (i in 0 until cands.length()) {
            val c = cands.optJSONObject(i) ?: continue
            val dur = c.optLong("duration")
            val diff = if (durationMs > 0L && dur > 0L) abs(dur - durationMs) else 0L
            if (diff < bestDiff) {
                bestDiff = diff
                id = c.optString("id")
                accessKey = c.optString("accesskey")
            }
        }
        /* hash 精确命中时也要求时长差不超过 8 秒：同一 hash 可能挂多条不同版本 */
        if (id.isEmpty() || accessKey.isEmpty()) return null
        if (durationMs > 20_000L && bestDiff > 8_000L) return null
        return kugouDownload(id, accessKey)
    }

    /**
     * 酷狗通用兜底：搜索 → 挑同名同歌手且时长最近的 → 换歌词 id → 下 LRC。
     *
     * 三个域名各有讲究：`mobilecdn.kugou.com` 的证书与主机名不匹配，
     * Android 会直接握手失败，所以搜索用 `mobiles.kugou.com`。
     */
    private fun kugouSearch(title: String, artist: String, durationMs: Long): Hit? {
        val keyword = URLEncoder.encode("$title $artist".trim(), "UTF-8")
        val root = json(
            get(
                "https://mobiles.kugou.com/api/v3/search/song" +
                    "?format=json&keyword=$keyword&page=1&pagesize=8&showtype=1",
                UA_MOBILE,
            ) ?: return null,
        ) ?: return null
        val info = root.optJSONObject("data")?.optJSONArray("info") ?: return null

        var bestHash = ""
        var bestAlbum = ""
        var bestSecond = 0L
        var bestScore = Double.MIN_VALUE
        for (i in 0 until info.length()) {
            val o = info.optJSONObject(i) ?: continue
            val songName = o.optString("songname")
            val singer = o.optString("singername")
            if (!nameMatch(title, songName)) continue
            if (!artistMatch(artist, singer)) continue
            val second = o.optLong("duration")
            var score = 0.0
            if (durationMs > 0L && second > 0L) {
                val diff = abs(second * 1000L - durationMs)
                /* 差 8 秒以上判为别的版本（升调/加速/伴奏），宁可没有 */
                if (diff > 8_000L) continue
                score += 20.0 - diff / 1000.0
            }
            if (norm(songName) == norm(title)) score += 10.0
            if (score > bestScore) {
                bestScore = score
                bestHash = o.optString("hash")
                bestAlbum = o.optString("album_id")
                bestSecond = second
            }
        }
        if (bestHash.isEmpty()) return null

        val krc = json(
            get(
                "https://krcs.kugou.com/search?ver=1&man=yes&client=mobi" +
                    "&keyword=&duration=$bestSecond&hash=$bestHash&album_id=$bestAlbum&lrcx=1",
                UA_MOBILE,
            ) ?: return null,
        ) ?: return null
        val cands = krc.optJSONArray("candidates") ?: return null
        if (cands.length() == 0) return null

        /* 候选里的 duration 是毫秒：挑和当前曲目时长最接近的那条 */
        var id = ""
        var accessKey = ""
        var bestDiff = Long.MAX_VALUE
        for (i in 0 until cands.length()) {
            val c = cands.optJSONObject(i) ?: continue
            val dur = c.optLong("duration")
            val diff = if (durationMs > 0L && dur > 0L) abs(dur - durationMs) else 0L
            if (diff < bestDiff) {
                bestDiff = diff
                id = c.optString("id")
                accessKey = c.optString("accesskey")
            }
        }
        if (id.isEmpty() || accessKey.isEmpty()) return null
        return kugouDownload(id, accessKey)
    }

    /** 酷狗歌词下载：base64 + UTF-8 BOM */
    private fun kugouDownload(id: String, accessKey: String): Hit? {
        val dl = json(
            get(
                "https://lyrics.kugou.com/download?ver=1&client=pc" +
                    "&id=$id&accesskey=$accessKey&fmt=lrc&charset=utf8",
                UA_MOBILE,
            ) ?: return null,
        ) ?: return null
        val encoded = dl.optString("content")
        if (encoded.isEmpty()) return null
        val lrc = runCatching {
            String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8).removePrefix("\uFEFF")
        }.getOrNull().orEmpty()
        if (!Lyrics.looksLikeLrc(lrc)) return null
        return Hit(lrc, "酷狗")
    }

    // ============================ 网易云 ============================

    /**
     * 网易云：`/api/song/lyric` 的**免加密**版本（weapi 那套要 AES+RSA，
     * 而 App 端只需要读一篇歌词，用不到账号）。
     *
     * 曲目 id 是纯数字，直接来自 `MEDIA_ID`，不猜、不搜索。
     */
    private fun netease(id: String): Hit? {
        if (!ID_DIGITS.matches(id)) return null
        val url = "https://music.163.com/api/song/lyric?id=$id&lv=-1&kv=-1&tv=-1"
        val root = json(get(url, referer = "https://music.163.com/") ?: return null) ?: return null
        if (root.optBoolean("nolyric") || root.optBoolean("uncollected")) return null
        val lrc = root.optJSONObject("lrc")?.optString("lyric").orEmpty()
        if (!Lyrics.looksLikeLrc(lrc)) return null
        return Hit(lrc, "网易云")
    }

    /**
     * 网易云**按名搜索**兜底：`/api/search/get/web` 是免登录 GET（不用 weapi 那套
     * AES+RSA），结果里自带歌名/歌手/时长，正好够三项自证。
     *
     * 为什么一定要自证：网易云同名翻唱、加速版、DJ 版极多，只按歌名取第一条
     * 大概率贴错歌 —— 错词比没词更糟（用户根本察觉不到，只会觉得"歌词对不上"）。
     *
     * 版权残缺是它的老问题（周杰伦整系、部分独家曲目搜不到），所以这条排在
     * 酷狗和 QQ 之后，纯粹当第三道网。
     */
    private fun neteaseSearch(title: String, artist: String, durationMs: Long): Hit? {
        val kw = URLEncoder.encode("$title $artist".trim(), "UTF-8")
        val root = json(
            get(
                "https://music.163.com/api/search/get/web?s=$kw&type=1&offset=0&limit=8",
                referer = "https://music.163.com/",
            ) ?: return null,
        ) ?: return null
        val list = root.optJSONObject("result")?.optJSONArray("songs") ?: return null

        var bestId = ""
        var bestScore = Double.MIN_VALUE
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val name = o.optString("name")
            if (!nameMatch(title, name)) continue
            val singers = ArrayList<String>(2)
            o.optJSONArray("artists")?.let { arr ->
                for (j in 0 until arr.length()) {
                    arr.optJSONObject(j)?.optString("name")?.let { singers.add(it) }
                }
            }
            if (!artistMatch(artist, singers.joinToString("/"))) continue
            /* 这个接口的 duration 是**毫秒**（酷狗那边是秒，别抄错） */
            val ms = o.optLong("duration")
            var score = 0.0
            if (durationMs > 0L && ms > 0L) {
                val diff = abs(ms - durationMs)
                /* 差 8 秒以上判为别的版本（现场/伴奏/升调），宁可没有 */
                if (diff > 8_000L) continue
                score += 20.0 - diff / 1000.0
            }
            if (norm(name) == norm(title)) score += 10.0
            if (score > bestScore) {
                bestScore = score
                bestId = o.optString("id")
            }
        }
        if (bestId.isEmpty()) return null
        return netease(bestId)
    }

    // ============================ 酷我 ============================

    /**
     * 酷我：`newh5/singles/songinfoandlrc` 返回的是**逐句 JSON**（时间用秒的
     * 浮点字符串），这里换算成标准 LRC。
     */
    private fun kuwo(id: String): Hit? {
        if (!ID_DIGITS.matches(id)) return null
        val url = "https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=$id&httpsStatus=1"
        val root = json(get(url) ?: return null) ?: return null
        val list = root.optJSONObject("data")?.optJSONArray("lrclist") ?: return null
        if (list.length() == 0) return null
        val sb = StringBuilder(list.length() * 24)
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val secs = o.optString("time").toDoubleOrNull() ?: continue
            sb.append(LyricFormats.tag(secs)).append(o.optString("lineLyric")).append('\n')
        }
        val lrc = sb.toString()
        if (!Lyrics.looksLikeLrc(lrc)) return null
        return Hit(lrc, "酷我")
    }

    // ============================ QQ 音乐 ============================

    /**
     * QQ 音乐：`fcg_query_lyric_new.fcg` 是网页播放器自己在用的接口，
     * 只要 `songmid`（14 位字母数字，播放器通常就填在 `MEDIA_ID` 里）。
     *
     * 必须带 `Referer: https://y.qq.com/`，否则返回 html 或空。
     */
    private fun qq(mid: String): Hit? {
        if (!ID_MID.matches(mid)) return null
        val url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg" +
            "?songmid=$mid&format=json&nobase64=1&g_tk=5381"
        val root = json(get(url, referer = "https://y.qq.com/portal/player.html") ?: return null)
            ?: return null
        val lrc = root.optString("lyric")
        if (!Lyrics.looksLikeLrc(lrc)) return null
        return Hit(lrc, "QQ音乐")
    }

    /** QQ 没有可用的 mid 时：用网页搜索接口按歌名+歌手找 mid，再取词 */
    private fun qqSearch(title: String, artist: String, durationMs: Long): Hit? {
        val kw = URLEncoder.encode("$title $artist".trim(), "UTF-8")
        val root = json(
            get(
                "https://c.y.qq.com/soso/fcgi-bin/client_search_cp" +
                    "?format=json&p=1&n=8&w=$kw",
                referer = "https://y.qq.com/",
            ) ?: return null,
        ) ?: return null
        val list = root.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list")
            ?: return null
        var bestMid = ""
        var bestScore = Double.MIN_VALUE
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val name = o.optString("songname")
            if (!nameMatch(title, name)) continue
            val singers = ArrayList<String>(2)
            o.optJSONArray("singer")?.let { arr ->
                for (j in 0 until arr.length()) {
                    arr.optJSONObject(j)?.optString("name")?.let { singers.add(it) }
                }
            }
            if (!artistMatch(artist, singers.joinToString("/"))) continue
            val interval = o.optLong("interval")
            var score = 0.0
            if (durationMs > 0L && interval > 0L) {
                val diff = abs(interval * 1000L - durationMs)
                if (diff > 8_000L) continue
                score += 20.0 - diff / 1000.0
            }
            if (norm(name) == norm(title)) score += 10.0
            if (score > bestScore) {
                bestScore = score
                bestMid = o.optString("songmid")
            }
        }
        if (bestMid.isEmpty()) return null
        return qq(bestMid)
    }

    // ============================ 校验 ============================

    /**
     * 接口返回的曲目和"屏上正在放的那一首"是不是同一首。
     *
     * 三项：歌名对得上、歌手对得上、时长差不超过 6 秒。
     * 时长是硬条件 —— 同名不同版本（现场版/伴奏/翻唱）全靠它区分。
     */
    private fun sameSong(
        title: String,
        artist: String,
        durationMs: Long,
        name: String,
        artists: List<String>,
        remoteDurationMs: Long,
    ): Boolean {
        if (!nameMatch(title, name)) return false
        if (artist.isNotEmpty() && artists.isNotEmpty()) {
            if (!artistMatch(artist, artists.joinToString("/"))) return false
        }
        if (durationMs > 20_000L && remoteDurationMs > 20_000L) {
            if (abs(remoteDurationMs - durationMs) > 6_000L) return false
        }
        return true
    }

    /** 歌名匹配：完全相等，或一边包含另一边（接口常给它自己加工过的标题） */
    private fun nameMatch(mine: String, theirs: String): Boolean {
        val a = norm(mine)
        val b = norm(theirs)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        return a.length >= 2 && b.length >= 2 && (a.contains(b) || b.contains(a))
    }

    private fun artistMatch(mine: String, theirs: String): Boolean {
        val a = norm(mine)
        if (a.isEmpty()) return true
        val b = norm(theirs)
        if (b.isEmpty()) return false
        return b.contains(a) || a.contains(b)
    }

    /** 归一化：只留字母数字与汉字，小写。括号、破折号、空格全去掉 */
    private fun norm(s: String): String {
        if (s.isEmpty()) return ""
        val sb = StringBuilder(s.length)
        for (c in s) if (c.isLetterOrDigit()) sb.append(c.lowercaseChar())
        return sb.toString()
    }

    private fun json(body: String): JSONObject? =
        runCatching { JSONObject(body.trim().removePrefix("\uFEFF")) }.getOrNull()

    /* 各家的曲目 id 形态：汽水/网易云/酷我是纯数字；酷狗是 32 位 hash；
       QQ 的 songmid 恒为 14 位且以 `00` 开头 */
    private val ID_DIGITS = Regex("""\d{5,24}""")
    private val ID_HEX32 = Regex("""[0-9a-fA-F]{32}""")
    private val ID_MID = Regex("""00[0-9A-Za-z]{12}""")

    // ============================ HTTP ============================

    /**
     * 极简 GET。失败一律返回 null（歌词是"锦上添花"，异常不该冒泡）。
     *
     * 超时给得从容（连接 4s / 读 5s）：这些接口首次要 TLS 握手，手机刚连上
     * WiFi 时偶尔慢一拍。整个调用在后台串行线程里，不卡界面。
     */
    private fun get(url: String, ua: String = UA_BROWSER, referer: String? = null): String? {
        var conn: HttpURLConnection? = null
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            conn = c
            c.connectTimeout = 4_000
            c.readTimeout = 5_000
            c.requestMethod = "GET"
            c.setRequestProperty("User-Agent", ua)
            c.setRequestProperty("Accept", "*/*")
            /* 别让服务端回 gzip：省一层解压，也避免个别接口给出损坏的流 */
            c.setRequestProperty("Accept-Encoding", "identity")
            if (referer != null) c.setRequestProperty("Referer", referer)
            if (c.responseCode !in 200..299) {
                Log.w(TAG, "HTTP ${c.responseCode} ${url.take(70)}")
                return null
            }
            val bytes = c.inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) return null
            String(bytes, Charsets.UTF_8)
        } catch (t: Throwable) {
            Log.w(TAG, "请求失败 ${url.take(70)}: ${t.javaClass.simpleName} ${t.message}")
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
