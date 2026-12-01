package com.electry.myapplication.feature.media

/**
 * 国内主流播放器"歌词开关"的路径表（**按包名适配**）。
 *
 * ── 为什么需要它（2026-11-19）──────────────────────────────────────────────
 * 汽水音乐、酷狗概念版这类 App **默认关闭**对外暴露歌词。它们的"车载蓝牙歌词"
 * 开关一旦打开，客户端就会把**当前这一句**写进系统媒体信息（车载蓝牙显示的
 * 原理就是这个），我们才读得到；关着的时候，无论怎么读都只有一个歌名 ——
 * 这不是 App 端的 bug，是对方的产品设计。
 *
 * 所以这一层不做"读歌词"，只做**精准告知**：检测到当前播放的应用是已知的
 * 几家之一、而三级来源都没拿到歌词时，直接把开关路径说出来。比让用户去翻
 * 设置找"为什么不出歌词"高效得多。
 *
 * ── 维护方式 ───────────────────────────────────────────────────────────────
 * 只放**确定**的路径。厂商改版后路径可能变，届时改这一张表即可，不必动逻辑。
 * 不确定的宁可不写（返回 null），也不要给用户一条找不到的路径。
 */
internal object MusicAppGuide {

    /**
     * @param name        对用户显示的应用名
     * @param switchPath  打开歌词开关的菜单路径（按当前版本的常见路径写）
     */
    data class Guide(val name: String, val switchPath: String)

    private val table: Map<String, Guide> = mapOf(
        /* 汽水音乐（字节） */
        "com.luna.music" to Guide("汽水音乐", "我的 → 设置 → 外接设备蓝牙时展示歌词"),
        /* 酷狗概念版 —— 用户当前在用的就是它 */
        "com.kugou.android.lite" to Guide("酷狗概念版", "设置 → 桌面与歌词 → 车载蓝牙歌词"),
        /* 酷狗音乐普通版，路径与概念版一致 */
        "com.kugou.android" to Guide("酷狗音乐", "设置 → 桌面与歌词 → 车载蓝牙歌词"),
        /* 网易云：开关名就叫"外接设备蓝牙歌词" */
        "com.netease.cloudmusic" to Guide("网易云音乐", "设置 → 外接设备蓝牙歌词"),
        /* QQ 音乐：开了之后 TITLE 就是当前句（旧版本一直如此） */
        "com.tencent.qqmusic" to Guide("QQ音乐", "设置 → 车载蓝牙歌词"),
    )

    fun of(packageName: String): Guide? = table[packageName]

    /**
     * 拿不到歌词时的提示语；不在表里的应用返回 null（不打扰用户）。
     *
     * 措辞刻意写明「联网也没找到」：现在 App 会自己上网取词（见 [OnlineLyrics]），
     * 走到这一句说明**接口里也没有这首歌**，用户该做的是去播放器打开开关
     * （开关打开后播放器会把当前句写进媒体信息，比联网更实时），
     * 而不是怀疑网络或以为改动没生效。
     */
    fun lyricHint(packageName: String): String? {
        val g = table[packageName] ?: return null
        return "${g.name}没给歌词，联网也没找到（屏上暂显歌名）：可在播放器里打开「${g.switchPath}」"
    }
}
