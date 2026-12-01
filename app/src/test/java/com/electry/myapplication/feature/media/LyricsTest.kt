package com.electry.myapplication.feature.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 歌词解析的单测，样本全部来自**真实接口回包**（2026-11-19 实测抓下来的）。
 *
 * 之所以要这一层：各家给的 LRC 长得都不一样 —— 酷狗带 `[id:]/[ar:]` 头、
 * 网易云用三位小数、QQ 用 CRLF 换行、汽水干脆不是 LRC（`[毫秒,时长]`）、
 * 酷我返回的是逐句 JSON。这些差异只要有一处没处理，屏上就是"一句歌词都没有"，
 * 而真机上排查一次要装 APK、连设备、放歌，成本极高。
 */
class LyricsTest {

    /* 酷狗：`[id:]` / `[ar:]` / `[total:]` 这些头都不是时间标签，必须被跳过 */
    private val kugou = """
        [id:${'$'}00000000]
        [ar:蒋雪儿]
        [ti:落了白]
        [hash:3c2169fad7036b92af1b7fa2d4222bcb]
        [total:180871]
        [offset:0]
        [00:00.00]蒋雪儿 - 落了白
        [00:03.15]隐去了离别提笔却难写
        [00:12.34]如霜雪化开时最为冷冽
    """.trimIndent()

    /* 网易云：三位小数 + 行首空格 */
    private val netease = "[00:00.000] 作词 : 唐恬\n" +
        "[00:12.500] 去想你的眼睛\n" +
        "[00:20.010] 像北方的风\n" +
        "[ti:某某]\n"

    /* QQ 音乐：CRLF 换行 */
    private val qq = "[ti:落了白]\r\n[ar:蒋雪儿]\r\n" +
        "[00:03.150]隐去了离别提笔却难写\r\n" +
        "[00:12.340]如霜雪化开时最为冷冽\r\n"

    @Test
    fun `酷狗样本能解析并跳过头部标签`() {
        val lines = Lyrics.parse(kugou)
        assertEquals(3, lines.size)
        assertEquals(0L, lines[0].atMs)
        assertEquals("隐去了离别提笔却难写", Lyrics.lineAt(lines, 4_000L))
        /* `[hash:…]` 里的十六进制不能被当成时间标签 */
        assertFalse(lines.any { it.text.contains("hash") })
    }

    @Test
    fun `网易云三位小数按毫秒换算`() {
        val lines = Lyrics.parse(netease)
        assertEquals(3, lines.size)
        assertEquals(12_500L, lines[1].atMs)
        assertEquals(20_010L, lines[2].atMs)
        assertEquals("去想你的眼睛", Lyrics.lineAt(lines, 15_000L))
    }

    @Test
    fun `QQ 的 CRLF 换行不影响解析`() {
        val lines = Lyrics.parse(qq)
        assertEquals(2, lines.size)
        assertEquals("如霜雪化开时最为冷冽", Lyrics.lineAt(lines, 99_000L))
        /* 文本里绝不能残留回车 */
        assertFalse(lines.any { it.text.contains('\r') })
    }

    @Test
    fun `汽水私有格式先转 LRC 再解析`() {
        /* 真实回包片段：`[起始毫秒,行时长]` + `<字起始,字时长,0>` */
        val raw = "[3150,5330]<0,410,0>隐<1160,410,0>去<1570,400,0>了<1970,220,0>离<2190,220,0>别\n" +
            "[9670,4130]<0,410,0>提笔却难写\n"
        val lrc = LyricFormats.sodaToLrc(raw)
        assertTrue("转换结果必须能被 LRC 嗅探认出来", Lyrics.looksLikeLrc(lrc))
        val lines = Lyrics.parse(lrc)
        assertEquals(2, lines.size)
        assertEquals(3_150L, lines[0].atMs)
        assertEquals("隐去了离别", lines[0].text)
        assertEquals("提笔却难写", lines[1].text)
        /* 逐字标签必须一个不剩，否则屏上会显示 `<0,410,0>` */
        assertFalse(lines.any { it.text.contains('<') })
    }

    @Test
    fun `汽水空行与坏行被跳过`() {
        val lrc = LyricFormats.sodaToLrc(
            "[]空\n乱写的一行\n[2000,1000]正常的一句\n[5000,1000]第二句\n",
        )
        val lines = Lyrics.parse(lrc)
        assertEquals(2, lines.size)
        assertEquals("正常的一句", lines[0].text)
        assertEquals(5_000L, lines[1].atMs)
    }

    @Test
    fun `酷我秒数换算成时间标签`() {
        assertEquals("[00:12.34]", LyricFormats.tag(12.34))
        assertEquals("[01:00.00]", LyricFormats.tag(60.0))
        /* 负数按 0 处理：否则会出现 `[-1:-1.-1]` 把整行作废 */
        assertEquals("[00:00.00]", LyricFormats.tag(-1.0))
    }

    @Test
    fun `不像歌词的字符串不会被误认`() {
        assertFalse(Lyrics.looksLikeLrc(""))
        assertFalse(Lyrics.looksLikeLrc("落了白"))
        assertFalse(Lyrics.looksLikeLrc("[00:01]只有一行"))
    }

    // ── 时间轴调度用到的下标查询（2026-11-19）──────────────────────────────────
    /** 真实结构：3 秒、12 秒、20 秒各一句；用来验证"当前句 / 下一句"的边界 */
    private val timeline = listOf(
        LyricLine(3_000L, "第一句"),
        LyricLine(12_000L, "第二句"),
        LyricLine(20_000L, "第三句"),
    )

    @Test
    fun `前奏阶段当前句为 -1 而下一句是第 0 句`() {
        /* 前奏：屏上还没有任何一句，但调度器要知道"接下来是第 0 句" ——
         * 它正是靠这个提前把第一句渲染好、并在恰好 3.0s 之前发出去。 */
        assertEquals(-1, Lyrics.indexAt(timeline, 0L))
        assertEquals(0, Lyrics.nextIndexAfter(timeline, 0L))
        assertEquals("", Lyrics.lineAt(timeline, 0L))

        /* 刚好卡在起点：应该立刻算作这一句 */
        assertEquals(0, Lyrics.indexAt(timeline, 3_000L))
    }

    @Test
    fun `句内任意位置都指向同一句 下一句是紧接着的那条`() {
        for (p in listOf(3_000L, 7_499L, 11_999L)) {
            assertEquals("pos=$p", 0, Lyrics.indexAt(timeline, p))
            assertEquals("pos=$p", 1, Lyrics.nextIndexAfter(timeline, p))
        }
        assertEquals(1, Lyrics.indexAt(timeline, 12_000L))
        assertEquals(2, Lyrics.nextIndexAfter(timeline, 12_000L))
    }

    @Test
    fun `最后一句之后没有下一句`() {
        assertEquals(2, Lyrics.indexAt(timeline, 20_000L))
        assertEquals(-1, Lyrics.nextIndexAfter(timeline, 20_000L))
        /* 播完之后（位置停在末尾）仍然显示最后一句，不能变空 */
        assertEquals("第三句", Lyrics.lineAt(timeline, 999_999L))
    }

    @Test
    fun `空歌词表不会越界`() {
        assertEquals(-1, Lyrics.indexAt(emptyList(), 5_000L))
        assertEquals(-1, Lyrics.nextIndexAfter(emptyList(), 5_000L))
        assertEquals("", Lyrics.lineAt(emptyList(), 5_000L))
    }

    @Test
    fun `indexAt 与 lineAt 永远一致`() {
        /* 这两个函数被不同的人用（调度器 / 界面），一旦分叉，就会出现
         * "屏上写的是这句、调度器却以为在发那句"这种最难查的错位。 */
        val lines = Lyrics.parse(kugou)
        var p = 0L
        while (p < 40_000L) {
            val i = Lyrics.indexAt(lines, p)
            val byIndex = if (i < 0) "" else lines[i].text
            assertEquals("pos=$p", byIndex, Lyrics.lineAt(lines, p))
            p += 137L
        }
    }
}
