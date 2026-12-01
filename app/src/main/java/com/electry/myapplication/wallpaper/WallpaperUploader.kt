package com.electry.myapplication.wallpaper

import android.os.SystemClock
import com.electry.myapplication.ble.BleManager
import com.electry.myapplication.ble.BleProtocol
import kotlinx.coroutines.delay

/**
 * 上传结果：不抛异常、不用布尔，直接把"为什么没成"带给界面。
 *
 * 壁纸上传是长事务（几百 KB 到几 MB、十几秒到几分钟），失败原因必须能被用户看到，
 * 否则又回到"点了没反应"的老问题。
 */
data class WallpaperUploadResult(
    val ok: Boolean,
    val message: String,
)

/**
 * 壁纸上传：把 [WallpaperPackage.bytes]（完整的 WPAK v2 文件）分片灌进设备 Flash。
 *
 * 通道（与固件 ble_bridge.cpp 的 b474/b475 对应）：
 *   · 指令通道 b472 发 `wp_begin` 声明总长度；
 *   · b474 用**无响应写**连发分片，每片 6 字节头（seq + offset）+ 最多 238 字节数据；
 *   · b475 回传"已连续收到多少字节"，本类用它做窗口流控与丢片后的回退重发。
 *
 * 为什么必须做窗口流控：WRITE_NR 不去等对端确认，App 可以一口气把几 MB 塞进
 * 协议栈缓冲，结果就是大量丢片 —— 而固件只接受**严格连续**的分片，
 * 一丢就是整次上传作废。所以这里始终保证"已发 − 已收"不超过 [WINDOW_BYTES]。
 *
 * 编码（缩放/位移合成、量化、条带 RLE、CRC32）全部已在 [WallpaperEncoder] 完成，
 * 这里只负责搬运。
 */
object WallpaperUploader {

    /**
     * 单次上传上限。
     *
     * 16 MB Flash 的 `anim` 分区约 10.4 MB（数据区 0x9EF000 ≈ 9.93 MB），
     * 所以卡住的不是容量而是**传输时间**：6 MB 在 50 KB/s 下约 2 分钟，
     * 再长用户会以为卡死。
     */
    private const val MAX_BYTES = 6 * 1024 * 1024

    /** "已发 − 已收"的上限。太小会让带宽用不满，太大会在丢片时回退很远 */
    private const val WINDOW_BYTES = 16 * 1024

    /** 链路忙时最多连续退避多少次（每次 8 ms ≈ 3.2 秒），超过就判定设备不收了 */
    private const val MAX_BUSY_RETRIES = 400

    /** 发满窗口后连续多少轮没有推进就回退重发（50 ms/轮 ≈ 1.5 秒） */
    private const val STALL_ROUNDS_BEFORE_REWIND = 30

    suspend fun uploadStatic(
        wallpaper: WallpaperPackage,
        onProgress: (Float) -> Unit = {},
    ): WallpaperUploadResult = upload(wallpaper, expectAnimated = false, onProgress)

    suspend fun uploadAnimated(
        wallpaper: WallpaperPackage,
        onProgress: (Float) -> Unit = {},
    ): WallpaperUploadResult = upload(wallpaper, expectAnimated = true, onProgress)

    private suspend fun upload(
        wallpaper: WallpaperPackage,
        expectAnimated: Boolean,
        onProgress: (Float) -> Unit,
    ): WallpaperUploadResult {
        val bytes = wallpaper.bytes
        if (bytes.isEmpty()) {
            return WallpaperUploadResult(false, "没有可上传的数据，请先生成")
        }
        if (wallpaper.animated != expectAnimated) {
            // 正常路径不会走到：类型现在由素材自己决定，上传分支也跟着 pkg.animated 走。
            // 留着只为防御以后有人手工塞错包。
            return WallpaperUploadResult(
                false,
                "素材类型与上传通道不匹配，请重新生成一次",
            )
        }
        if (bytes.size > MAX_BYTES) {
            return WallpaperUploadResult(
                false,
                "数据 ${bytes.size / 1024} KB 太大，减少帧数或换个更短的动图",
            )
        }
        if (!BleManager.wallpaperChannelReady) {
            return WallpaperUploadResult(
                false,
                "设备未连接，或固件还没有壁纸上传通道（b474/b475）。请先连接设备并确认固件已更新。",
            )
        }

        val total = bytes.size
        BleManager.resetWpProgress()

        // 1) 声明总长度。固件会在这条指令里校验分区容量，并立刻作废旧壁纸的头扇区
        //    （等于"从现在起旧数据不可用"，所以失败时设备会退回电池界面，不会留着半张图）。
        if (!BleManager.wpBegin(total)) {
            return WallpaperUploadResult(false, "设备拒绝了上传请求（可能容量不足或链路忙）")
        }

        // 2) 分片灌数据
        var sent = 0
        var seq = 0
        var received = 0
        var busyRetries = 0
        var stallRounds = 0

        // 总超时：按 20 KB/s 的保守估计 + 2 分钟余量。校验 6 MB 的 CRC 还要 1 秒左右
        val deadline = SystemClock.elapsedRealtime() +
            (total / 20480L + 120L) * 1000L

        while (true) {
            if (SystemClock.elapsedRealtime() > deadline) {
                BleManager.wpAbort()
                return WallpaperUploadResult(false, "上传超时，请靠近设备后重试")
            }

            val progress = BleManager.wpProgress.value
            if (progress != null) {
                received = progress.received
                if (progress.failed) {
                    return WallpaperUploadResult(
                        false,
                        "设备校验失败：${progress.message.ifEmpty { "未知原因" }}",
                    )
                }
                if (progress.done) {
                    onProgress(1f)
                    /* 上传成功 → 顺手把屏幕切到对应壁纸模式。
                     *
                     * 固件会自己判断要不要**不**听这条：如果这次上传是从媒体页
                     * 出来的、而且音乐还在放，它会在上传结束后回媒体页并重放入场
                     * 动画，把这条请求当作"老契约"忽略掉（display_mode.cpp 里的
                     * s_media_resume_hold）。所以下面的提示语只说"已上传"，
                     * 不断言设备现在显示什么。 */
                    BleManager.sendDisplay(
                        if (wallpaper.animated) BleProtocol.DISP_ANIM else BleProtocol.DISP_STATIC,
                    )
                    return WallpaperUploadResult(
                        true,
                        "已上传 ${total / 1024} KB，设备已更新",
                    )
                }
            }

            if (sent < total && sent - received < WINDOW_BYTES) {
                val len = minOf(BleProtocol.WP_CHUNK_MAX, total - sent)
                if (BleManager.wpSendChunk(seq, sent, bytes, len)) {
                    sent += len
                    seq++
                    busyRetries = 0
                    stallRounds = 0
                    onProgress(received.toFloat() / total)
                } else {
                    // 协议栈缓冲满了（或链路正忙）：退让一会儿再试，不要把 CPU 打满
                    delay(8)
                    busyRetries++
                    if (busyRetries > MAX_BUSY_RETRIES) {
                        BleManager.wpAbort()
                        return WallpaperUploadResult(false, "设备长时间无法接收数据，请重连后重试")
                    }
                }
                continue
            }

            // 窗口满了 / 数据发完了：等固件推进进度
            delay(50)
            val advanced = BleManager.wpProgress.value?.received ?: received
            if (advanced > received) {
                received = advanced
                stallRounds = 0
                continue
            }

            // 一直不推进 = 中间有分片丢了（固件只接受严格连续的分片，
            // 丢了之后它不会前进，也不会报错）。退回到"已收"位置重发。
            if (sent >= total || sent - received >= WINDOW_BYTES) {
                stallRounds++
                if (stallRounds >= STALL_ROUNDS_BEFORE_REWIND) {
                    sent = received
                    stallRounds = 0
                }
            }
        }
    }
}
