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
 * ── 注意：本类不持有任何业务逻辑 ─────────────────────────────────────────
 * 它只做三件事：记下自己的实例、把每个包的最新大图标缓存成一个 Bitmap、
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
        /* fromEvent = true：这是我们**亲眼看到**一条通知被发出/刷新，
         * 此刻就是这张图的新鲜度。见 cacheIcon 里对 postTime 的说明。 */
        runCatching { cacheIcon(sbn, fromEvent = true) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // 不删缓存：通知被移除时往往正在切后台播放，封面还得继续显示。
        // 缓存本身就是按包名覆盖的，最多十几个 Bitmap，不会涨。
    }

    /** 把 [activeNotifications] 里每个包的大图标都收一遍 */
    private fun refreshActiveIcons() {
        val list = activeNotifications ?: return
        for (sbn in list) {
            /* fromEvent = false：这些是"早就在那里的"通知，不能用 now 当新鲜度 */
            runCatching { cacheIcon(sbn, fromEvent = false) }
        }
    }

    private fun cacheIcon(sbn: StatusBarNotification, fromEvent: Boolean) {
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
