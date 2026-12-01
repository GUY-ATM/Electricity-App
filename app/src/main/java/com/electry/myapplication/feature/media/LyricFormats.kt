package com.electry.myapplication.feature.media

/**
 * 各家"非 LRC"歌词格式 → 标准 LRC 的纯转换函数。
 *
 * **纯 Kotlin，不碰 Android 类**（和 [Lyrics] 一样），所以能脱离设备单测。
 * 转换完统一交给 [Lyrics.parse] —— 时间轴解析、去重、取句只有一套实现，
 * 别在这里再写一遍。
 */
internal object LyricFormats {

    /**
     * 汽水音乐私有格式 → LRC。
     *
     * 原文每行形如：
     * ```
     * [3150,5330]<0,410,0>隐<1160,410,0>去<1570,400,0>了
     * ```
     * 方括号里是「起始毫秒, 该行时长毫秒」，尖括号是**逐字**时间
     * （字起始毫秒、字时长毫秒、固定 0）。尖括号必须整段剥掉，
     * 否则屏上会显示一串数字。
     *
     * 这不是 LRC 的变种，而是汽水自己的一套格式：`[` 后面没有冒号，
     * 所以绝不能指望 [Lyrics.looksLikeLrc] 直接认出来。
     */
    fun sodaToLrc(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        for (line in raw.lineSequence()) {
            val t = line.trim()
            if (t.length < 6 || !t.startsWith("[")) continue
            val close = t.indexOf(']')
            if (close <= 1) continue
            val startMs = t.substring(1, close).substringBefore(',').trim().toLongOrNull() ?: continue
            if (startMs < 0L) continue
            val text = stripAngle(t.substring(close + 1)).trim()
            sb.append('[')
                .append((startMs / 60_000).toString().padStart(2, '0')).append(':')
                .append((startMs % 60_000 / 1000).toString().padStart(2, '0')).append('.')
                .append((startMs % 1000 / 10).toString().padStart(2, '0')).append(']')
                .append(text).append('\n')
        }
        return sb.toString()
    }

    /**
     * 秒数（可以是小数，酷我用的是 `"12.34"` 这种字符串）→ LRC 时间标签。
     * 负数按 0 处理，避免出现 `[-1:-1.-1]` 这种把整行作废的标签。
     */
    fun tag(seconds: Double): String {
        val total = if (seconds <= 0.0) 0L else (seconds * 1000).toLong()
        val sb = StringBuilder(10)
        sb.append('[')
            .append((total / 60_000).toString().padStart(2, '0')).append(':')
            .append((total % 60_000 / 1000).toString().padStart(2, '0')).append('.')
            .append((total % 1000 / 10).toString().padStart(2, '0')).append(']')
        return sb.toString()
    }

    /** 去掉 `<...>` 逐字标记，保留纯文本 */
    fun stripAngle(s: String): String {
        if (s.indexOf('<') < 0) return s
        val sb = StringBuilder(s.length)
        var inside = false
        for (c in s) {
            when {
                c == '<' && !inside -> inside = true
                c == '>' && inside -> inside = false
                !inside -> sb.append(c)
            }
        }
        return sb.toString()
    }
}
