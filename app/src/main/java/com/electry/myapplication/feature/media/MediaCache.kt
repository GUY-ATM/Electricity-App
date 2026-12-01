package com.electry.myapplication.feature.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * 媒体数据的**跨进程磁盘缓存**：歌词（LRC 原文）与封面（已裁圆的 140×140 JPEG）。
 *
 * ── 为什么必须有这一层（2026-11-21 用户点明的设计前提）──────────────────────
 * 「手机端预处理」的意义不只是省固件的算力，更是让设备屏上的内容**不再依赖
 * 播放器此刻还愿不愿意给**。可预见的典型场景：
 *
 *   · 用户先暂停了某一首，**之后**才打开中继（甚至 App 进程已经被系统回收过一轮）；
 *   · 此时播放器可能不再刷新通知、不再给整篇 LRC，有的连 largeIcon 都收回了；
 *   · 中继要么把**手上已有的**封面和歌词直接推过去，要么就得重新联网取词 ——
 *     而宿舍那种"手机连的就是 ESP 自己"的环境里，联网根本走不通。
 *
 * [MediaRepository.coverCache] 和 [OnlineLyrics] 的 LRU 都活在**堆**上，进程一死
 * 就全没了。这里补一层文件缓存：键是曲目 / 封面的**指纹**（不是标题，见
 * [NowPlayingBridge.artSourceKeyOf]），值是最终产物（LRC 原文、编码好的 JPEG），
 * 冷启动直接命中，**一次网络请求都不发**。
 *
 * ── 边界 ──────────────────────────────────────────────────────────────────
 * · 只读写自己的两个子目录，不碰用户的任何文件；
 * · 文件名 = 键的 MD5（键里含包名、URI、时长，什么字符都有，不能直接当文件名）；
 * · 容量硬限（[LYRIC_MAX_FILES] 首 / [COVER_MAX_FILES] 张），超了按 mtime 删最旧
 *   —— 这是缓存不是资料库；
 * · 写全部走单线程后台队列，主线程一次都不碰磁盘；
 * · 读的接口是同步的，**只允许后台线程调**（[NowPlayingBridge.requestArt] 的
 *   `artExecutor`、[OnlineLyrics] 的取词线程池）。
 */
internal object MediaCache {

    private const val TAG = "MediaCache"

    private const val LYRICS_DIR = "media_lyrics"
    private const val COVERS_DIR = "media_covers"

    /** 歌词最多留这么多首。一首 LRC 通常 5~30 KB，40 首 < 1.5 MB */
    private const val LYRIC_MAX_FILES = 40

    /** 封面最多留这么多张。一张 140×140 圆形 JPEG 4~8 KB，60 张 < 0.5 MB */
    private const val COVER_MAX_FILES = 60

    /** 单张封面上限：正常 4~8 KB，给到 24 KB 是防脏数据把磁盘吃满 */
    private const val COVER_MAX_BYTES = 24 * 1024

    /** 读封面时接受的边长上限（正常就是 140；放宽到 512 只为容错） */
    private const val COVER_MAX_PX = 512

    /** 歌词文件头前缀，后面跟来源名（"酷狗" / "网易云"…），只用于事件行措辞 */
    private const val HEADER = "#src="

    private const val HEX = "0123456789abcdef"

    private var lyricsDir: File? = null
    private var coversDir: File? = null

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "media-cache-io").apply { isDaemon = true }
    }

    fun init(context: Context) {
        if (lyricsDir != null) return
        val base = context.applicationContext.filesDir
        val l = File(base, LYRICS_DIR).also { runCatching { it.mkdirs() } }
        val c = File(base, COVERS_DIR).also { runCatching { it.mkdirs() } }
        lyricsDir = l.takeIf { it.isDirectory }
        coversDir = c.takeIf { it.isDirectory }
        if (lyricsDir == null || coversDir == null) {
            Log.w(TAG, "缓存目录不可用，本次运行退化为纯内存缓存")
        }
    }

    // ============================ 歌词 ============================

    /** 一首从磁盘捞回来的歌词。[source] 空串 = 老格式/来源未知，只影响事件行措辞 */
    class CachedLyric(val lrc: String, val source: String)

    /**
     * 存一首歌词。**异步**，调用方立刻返回。
     *
     * 重复写同一首是常态（网络取回、复核重试），内容一样就不重写，
     * 只把 mtime 往后挪 —— 让"最近听过的那几首"在 [prune] 里活得久一点。
     */
    fun putLyric(key: String, lrc: String, source: String) {
        val dir = lyricsDir ?: return
        if (key.isEmpty() || lrc.isEmpty()) return
        io.execute {
            runCatching {
                val f = File(dir, nameOf(key, "lrc"))
                val body = HEADER + source + "\n" + lrc
                if (!f.isFile || f.length() != body.toByteArray(Charsets.UTF_8).size.toLong()) {
                    f.writeText(body)
                }
                f.setLastModified(System.currentTimeMillis())
                prune(dir, LYRIC_MAX_FILES)
            }.onFailure { Log.w(TAG, "写歌词缓存失败: ${it.message}") }
        }
    }

    /**
     * 同步读一首歌词。**只给后台线程调**。
     *
     * 读出来还要过一次 [Lyrics.looksLikeLrc]：磁盘上的东西可能是上一版程序写的、
     * 也可能中途写坏。校验不过就当没命中并删掉 —— 宁可重新联网，
     * 也不能把一段垃圾当歌词推到设备屏上。
     */
    fun loadLyric(key: String): CachedLyric? {
        val dir = lyricsDir ?: return null
        if (key.isEmpty()) return null
        val f = File(dir, nameOf(key, "lrc"))
        if (!f.isFile) return null
        return runCatching {
            val text = f.readText().removePrefix("\uFEFF")
            val nl = text.indexOf('\n')
            val hasHead = nl > 0 && text.startsWith(HEADER)
            val head = if (hasHead) text.substring(HEADER.length, nl) else ""
            val body = if (hasHead) text.substring(nl + 1) else text
            if (!Lyrics.looksLikeLrc(body)) {
                f.delete()
                return null
            }
            f.setLastModified(System.currentTimeMillis())
            CachedLyric(body, head)
        }.getOrNull()
    }

    // ============================ 封面 ============================

    /**
     * 存一张已编码好的封面（[MediaRepository.encodeCoverCircular] 的产物）。
     *
     * 键用**不含 artSerial 的封面指纹**：同一首歌的封面不该因为位图代次不同
     * 而分成两个文件，否则冷启动时得靠猜代次才能命中。
     */
    fun putCover(key: String, jpeg: ByteArray) {
        val dir = coversDir ?: return
        if (key.isEmpty() || jpeg.isEmpty() || jpeg.size > COVER_MAX_BYTES) return
        io.execute {
            runCatching {
                val f = File(dir, nameOf(key, "jpg"))
                if (!f.isFile || f.length() != jpeg.size.toLong()) f.writeBytes(jpeg)
                f.setLastModified(System.currentTimeMillis())
                prune(dir, COVER_MAX_FILES)
            }.onFailure { Log.w(TAG, "写封面缓存失败: ${it.message}") }
        }
    }

    /**
     * 同步读一张封面位图。**只给后台线程调**（主线程读文件会卡帧）。
     *
     * 尺寸校验的意义：这个文件是"我们自己的缓存"，但磁盘上什么都可能发生
     * （用户清理工具截断、多进程写坏）。超出 [COVER_MAX_BYTES] 或边长离谱的
     * 一律当脏数据删掉，绝不让 `decodeByteArray` 去分配一张 4000×4000 的图。
     */
    fun loadCover(key: String): Bitmap? {
        val dir = coversDir ?: return null
        if (key.isEmpty()) return null
        val f = File(dir, nameOf(key, "jpg"))
        if (!f.isFile) return null
        if (f.length() > COVER_MAX_BYTES) {
            runCatching { f.delete() }
            return null
        }
        return runCatching {
            val bytes = f.readBytes()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth !in 1..COVER_MAX_PX || bounds.outHeight !in 1..COVER_MAX_PX) {
                f.delete()
                return null
            }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            f.setLastModified(System.currentTimeMillis())
            bmp
        }.getOrNull()
    }

    // ============================ 内部 ============================

    /** 键 → 文件名。MD5 十六进制 + 扩展名，永远合法、定长、不暴露内容 */
    private fun nameOf(key: String, ext: String): String {
        val md = MessageDigest.getInstance("MD5").digest(key.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(md.size * 2 + 4)
        for (b in md) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.append('.').append(ext).toString()
    }

    /** 只留最近用过的 [max] 个文件（访问会把 mtime 往后挪，见各自的读方法） */
    private fun prune(dir: File, max: Int) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= max) return
        files.sortedBy { it.lastModified() }
            .take(files.size - max)
            .forEach { runCatching { it.delete() } }
    }
}
