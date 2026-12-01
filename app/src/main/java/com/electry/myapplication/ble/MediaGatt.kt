package com.electry.myapplication.ble

import java.util.UUID

/**
 * 媒体服务的 GATT 定义（清单 2.1 节）。
 *
 * ── 为什么单独一个文件而不是塞进 [BleProtocol] ─────────────────────────────
 * 这是**第二个 Service**，与电量服务（0xB470）互不相干：电量服务缺了它照常工作，
 * 它缺了电量服务也照常工作。把两套 UUID 放同一文件会让人误以为它们同生共死。
 * 更要紧的是依赖方向：[BleManager] 和 `feature/media/MediaProtocol` 都要读这些
 * 常量。放这里，两边都只依赖 `ble/` 这一层，媒体模块整个删掉也不会牵连电量。
 *
 * ── 本服务里的四个特征谁给谁用 ─────────────────────────────────────────────
 * 同一块 ESP32 上同时连着两个中心端（手机 + 电脑），ESP 只负责转发：
 *
 * ```
 * 电脑 --CMD(FFF1,写)--> ESP --EVENT(FFF2,通知)--> 手机   控制命令下行
 * 手机 --REPORT(FFF3,无响应写)--> ESP --STATE(FFF4,通知)--> 电脑   状态/封面上行
 * ```
 *
 * 所以**手机侧只碰 FFF2（订阅通知）和 FFF3（写）**，FFF1 / FFF4 是电脑的活。
 * 手机端去订阅 FFF1 或者写 FFF4 都是错的，ESP 会把它们当成对端发来的数据。
 *
 * ── 广播包的坑（清单 2.2）──────────────────────────────────────────────────
 * 两个服务都用 16-bit 短 UUID，广播里各占 4 字节，加起来 8 字节，31 字节的主广播包
 * 塞得下。**如果以后有人改成 128-bit UUID，先算一遍长度再说** —— 超了的话 ESP
 * 直接发不出广播，旧版 App 连设备都扫不到，看起来像"设备坏了"。
 */
object MediaGatt {
    val SERVICE_UUID: UUID = uuid16(0xFFF0)

    /** 控制命令：电脑 → ESP（Write With Response） */
    val CHAR_CMD_UUID: UUID = uuid16(0xFFF1)

    /** 命令转发：ESP → 手机（Notify）—— 手机要订阅这个 */
    val CHAR_EVENT_UUID: UUID = uuid16(0xFFF2)

    /** 状态 + 封面分片：手机 → ESP（Write Without Response）—— 手机往里写 */
    val CHAR_REPORT_UUID: UUID = uuid16(0xFFF3)

    /** 状态转发：ESP → 电脑（Notify） */
    val CHAR_STATE_UUID: UUID = uuid16(0xFFF4)

    /**
     * REPORT 单包能带的裸数据。
     *
     * MTU 247 → ATT 载荷 244 → 减去 2 字节 opcode/子类型 + 2 字节 seq = 240。
     * 取 236 留 4 字节余量：部分 ROM 协商出来的 MTU 会比请求值小 1~3，
     * 卡着 240 写会在那些机型上被协议栈截断，表现是封面上半张清楚、下半张花。
     */
    const val REPORT_CHUNK_MAX = 236

    private fun uuid16(id: Int): UUID =
        UUID.fromString(String.format("0000%04X-0000-1000-8000-00805F9B34FB", id and 0xFFFF))
}
