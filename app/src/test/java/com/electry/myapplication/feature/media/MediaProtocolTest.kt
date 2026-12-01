package com.electry.myapplication.feature.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 帧编解码的单元测试（清单 C1 要求的"纯函数、可单测"）。
 *
 * 这一层最容易"看着对、实际错一位"：小端序、seq 回绕、字节预算。
 * 放在 JVM 单测里跑，就不必为了验证一个字节序去连设备。
 *
 * 注：这里**不解析 JSON**（不用 JSONObject）—— JVM 单测里 android.jar 的
 * org.json 是抛异常的桩，真去解析会得到 "not mocked"。改成对字符串做断言，
 * 既能验证字段存在，又不依赖 Android 运行时。
 */
class MediaProtocolTest {

    // ============================ 下行命令 ============================

    @Test
    fun `解码播放暂停`() {
        val cmd = MediaProtocol.decodeCmd(byteArrayOf(0x01, 0x07))
        assertNotNull(cmd)
        assertEquals(MediaProtocol.OP_PLAY_PAUSE, cmd!!.opcode)
        assertEquals(7, cmd.seq)
    }

    @Test
    fun `解码seek为小端毫秒`() {
        // 0x0001E240 = 123456 ms
        val bytes = byteArrayOf(0x07, 0x09, 0x40, 0xE2.toByte(), 0x01, 0x00)
        val cmd = MediaProtocol.decodeCmd(bytes)
        assertNotNull(cmd)
        assertEquals(MediaProtocol.OP_SEEK_TO, cmd!!.opcode)
        assertEquals(9, cmd.seq)
        assertEquals(123_456L, cmd.seekMs)
    }

    @Test
    fun `seek帧过短返回null而不是抛异常`() {
        assertNull(MediaProtocol.decodeCmd(byteArrayOf(0x07, 0x01, 0x40)))
    }

    @Test
    fun `未知opcode与空帧都被忽略`() {
        assertNull(MediaProtocol.decodeCmd(byteArrayOf(0x7F, 0x01)))
        assertNull(MediaProtocol.decodeCmd(ByteArray(0)))
        assertNull(MediaProtocol.decodeCmd(byteArrayOf(0x01)))  // 缺 seq
    }

    @Test
    fun `固件能力帧解出caps位`() {
        /* 新固件订阅 EVENT 后主动报：`[0x12, seq, caps]` */
        val c = MediaProtocol.decodeCmd(
            byteArrayOf(0x12, 0x00, MediaProtocol.CAP_TEXT_HOLD.toByte()),
        )
        assertEquals(MediaProtocol.OP_CAPS, c?.opcode)
        assertEquals(MediaProtocol.CAP_TEXT_HOLD, c?.caps)
        /* 只有两个字节（老固件将来若只报 opcode）也认，caps 按 0 */
        assertEquals(0, MediaProtocol.decodeCmd(byteArrayOf(0x12, 0x00))?.caps)
        /* caps 不带任何命令语义，不能被当成 seek 之类执行 */
        assertEquals(0L, c?.seekMs)
    }

    @Test
    fun `静音帧第三字节决定静音还是取消`() {
        /* 电脑端 `[0x08, seq, on]`：on=1 静音、0 取消。
         * 用绝对目标而不是"切换"，两边都能改状态时才不会点两次才生效。 */
        val on = MediaProtocol.decodeCmd(byteArrayOf(0x08, 0x03, 1))
        assertEquals(MediaProtocol.OP_MUTE, on?.opcode)
        assertTrue(on!!.muteOn)
        val off = MediaProtocol.decodeCmd(byteArrayOf(0x08, 0x03, 0))
        assertFalse(off!!.muteOn)
        /* 只有两个字节时按"要静音"处理，不返回 null（否则按钮看着没反应） */
        assertTrue(MediaProtocol.decodeCmd(byteArrayOf(0x08, 0x00))!!.muteOn)
    }

    @Test
    fun `seq回绕仍在单字节范围`() {
        var seq = 250
        val seen = mutableListOf<Int>()
        repeat(10) {
            seq = (seq + 1) and 0xFF
            seen.add(seq)
        }
        assertEquals(listOf(251, 252, 253, 254, 255, 0, 1, 2, 3, 4), seen)
    }

    // ============================ 上行状态 ============================

    @Test
    fun `状态帧字段齐全`() {
        val text = String(
            MediaProtocol.encodeStateFrame(
                seq = 7, st = MediaProtocol.ST_PLAYING, posSec = 120, durSec = 240,
                vol = 12, vmax = 15, flags = 11, title = "晴天", artist = "周杰伦",
            ),
            Charsets.UTF_8,
        )
        assertTrue(text, text.contains("\"op\":128"))
        assertTrue(text, text.contains("\"seq\":7"))
        assertTrue(text, text.contains("\"st\":1"))
        assertTrue(text, text.contains("\"pos\":120"))
        assertTrue(text, text.contains("\"dur\":240"))
        assertTrue(text, text.contains("\"vol\":12"))
        // 档位上限必须和 vol 成对出现，否则电脑端算不出百分比
        assertTrue(text, text.contains("\"vmax\":15"))
        assertTrue(text, text.contains("\"flags\":11"))
        assertTrue(text, text.contains("\"title\":\"晴天\""))
        assertTrue(text, text.contains("\"artist\":\"周杰伦\""))
    }

    @Test
    fun `无会话时只发裸字段不带空标题`() {
        val text = String(
            MediaProtocol.encodeStateFrame(
                seq = 1, st = MediaProtocol.ST_STOPPED, posSec = 0, durSec = 0,
                vol = 0, vmax = 15, flags = MediaProtocol.FLAG_NO_SESSION, title = "", artist = "",
            ),
            Charsets.UTF_8,
        )
        assertFalse(text.contains("title"))
        assertTrue(text.contains("\"flags\":8"))
    }

    @Test
    fun `超长标题被裁剪后整帧仍不超200字节`() {
        val long = "这是一个非常非常长的歌曲名字".repeat(20)
        val bytes = MediaProtocol.encodeStateFrame(
            seq = 1, st = 1, posSec = 0, durSec = 0, vol = 7, vmax = 15, flags = 0,
            title = long, artist = long,
        )
        assertTrue("整帧 ${bytes.size} 字节，超过 200", bytes.size <= MediaProtocol.STATE_FRAME_MAX_BYTES)
        val text = String(bytes, Charsets.UTF_8)
        // 裁剪之后结构还得完整 —— 半截字符串会让电脑端整个解析失败
        assertTrue(text.startsWith("{"))
        assertTrue(text.endsWith("}"))
        assertTrue(text.contains("\"op\":128"))
    }

    @Test
    fun `按字节裁剪不会劈坏汉字且不超过预算`() {
        // 每个汉字 3 字节；预算 8 字节 → 内容只能放 1 个字（3 字节）+ 省略号（3 字节）
        val out = MediaProtocol.fit("一二三四", 8)
        assertEquals("一…", out)
        assertTrue(out.toByteArray(Charsets.UTF_8).size <= 8)

        // 预算给小到放不下一个字时宁可不返回半个省略号
        assertEquals("", MediaProtocol.fit("一二三", 2))
    }

    @Test
    fun `短文本原样返回不加省略号`() {
        assertEquals("晴天", MediaProtocol.fit("晴天", 96))
        assertEquals("", MediaProtocol.fit("", 96))
    }

    @Test
    fun `flags位掩码`() {
        assertEquals(0, MediaProtocol.flagsOf(false, false, false, false))
        assertEquals(1, MediaProtocol.flagsOf(true, false, false, false))
        assertEquals(2, MediaProtocol.flagsOf(false, true, false, false))
        assertEquals(4, MediaProtocol.flagsOf(false, false, true, false))
        assertEquals(8, MediaProtocol.flagsOf(false, false, false, true))
        assertEquals(15, MediaProtocol.flagsOf(true, true, true, true))
    }

    // ============================ 封面分片 ============================

    @Test
    fun `封面START头部布局`() {
        val b = MediaProtocol.encodeCoverStart(totalLen = 0x01020304, width = 128, height = 96, crc = 0xDEADBEEFL)
        assertEquals(14, b.size)
        assertEquals(0x81.toByte(), b[0])
        assertEquals(0x00.toByte(), b[1])
        // 小端：低字节在前
        assertEquals(0x04.toByte(), b[2])
        assertEquals(0x03.toByte(), b[3])
        assertEquals(0x02.toByte(), b[4])
        assertEquals(0x01.toByte(), b[5])
        assertEquals(128, b[6].toInt() and 0xFF)
        assertEquals(0, b[7].toInt() and 0xFF)
        assertEquals(96, b[8].toInt() and 0xFF)
        assertEquals(0xEF.toByte(), b[10])
        assertEquals(0xBE.toByte(), b[11])
    }

    @Test
    fun `封面DATA携带自身序号并从offset开始拷贝`() {
        val payload = ByteArray(500) { it.toByte() }
        val b = MediaProtocol.encodeCoverData(seq = 0x0102, payload = payload, offset = 10, length = 236)
        assertEquals(4 + 236, b.size)
        assertEquals(0x81.toByte(), b[0])
        assertEquals(0x01.toByte(), b[1])
        assertEquals(0x02.toByte(), b[2])   // seq 低字节
        assertEquals(0x01.toByte(), b[3])   // seq 高字节
        assertEquals(payload[10], b[4])
        assertEquals(payload[245], b[4 + 235])
    }

    @Test
    fun `封面DATA长度被钳到单包上限`() {
        val payload = ByteArray(1000)
        val b = MediaProtocol.encodeCoverData(seq = 0, payload = payload, offset = 0, length = 999)
        assertEquals(4 + 236, b.size)
    }

    @Test
    fun `封面分片数量向上取整`() {
        assertEquals(1, MediaProtocol.coverChunkCount(1))
        assertEquals(1, MediaProtocol.coverChunkCount(236))
        assertEquals(2, MediaProtocol.coverChunkCount(237))
        assertEquals(0, MediaProtocol.coverChunkCount(0))
    }

    @Test
    fun `CRC32与标准实现一致`() {
        // "123456789" 的 CRC32 = 0xCBF43926，与固件的 0xEDB88320 同源
        assertEquals(0xCBF43926L, MediaProtocol.crc32("123456789".toByteArray()))
    }

    // ============================ 文字位图 ============================

    @Test
    fun `文字START与固件下标一一对应`() {
        val pal = MediaProtocol.grayPalette565()
        val b = MediaProtocol.encodeTextStart(
            totalLen = 0x00001234, x = 156, y = 8, width = 156, height = 100, palette565 = pal,
        )
        // 固件 text_on_start 里 n < 47 就返回；49 = 47 + 预存时长(2)
        assertEquals(49, b.size)
        assertEquals(49, MediaProtocol.TEXT_START_LEN)
        assertEquals(0x82.toByte(), b[0])
        assertEquals(0x00.toByte(), b[1])
        assertEquals(0x34.toByte(), b[2])              // total 小端
        assertEquals(0x12.toByte(), b[3])
        assertEquals(156, b[6].toInt() and 0xFF)       // x
        assertEquals(8, b[8].toInt() and 0xFF)         // y
        assertEquals(156, b[10].toInt() and 0xFF)      // w
        assertEquals(100, b[12].toInt() and 0xFF)      // h
        assertEquals(MediaProtocol.TEXT_BPP, b[14].toInt() and 0xFF)  // bpp
        // 调色板从第 15 字节起，每项 2 字节小端
        val p1 = pal[1].toInt() and 0xFFFF
        assertEquals(p1 and 0xFF, b[17].toInt() and 0xFF)
        assertEquals((p1 shr 8) and 0xFF, b[18].toInt() and 0xFF)
        // 预存时长在第 47、48 字节；不传时必须是 0（旧固件按"立刻贴"处理）
        assertEquals(0, b[47].toInt() and 0xFF)
        assertEquals(0, b[48].toInt() and 0xFF)
    }

    @Test
    fun `文字START的预存时长被正确夹取`() {
        val pal = MediaProtocol.grayPalette565()
        fun holdOf(ms: Int): Int {
            val b = MediaProtocol.encodeTextStart(
                totalLen = 100, x = 0, y = 0, width = 8, height = 8,
                palette565 = pal, holdMs = ms,
            )
            return (b[47].toInt() and 0xFF) or ((b[48].toInt() and 0xFF) shl 8)
        }
        assertEquals(280, holdOf(280))
        /* 负数按 0：固件把 0 当"立刻贴"，不会等 */
        assertEquals(0, holdOf(-5))
        /* 超上限按上限：再长就跨过好几句歌词了，一定是算错 */
        assertEquals(MediaProtocol.TEXT_HOLD_MAX_MS, holdOf(99_999))
    }

    @Test
    fun `调色板是16级等距灰且首尾正确`() {
        val pal = MediaProtocol.grayPalette565()
        assertEquals(16, pal.size)
        // 索引 0 = 纯黑（RGB565 全 0），索引 15 = 纯白（全 1）
        assertEquals(0, pal[0].toInt() and 0xFFFF)
        assertEquals(0xFFFF, pal[15].toInt() and 0xFFFF)
        // 中间项必须是单调递增，否则量化后会出现亮度回退的色带
        for (i in 1 until pal.size) {
            val prev = pal[i - 1].toInt() and 0xFFFF
            val cur = pal[i].toInt() and 0xFFFF
            assertTrue("索引 $i 亮度没有递增", cur > prev)
        }
    }

    @Test
    fun `4bpp字节数与分片数`() {
        // 156×130 @4bpp = 78 字节/行 × 130 = 10,140 字节 → 每片 236 字节 → 43 片。
        // 这两个数是 leadMsFor() 反推"提前多久开始发"的依据，写死在这里当护栏。
        assertEquals(78, (156 + 1) / 2)
        assertEquals(10_140, MediaProtocol.textByteSize(156, 130))
        val full = ByteArray(156 * 130) { 255.toByte() }
        assertEquals(10_140, MediaProtocol.packGray(full, 156, 130).size)
        assertEquals(43, (10_140 + 235) / 236)
    }

    @Test
    fun `START里的bpp字节恒为4`() {
        // 固件靠这个字节反推字节数做越界校验；写成别的值（比如还残留 1）
        // 会让它按错误的行宽解包，屏上直接花屏。
        val start = MediaProtocol.encodeTextStart(
            totalLen = MediaProtocol.textByteSize(156, 130),
            x = 156, y = 41, width = 156, height = 130,
            palette565 = MediaProtocol.textPalette(),
        )
        assertEquals(4, start[14].toInt() and 0xFF)
        assertEquals(MediaProtocol.TEXT_BPP, start[14].toInt() and 0xFF)
    }


    @Test
    fun `4bpp打包高半字节是左边像素`() {
        // 两个像素：0 和 255 → 索引 0 和 15，打成一字节 0x0F
        val lum = byteArrayOf(0, 255.toByte())
        val out = MediaProtocol.packGray4bpp(lum, width = 2, height = 1)
        assertEquals(1, out.size)
        assertEquals(0x0F.toByte(), out[0])

        // 反过来验证顺序没搞反：255 在左 → 0xF0
        val out2 = MediaProtocol.packGray4bpp(byteArrayOf(255.toByte(), 0), 2, 1)
        assertEquals(0xF0.toByte(), out2[0])
    }

    @Test
    fun `4bpp奇数宽度按行补齐且不越界`() {
        // 宽 3 → stride 2，高 2 → 4 字节
        val lum = ByteArray(3 * 2) { 255.toByte() }
        val out = MediaProtocol.packGray4bpp(lum, width = 3, height = 2)
        assertEquals(4, out.size)
        assertEquals(0xFF.toByte(), out[0])   // 前两个像素
        assertEquals(0xF0.toByte(), out[1])   // 第三个像素 + 补 0
        assertEquals(0xFF.toByte(), out[2])
        assertEquals(0xF0.toByte(), out[3])
        // textByteSize 跟随 TEXT_BPP：1bpp 每行 (3+7)/8=1 字节，4bpp 每行 (3+1)/2=2 字节
        val perRow = if (MediaProtocol.TEXT_BPP == 1) 1 else 2
        assertEquals(perRow * 2, MediaProtocol.textByteSize(3, 2))
    }

    @Test
    fun `文字DATA与END的帧头`() {
        val payload = ByteArray(300) { it.toByte() }
        val d = MediaProtocol.encodeTextData(seq = 7, payload = payload, offset = 4, length = 236)
        assertEquals(4 + 236, d.size)
        assertEquals(0x82.toByte(), d[0])
        assertEquals(0x01.toByte(), d[1])
        assertEquals(7, d[2].toInt() and 0xFF)
        assertEquals(payload[4], d[4])

        val e = MediaProtocol.encodeTextEnd(0xA1B2C3D4L)
        assertEquals(6, e.size)
        assertEquals(0x82.toByte(), e[0])
        assertEquals(0x02.toByte(), e[1])
        assertEquals(0xD4.toByte(), e[2])     // 小端
        assertEquals(0xA1.toByte(), e[5])
    }

    @Test
    fun `固件的重发请求能被解成命令`() {
        // 0x11 是 ESP 自己往 EVENT 写的，方向和电脑命令相同，解析路径也相同。
        // 它只有两个字节（opcode + 保留位），不能被"长度不足"挡掉。
        val cmd = MediaProtocol.decodeCmd(byteArrayOf(0x11, 0x00))
        assertNotNull(cmd)
        assertEquals(MediaProtocol.OP_RESEND_ART, cmd!!.opcode)
        assertEquals("固件请求重发封面", cmd.label())
        // 顺手确认它不会被 SEEK_TO 那条长度检查误伤
        assertNull(MediaProtocol.decodeCmd(byteArrayOf(0x11)))
    }
}
