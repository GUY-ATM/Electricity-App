package com.electry.myapplication.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Movie
import android.graphics.Paint
import android.net.Uri
import android.provider.OpenableColumns
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 用户选的壁纸素材：静态图或动图（GIF）。
 *
 * 为什么不用 `AnimatedImageDrawable`：它只提供"自动播放"，没有"取第 N 帧"的接口，
 * 而打包必须逐帧取。`Movie` 虽然从 API 28 起被标记 deprecated，但它是系统里唯一
 * 能按时间轴取帧的 GIF 解码器，且至今仍在（只是不再演进）。静态图不走 Movie，
 * 走 BitmapFactory 并按需降采样，避免用户选一张 4000×3000 的图直接 OOM。
 *
 * 这个类只负责"把源内容画到给定 Canvas 上"，不持有任何目标尺寸信息 ——
 * 画到什么尺寸由调用方给的 Matrix 决定（预览和正式编码共用同一套矩阵）。
 */
class WallpaperSource private constructor(
    /** 是否动图。静态图恒为 false，即使扩展名是 .gif */
    val animated: Boolean,
    /** 源素材原始宽高（像素），用于算"铺满屏幕"的基准缩放 */
    val srcWidth: Int,
    val srcHeight: Int,
    /** 动图一个完整循环的时长（毫秒）；静态为 0 */
    val durationMs: Int,
    /** 展示给用户看的文件名 */
    val displayName: String,
    private val still: Bitmap?,
    private val movie: Movie?,
) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** 估算循环帧数（按给定帧率采样）。静态恒为 1 */
    fun estimatedFrames(fps: Int): Int {
        if (!animated || durationMs <= 0) return 1
        val raw = (durationMs.toLong() * fps + 999L) / 1000L
        return raw.toInt().coerceIn(1, WP_MAX_FRAMES)
    }

    /**
     * 把素材的第 [timeMs] 毫秒画到 [canvas] 上。
     *
     * 调用方已经 `canvas.save()` 并 `concat(matrix)` 过，这里只负责"画在原点"，
     * 这样预览（显示缩放）和编码（1:1 像素）能复用同一份矩阵计算，
     * 保证「预览里看到的位置」就是「发到设备上的位置」。
     */
    @Suppress("DEPRECATION")
    fun renderFrame(canvas: Canvas, matrix: Matrix, timeMs: Int) {
        val m = movie
        if (m != null) {
            if (durationMs > 0) m.setTime(((timeMs % durationMs) + durationMs) % durationMs)
            canvas.save()
            canvas.concat(matrix)
            m.draw(canvas, 0f, 0f)
            canvas.restore()
            return
        }
        val bmp = still ?: return
        canvas.drawBitmap(bmp, matrix, paint)
    }

    /** 释放位图内存（离开页面时调用） */
    fun recycle() {
        still?.recycle()
    }

    /**
     * 逐级减半预缩，返回一条**临时**的 [WallpaperSource]（调用方画完负责 [recycle]）。
     *
     * 为什么需要它（2026-11-12）：编码是把源**一次性** cover 到 172×320，普通竖图
     * 从 1376 px 长边直降到 320，是 4 倍多的一次双线性下采样；源再大就更糟
     * （4000 px 时 12.5 倍）。这种大比例单次插值会漏掉大量像素 —— 密集纹理
     * （织物、草地、树叶、建筑细密窗格）出来是摩尔纹和锯齿，看起来"脏"，
     * 而这和编码格式无关，是重采样算法的问题。
     *
     * 解法是经典的 mipmap 链：每次缩一半（每步只用 2×2 邻域，就是标准的 box 平均），
     * 到接近目标时再精确缩一次。多次小步下采样近似面积平均，比一次大步插值干净。
     *
     * **目标尺寸按"源在画布上占多大"反算**，而不是固定写 640：
     * 一张 4000×1000 的超宽图被 cover 放大到 1280×320 后再裁掉两侧，
     * 它需要比竖图高得多的分辨率才不亏；写死 640 会让它变成上采样。
     * 公式 `target = 2 × 源在画布上的长边` 对两种极端都对：
     * 竖图 1376→640（画布上 320），超宽图 1376→不缩（画布上就有 1280）。
     *
     * 只处理静态图：动图走 `Movie.draw`，拿不到中间位图，硬做要每帧多一次
     * 全尺寸渲染再拷贝，几秒的动画会直接卡死。
     *
     * @return 缩好的临时对象；源本来就不算大（比例在 2 倍以内）时返回 null，
     *         直接用原图更省事也更清晰。
     */
    fun mipmapFor(canvasW: Int, canvasH: Int, transform: WallpaperTransform): WallpaperSource? {
        val bmp = still ?: return null
        val sw = max(srcWidth, 1).toFloat()
        val sh = max(srcHeight, 1).toFloat()
        /* 与 WallpaperEncoder.coverMatrix 用同一套口径算"源在画布上的长边"，
         * 否则算出来的目标和实际绘制对不上，预缩就白做了。 */
        val cover = max(canvasW / sw, canvasH / sh)
        val s = cover * transform.scale.coerceIn(0.05f, 8f)
        val drawnLong = max(sw, sh) * s
        val target = (drawnLong * 2f).roundToInt().coerceAtLeast(48)
        if (max(srcWidth, srcHeight) <= target) return null

        var cur: Bitmap = bmp
        var owned: Bitmap? = null
        var longEdge = max(cur.width, cur.height)
        while (longEdge / 2 >= target) {
            val next = Bitmap.createScaledBitmap(
                cur,
                max(1, cur.width / 2),
                max(1, cur.height / 2),
                true,
            )
            owned?.recycle()
            owned = next
            cur = next
            longEdge = max(cur.width, cur.height)
        }
        /* 一次都没减半（源和目标在 1~2 倍之间）：剩下的交给 canvas 那一次插值就够了，
         * 多缩一次只是白搬内存。 */
        val last = owned ?: return null
        if (longEdge > target) {
            val k = target.toFloat() / longEdge
            val next = Bitmap.createScaledBitmap(
                cur,
                max(1, (cur.width * k).roundToInt()),
                max(1, (cur.height * k).roundToInt()),
                true,
            )
            last.recycle()
            return WallpaperSource(false, next.width, next.height, 0, displayName, next, null)
        }
        return WallpaperSource(false, cur.width, cur.height, 0, displayName, last, null)
    }

    companion object {
        /**
         * 静态图解码后的长边下限。
         *
         * 预览屏是 172×320 的等比画布，但它在手机上并不是 172 物理像素：宽度取
         * `min(可用宽 × 0.68, 210dp)`，3x 屏上约 **630 px**。所以这个值必须按
         * "屏上真实像素"来定，不能按 172 来定。
         *
         * 曾经是 `172 * 3 = 516`，比屏还窄 —— 等于把一张 500px 的画**放大**到 630px
         * 画出去，肉眼就是"比相册里看糊很多"。现在取 `172 * 8 = 1376`：
         *   · 是 630px 的 2.2 倍，双指放大到 2 倍也不虚；
         *   · 4200px 以内的高清图只降一档（剩 2100），仍在 2 倍以上；
         *   · 最坏内存：sample 最多到 8，源边长约 2500，方图约 25 MB，和改动前同一量级。
         *
         * 编码只需要 172×320，本来 516 就够 —— **这个值纯粹是为编辑屏的观感服务的**。
         * 用户的原话："默认给用户展示未处理过的原内容，只有实际运行效果那一屏才展示处理过的。"
         */
        private const val MAX_DECODE_EDGE = 172 * 8

        /**
         * 从相册 Uri 加载素材。失败返回 null（调用方提示用户换一张）。
         *
         * GIF 判定不看 MIME：Photo Picker 给的 MIME 有时只写 image 大类，
         * 直接拿 `Movie` 试解码更可靠，但必须要求 `duration > 20ms` ——
         * Movie 也能"解码"PNG/JPEG，只是 duration 为 0，那种情况要走静态分支。
         */
        @Suppress("DEPRECATION", "TooGenericExceptionCaught")
        fun load(context: Context, uri: Uri): WallpaperSource? {
            val bytes = try {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (e: Exception) {
                null
            } ?: return null
            if (bytes.isEmpty()) return null

            val name = queryName(context, uri)

            val movie = try {
                Movie.decodeByteArray(bytes, 0, bytes.size)
            } catch (e: Exception) {
                null
            }
            if (movie != null && movie.width() > 0 && movie.height() > 0 && movie.duration() > 20) {
                return WallpaperSource(
                    animated = true,
                    srcWidth = movie.width(),
                    srcHeight = movie.height(),
                    durationMs = movie.duration(),
                    displayName = name,
                    still = null,
                    movie = movie,
                )
            }

            val bmp = decodeStill(bytes) ?: return null
            return WallpaperSource(
                animated = false,
                srcWidth = bmp.width,
                srcHeight = bmp.height,
                durationMs = 0,
                displayName = name,
                still = bmp,
                movie = null,
            )
        }

        private fun decodeStill(bytes: ByteArray): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            /* 挑 2 的幂里**降完之后仍不小于 [MAX_DECODE_EDGE]** 的最大档。
             *
             * 原来写的是 `while (长边 / sample > MAX) sample *= 2`，那会多降一档：
             * 4000 的图落到 500（sample=8），比目标还小一半多。
             * 现在的规则保证降完仍 ≥ 目标，源永远比显示尺寸大，是下采样而不是上采样。 */
            val longEdge = max(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (sample < 16 && longEdge / (sample * 2) >= MAX_DECODE_EDGE) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            } catch (e: OutOfMemoryError) {
                null
            }
        }

        private fun queryName(context: Context, uri: Uri): String {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c ->
                        if (c.moveToFirst()) {
                            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) {
                                val n = c.getString(idx)
                                if (!n.isNullOrBlank()) return n
                            }
                        }
                    }
            } catch (_: Exception) {
                // 查询失败不影响加载，用兜底名
            }
            return "已选择的图片"
        }

        /** 供 UI 显示"素材原始尺寸"的辅助 */
        fun aspectLabel(w: Int, h: Int): String {
            val a = max(w, 1).toFloat()
            val b = max(h, 1).toFloat()
            return if (a >= b) String.format("%.2f : 1", a / b) else String.format("1 : %.2f", b / a)
        }
    }
}
