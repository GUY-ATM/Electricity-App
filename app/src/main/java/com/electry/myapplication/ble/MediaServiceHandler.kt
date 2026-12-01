package com.electry.myapplication.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothStatusCodes
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 媒体服务（FFF0）的接线员。
 *
 * 职责边界刻意收得很窄：**只认特征、只搬字节**。
 * 不解析命令、不认识"播放/暂停"，也不知道什么是封面 —— 那些在
 * `feature/media/MediaRepository` 里。这样媒体模块整个删掉，本文件跟着删掉即可，
 * 电量那条链路一行都不用动（清单 1.1 的铁律：两边互不 import）。
 *
 * ── 为什么不是"再连一条 GATT" ─────────────────────────────────────────────
 * 同一块板子是**同一个**外围设备，Android 对同一地址只会给出一个 BluetoothGatt
 * 实例。媒体模块自己再 connectGatt 一次，拿到的还是同一个对象，任何一方 close()
 * 都会把另一方一起废掉 —— 表现是"打开媒体页，电量就不刷新了"，极难排查。
 * 所以这里只拿着 [BleManager] 已经发现好的两个特征句柄，不碰连接生命周期。
 */
object MediaServiceHandler {
    private const val TAG = "MediaService"

    /** 写被拒日志的限流时刻：连续 40 多片都失败时，1 秒一条就够看出规律了 */
    private var lastFailLogAt = 0L

    /** 上行事件（电脑发来的命令，经 ESP 转发） */
    private val _events = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<ByteArray> = _events.asSharedFlow()

    /**
     * 媒体通道是否可用（FFF2 + FFF3 都在才算）。
     * UI 用它区分"固件没烧媒体服务"和"服务在跑但电脑没连"。
     */
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    /** 能力帧的 opcode，等于 `MediaProtocol.OP_CAPS`。这里只认长度，不做通用解析。 */
    private const val OP_CAPS = 0x12

    /**
     * 固件能力位图（`[0x12, seq, caps]` 的第三字节）。`0` = 这条链路上没收到过。
     *
     * ── 为什么在"只搬字节"的这一层留个解析口（2026-11-23）─────────────────
     * 能力帧是固件在**手机订阅 EVENT 那一刻**推上来的，一次性的；而 [events]
     * 是热流（`replay = 0`），谁在那一刻没在收，这帧就永久没了。
     *
     * 踩过的现场：位图原本存在 `MediaRepository` 的普通字段里，还在
     * `startRelay()` 的 `connectionState.collect` 里被清零（本意是"换设备要重问"，
     * 可那个 collect 会**立刻重放当前的 CONNECTED**）。于是顺序变成
     * "连上 → 收到 caps → 开中继 → 清零"，之后没有任何补发 → `hold` 永远是 0，
     * 预存形同虚设，屏上还是"传完才贴"。
     *
     * 存成 StateFlow + 在 [unbind] 里清，语义正好是"**这条链路**的能力"：
     * 消费方什么时候读都拿得到，链路断了自动作废，重连重新订阅会重新推。
     */
    private val _firmwareCaps = MutableStateFlow(0)
    val firmwareCaps: StateFlow<Int> = _firmwareCaps.asStateFlow()

    private var eventChar: BluetoothGattCharacteristic? = null
    private var reportChar: BluetoothGattCharacteristic? = null

    /**
     * 服务发现结束时调一次。
     *
     * @return 需要订阅 CCCD 的 EVENT 特征；null 表示本固件没有媒体服务
     *         （老固件就是这样，属于正常降级，不是错误）。
     */
    fun bind(gatt: BluetoothGatt, service: BluetoothGattService): BluetoothGattCharacteristic? {
        eventChar = service.getCharacteristic(MediaGatt.CHAR_EVENT_UUID)
        reportChar = service.getCharacteristic(MediaGatt.CHAR_REPORT_UUID)
        val ok = eventChar != null && reportChar != null
        _ready.value = ok
        Log.d(
            TAG,
            if (ok) "媒体服务就绪"
            else "媒体服务特征不全 (event=${eventChar != null} report=${reportChar != null})，媒体中继不可用",
        )
        return eventChar
    }

    /** 断连时清干净：句柄属于那个已经关掉的 gatt，留着只会被误用 */
    fun unbind() {
        eventChar = null
        reportChar = null
        _ready.value = false
        /* 能力跟着链路走：重连会重新订阅 EVENT，固件会把 caps 再推一遍。
         * 不清的话，换一台旧固件会沿用上一台的能力位图 → 发出它不认识的 holdMs。 */
        _firmwareCaps.value = 0
    }

    /** 收到 EVENT 通知：原样丢给上层，二进制帧不在这里解析 */
    fun onEvent(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        /* 唯一的例外：3 字节的能力帧。它是**元数据**（"对面支持什么"），
         * 不是命令，而且只在这一刻存在一次，丢了就再也拿不到 —— 见
         * [_firmwareCaps] 的说明。命令依旧只搬不解析。 */
        if (bytes.size >= 3 && (bytes[0].toInt() and 0xFF) == OP_CAPS) {
            _firmwareCaps.value = bytes[2].toInt() and 0xFF
        }
        _events.tryEmit(bytes)
    }

    /**
     * 写一帧上行数据（状态或封面分片）。
     *
     * 用 WRITE_TYPE_NO_RESPONSE：状态每 3 秒一帧、封面一次几十片，
     * 带响应的写每个连接间隔只走一包（约 8KB/s），封面会传成幻灯片。
     *
     * ── 失败码为什么要打出来（2026-11-18）────────────────────────────────
     * 之前只返回 Boolean，"链路忙"到底是没连接、特征丢了，还是 GATT 槽位被
     * 上一个在途命令占着，串口/logcat 里一点线索都没有。现在把真实状态码
     * 打出来（限流 1 秒一条）：200 是 ERROR_GATT_WRITE_REQUEST_BUSY，
     * 也就是"上一条还没被协议栈确认"，那属于节奏问题，不是断链。
     *
     * @return true = 已交给协议栈；false = 未连接 / 通道缺失 / 协议栈正忙，调用方应退避
     */
    @SuppressLint("MissingPermission")
    fun sendReport(gatt: BluetoothGatt?, bytes: ByteArray): Boolean {
        val g = gatt ?: return false
        val ch = reportChar ?: return false
        if (bytes.isEmpty()) return false
        val status = g.writeCharacteristic(
            ch,
            bytes,
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
        )
        if (status == BluetoothStatusCodes.SUCCESS) return true

        val now = SystemClock.elapsedRealtime()
        if (now - lastFailLogAt >= 1000L) {
            lastFailLogAt = now
            Log.d(TAG, "REPORT 写被拒 status=$status（${bytes.size} 字节）")
        }
        return false
    }

    /** 当前实际协商出来的单包上限（目前固定按 MTU 247 算） */
    val chunkMax: Int get() = MediaGatt.REPORT_CHUNK_MAX
}
