package com.electry.myapplication.wallpaper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 目标屏幕像素尺寸。必须与固件一致（竖屏 172×320） */
const val WP_SCREEN_W = 172
const val WP_SCREEN_H = 320

/**
 * 单次最多打包的帧数。
 *
 * 2026-11-10 从 60 提到 120：模组是 16 MB Flash，`anim` 分区按 8 MB 规划，
 * 120 帧在最高画质（RGB565 条带 RLE）下约 3~4 MB，装得下。
 * 真正的门槛是 BLE 传输时间，UI 里会按实际字节数给出预估，让用户自己取舍。
 */
const val WP_MAX_FRAMES = 120

/** 动态壁纸可选的帧率档位 */
val WP_FPS_OPTIONS = listOf(8, 10, 12, 15)

/**
 * 「最近上传」缩略图墙上那张**未量化**预览的尺寸（2026-11-12）。
 *
 * 取屏的 2 倍：墙面缩略图最大 120 dp，3x 屏上是 360 px，而 172 的编码图在那个位置
 * 是**放大两倍多**画出去的，肉眼就是一层糊。344 宽基本做到 1:1，
 * 再大只是白占内存和磁盘（JPEG 每条两三万字节，12 条约 1 MB）。
 */
const val WP_ORIGIN_PREVIEW_W = WP_SCREEN_W * 2
const val WP_ORIGIN_PREVIEW_H = WP_SCREEN_H * 2

// ======================= 文件格式常量（与 docs/WALLPAPER_PROTOCOL.md 同步）======

/** 4bpp 索引 + 条带 RLE */
private const val FMT_I4_RLE = 1

/** 8bpp 索引 + 条带 RLE */
private const val FMT_I8_RLE = 2

/** RGB565 + 条带 RLE（无损） */
private const val FMT_RGB565_RLE = 3

/**
 * 条带高度（行）。172×16 = 2752 像素，RGB565 下 5504 B。
 *
 * 为什么从"整帧 RLE"改成"条带 RLE"：整帧 RGB565 解压要 107.5 KB 缓冲，
 * ESP32-S3 开着 WiFi + BLE 时堆余量吃紧；条带方案让固件只需
 * 「5.5 KB 解码后原始数据 + 5.5 KB RGB565 输出」共 11 KB，
 * 比原来的 27.5 + 11 = 38.5 KB 还省，并且顺带支持了无损格式。
 */
private const val STRIP_ROWS = 16

private val STRIP_COUNT = (WP_SCREEN_H + STRIP_ROWS - 1) / STRIP_ROWS

/** 建调色板时的采样上限，过大只会拖慢编码，对观感无实质提升 */
private const val PALETTE_SAMPLES = 24000

/**
 * 动态壁纸画质档位（2026-11-10 新增）。
 *
 * 之前只有一档 16 色，是"4 MB Flash 时代"的妥协；模组实测 16 MB 后，
 * 限制其实来自传输时间和固件内存，而不是存储。所以把选择权交给用户：
 * 表情包用 256 色几乎无损，照片可以开到 65536 色完全无损。
 */
enum class WallpaperQuality(
    val label: String,
    val hint: String,
    internal val format: Int,
    internal val paletteSize: Int,
    internal val bitsPerPixel: Int,
) {
    STANDARD(
        label = "标准 · 16 色",
        hint = "体积最小，照片会出现色带",
        format = FMT_I4_RLE,
        paletteSize = 16,
        bitsPerPixel = 4,
    ),
    HIGH(
        label = "高清 · 256 色",
        hint = "与原 GIF 色数一致，推荐",
        format = FMT_I8_RLE,
        paletteSize = 256,
        bitsPerPixel = 8,
    ),
    LOSSLESS(
        label = "无损 · 65536 色",
        hint = "面板原生色深，照片选它",
        format = FMT_RGB565_RLE,
        paletteSize = 0,
        bitsPerPixel = 16,
    );

    /** RGB565 是"真色"直接存，没有调色板可抖，抖动只会毁掉压缩率 */
    val supportsDither: Boolean get() = bitsPerPixel < 16

    /** 单帧解码后（未压缩）的字节数 */
    val rawFrameBytes: Int get() = WP_SCREEN_W * WP_SCREEN_H * bitsPerPixel / 8
}

/**
 * 用户对图片在屏幕上的摆放：以「铺满屏幕(cover)」为 1.0 的缩放倍数 + 画布像素偏移。
 *
 * 采用"相对 cover 的倍数"而不是绝对像素宽，是为了让换一张不同分辨率的图时
 * 手感一致（都能先铺满，再放大/缩小），也让"重置"有个确定的目标值。
 */
data class WallpaperTransform(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    companion object {
        val Default = WallpaperTransform()
    }
}

/**
 * 屏保**构图**用的画布朝向（2026-11-24 新增）。
 *
 * 关键前提：**输出缓冲永远是竖屏 172×320**。面板是竖的，这是硬件事实，固件也只认
 * 这个尺寸（`media_store.cpp` 里 `if (w != 172 || h != 320) return false`，非竖屏的包
 * 直接拒收）。所以"横屏屏保"不是把包改成 320×172，而是：
 *
 *   构图时画布转成 320×172 → 编码时把这一整幅画面**逆时针转 90°**烘进竖屏缓冲。
 *
 * 两边都是 55040 个像素，**一个像素都不丢**，固件一行都不用改。
 *
 * 代价必须说清楚：设备上看到的是"躺倒"的横屏画面 —— 要**顺时针转 90°**（顶边朝右）
 * 横放才正看，与固件媒体页（歌词那一屏）的方向一致。2026-11-28 之前这里是反的 180°，
 * 设备上就是上下颠倒。
 * 由于 [WallpaperTransform] 的位移与缩放都是**画布像素**，换朝向后旧摆位没有意义，
 * 调用方必须重置成 [WallpaperTransform.Default]（见 WallpaperScreen 的旋转按钮）。
 */
enum class WallpaperOrientation(val canvasW: Int, val canvasH: Int) {
    /** 竖屏构图（默认）：画布 = 缓冲，不需要旋转 */
    PORTRAIT(WP_SCREEN_W, WP_SCREEN_H),

    /** 横屏构图：画布 320×172，编码时逆时针转 90° 落进竖屏缓冲 */
    LANDSCAPE(WP_SCREEN_H, WP_SCREEN_W);

    val isLandscape: Boolean get() = this == LANDSCAPE

    /** 给界面显示的尺寸文案，如 "172 × 320" */
    val sizeText: String get() = "$canvasW × $canvasH"
}

/** 打包结果：既有要发给设备的字节流，也有给用户看的"实际显示效果" */
class WallpaperPackage(
    val bytes: ByteArray,
    val animated: Boolean,
    val frames: Int,
    /** 实际写入文件的帧率（可能因为帧数被上限截断而低于用户选择） */
    val fps: Int,
    /** 单帧平均字节数 */
    val frameBytes: Int,
    /** 编码后的第一帧，**已经过量化/抖动**，即设备真实显示的样子 */
    val preview: Bitmap,
    val quality: WallpaperQuality,
    val dither: Boolean,
) {
    val sizeKb: Float get() = bytes.size / 1024f

    /** 估算传输耗时（秒）。按含 15% 协议开销算，仅用于给用户一个量级感 */
    fun secondsAt(bytesPerSecond: Int): Float =
        if (bytesPerSecond <= 0) 0f else bytes.size * 1.15f / bytesPerSecond
}

/**
 * 把"用户选的原图 + 摆放参数"编码成可以直接灌进 ESP32 Flash 的字节流。
 *
 * 输出格式由 [WallpaperQuality] 决定：
 *   - [WallpaperQuality.STANDARD] 16 色索引 + 条带 RLE（约 5~8 KB/帧）
 *   - [WallpaperQuality.HIGH]     256 色索引 + 条带 RLE（约 12~25 KB/帧）
 *   - [WallpaperQuality.LOSSLESS] RGB565 + 条带 RLE（约 25~60 KB/帧，零损失）
 *
 * 静态壁纸恒用 LOSSLESS：只有一帧，省那点空间没有意义。
 *
 * 所有缩放/位移都在 App 侧"烘"进像素里，**固件不需要知道图片原始位置和大小**，
 * 收到什么就整屏推什么。这一条把固件侧的实现难度砍掉一大半。
 */
object WallpaperEncoder {

    /**
     * 构图/旋转算法版本号。
     *
     * 2026-11-28 修了横屏烘焙方向（差 180°）与缩略图缩放，历史里旧包的像素已经不对了。
     * 这个号一改，[com.electry.myapplication.wallpaper.WallpaperHistory.findReusable]
     * 就不再命中旧条目，同一张图重新点「生成」会真编一次，而不是把旧的错包顶上去。
     */
    const val ENCODE_REV = 2

    /**
     * 计算把源图摆到画布上的矩阵。
     *
     * 预览（乘上显示缩放）和正式编码（1:1 像素）都调这一个函数，
     * 所以不存在"预览偏了 1cm、发过去才发现"这类问题。
     *
     * [canvasW] / [canvasH] 是**构图画布**的尺寸，默认竖屏 172×320；
     * 横屏构图传 [WallpaperOrientation.LANDSCAPE] 的 320×172。
     * 注意这不是输出尺寸 —— 输出永远是竖屏，横屏由 [encode] 统一旋转。
     */
    fun coverMatrix(
        srcW: Int,
        srcH: Int,
        t: WallpaperTransform,
        canvasW: Int = WP_SCREEN_W,
        canvasH: Int = WP_SCREEN_H,
    ): Matrix {
        val sw = max(srcW, 1).toFloat()
        val sh = max(srcH, 1).toFloat()
        val cover = max(canvasW / sw, canvasH / sh)
        val s = cover * t.scale.coerceIn(0.05f, 8f)
        val w = sw * s
        val h = sh * s
        val left = canvasW / 2f + t.offsetX - w / 2f
        val top = canvasH / 2f + t.offsetY - h / 2f
        return Matrix().apply {
            postScale(s, s)
            postTranslate(left, top)
        }
    }

    /**
     * 渲染一张**未经量化**的预览图，给「最近上传」的缩略图墙用（2026-11-12）。
     *
     * 为什么不能直接用 [WallpaperPackage.preview]：那是编码后的第一帧 ——
     * 颜色已被压进 16 / 256 色调色板（会出色带），分辨率只有 172×320。
     * 墙上最大要画到 120 dp ≈ 360 px，等于把 172 px 放大两倍多，于是
     * "缩略图比原图糊得多"。用户的要求是**缩略图也展示原始画质**。
     *
     * 这里只做「cover 缩放 + 位移 + 裁切」，构图与设备上看到的严格一致
     * （同一个 [WallpaperTransform]），但颜色全程 ARGB_8888 原样画下来 ——
     * 不建调色板、不抖动、不做色深压缩。
     *
     * 动图取 [timeMs] 那一帧（默认第一帧），因为缩略图是静态的一格。
     */
    fun renderOrigin(
        source: WallpaperSource,
        transform: WallpaperTransform,
        width: Int = WP_ORIGIN_PREVIEW_W,
        height: Int = WP_ORIGIN_PREVIEW_H,
        timeMs: Int = 0,
        orientation: WallpaperOrientation = WallpaperOrientation.PORTRAIT,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xFF000000.toInt())
        val sw = max(source.srcWidth, 1).toFloat()
        val sh = max(source.srcHeight, 1).toFloat()
        /* 构图按**朝向的画布**算，输出按给定的 width×height 算。
         * 横屏时调用方传 640×344（宽高比 320:172），画出来的就是横着的缩略图 ——
         * 缩略图墙要的是"用户设计的那幅画"，不是"躺倒的设备缓冲"。 */
        val cw = orientation.canvasW
        val ch = orientation.canvasH
        val cover = max(cw / sw, ch / sh)
        val s = cover * transform.scale.coerceIn(0.05f, 8f)
        /* 缩放是按**画布像素**算的，但这里是往 width×height 的输出图上画 ——
         * 两者差一个倍数（344/172 = 2）。漏乘这一步，图会只画一半大、
         * 周围全是黑边，横向还会被输出框切掉两侧（2026-11-28 修正）。 */
        val sx = width / cw.toFloat()
        val sy = height / ch.toFloat()
        val w = sw * s * sx
        val h = sh * s * sy
        /* 位移记的是**画布像素**，换到高分辨率要按比例放大 ——
         * 否则同样的 offset 在这里只挪了不到一半的距离，构图就和设备对不上了。 */
        val left = width / 2f + transform.offsetX * sx - w / 2f
        val top = height / 2f + transform.offsetY * sy - h / 2f
        source.renderFrame(
            canvas,
            Matrix().apply {
                postScale(s * sx, s * sy)
                postTranslate(left, top)
            },
            timeMs,
        )
        return bmp
    }

    /** 图片在画布坐标系里占据的矩形（给 UI 显示"位置/尺寸"用） */
    fun imageRect(
        srcW: Int,
        srcH: Int,
        t: WallpaperTransform,
        canvasW: Int = WP_SCREEN_W,
        canvasH: Int = WP_SCREEN_H,
    ): RectF {
        val sw = max(srcW, 1).toFloat()
        val sh = max(srcH, 1).toFloat()
        val cover = max(canvasW / sw, canvasH / sh)
        val s = cover * t.scale.coerceIn(0.05f, 8f)
        val w = sw * s
        val h = sh * s
        val cx = canvasW / 2f + t.offsetX
        val cy = canvasH / 2f + t.offsetY
        return RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
    }

    /**
     * 限制偏移量，保证图片至少还有一部分在画布里。
     *
     * 刻意不做"必须铺满"的强约束：有人就是想把小图标放在屏幕左上角，
     * 露黑底是需求而不是错误。这里只防止用户把图彻底拖出可视区后找不回来。
     */
    fun clamp(
        srcW: Int,
        srcH: Int,
        t: WallpaperTransform,
        canvasW: Int = WP_SCREEN_W,
        canvasH: Int = WP_SCREEN_H,
    ): WallpaperTransform {
        val sw = max(srcW, 1).toFloat()
        val sh = max(srcH, 1).toFloat()
        val cover = max(canvasW / sw, canvasH / sh)
        val s = cover * t.scale.coerceIn(0.05f, 8f)
        val w = sw * s
        val h = sh * s
        // 留 24px 可见边，避免"图只剩一条缝"之后完全没法拖回来
        val minVisible = 24f
        val maxX = w / 2f + canvasW / 2f - minVisible
        val maxY = h / 2f + canvasH / 2f - minVisible
        return t.copy(
            offsetX = t.offsetX.coerceIn(-maxX, maxX),
            offsetY = t.offsetY.coerceIn(-maxY, maxY),
        )
    }

    /**
     * 编码。
     *
     * @param animated 用户选的是"动态壁纸"标签页；若素材本身是静态图，
     *                 这里会静默退化成单帧（UI 侧负责提示"这张图不是动图"）。
     * @param fps      目标帧率，仅动态生效；帧数会被 [WP_MAX_FRAMES] 截断
     * @param quality  动态壁纸画质档位；静态壁纸恒按 [WallpaperQuality.LOSSLESS] 编码
     * @param dither   是否用 Floyd–Steinberg 误差扩散减弱色带，仅调色板格式有效
     * @param background 未覆盖区域的底色。取黑，与 ESP 面板的熄屏底色一致
     */
    fun encode(
        source: WallpaperSource,
        transform: WallpaperTransform,
        animated: Boolean,
        fps: Int,
        quality: WallpaperQuality = WallpaperQuality.HIGH,
        dither: Boolean = true,
        background: Int = 0xFF000000.toInt(),
        onProgress: (Float) -> Unit = {},
        /** 构图朝向。横屏只是"构图时横着"，输出恒为竖屏 172×320（固件只认这个尺寸） */
        orientation: WallpaperOrientation = WallpaperOrientation.PORTRAIT,
    ): WallpaperPackage {
        /* 缓冲尺寸**永远是竖屏的 172×320**，与 [orientation] 无关 ——
         * 横屏只影响"画的时候坐标是 320×172"，画完再整体转进这个缓冲。 */
        val canvasBitmap = Bitmap.createBitmap(WP_SCREEN_W, WP_SCREEN_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        val cw = orientation.canvasW
        val ch = orientation.canvasH
        /* 分级预缩（2026-11-12，见 [WallpaperSource.mipmapFor]）。
         *
         * 直接把 1376 px 的源一次 cover 到 320 px，是 4 倍多的单次双线性下采样；
         * 源更大时（4000 px）比例到 12.5 倍，采样点稀疏到会漏掉整块纹理 ——
         * 织物、草地、树叶这类高频内容出来是摩尔纹和锯齿。
         *
         * 先按 1/2 逐级缩到接近目标，每一步都是标准的 2×2 面积平均，
         * 最后再小比例插值到画布，细节会明显干净。**与编码格式无关**，
         * 换 JPEG/WebP 救不了这个问题，换重采样方式才行。
         *
         * 只对静态图做：动图走 `Movie.draw`，没有中间位图可取，硬做要每帧
         * 多渲染一次全尺寸再拷贝，几秒的动画直接卡死。 */
        val shrunk = if (source.animated) null
        else source.mipmapFor(cw, ch, transform)
        val renderSource = shrunk ?: source
        val matrix = coverMatrix(renderSource.srcWidth, renderSource.srcHeight, transform, cw, ch)
        val pixels = IntArray(WP_SCREEN_W * WP_SCREEN_H)

        fun renderAt(timeMs: Int) {
            /* 底色整块刷黑：`drawColor` 不受矩阵影响、只受裁剪约束，
             * 所以先刷再转，横屏时缓冲里不会有没刷到的斜角。 */
            canvas.drawColor(background)
            val save = canvas.save()
            if (orientation.isLandscape) {
                /* 横屏构图 → 竖屏缓冲：整幅画面**逆时针转 90°**。
                 *
                 * 2026-11-28 修正：原先用的是 `translate(172, 0) + rotate(90)`，
                 * 烘出来的方向和歌词那套横向显示正好差 180°，设备上就是"上下颠倒"。
                 * 现在改成 `translate(0, 320) + rotate(-90)`。
                 *
                 * 这组变换把画布点 (x, y) 映到 (y, 320 - x)：
                 * 横屏画布的长边（x，320）落在缓冲的长边（y，320）上，
                 * 短边（y，172）落在缓冲的短边（x，172）上。两轴都是满的，不裁不缩。
                 *
                 * 设备上要**顺时针转 90°**（顶边朝右）横放才正看，与歌词一致。
                 * 后续若再调方向，这四行和三处预览的补偿角必须一起改，别处不用动。 */
                canvas.translate(0f, WP_SCREEN_H.toFloat())
                canvas.rotate(-90f)
            }
            renderSource.renderFrame(canvas, matrix, timeMs)
            canvas.restoreToCount(save)
            canvasBitmap.getPixels(pixels, 0, WP_SCREEN_W, 0, 0, WP_SCREEN_W, WP_SCREEN_H)
        }

        val useAnimation = animated && source.animated && source.durationMs > 0

        // 静态壁纸不分档：只有一帧，110 KB 无损换来的观感提升远大于省下的空间
        val effectiveQuality = if (useAnimation) quality else WallpaperQuality.LOSSLESS
        val effectiveDither = dither && effectiveQuality.supportsDither

        if (!useAnimation) {
            renderAt(0)
            val frame = encodeFrame(pixels, effectiveQuality, effectiveDither)
            // 静态图也走 packFrames：payload 统一是「帧偏移表 + 帧数据」。
            // 曾经这里直接写 header + frame（省掉 4 字节的表），固件却按表去读，
            // 把条带长度当成了偏移，第 0 帧必然解码失败 —— 静态图整块黑屏。
            // 4 字节换一条"所有 clip 布局一致"的规则，值。
            val payload = packFrames(listOf(frame))
            val header = header(
                kind = KIND_STATIC,
                format = effectiveQuality.format,
                fps = 0,
                frames = 1,
                payloadLen = payload.size,
                crc = crc32(payload),
            )
            onProgress(1f)
            canvasBitmap.recycle()
            shrunk?.recycle()   // 预缩链的临时位图，画完就没用了
            return WallpaperPackage(
                bytes = header + payload,
                animated = false,
                frames = 1,
                fps = 0,
                frameBytes = frame.size,
                preview = decodePreview(pixels, frame, effectiveQuality),
                quality = effectiveQuality,
                dither = false,
            )
        }

        val wantFrames = source.estimatedFrames(fps)
        val stepMs = max(1, source.durationMs / wantFrames)
        // 帧数被上限截断时，播放时长会变短；按"实际帧数 / 素材时长"回算真实帧率，
        // 让设备按真实节奏播，而不是慢放。
        val realFps = ((wantFrames * 1000.0) / source.durationMs).roundToInt().coerceIn(1, 30)

        // ===== 调色板与查表缓存：全片只准备一次 =====
        //
        // 曾经 buildPalette 写在逐帧循环里，每帧重切一遍。两个后果都很实在：
        //   1) 256 色档要吃 255 刀中位切分 × 帧数，实测 3035 ms 里八成花在这上面；
        //   2) 每帧调色板各不相同，播放时整屏底色会周期性"呼吸"偏色，肉眼可见。
        // 固件每帧自带调色板（paletteBytes + packStrips），全片共用一份在格式上完全合法，
        // 只是把"每帧一份"改成"整片一份"——画质只会更稳，不会更差。
        //
        // 采样帧不取全部（那等于把渲染多跑一遍），取 首 / 1/3 / 2/3 / 末 四处：
        // 只多渲染 3 次，却能避开"首帧纯黑淡入把整片压成黑白"这种致命翻车。
        // 每处采样量 = PALETTE_SAMPLES / 处数，总量与原先单帧采样一致，不额外变慢。
        val fixedPalette: IntArray?
        val indexCache: IntArray?
        if (effectiveQuality.bitsPerPixel < 16) {
            val probes = if (wantFrames <= 4) {
                (0 until wantFrames).toList()
            } else {
                listOf(0, wantFrames / 3, wantFrames * 2 / 3, wantFrames - 1).distinct()
            }
            val perProbe = max(4096, PALETTE_SAMPLES / probes.size)
            val bag = ArrayList<Int>(perProbe * probes.size)
            for (pi in probes) {
                renderAt(pi * stepMs)
                for (c in sampleColors(pixels, perProbe)) bag.add(c)
            }
            fixedPalette = buildPalette(bag.toIntArray(), effectiveQuality.paletteSize)
            // 映射表在同一份调色板下恒定，跨帧复用即可；省掉每帧 128 KB 的分配与填充
            indexCache = IntArray(1 shl 15) { -1 }
        } else {
            fixedPalette = null
            indexCache = null
        }

        val encodedFrames = ArrayList<ByteArray>(wantFrames)
        var preview: Bitmap? = null
        for (i in 0 until wantFrames) {
            renderAt(i * stepMs)
            val frame = encodeFrame(pixels, effectiveQuality, effectiveDither, fixedPalette, indexCache)
            if (i == 0) preview = decodePreview(pixels, frame, effectiveQuality)
            encodedFrames += frame
            onProgress((i + 1).toFloat() / wantFrames)
        }

        val payload = packFrames(encodedFrames)
        val header = header(
            kind = KIND_ANIMATED,
            format = effectiveQuality.format,
            fps = realFps,
            frames = encodedFrames.size,
            payloadLen = payload.size,
            crc = crc32(payload),
        )
        canvasBitmap.recycle()
        return WallpaperPackage(
            bytes = header + payload,
            animated = true,
            frames = encodedFrames.size,
            fps = realFps,
            frameBytes = payload.size / encodedFrames.size,
            preview = preview ?: Bitmap.createBitmap(WP_SCREEN_W, WP_SCREEN_H, Bitmap.Config.ARGB_8888),
            quality = effectiveQuality,
            dither = effectiveDither,
        )
    }

    // ======================= 编码实现 =======================

    private const val KIND_STATIC = 0
    private const val KIND_ANIMATED = 1

    /** 文件头固定 32 字节，字段含义见 docs/WALLPAPER_PROTOCOL.md */
    private fun header(
        kind: Int,
        format: Int,
        fps: Int,
        frames: Int,
        payloadLen: Int,
        crc: Long,
    ): ByteArray {
        val h = ByteArray(HEADER_SIZE)
        h[0] = 'W'.code.toByte()
        h[1] = 'P'.code.toByte()
        h[2] = 'A'.code.toByte()
        h[3] = 'K'.code.toByte()
        h[4] = 2                                    // 版本：v2 起改为条带 RLE + 三档色深
        h[5] = kind.toByte()
        h[6] = format.toByte()
        h[7] = 0                                    // 保留
        putU16(h, 8, WP_SCREEN_W)
        putU16(h, 10, WP_SCREEN_H)
        putU16(h, 12, fps)
        putU16(h, 14, frames)
        putU32(h, 16, payloadLen)
        putU32(h, 20, crc.toInt())
        // 24..31 保留给后续扩展（生效时间、目标角色等），必须写 0
        return h
    }

    private const val HEADER_SIZE = 32

    private fun putU16(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun putU32(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFF).toByte()
        b[off + 2] = ((v shr 16) and 0xFF).toByte()
        b[off + 3] = ((v shr 24) and 0xFF).toByte()
    }

    /**
     * 单帧编码。
     *
     * 帧结构（format 决定前面有没有调色板）：
     *   I4     → [16×u16 调色板 32B] + 20 × (u16 len + RLE)
     *   I8     → [256×u16 调色板 512B] + 20 × (u16 len + RLE)
     *   RGB565 → 20 × (u16 len + RLE)，没有调色板
     *
     * [palette] / [cache] 为动画链路传入的**全片共用**调色板与查表缓存；
     * 传 null 时（静态图、以及任何单帧调用）就地自建，行为与旧版一致。
     */
    private fun encodeFrame(
        pixels: IntArray,
        q: WallpaperQuality,
        dither: Boolean,
        palette: IntArray? = null,
        cache: IntArray? = null,
    ): ByteArray {
        if (q.bitsPerPixel == 16) {
            val raw = rgb565(pixels)
            return packStrips(raw, STRIP_ROWS * WP_SCREEN_W * 2)
        }
        val pal = palette ?: buildPalette(sampleColors(pixels, PALETTE_SAMPLES), q.paletteSize)
        val idxCache = cache ?: IntArray(1 shl 15) { -1 }
        val indexed = quantize(pixels, pal, q.bitsPerPixel, dither, idxCache)
        val stripRaw = STRIP_ROWS * WP_SCREEN_W * q.bitsPerPixel / 8
        return paletteBytes(pal) + packStrips(indexed, stripRaw)
    }

    /** 从编码结果还原"设备真实会显示的像素"，用于预览 */
    private fun decodePreview(pixels: IntArray, frame: ByteArray, q: WallpaperQuality): Bitmap {
        val out = IntArray(WP_SCREEN_W * WP_SCREEN_H)
        if (q.bitsPerPixel == 16) {
            // 无损格式：只是把 8-8-8 砍到 5-6-5 再还原，肉眼几乎无差
            for (i in out.indices) out[i] = from565(to565(pixels[i]))
        } else {
            val palette = IntArray(q.paletteSize) { i -> from565(readU16(frame, i * 2)) }
            // 直接按条带解码，走的是和固件完全一样的路径
            var p = q.paletteSize * 2
            val indexed = ByteArray(q.rawFrameBytes)
            val stripBytes = STRIP_ROWS * WP_SCREEN_W * q.bitsPerPixel / 8
            var dst = 0
            for (s in 0 until STRIP_COUNT) {
                val len = readU16(frame, p); p += 2
                rleDecode(frame, p, len, indexed, dst, stripBytes)
                p += len
                dst = min(dst + stripBytes, indexed.size)
            }
            val bpp = q.bitsPerPixel
            for (i in out.indices) {
                val idx = if (bpp == 4) {
                    val b = indexed[i shr 1].toInt() and 0xFF
                    if (i and 1 == 0) (b shr 4) else (b and 0x0F)
                } else {
                    indexed[i].toInt() and 0xFF
                }
                out[i] = palette[idx.coerceIn(0, palette.size - 1)]
            }
        }
        return Bitmap.createBitmap(out, WP_SCREEN_W, WP_SCREEN_H, Bitmap.Config.ARGB_8888)
    }

    /**
     * 从**打包好的字节流**里解出第 [index] 帧，供「设备实际显示效果」循环预览。
     *
     * 为什么要有它：`WallpaperPackage.preview` 只有第一帧，动图在界面上就是一帧静止画面，
     * 用户看不出"我传上去的到底动不动"。这里按固件完全相同的路径解
     * （条带 RLE → 调色板 → RGB565 → 位扩展），解出来就是设备真正会推的那一屏，
     * 一帧一帧换着放，所见即所发。
     *
     * 刻意**不在编码阶段把所有帧都解成 Bitmap**：172×320 ARGB 每帧 220 KB，
     * 60 帧就是 13 MB，低端机直接 OOM。这里每次只解一帧，旧的交给 GC。
     *
     * 任何越界/坏数据都返回 null（或提前结束当前帧），绝不抛异常 —— 预览挂掉不能牵连上传。
     */
    fun decodeFrame(pkg: WallpaperPackage, index: Int): Bitmap? {
        val b = pkg.bytes
        if (b.size < HEADER_SIZE) return null
        val format = b[6].toInt() and 0xFF
        val frames = readU16(b, 14)
        val payloadLen = readU32(b, 16)
        if (frames <= 0 || payloadLen <= 0) return null
        if (HEADER_SIZE + payloadLen > b.size) return null

        val idx = index.coerceIn(0, frames - 1)
        // 单帧也要读偏移表：静态图同样是 packFrames 出来的（表里只有一项，值恒为 4）。
        if (HEADER_SIZE + frames * 4 > b.size) return null
        val off = readU32(b, HEADER_SIZE + idx * 4)
        val end = if (idx + 1 < frames) readU32(b, HEADER_SIZE + (idx + 1) * 4) else payloadLen
        if (off < 0 || end <= off || HEADER_SIZE + end > b.size) return null

        val bpp = when (format) {
            1 -> 4
            2 -> 8
            3 -> 16
            else -> return null
        }

        var p = HEADER_SIZE + off
        val frameEnd = HEADER_SIZE + end

        // 调色板（RGB565 格式没有）
        val paletteCount = if (bpp == 16) 0 else (1 shl bpp)
        val palette = IntArray(paletteCount)
        for (i in 0 until paletteCount) {
            if (p + 2 > frameEnd) return null
            palette[i] = from565(readU16(b, p))
            p += 2
        }

        val stripBytes = STRIP_ROWS * WP_SCREEN_W * bpp / 8
        val stripPixels = STRIP_ROWS * WP_SCREEN_W
        val strip = ByteArray(stripBytes)
        val out = IntArray(WP_SCREEN_W * WP_SCREEN_H)
        var y = 0
        for (s in 0 until STRIP_COUNT) {
            if (p + 2 > frameEnd || y >= WP_SCREEN_H) break
            val len = readU16(b, p)
            p += 2
            if (len <= 0 || p + len > frameEnd) break   // 坏条带：停在已解出的部分，不越界
            strip.fill(0)
            rleDecode(b, p, len, strip, 0, stripBytes)
            p += len

            val base = y * WP_SCREEN_W
            when (bpp) {
                16 -> {
                    val n = min(stripPixels, out.size - base)
                    for (i in 0 until n) {
                        val o = i * 2
                        val v = (strip[o].toInt() and 0xFF) or ((strip[o + 1].toInt() and 0xFF) shl 8)
                        out[base + i] = from565(v)
                    }
                }
                8 -> {
                    val n = min(stripPixels, out.size - base)
                    for (i in 0 until n) {
                        val ix = strip[i].toInt() and 0xFF
                        out[base + i] = palette[if (ix < paletteCount) ix else 0]
                    }
                }
                else -> {
                    val n = min(stripPixels, out.size - base)
                    for (i in 0 until n) {
                        val byte = strip[i shr 1].toInt() and 0xFF
                        val ix = if (i and 1 == 0) (byte shr 4) else (byte and 0x0F)
                        out[base + i] = palette[if (ix < paletteCount) ix else 0]
                    }
                }
            }
            y += STRIP_ROWS
        }

        return try {
            Bitmap.createBitmap(out, WP_SCREEN_W, WP_SCREEN_H, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /** ARGB 像素 → RGB565 小端字节流（LVGL / TFT_eSPI 的 swapBytes=true 口径） */
    private fun rgb565(pixels: IntArray): ByteArray {
        val out = ByteArray(pixels.size * 2)
        for (i in pixels.indices) {
            val v = to565(pixels[i])
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun to565(c: Int): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return ((r shr 3) shl 11) or ((g shr 2) shl 5) or (b shr 3)
    }

    private fun from565(v: Int): Int {
        val r = (v shr 11) and 0x1F
        val g = (v shr 5) and 0x3F
        val b = v and 0x1F
        // 位扩展：把 5/6/5 拉到 8 位时补高位，避免整体偏暗
        val r8 = (r shl 3) or (r shr 2)
        val g8 = (g shl 2) or (g shr 4)
        val b8 = (b shl 3) or (b shr 2)
        return (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8
    }

    /** 调色板序列化成 u16 RGB565（固件直接 `color565_t[]` 用） */
    private fun paletteBytes(palette: IntArray): ByteArray {
        val out = ByteArray(palette.size * 2)
        for (i in palette.indices) {
            val v = to565(palette[i])
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    /** 动态帧索引表 + 各帧数据 */
    private fun packFrames(frames: List<ByteArray>): ByteArray {
        val indexSize = frames.size * 4
        val total = indexSize + frames.sumOf { it.size }
        val out = ByteArray(total)
        var off = indexSize
        frames.forEachIndexed { i, f ->
            putU32(out, i * 4, off)          // 相对 payload 起点
            System.arraycopy(f, 0, out, off, f.size)
            off += f.size
        }
        return out
    }

    /**
     * 把一帧原始数据按 [STRIP_ROWS] 行切条带，逐条带 RLE。
     *
     * 每条带前面写 u16 长度（不含长度字段本身），固件顺序读即可，
     * 不需要额外的条带偏移表 —— 少一张表就少一个对不齐的隐患。
     */
    private fun packStrips(raw: ByteArray, stripRawBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(raw.size / 2 + 256)
        var off = 0
        while (off < raw.size) {
            val end = min(off + stripRawBytes, raw.size)
            val seg = if (off == 0 && end == raw.size) raw else raw.copyOfRange(off, end)
            val r = rle(seg)
            val n = r.size
            out.write(n and 0xFF)
            out.write((n shr 8) and 0xFF)
            out.write(r, 0, n)
            off = end
        }
        return out.toByteArray()
    }

    /**
     * 量化成索引。4bpp 时按行打包成半字节，8bpp 时一像素一字节。
     *
     * [dither] 开时用 Floyd–Steinberg 误差扩散：把"选最近色"的误差按
     * 7/16、3/16、5/16、1/16 分给右、左下、下、右下四个邻居。
     * 16 色下这一步是决定性的 —— 同样是 16 色，不抖是一场色块，抖了有明显颗粒过渡。
     *
     * [cache] 由调用方持有：动画全片共用同一份调色板，映射关系恒定，
     * 因此这张 128 KB 的表可以跨帧一直用下去，不必每帧重新分配并填 -1。
     */
    private fun quantize(
        pixels: IntArray,
        palette: IntArray,
        bpp: Int,
        dither: Boolean,
        cache: IntArray,
    ): ByteArray {
        val out = ByteArray(if (bpp == 4) pixels.size / 2 else pixels.size)
        val w = WP_SCREEN_W

        if (!dither) {
            for (i in pixels.indices) {
                val idx = nearestIndex(palette, pixels[i], cache)
                if (bpp == 4) {
                    val pos = i shr 1
                    if (i and 1 == 0) {
                        out[pos] = (idx shl 4).toByte()
                    } else {
                        out[pos] = ((out[pos].toInt() and 0xF0) or idx).toByte()
                    }
                } else {
                    out[i] = idx.toByte()
                }
            }
            return out
        }

        // 误差缓冲带 +1 偏移，避免 x-1 时下标越界
        var curR = FloatArray(w + 2)
        var curG = FloatArray(w + 2)
        var curB = FloatArray(w + 2)
        var nxtR = FloatArray(w + 2)
        var nxtG = FloatArray(w + 2)
        var nxtB = FloatArray(w + 2)

        for (y in 0 until WP_SCREEN_H) {
            java.util.Arrays.fill(nxtR, 0f)
            java.util.Arrays.fill(nxtG, 0f)
            java.util.Arrays.fill(nxtB, 0f)
            val row = y * w
            for (x in 0 until w) {
                val c = pixels[row + x]
                val rRaw = ((c shr 16) and 0xFF) + curR[x + 1]
                val gRaw = ((c shr 8) and 0xFF) + curG[x + 1]
                val bRaw = (c and 0xFF) + curB[x + 1]
                val r = rRaw.coerceIn(0f, 255f).roundToInt()
                val g = gRaw.coerceIn(0f, 255f).roundToInt()
                val b = bRaw.coerceIn(0f, 255f).roundToInt()

                val idx = nearestIndex(palette, (0xFF shl 24) or (r shl 16) or (g shl 8) or b, cache)
                val p = palette[idx]
                val er = (r - ((p shr 16) and 0xFF)).toFloat()
                val eg = (g - ((p shr 8) and 0xFF)).toFloat()
                val eb = (b - (p and 0xFF)).toFloat()

                // 右 7/16
                curR[x + 2] += er * 0.4375f
                curG[x + 2] += eg * 0.4375f
                curB[x + 2] += eb * 0.4375f
                // 左下 3/16、下 5/16、右下 1/16
                nxtR[x] += er * 0.1875f
                nxtG[x] += eg * 0.1875f
                nxtB[x] += eb * 0.1875f
                nxtR[x + 1] += er * 0.3125f
                nxtG[x + 1] += eg * 0.3125f
                nxtB[x + 1] += eb * 0.3125f
                nxtR[x + 2] += er * 0.0625f
                nxtG[x + 2] += eg * 0.0625f
                nxtB[x + 2] += eb * 0.0625f

                if (bpp == 4) {
                    val pos = (row + x) shr 1
                    if (x and 1 == 0) {
                        out[pos] = (idx shl 4).toByte()
                    } else {
                        out[pos] = ((out[pos].toInt() and 0xF0) or idx).toByte()
                    }
                } else {
                    out[row + x] = idx.toByte()
                }
            }
            // 行间滚动：下一行变成当前行
            curR = nxtR.also { nxtR = curR }
            curG = nxtG.also { nxtG = curG }
            curB = nxtB.also { nxtB = curB }
        }
        return out
    }

    /**
     * 找最近的调色板色号。
     *
     * 先用颜色高 5 位（15 bit）做缓存键：屏幕上绝大多数相邻像素落在同一个
     * 32 级色格里，命中率很高，能把 55040×256 次比较压到几百次。
     */
    private fun nearestIndex(palette: IntArray, color: Int, cache: IntArray): Int {
        val key = (((color shr 19) and 0x1F) shl 10) or
            (((color shr 11) and 0x1F) shl 5) or
            ((color shr 3) and 0x1F)
        val hit = cache[key]
        if (hit >= 0) return hit
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        var best = 0
        var bestD = Int.MAX_VALUE
        for (i in palette.indices) {
            val p = palette[i]
            val dr = r - ((p shr 16) and 0xFF)
            val dg = g - ((p shr 8) and 0xFF)
            val db = b - (p and 0xFF)
            // 人眼对绿更敏感，按 2:4:3 加权，小屏上观感差别明显
            val d = dr * dr * 3 + dg * dg * 6 + db * db * 2
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        cache[key] = best
        return best
    }

    private fun sampleColors(pixels: IntArray, maxSamples: Int): IntArray {
        val step = max(1, pixels.size / maxSamples)
        val out = IntArray((pixels.size + step - 1) / step)
        var n = 0
        var i = 0
        while (i < pixels.size) {
            out[n++] = pixels[i]
            i += step
        }
        return if (n == out.size) out else out.copyOf(n)
    }

    /** 中位切分（median cut）：把样本色按最宽通道反复对半切，取每盒平均色 */
    private fun buildPalette(samples: IntArray, maxColors: Int): IntArray {
        if (samples.isEmpty()) return IntArray(maxColors) { 0xFF000000.toInt() }

        var boxes = mutableListOf(samples.toMutableList())
        while (boxes.size < maxColors) {
            var pick = -1
            var pickChannel = 0
            var pickRange = 0
            boxes.forEachIndexed { idx, box ->
                if (box.size < 2) return@forEachIndexed
                val (ch, range) = widestChannel(box)
                if (range > pickRange) {
                    pickRange = range
                    pick = idx
                    pickChannel = ch
                }
            }
            if (pick < 0 || pickRange == 0) break

            val box = boxes[pick]
            box.sortBy { channel(it, pickChannel) }
            val mid = box.size / 2
            val left = box.subList(0, mid).toMutableList()
            val right = box.subList(mid, box.size).toMutableList()
            if (left.isEmpty() || right.isEmpty()) break
            boxes[pick] = left
            boxes.add(right)
        }

        val out = IntArray(maxColors)
        boxes.forEachIndexed { i, box ->
            out[i] = if (box.isEmpty()) 0xFF000000.toInt() else average(box)
        }
        return out
    }

    private fun channel(color: Int, ch: Int): Int = when (ch) {
        0 -> (color shr 16) and 0xFF
        1 -> (color shr 8) and 0xFF
        else -> color and 0xFF
    }

    private fun widestChannel(box: List<Int>): Pair<Int, Int> {
        var rMin = 255; var rMax = 0
        var gMin = 255; var gMax = 0
        var bMin = 255; var bMax = 0
        for (c in box) {
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            if (r < rMin) rMin = r; if (r > rMax) rMax = r
            if (g < gMin) gMin = g; if (g > gMax) gMax = g
            if (b < bMin) bMin = b; if (b > bMax) bMax = b
        }
        val dr = rMax - rMin
        val dg = gMax - gMin
        val db = bMax - bMin
        // 同样按亮度感知加权，避免把一盒"绿差异大"当成"红差异大"
        return when {
            dg * 6 >= dr * 3 && dg * 6 >= db * 2 -> 1 to dg
            dr * 3 >= db * 2 -> 0 to dr
            else -> 2 to db
        }
    }

    private fun average(box: List<Int>): Int {
        var r = 0L; var g = 0L; var b = 0L
        for (c in box) {
            r += (c shr 16) and 0xFF
            g += (c shr 8) and 0xFF
            b += c and 0xFF
        }
        val n = box.size.toLong().coerceAtLeast(1)
        return (0xFF shl 24) or
            (((r / n).toInt() and 0xFF) shl 16) or
            (((g / n).toInt() and 0xFF) shl 8) or
            ((b / n).toInt() and 0xFF)
    }

    /**
     * 字节级 RLE。控制字节约定（与固件解码端一一对应）：
     *   c & 0x80 == 0 → 字面量，长度 = (c & 0x7F) + 1（1..128），随后跟该长度的字节
     *   c & 0x80 != 0 → 重复，长度 = (c & 0x7F) + 3（3..130），随后跟 1 个字节
     */
    private fun rle(src: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(src.size / 2 + 64)
        var i = 0
        while (i < src.size) {
            val v = src[i]
            var run = 1
            while (i + run < src.size && src[i + run] == v && run < 130) run++

            if (run >= 3) {
                out.write(0x80 or (run - 3))
                out.write(v.toInt() and 0xFF)
                i += run
                continue
            }

            // 收集一段字面量：一旦后面出现 >=3 的重复就立刻收口，交给下一轮压缩
            val start = i
            var j = i
            while (j < src.size && j - start < 128) {
                if (j + 2 < src.size && src[j] == src[j + 1] && src[j] == src[j + 2]) break
                j++
            }
            if (j == start) j++          // 防御：绝不允许零长度字面量把循环卡死
            out.write(j - start - 1)
            out.write(src, start, j - start)
            i = j
        }
        return out.toByteArray()
    }

    /**
     * 与 [rle] 对应的解码，只在生成预览时用（固件侧有等价实现）。
     *
     * [stripBytes] 是这条**解压后**应有的字节数：I4 是 1376、I8 是 2752、
     * RGB565 是 5504 —— 不是统一按 RGB565 算，否则 I4/I8 会越界写进下一带。
     */
    private fun rleDecode(
        src: ByteArray,
        off: Int,
        len: Int,
        dst: ByteArray,
        dstOff: Int,
        stripBytes: Int,
    ): Int {
        var p = off
        val end = min(off + len, src.size)
        var d = dstOff
        val limit = min(dst.size, dstOff + stripBytes)
        while (p < end && d < limit) {
            val c = src[p++].toInt() and 0xFF
            if (c and 0x80 != 0) {
                if (p >= end) break
                val v = src[p++]
                val n = (c and 0x7F) + 3
                var k = 0
                while (k < n && d < limit) {
                    dst[d++] = v
                    k++
                }
            } else {
                val n = (c and 0x7F) + 1
                var k = 0
                while (k < n && d < limit && p < end) {
                    dst[d++] = src[p++]
                    k++
                }
            }
        }
        return d - dstOff
    }

    private fun readU16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun readU32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun crc32(bytes: ByteArray): Long {
        val c = CRC32()
        c.update(bytes)
        return c.value
    }
}
