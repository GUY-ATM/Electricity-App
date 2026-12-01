package com.electry.myapplication.feature.media

import android.content.Context
import android.graphics.Typeface
import android.util.Log

/**
 * 屏上歌词用的字体。
 *
 * 为什么值得做成可选项：屏幕只有 172×320，歌词占 28px 高，笔画粗细分得清清楚楚 ——
 * 黑体饱满、宋体横细竖粗、楷体带笔锋，观感差别比在手机上大得多。
 *
 * **字体对同步率几乎没有影响**，这一点别抱期待：发出去的字节数只由位图高度决定
 * （`ceil(156/2) × h`），而高度取决于折行行数 + `fontMetrics`。所有字体的全角字宽
 * 都是 1em（28px，5 字/行），**折行结果完全一致**；差别只在行高和下面说的 `pad*`：
 *
 * | 字体 | ascent+descent | 1 行高 | 3 行 | 4 行 |
 * |---|---|---|---|---|
 * | 黑体（系统） | 30+8=38 | 40 | 104 | 132（封顶） |
 * | 楷体（霞鹜） | 26+8=34 | 36 | 100 | 132（封顶） |
 * | 宋体（思源） | 33+9=42 | 44 | 108 | 132（封顶） |
 * | 书法楷（马善政） | 25+3=28，**下溢 7px** | 38 | 102 | 132（封顶） |
 * | 小薇 | 25+3=28，下溢 3px | 33 | 97 | 129 |
 * | 快乐体 | 25+3=28，右撇 1.5px | 30 | 94 | 126 |
 * | 得意黑 | 27+6=34，左撇 3px | 38 | 102 | 132（封顶） |
 * | 黄油体 | 25+3=28 | 30 | 94 | 126 |
 *
 * 即：单行句子在 30~44 之间浮动，约合 1~2 片 / 6~15ms 的差别。所以换字体是观感
 * 选择，不是性能选项 —— 真要快，用快乐体/黄油体（行高最小），别指望字体解决延迟。
 *
 * ### padLeft / padBottom 是干什么的
 *
 * 书法类字体的字形会**越出 em 框**：马善政楷书的竖钩、捺脚比 `descent` 还低
 * 7.1px，左侧撇笔向左探出 6.7px。而位图是按 `fontMetrics` 裁的（只给 1px 抗锯齿
 * 余量），不补的话「下」「字」「我」的勾和捺**会被裁掉一截**，看起来像字体坏了。
 *
 * 数值来源：`fontTools` 遍历字库里 3868 个常用字，取 `glyf.yMin` 相对
 * `hhea.descent`、`glyf.xMin` 相对 0 的最大溢出量，再 × 28/upm 换算到屏上像素
 * （见 `FONT_LICENSES.md` 的复现命令）。**换字体、换字号都要重测**。
 *
 * 字库来源：中文字体全套 12~25MB，直接放进 APK 会让体积涨三成，所以用 fonttools
 * 按 **3868 字**（3500 常用汉字 + ASCII + 常用标点）子集化到 0.7~3.0MB。
 * 子集外的生僻字会由 Android 自动回退到系统字体，不会出现方框 —— 歌词里偶尔
 * 一个怪字，比整句不显示好得多。
 *
 * **授权（可以随仓库/APK 一起分发，全部 SIL OFL 1.1）**：
 * - 楷体 = [霞鹜文楷 LXGW WenKai](https://github.com/lxgw/LxgwWenKai) v1.530
 * - 宋体 = [思源宋体 Noto Serif SC](https://github.com/google/fonts/tree/main/ofl/notoserifsc)
 *   （可变字体固定 wght=400）
 * - 书法楷 = [Ma Shan Zheng](https://github.com/googlefonts/mashanzheng)
 * - 得意黑 = [Smiley Sans](https://github.com/atelier-anchor/smiley-sans)
 * - 小薇 / 快乐体 / 黄油体 = [ZCOOL 系列](https://github.com/googlefonts)（Google Fonts）
 *
 * 每款的许可证原文随包放在 `assets/fonts/LICENSE-*.txt`。
 * - 黑体直接用系统字体，不随包分发，无授权问题
 *
 * ⚠️ 霞鹜文楷的 OFL 带保留字体名（'霞鹜'/'LXGW'）。它的 ADDITIONAL PERMISSION
 * 明确允许**子集化**后保留原名，所以这里的子集文件不需要改名；但如果你以后
 * 改了字形（而不是只裁字集），就必须改名。其余字体无保留名。
 */
enum class LyricFont(
    /**
     * 落盘用的稳定标识。**不要用 ordinal** —— 以后在中间插一个选项，
     * 所有人已存的偏好都会错位到别的字体上。
     */
    val id: String,
    val label: String,
    /** assets 里的路径；null = 用系统字体 */
    val asset: String?,
    /** 字形向左越出 em 框的像素（28px 字号），渲染时把起点右移这么多 */
    val padLeft: Int = 0,
    /** 字形向上越出 `-ascent` 的像素，一般书法字体为 0，留字段为了对称 */
    val padTop: Int = 0,
    /** 字形向下越出 `descent` 的像素 —— 竖钩/捺脚就靠它保住 */
    val padBottom: Int = 0,
) {
    HEI("hei", "黑体（默认）", null),
    KAI("kai", "楷体（霞鹜）", "fonts/lyric_kai.ttf"),
    SONG("song", "宋体（思源）", "fonts/lyric_song.ttf"),

    /* 下面五款是"挑观感"用的候选，体积 0.7~3.0MB，全部 3868 字。 */
    MA_SHAN("mashan", "书法楷（马善政）", "fonts/lyric_mashan.ttf", padLeft = 7, padBottom = 8),
    XIAO_WEI("xiaowei", "小薇（细手写）", "fonts/lyric_xiaowei.ttf", padBottom = 3),
    KUAI_LE("kuaile", "快乐体（圆胖）", "fonts/lyric_kuaile.ttf", padLeft = 2, padBottom = 1),
    SMILEY("smiley", "得意黑（斜黑）", "fonts/lyric_smiley.ttf", padLeft = 4, padBottom = 2),
    HUANG_YOU("huangyou", "黄油体（粗圆）", "fonts/lyric_huangyou.ttf", padBottom = 1);

    companion object {
        fun fromId(id: String?): LyricFont = entries.firstOrNull { it.id == id } ?: HEI
    }
}

/**
 * 字体加载与缓存。
 *
 * `createFromAsset` 第一次要把 1~3MB 的字体表解析进内存，实测 30~80ms。每句歌词都
 * 做一遍就白白吃掉渲染预算（那正是"词慢半拍"里唯一还能省的部分），所以加载一次
 * 留着。全部字体都加载也就二十来 MB —— 只有用户真去点过才会加载，不值得做 LRU；
 * 真占满了系统会先杀别的进程。
 *
 * 加载失败（assets 丢失、文件被裁坏）一律**静默回退到黑体**：字体是锦上添花，
 * 不能因为它出问题就让歌词不显示。
 */
object LyricTypeface {
    private var appCtx: Context? = null

    /** 渲染协程在 Dispatchers.Default 上跑，可能和主线程的设置读取撞在一起 */
    private val cache = HashMap<LyricFont, Typeface>()
    private val lock = Any()

    fun init(context: Context) {
        if (appCtx == null) appCtx = context.applicationContext
    }

    fun of(font: LyricFont): Typeface = synchronized(lock) {
        cache[font] ?: load(font).also { cache[font] = it }
    }

    private fun load(font: LyricFont): Typeface {
        val path = font.asset ?: return defaultFace()
        val ctx = appCtx ?: return defaultFace()
        return runCatching { Typeface.createFromAsset(ctx.assets, path) }
            .getOrElse {
                /* 静默回退，但要留痕：字体文件被裁坏/打包漏了时，
                 * 屏上会显示成黑体，光看界面分不出是"没生效"还是"选的本来就是黑体"。 */
                Log.w(TAG, "字体 ${font.id} 加载失败，回退黑体：$path", it)
                defaultFace()
            }
    }

    private const val TAG = "LyricTypeface"

    /**
     * 黑体保持和加这个功能之前**一模一样**（`DEFAULT` + 合成粗体）。
     * 它是默认项，新功能不能顺手把默认观感改掉。
     */
    private fun defaultFace(): Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
}
