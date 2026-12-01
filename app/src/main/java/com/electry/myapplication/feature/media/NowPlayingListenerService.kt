package com.electry.myapplication.feature.media

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * 通知使用权载体。
 *
 * ── 为什么非要有这个 Service（而不是直接调 MediaSessionManager）──────────────
 * `MediaSessionManager.getActiveSessions(ComponentName)` 只对两类调用者开放：
 *   1. 系统 / 持有 MEDIA_CONTENT_CONTROL 的应用（第三方拿不到）；
 *   2. **已获授权的 NotificationListenerService**。
 * 它的语义是"能读你通知栏的应用，才配知道你在放什么歌"。所以这是唯一正规入口，
 * 没有它 `getActiveSessions` 会直接抛 SecurityException。
 *
 * ── 它还顺手解决第二件事：封面 ─────────────────────────────────────────────
 * 清单里封面三级兜底的最后一级是"通知的 largeIcon"。那一级只有本类拿得到
 * （[Notification.extras] 的 EXTRA_LARGE_ICON / getLargeIcon）。
 * 不少播放器把封面只塞在通知里、metadata 里干干净净，缺了这一级就只能显示占位图。
 *
 * ── 只碰播放器，别的通知一律不看（2026-12-01）─────────────────────────────
 * 通知使用权在系统眼里意味着"能读你所有通知"，但本类**只需要播放器那一条**。
 * 所以每条通知进来先过 [isKnownMediaPackage]：
 *   · 已知媒体包（静态前缀表 [KNOWN_MEDIA_PREFIXES]）；
 *   · 或者系统已经把它当成活动媒体会话的包（[noteMediaPackage] 学到的）。
 * 过不了的直接 return —— 短信、微信、验证码这些连标题都不会被读进内存。
 * 这不是性能优化，是隐私边界：一个电量 App 没有理由持有别人的通知正文。
 *
 * ── 注意：本类不持有任何业务逻辑 ─────────────────────────────────────────
 * 它只做三件事：记下自己的实例、把**播放器**通知里的大图标/文本缓存一份、
 * 在连接/断开时通知 [NowPlayingBridge] 重新探测权限。
 * 播放状态、命令分发全在 [NowPlayingBridge] 与 [MediaRepository]，别往这里塞。
 */
class NowPlayingListenerService : NotificationListenerService() {

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onListenerConnected() {
        Log.d(TAG, "通知使用权已连接")
        instance = this
        // 连着的时候先把已经挂着的通知扫一遍，避免"刚授权、还没切歌"时封面是空的
        runCatching { refreshActiveIcons() }
        NowPlayingBridge.onAccessMaybeChanged()
    }

    override fun onListenerDisconnected() {
        Log.d(TAG, "通知使用权已断开")
        NowPlayingBridge.onAccessMaybeChanged()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        /* 门槛放在最前面：不是播放器就直接不看，连 extras 都不打开。
         * 放行判据见 [isKnownMediaPackage] 的说明。 */
        if (!isKnownMediaPackage(sbn.packageName)) return
        /* fromEvent = true：这是我们**亲眼看到**一条通知被发出/刷新，
         * 此刻就是这张图的新鲜度。见 cacheIcon 里对 postTime 的说明。 */
        runCatching { cacheIcon(sbn, fromEvent = true) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // 不删缓存：通知被移除时往往正在切后台播放，封面还得继续显示。
        // 缓存本身就是按包名覆盖的，最多十几个 Bitmap，不会涨。
    }

    /** 把 [activeNotifications] 里每个**播放器**的大图标都收一遍 */
    private fun refreshActiveIcons() {
        val list = activeNotifications ?: return
        for (sbn in list) {
            if (!isKnownMediaPackage(sbn.packageName)) continue
            /* fromEvent = false：这些是"早就在那里的"通知，不能用 now 当新鲜度 */
            runCatching { cacheIcon(sbn, fromEvent = false) }
        }
    }

    /**
     * 补扫某个包已经挂着的通知。
     *
     * 用于"刚认出来这是播放器"的那一刻（见 companion 的 [noteMediaPackage]）：
     * 陌生播放器的通知往往在我们认得它之前就发出来了，不补扫的话要等它下次
     * 切歌刷新通知，才有封面和歌词文本可用。
     */
    private fun rescan(packageName: String) {
        val list = runCatching { activeNotifications }.getOrNull() ?: return
        for (sbn in list) {
            if (sbn.packageName != packageName) continue
            /* 这条通知不是"刚刚"发的，新鲜度只能用 postTime */
            runCatching { cacheIcon(sbn, fromEvent = false) }
        }
    }

    private fun cacheIcon(sbn: StatusBarNotification, fromEvent: Boolean) {
        /* 两个调用方都已经筛过，这里再挡一次：以后加新的调用方（比如补扫）时，
         * 不会因为忘了判断就把随便一条通知收进缓存。 */
        if (!isKnownMediaPackage(sbn.packageName)) return
        val n = sbn.notification ?: return
        /* 文本要在"有没有大图标"之前收：有些播放器把**歌词**只写在通知文本里
         * （酷我、部分定制的"状态栏歌词"），而它们的通知可能根本没有大图标。
         * 放在 `?: return` 后面就等于把这级兜底整条掐掉。 */
        runCatching { cacheTexts(sbn.packageName, n) }
        val bmp = extractLargeIcon(n) ?: return
        if (bmp.width <= 0 || bmp.height <= 0) return
        /* 新鲜度要分两种来源看：
         *
         * ① 授权连上时**扫描**已挂通知（fromEvent=false）：只能用 `postTime`。
         *    用 now 的话，几分钟前那张旧图会被当成"刚刚更新"，切歌后就会被
         *    误判成新歌的封面 —— 屏上是"新歌名配旧图"，极难排查。
         *
         * ② 收到 `onNotificationPosted`（fromEvent=true）：**必须用 now**。
         *    `postTime` 是通知**第一次发布**的时间，而国内播放器切歌时几乎都是
         *    复用同一个通知 `notify()` 换内容，postTime 根本不变。旧写法于是让
         *    "只把封面放在通知里"的播放器在切歌后永远过不了
         *    `largeIconFor(pkg, 切歌时刻)` 的判据，封面一直停在上一首，
         *    直到 metadata 那条路偶然给出图 —— 用户看到的就是"偶尔晚十几秒才换"。
         *    这是 2026-11-18 定位到的一处真缺陷，别再改回 postTime。 */
        val at = if (fromEvent) {
            System.currentTimeMillis()
        } else {
            sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        }
        icons[sbn.packageName] = IconEntry(bmp, at)
        /* 通知刷新了 → 通知里那张封面可能刚刚换成新歌的。
         * 只放封面在通知里的播放器全靠这一条。 */
        NowPlayingBridge.onNotificationIcon(sbn.packageName)
    }

    /**
     * 记下这条通知里的几个文本字段（歌词的**最后一级**兜底）。
     *
     * 顺序有讲究：`EXTRA_BIG_TEXT` 在最前 —— 国内播放器做"状态栏歌词"时
     * 普遍把展开态的正文写成当前句，而折叠态的 `EXTRA_TEXT` 往往还是歌手名。
     * 全部按原顺序保存，怎么筛选（哪些算歌词）交给 [NowPlayingBridge] ——
     * 这里只做"抄一份"，不持有任何判定逻辑。
     */
    private fun cacheTexts(pkg: String, n: Notification) {
        val ex = n.extras ?: return
        fun read(key: String): String =
            runCatching { ex.getCharSequence(key)?.toString() }.getOrNull().orEmpty().trim()
        val list = listOf(
            read(Notification.EXTRA_BIG_TEXT),
            read(Notification.EXTRA_TEXT),
            read(Notification.EXTRA_SUB_TEXT),
            read(Notification.EXTRA_TITLE),
        ).filter { it.isNotEmpty() }.distinct()
        if (list.isEmpty()) return
        texts[pkg] = list
    }

    private fun extractLargeIcon(n: Notification): Bitmap? {
        // 优先 extras 里的位图：不需要 Context，也不受 Icon 类型限制
        @Suppress("DEPRECATION")
        (n.extras?.getParcelable(Notification.EXTRA_LARGE_ICON) as? Bitmap)?.let { return it }

        val icon = n.getLargeIcon() ?: return null
        val drawable = runCatching { icon.loadDrawable(this) }.getOrNull() ?: return null
        return drawableToBitmap(drawable)
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap? {
        if (drawable is BitmapDrawable) {
            drawable.bitmap?.let { return it }
        }
        val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: 256
        val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: 256
        val bmp = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bmp
    }

    companion object {
        private const val TAG = "NowPlayingListener"

        /**
         * 已知媒体播放器的包名前缀。
         *
         * 用前缀而不是全名：酷狗概念版是 `com.kugou.android.lite`，
         * 前缀 `com.kugou.android` 一并覆盖；各家也会出 `.car` / `.hd` 之类的变体。
         *
         * 这张表**只是"不用等学习就能认出来"的快捷通道**，不是唯一入口 ——
         * 没列在这里的播放器会在系统把它当成活动媒体会话时由 [noteMediaPackage]
         * 自动补进来。所以表里漏了谁，顶多第一次切歌晚一拍，不会永久读不到。
         */
        private val KNOWN_MEDIA_PREFIXES = listOf(
            "com.kugou.android",                 // 酷狗音乐 / 概念版(lite)
            "com.tencent.qqmusic",               // QQ 音乐
            "com.netease.cloudmusic",            // 网易云音乐
            "com.kuwo.music",                    // 酷我音乐
            "com.luna.music",                    // 汽水音乐
            "com.ximalaya.ting.android",         // 喜马拉雅
            "com.huawei.music",                  // 华为音乐
            "com.miui.player",                   // 小米音乐
            "com.sec.android.app.music",         // 三星音乐
            "com.android.bbkmusic",              // vivo 音乐
            "com.oppo.music",                    // OPPO 音乐
            "com.migu.music",                    // 咪咕音乐
            "com.spotify.music",                 // Spotify
            "com.google.android.apps.youtube.music",
            "com.apple.android.music",
        )
        /* 视频类（B 站 / 抖音）故意不列：它们平时推送的通知比音乐 App 杂得多，
         * 而"播放时有媒体会话"这条学习路径已经能覆盖 —— 真在放的时候才放行，
         * 不放的时候一条都不碰。静态表只留给"通知可能早于会话注册"的音乐 App。 */

        /**
         * 系统认定过"有活动媒体会话"的包（[noteMediaPackage] 写入）。
         *
         * 这是白名单之外的第二条放行路径，也是**唯一不需要维护**的那条：
         * 只要 `MediaSessionManager.getActiveSessions` 返回过它，它就是播放器，
         * 没有疑问。用并发集合：写在桥接线程，读在通知的 binder 线程。
         */
        private val learnedMediaPackages = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        /**
         * 这个包是不是播放器（决定要不要读它的通知）。
         *
         * 只做字符串比较，不碰 Notification 对象 —— 调用点在每条通知的最前面，
         * 短信/微信那种每秒好几条的通知必须在这一步就被挡掉。
         */
        private fun isKnownMediaPackage(pkg: String): Boolean {
            if (pkg.isEmpty()) return false
            if (learnedMediaPackages.contains(pkg)) return true
            return KNOWN_MEDIA_PREFIXES.any { pkg == it || pkg.startsWith("$it.") }
        }

        /**
         * 告诉本服务"这个包确实是媒体播放器"（由 [NowPlayingBridge] 在拿到
         * 活动会话列表时调用）。
         *
         * 只对**第一次**认得出来的包生效：补扫一次它已经挂着的通知，
         * 让封面/歌词文本立刻可用，不用等它下次切歌。之后重复调用无害。
         */
        fun noteMediaPackage(packageName: String) {
            if (packageName.isEmpty()) return
            if (!learnedMediaPackages.add(packageName)) return
            /* 静态表里已经有的话，onListenerConnected 的扫盘已经覆盖它了，
             * 不必再补扫一遍（重复扫只是浪费，不会出错）。 */
            if (KNOWN_MEDIA_PREFIXES.any { packageName == it || packageName.startsWith("$it.") }) return
            runCatching { instance?.rescan(packageName) }
        }

        @Volatile
        private var instance: NowPlayingListenerService? = null

        /**
         * 每个包名的最新通知大图标（封面第三级兜底）。
         *
         * **必须带时间戳**：切歌瞬间通知往往还挂着上一首的图，没有时间就没法
         * 判断"这张是不是换歌之前发的"，于是旧封面会被当成新歌推出去。
         * 用 ConcurrentHashMap：写来自通知的 binder 线程，读来自封面解码线程。
         */
        private class IconEntry(val bitmap: Bitmap, val at: Long)

        private val icons =
            java.util.concurrent.ConcurrentHashMap<String, IconEntry>()

        /**
         * 每个包最新一条通知的文本候选（bigText / text / subText / title，已去重、已去空）。
         *
         * 值本身**不做任何过滤**：有的播放器把它放的是歌词，有的放的是歌名，
         * 甚至同一条通知里两个字段各放一种。判定在 [NowPlayingBridge] 那边做，
         * 因为只有那里同时看得到歌名、歌手和"这份文本会不会变"。
         */
        private val texts =
            java.util.concurrent.ConcurrentHashMap<String, List<String>>()

        /** 取某个包最新一条通知的文本候选；没有就返回空表 */
        fun notificationTexts(packageName: String): List<String> =
            texts[packageName].orEmpty()

        /**
         * 拿到某个包的封面（可能为 null，调用方自己走占位图）。
         *
         * @param minAt 只接受**这个时刻之后**发布的通知里的图。0 = 不限
         *              （首次加载时用，否则刚开中继就永远取不到图）。
         */
        fun largeIconFor(packageName: String, minAt: Long = 0L): Bitmap? {
            val e = icons[packageName] ?: return null
            if (e.at < minAt) return null
            return e.bitmap
        }

        /** 给 [MediaSessionManager.getActiveSessions] 用的授权身份 */
        fun componentName(context: Context): ComponentName =
            ComponentName(context, NowPlayingListenerService::class.java)

        /**
         * 部分 ROM 在应用被强杀/升级后会丢掉通知监听绑定，这里主动请求重新绑定一次。
         * 失败无所谓（系统不允许时返回 false），下次进媒体页会再试。
         */
        fun tryRebind(context: Context) {
            runCatching { requestRebind(componentName(context)) }
        }

        /** 服务当前是否真的连着（决定要不要把会话错误当成"尚未授权"） */
        val connected: Boolean get() = instance != null
    }
}
