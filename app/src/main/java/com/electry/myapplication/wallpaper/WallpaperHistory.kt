package com.electry.myapplication.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.CRC32

/**
 * 一条屏保成品记录。
 *
 * **生成完成就记一笔，不必等到上传成功**（2026-11-11 用户要求）。这样用户把同一份
 * 素材、同一套参数再点一次「生成」时，可以直接拿这份成品，不用重新编码 ——
 * 256 色加抖动那一档要三秒，重复算是纯浪费。
 *
 * **存的是编码后的成品（WPAK 字节流），不是原图**。理由：
 *  1. 再传一次是零成本的 —— 不用重新选文件、不用重新解码 60 帧 GIF、不用再量化一遍，
 *     点一下就按原来那份字节流重发，内容和上次**逐字节相同**；
 *  2. 原文件被删除 / 移动 / 权限失效之后，这条记录依然能传（用户从相册手滑删掉的情况太多了）；
 *  3. 体积可控：一条最多 6 MB，总上限 40 MB，都是应用私有目录，不占用户可见空间。
 *
 * 代价是「载入历史后不能再调位置/画质」—— 那需要原始像素。所以记录里同时留了原文件
 * 的 `uri`：文件还在就顺手把 [WallpaperSource] 一起恢复，能继续调；不在了就只读可传。
 */
data class WallpaperHistoryEntry(
    /** 内容指纹：`crc32-长度`。同一份字节流永远同一个 id，重复上传只会刷新时间 */
    val id: String,
    val name: String,
    val animated: Boolean,
    val frames: Int,
    val fps: Int,
    /**
     * 用户当时在界面里选的帧率档位。
     *
     * [fps] 是**编码后回算的真实帧率**（帧数被 [WP_MAX_FRAMES] 截断时会低于所选值），
     * 拿它当缓存命中条件会永远匹配不上长素材。旧数据没有这个字段，读出来是 0，
     * 表示"不可比"，命中判断那一项就不比了。
     */
    val requestedFps: Int,
    val frameBytes: Int,
    /** WPAK 总字节数（含 32 字节头） */
    val bytes: Int,
    /** [WallpaperQuality] 的枚举名，用于还原 */
    val qualityName: String,
    val dither: Boolean,
    /* 摆放参数：历史里存一份，载入时能把滑杆恢复成上次的样子 */
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float,
    val srcWidth: Int,
    val srcHeight: Int,
    val durationMs: Int,
    /** 原文件的 content:// URI；可能已失效（文件被删/被移走） */
    val uri: String?,
    /**
     * 这一包是**横屏构图**烘进竖屏缓冲的（2026-11-24）。
     *
     * 必须存：`scale/offsetX/offsetY` 是**画布像素**，横屏画布是 320×172、
     * 竖屏是 172×320，同一组数字在两种朝向下指的是完全不同的构图。
     * 不存的话，载入一条横屏历史会被当成竖屏还原 —— 预览和成品对不上。
     */
    val landscape: Boolean,
    /**
     * 编码这份包时的算法版本（见 [WallpaperEncoder.ENCODE_REV]）。
     *
     * 同一个文件 + 同一套参数，旧版本编出来的像素可能是错的（例如 2026-11-28 之前
     * 横屏烘反了 180°）。缓存命中时比一下这个号，旧包一律不复用，宁可重编一次，
     * 也不要把一张"设备上颠倒"的图再推回设备。旧数据没有这个字段，读出来是 0。
     */
    val rev: Int,
    val savedAt: Long,
    /** 最后一次「上传成功」的时间，列表按它倒序 */
    val usedAt: Long,
)

/**
 * 屏保上传历史的本地存储（2026-11-10）。
 *
 * 目录结构（`context.filesDir` 下，应用私有，卸载即清）：
 *
 * ```
 * wallpaper_history/
 * ├── index.json                  # 元数据 + 排序，原子写（先写 .tmp 再改名）
 * └── <id>/
 *     ├── pkg.wpak                # 编码后的成品，原样重发
 *     ├── thumb.png               # 172×320 预览（设备真实会显示的样子，已量化）
 *     └── orig.jpg                # 344×640 未量化预览（缩略图墙用，见 [thumbnail]）
 * ```
 *
 * 淘汰规则：最多 [MAX_ENTRIES] 条、总计不超过 [MAX_TOTAL_BYTES]，按 `usedAt` 从旧到新删。
 * 单独一条超过 [MAX_ENTRY_BYTES] 的直接不记（上传器本来也会拦）。
 */
object WallpaperHistory {

    private const val ROOT_DIR = "wallpaper_history"
    private const val INDEX_FILE = "index.json"
    private const val PKG_FILE = "pkg.wpak"
    private const val THUMB_FILE = "thumb.png"

    /* 缩略图墙专用的「原始画质」预览（2026-11-12）。
     * 与 [THUMB_FILE] 分开存，因为两者用途完全相反：
     *   thumb.png = 设备真实会显示的样子（已量化，172×320，会掉色阶）
     *   orig.jpg  = 用户眼里的原图（未量化，344×640，只做过裁切缩放）
     * 混用会出问题：拿 orig 当包预览，设备预览会显示"没处理的颜色"；
     * 拿 thumb 当墙缩略图，就是用户抱怨的"比相册里糊很多"。 */
    private const val ORIGIN_FILE = "orig.jpg"

    /* 12 = 3 页 × 4 张，正好铺满「最近上传」的横向翻页。
     * 总字节上限跟着放大：12 条都按单条 6 MB 满载预留，否则条数够了也会被体积挤掉。 */
    private const val MAX_ENTRIES = 12
    private const val MAX_TOTAL_BYTES = 72L * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 6 * 1024 * 1024

    /* ======================== 路径 ======================== */

    private fun root(context: Context) = File(context.filesDir, ROOT_DIR)
    private fun dirOf(context: Context, id: String) = File(root(context), id)
    fun packageFile(context: Context, id: String) = File(dirOf(context, id), PKG_FILE)
    fun thumbFile(context: Context, id: String) = File(dirOf(context, id), THUMB_FILE)
    private fun originFile(context: Context, id: String) = File(dirOf(context, id), ORIGIN_FILE)

    /* ======================== 读 ======================== */

    /** 按使用时间倒序返回。**只返回包文件还在的**（防止目录被外部清掉后列表里出现空条目）。 */
    suspend fun list(context: Context): List<WallpaperHistoryEntry> =
        withContext(Dispatchers.IO) { readIndex(context) }

    /**
     * 同步版 [list]，**只用于首帧**。
     *
     * 读的是几 KB 的 index.json 加几次文件存在性检查，远不到一毫秒；反过来，
     * 若先给 UI 一个空列表、再异步补齐，「最近上传」这张卡就是后插进来的，
     * 会把下面的预览卡整体往下推一截 —— 用户看到的是"进页面时闪一下"。
     * 首帧就拿到真实条数，卡片数量和位置一次到位，不存在插入位移。
     *
     * 缩略图不在这里读（PNG 解码要上百毫秒），仍然走异步，由调用方填占位。
     */
    fun listBlocking(context: Context): List<WallpaperHistoryEntry> =
        runCatching { readIndex(context) }.getOrDefault(emptyList())

    private fun readIndex(context: Context): List<WallpaperHistoryEntry> {
        val f = File(root(context), INDEX_FILE)
        if (!f.exists()) return emptyList()
        val items = runCatching {
            val arr = JSONObject(f.readText()).optJSONArray("items") ?: JSONArray()
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
        }.getOrElse { emptyList() }
        return items
            .filter { packageFile(context, it.id).exists() }
            .sortedByDescending { it.usedAt }
    }

    /**
     * 列表里那个"小屏幕"要用的图 —— **优先未量化的 orig.jpg**（2026-11-12）。
     *
     * 用户的原话是"最近上传的缩略图也要展示原始的画质"：编码后的 172×320 在墙上
     * 被放大两倍多，还带着调色板色带，和相册里看的完全不是一张图。所以这里先取
     * orig.jpg（344×640、ARGB 原色）。
     *
     * 回落到 thumb.png 只为了兼容本次更新之前记下的老条目 —— 那些还没有 orig.jpg。
     * 它们会在下一次被「生成」复用时补写（见 [writeOrigin]）。
     */
    suspend fun thumbnail(context: Context, entry: WallpaperHistoryEntry): Bitmap? =
        withContext(Dispatchers.IO) {
            decodeFile(originFile(context, entry.id)) ?: decodeFile(thumbFile(context, entry.id))
        }

    /** 这条记录有没有原画质预览。UI 用来决定要不要补写一张。 */
    fun hasOrigin(context: Context, id: String): Boolean = originFile(context, id).exists()

    /** 给已有记录补写原画质预览（老记录第一次被复用时走这里）。 */
    suspend fun writeOrigin(context: Context, id: String, bmp: Bitmap) = withContext(Dispatchers.IO) {
        runCatching { writeOriginFile(dirOf(context, id), bmp) }
        Unit
    }

    private fun decodeFile(f: File): Bitmap? {
        if (!f.exists()) return null
        return runCatching {
            BitmapFactory.decodeFile(
                f.absolutePath,
                BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
            )
        }.getOrNull()
    }

    private fun writeOriginFile(dir: File, bmp: Bitmap) {
        File(dir, ORIGIN_FILE).outputStream().use {
            /* 90 是"看不出损失"和"体积可以忽略"的平衡点：344×640 约 40~90 KB，
             * 12 条加起来也就 1 MB 上下，相对单条最多 6 MB 的包可以忽略不计。 */
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, it)
        }
    }

    /**
     * 把一条记录还原成可以直接上传的 [WallpaperPackage]。
     *
     * 预览图取的是 **thumb.png**（不是 [thumbnail]）—— 它是这个包编出来的第一帧，
     * 颜色已经量化成设备真实显示的样子。这里不能图省事用 [thumbnail]：
     * 那个优先返回未量化的 orig.jpg，装进 [WallpaperPackage.preview] 会让
     * "实际显示效果"那屏展示出设备根本画不出来的颜色。
     */
    suspend fun loadPackage(context: Context, entry: WallpaperHistoryEntry): WallpaperPackage? =
        withContext(Dispatchers.IO) {
            val f = packageFile(context, entry.id)
            if (!f.exists()) return@withContext null
            val bytes = runCatching { f.readBytes() }.getOrNull() ?: return@withContext null
            if (bytes.size != entry.bytes) return@withContext null
            val preview = decodeFile(thumbFile(context, entry.id)) ?: return@withContext null
            val quality = runCatching { WallpaperQuality.valueOf(entry.qualityName) }
                .getOrDefault(WallpaperQuality.LOSSLESS)
            WallpaperPackage(
                bytes = bytes,
                animated = entry.animated,
                frames = entry.frames.coerceAtLeast(1),
                fps = entry.fps,
                frameBytes = entry.frameBytes,
                preview = preview,
                quality = quality,
                dither = entry.dither,
            )
        }

    /* ======================== 复用 ======================== */

    /**
     * 找出「同一份素材 + 同一套参数」已经编好的包，用来跳过重复编码。
     *
     * 判定条件必须覆盖**所有影响输出的输入**，少一项就会拿错包：素材（文件名、
     * 原始宽高、循环时长）、编码参数（画质、抖动、所选帧率）、摆放（缩放 + 两向位移）。
     *
     * 用文件名而不是 URI 当主键，是顺着用户的心智"同一个文件"来的：从相册再选一次
     * 同一张图，Photo Picker 给的 URI 可能不一样（不同的 document id），
     * 但名字、尺寸、时长都对得上。反过来，同名但内容不同的两个文件，
     * 尺寸和时长同时撞车的概率很低；真撞了也只是复用了一张视觉几乎一样的图。
     */
    fun findReusable(
        context: Context,
        name: String,
        srcWidth: Int,
        srcHeight: Int,
        durationMs: Int,
        quality: WallpaperQuality,
        dither: Boolean,
        requestedFps: Int,
        transform: WallpaperTransform,
        orientation: WallpaperOrientation = WallpaperOrientation.PORTRAIT,
    ): WallpaperHistoryEntry? = runCatching {
        readIndex(context).firstOrNull { e ->
            e.name.equals(name, ignoreCase = true) &&
                e.srcWidth == srcWidth &&
                e.srcHeight == srcHeight &&
                e.durationMs == durationMs &&
                e.qualityName == quality.name &&
                e.dither == dither &&
                // 旧记录没存档位（0）：这一项放过，别让历史数据永远命中不了
                (e.requestedFps == 0 || e.requestedFps == requestedFps) &&
                e.scale == transform.scale &&
                e.offsetX == transform.offsetX &&
                e.offsetY == transform.offsetY &&
                /* 朝向必须一致：同一张图、同一组摆位数字，横屏和竖屏编出来是
                 * 两幅完全不同的画面，命中错了就是把上一版顶上去。 */
                e.landscape == orientation.isLandscape &&
                /* 编码算法版本必须一致：旧版把横屏烘反了 180°，
                 * 复用那条包等于把错的那一版再传一次。 */
                e.rev >= WallpaperEncoder.ENCODE_REV
        }
    }.getOrNull()

    /* ======================== 写 ======================== */

    /**
     * 记一笔成品。**生成完成和上传成功两个时机都会调它**（前者为了复用，后者为了
     * 把人肉用过的排到前面）。
     *
     * 两条去重规则：
     *
     * 1. **同一份字节流**重复记录不新增条目，只刷新 `usedAt`（顺带补上缺失的原文件
     *    URI），列表里不会出现一串一模一样的缩略图。
     * 2. **同一份素材**只留最近生成的那一条（2026-11-11 用户要求）。
     *
     * 第 2 条是补第 1 条的漏：字节指纹随画质/帧率/摆放变化，同一个文件换一档画质
     * 再生成就是另一个 id，于是"同一个文件"在墙上留下好几张只差一点点的缩略图，
     * 用户根本分不出哪张是当前用的。用户的说法很直接 —— 最新上传里同一个文件
     * 只该有最近一次生成的画质。所以旧的那条连同它的包目录一起删掉。
     *
     * 判"同一份素材"用文件名 + 原始宽高 + 循环时长（同名同尺寸同时长，实际就是同一个
     * 文件）；名字为空（某些来源拿不到文件名）时不参与这条规则，宁可多留一条也不误删。
     */
    suspend fun record(
        context: Context,
        pkg: WallpaperPackage,
        transform: WallpaperTransform,
        name: String?,
        uri: String?,
        srcWidth: Int,
        srcHeight: Int,
        durationMs: Int,
        requestedFps: Int = 0,
        /* 未量化的原画质预览（见 [WallpaperEncoder.renderOrigin]），只给缩略图墙用。
         * 传 null 也照样能记一条，只是墙上会退回编码后的 thumb.png（会糊一点）。 */
        origin: Bitmap? = null,
        /* 这一包是不是横屏构图。命中已有条目时要跟着更新 —— 同一份字节流也可能
         * 是"同一张图先横屏生成、再竖屏生成"里后来那一版。 */
        landscape: Boolean = false,
    ): List<WallpaperHistoryEntry> = withContext(Dispatchers.IO) {
        if (pkg.bytes.size > MAX_ENTRY_BYTES) return@withContext readIndex(context)

        val id = idOf(pkg.bytes)
        val now = System.currentTimeMillis()
        val existing = readIndex(context)
        val found = existing.firstOrNull { it.id == id }
        /* 同一份素材的旧成品（换了画质/帧率/摆位又生成一次的那几条）。
         * 它们必须让位：留着的话墙上会出现同一个文件的多张近似缩略图，
         * 用户既分不清也没法判断哪张对应现在这套参数。 */
        val superseded = existing.filter {
            it.id != id && sameSource(it, name, srcWidth, srcHeight, durationMs)
        }

        val entry = if (found != null) {
            found.copy(
                usedAt = now,
                name = if (found.name.isBlank()) name ?: found.name else found.name,
                uri = found.uri ?: uri,
                /* 文件还在的话，摆放参数可能被用户改过又重传了一次，跟着更新 */
                scale = transform.scale,
                offsetX = transform.offsetX,
                offsetY = transform.offsetY,
                /* 旧条目没记过档位，现在知道了就补上 */
                requestedFps = if (requestedFps > 0) requestedFps else found.requestedFps,
                landscape = landscape,
                /* 这份字节流是当前算法编出来的，标记成最新版本 */
                rev = WallpaperEncoder.ENCODE_REV,
            )
        } else {
            val ok = runCatching {
                val d = dirOf(context, id)
                d.mkdirs()
                File(d, PKG_FILE).writeBytes(pkg.bytes)
                File(d, THUMB_FILE).outputStream().use {
                    pkg.preview.compress(Bitmap.CompressFormat.PNG, 92, it)
                }
                if (origin != null) writeOriginFile(d, origin)
            }.isSuccess
            if (!ok) {
                dirOf(context, id).deleteRecursively()
                return@withContext existing
            }
            WallpaperHistoryEntry(
                id = id,
                name = name?.takeIf { it.isNotBlank() } ?: "屏保 ${existing.size + 1}",
                animated = pkg.animated,
                frames = pkg.frames,
                fps = pkg.fps,
                requestedFps = requestedFps,
                frameBytes = pkg.frameBytes,
                bytes = pkg.bytes.size,
                qualityName = pkg.quality.name,
                dither = pkg.dither,
                scale = transform.scale,
                offsetX = transform.offsetX,
                offsetY = transform.offsetY,
                srcWidth = srcWidth,
                srcHeight = srcHeight,
                durationMs = durationMs,
                uri = uri,
                landscape = landscape,
                rev = WallpaperEncoder.ENCODE_REV,
                savedAt = now,
                usedAt = now,
            )
        }

        /* 命中已有条目时（同一份字节流又记了一次），顺手补上它缺的原画质预览。
         * 本次更新之前记下的老条目只有 thumb.png，不补的话它会一直在墙上糊着。 */
        if (found != null && origin != null && !hasOrigin(context, id)) {
            runCatching { writeOriginFile(dirOf(context, id), origin) }
        }

        /* 新条目顶掉旧的同素材条目：按 id 替换同名那条，再把被顶掉的整条剔出去。
         * 顺序不能反 —— 先 filter 再 map 会漏掉 found 命中的那一份。 */
        val supersededIds = superseded.mapTo(HashSet()) { it.id }
        val next = if (found != null) {
            existing.map { if (it.id == id) entry else it }
        } else {
            listOf(entry) + existing
        }.filterNot { it.id in supersededIds }
        /* 字节不在了就该清掉目录，否则 pkg.wpak 会一直占着私有空间，
         * 而 index.json 里已经没有任何一条指向它 —— 用户永远看不到、也删不掉。 */
        supersededIds.forEach { runCatching { dirOf(context, it).deleteRecursively() } }
        writeIndex(context, next)
    }

    /**
     * 两条记录是不是「同一份素材」。
     *
     * 用文件名 + 原始宽高 + 循环时长判定：同名同尺寸同时长，实际上就是同一个文件。
     * 不比较 URI —— 从相册再选一次同一张图，Photo Picker 给的 document id 会变，
     * 但用户眼里那就是"同一个文件"，我们的去重口径必须跟他一致。
     *
     * [name] 为空时一律返回 false：拿不到文件名的来源（某些分享入口）无法可靠判重，
     * 宁可多留一条也不要误删用户真上传过的包。
     */
    private fun sameSource(
        e: WallpaperHistoryEntry,
        name: String?,
        srcWidth: Int,
        srcHeight: Int,
        durationMs: Int,
    ): Boolean {
        val n = name?.takeIf { it.isNotBlank() } ?: return false
        return e.name.equals(n, ignoreCase = true) &&
            e.srcWidth == srcWidth &&
            e.srcHeight == srcHeight &&
            e.durationMs == durationMs
    }

    /**
     * 一次性收拾旧版构图留下的历史数据（2026-11-28）。
     *
     * 旧代码有两个已被证实的问题，改完之后**历史里的旧数据不会自己变好**：
     *
     *  1. 横屏包被烘反了 180°（设备上上下颠倒）。这种包留着没有任何用处，
     *     反而会被「↑ 直接重传」推回设备 —— 整条清掉。源文件还在的话，
     *     重新点一次「生成」就得到正确的一份。
     *  2. `orig.jpg` 是漏乘输出倍数的旧渲染（图只有一半大、四周一圈黑边）——
     *     只删这张**派生**图，让页面上的补图任务按新算法重画，包文件一个字都不动。
     *     竖屏的编码逻辑这次没变，所以包本身仍然有效，顺手把 rev 标成最新，
     *     免得下次进页面又删一遍。
     *
     * 历史本来就只是本机缓存（`pkg.wpak` 可以从源文件随时重编），不做备份。
     */
    suspend fun purgeLegacyLayout(context: Context) = withContext(Dispatchers.IO) {
        val entries = readIndex(context)
        if (entries.isEmpty()) return@withContext
        var changed = false
        val next = entries.mapNotNull { e ->
            when {
                e.landscape && e.rev < WallpaperEncoder.ENCODE_REV -> {
                    runCatching { dirOf(context, e.id).deleteRecursively() }
                    changed = true
                    null
                }
                e.rev < WallpaperEncoder.ENCODE_REV -> {
                    runCatching { originFile(context, e.id).delete() }
                    changed = true
                    e.copy(rev = WallpaperEncoder.ENCODE_REV)
                }
                else -> e
            }
        }
        if (changed) writeIndex(context, next)
    }

    /** 仅刷新使用时间（从历史里重传时用），不重写包文件。 */
    suspend fun touch(context: Context, id: String): List<WallpaperHistoryEntry> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val entries = readIndex(context)
            writeIndex(context, entries.map { if (it.id == id) it.copy(usedAt = now) else it })
        }

    suspend fun delete(context: Context, id: String): List<WallpaperHistoryEntry> =
        withContext(Dispatchers.IO) {
            val entries = readIndex(context)
            val kept = entries.filterNot { it.id == id }
            runCatching { dirOf(context, id).deleteRecursively() }
            writeIndex(context, kept)
        }

    /** 立即真删（没有撤销窗口）。页面里的「清空」走 [clearStaged]，别直接调这个。 */
    suspend fun clear(context: Context) = withContext(Dispatchers.IO) {
        runCatching { root(context).deleteRecursively() }
        Unit
    }

    /* ======================== 可撤销的清空 ======================== */

    /* 「清空最近上传」给了用户一个撤销按钮（2026-11-12 用户要求），作为手滑的兜底。
     * 实现是**整目录改名**而不是逐条删：同一分区内的 rename 是原子的、只动目录项，
     * 12 条 × 6 MB 的包文件一个字节都不用搬，也就不会出现"清到一半"的中间态。
     *
     * 三个动作构成一个闭环：
     *   clearStaged  → 主目录改名成 `.trash`，列表立刻空掉
     *   restoreStaged → 改回来，一条不少
     *   dropStaged   → 真删 `.trash`，撤销窗口关闭
     * 撤销窗口只在**这一次**有效：用户再点「生成」就 drop（他要往前走了），
     * 页面重建/重进也按过期处理。所以 `.trash` 永远不会长期占着空间。 */

    private const val TRASH_DIR = "wallpaper_history.trash"

    private fun trashRoot(context: Context) = File(context.filesDir, TRASH_DIR)

    /**
     * 把整个历史目录挪进暂存区，返回被清掉的条数（没历史时返回 0）。
     *
     * @return 条数；返回 **null** 表示改名失败、已按老路真删（此时不能撤销）。
     */
    suspend fun clearStaged(context: Context): Int? = withContext(Dispatchers.IO) {
        val src = root(context)
        if (!src.exists()) return@withContext 0
        val count = runCatching { readIndex(context).size }.getOrDefault(0)
        val trash = trashRoot(context)
        /* 上一次的暂存若还在（清空后没撤销也没生成就离开了页面），先丢掉 ——
         * 撤销只对最近一次清空有效，不能越攒越多。 */
        runCatching { trash.deleteRecursively() }
        val moved = runCatching { src.renameTo(trash) }.getOrDefault(false)
        if (!moved) {
            runCatching { src.deleteRecursively() }
            return@withContext null
        }
        count
    }

    /**
     * 撤销 [clearStaged]：把暂存目录改回原名。
     *
     * 目标目录若已经存在（撤销之前又生成了新记录、主目录被重建），不覆盖也不合并 ——
     * 那两份数据的顺序无法可靠重建，直接放弃恢复，让用户看到的就是"已经清了"。
     */
    suspend fun restoreStaged(context: Context): List<WallpaperHistoryEntry> =
        withContext(Dispatchers.IO) {
            val trash = trashRoot(context)
            if (!trash.exists()) return@withContext readIndex(context)
            val dst = root(context)
            if (!dst.exists()) runCatching { trash.renameTo(dst) }
            readIndex(context)
        }

    /** 真正丢弃暂存区。用户再点「生成」时调它 —— 那时撤销窗口就该关掉了。 */
    suspend fun dropStaged(context: Context) = withContext(Dispatchers.IO) {
        runCatching { trashRoot(context).deleteRecursively() }
        Unit
    }

    /**
     * 排序 + 容量淘汰 + 落盘。
     *
     * 先写 `index.json.tmp` 再改名：中途掉电/被杀，最坏是丢掉这次记录，
     * 不会留下一份半截 JSON 让下次启动整个历史读不出来。
     */
    private fun writeIndex(
        context: Context,
        entries: List<WallpaperHistoryEntry>,
    ): List<WallpaperHistoryEntry> {
        val sorted = entries.sortedByDescending { it.usedAt }
        val kept = ArrayList<WallpaperHistoryEntry>(sorted.size)
        var total = 0L
        for (e in sorted) {
            val tooMany = kept.size >= MAX_ENTRIES
            val tooBig = kept.isNotEmpty() && total + e.bytes > MAX_TOTAL_BYTES
            if (tooMany || tooBig) {
                runCatching { dirOf(context, e.id).deleteRecursively() }
                continue
            }
            kept += e
            total += e.bytes
        }

        runCatching {
            val arr = JSONArray()
            kept.forEach { arr.put(toJson(it)) }
            val root = root(context).apply { mkdirs() }
            val tmp = File(root, "$INDEX_FILE.tmp")
            tmp.writeText(JSONObject().put("version", 1).put("items", arr).toString())
            val target = File(root, INDEX_FILE)
            if (target.exists()) target.delete()
            tmp.renameTo(target)
        }
        return kept
    }

    /* ======================== JSON ======================== */

    private fun idOf(bytes: ByteArray): String {
        val crc = CRC32().apply { update(bytes) }.value
        return "%08x-%06x".format(crc, bytes.size)
    }

    private fun toJson(e: WallpaperHistoryEntry) = JSONObject().apply {
        put("id", e.id)
        put("name", e.name)
        put("animated", e.animated)
        put("frames", e.frames)
        put("fps", e.fps)
        put("reqFps", e.requestedFps)
        put("frameBytes", e.frameBytes)
        put("bytes", e.bytes)
        put("quality", e.qualityName)
        put("dither", e.dither)
        put("scale", e.scale.toDouble())
        put("ox", e.offsetX.toDouble())
        put("oy", e.offsetY.toDouble())
        put("sw", e.srcWidth)
        put("sh", e.srcHeight)
        put("dur", e.durationMs)
        put("uri", e.uri ?: "")
        put("landscape", e.landscape)
        put("rev", e.rev)
        put("savedAt", e.savedAt)
        put("usedAt", e.usedAt)
    }

    private fun fromJson(o: JSONObject): WallpaperHistoryEntry? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
        return WallpaperHistoryEntry(
            id = id,
            name = o.optString("name"),
            animated = o.optBoolean("animated"),
            frames = o.optInt("frames", 1),
            fps = o.optInt("fps", 0),
            requestedFps = o.optInt("reqFps", 0),
            frameBytes = o.optInt("frameBytes", 0),
            bytes = o.optInt("bytes", 0),
            qualityName = o.optString("quality", WallpaperQuality.LOSSLESS.name),
            dither = o.optBoolean("dither"),
            scale = o.optDouble("scale", 1.0).toFloat(),
            offsetX = o.optDouble("ox", 0.0).toFloat(),
            offsetY = o.optDouble("oy", 0.0).toFloat(),
            srcWidth = o.optInt("sw", 0),
            srcHeight = o.optInt("sh", 0),
            durationMs = o.optInt("dur", 0),
            uri = o.optString("uri").takeIf { it.isNotBlank() },
            /* 这一版之前的条目没有这个字段 —— 那时只有竖屏，缺省 false 正是对的。 */
            landscape = o.optBoolean("landscape", false),
            /* 没写 rev 的一律当 0（旧算法），缓存命中判断会因此放过它们 */
            rev = o.optInt("rev", 0),
            savedAt = o.optLong("savedAt", 0L),
            usedAt = o.optLong("usedAt", 0L),
        )
    }
}
