package com.electry.myapplication.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.electry.myapplication.MainActivity
import com.electry.myapplication.R
import com.electry.myapplication.ble.BleConnectionState
import com.electry.myapplication.ble.BleManager
import com.electry.myapplication.feature.media.MediaRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 媒体中继的前台服务。
 *
 * ── 它只做三件事（清单 D4 的硬要求）────────────────────────────────────────
 * 1. `startForeground`：把进程抬到前台服务级别，锁屏/切 App 之后还活着；
 * 2. 确保 BLE 处于连接态（断了按退避重连）；
 * 3. 把连接状态写进常驻通知。
 *
 * **不解析任何业务**：不读播放状态、不组帧、不发命令。那些在
 * [MediaRepository] 里 —— 这样"服务被系统杀掉重拉"和"业务状态错乱"
 * 不会互相伪装成对方的 bug。
 *
 * ── 为什么"划掉任务列表 = 停止"（清单 D/E 的明确取舍）─────────────────────
 * `stopWithTask=true` + `onTaskRemoved` 里 `stopSelf()` + `START_NOT_STICKY`，
 * 三件一起才等于"用户划掉就真的没了"。需求本身就是"划掉即失效"：
 * 用户手动结束任务，说明他不想让这东西继续占着蓝牙。反过来加
 * JobScheduler 拉起、双进程守护、START_STICKY 只会制造"明明关了却还在跑"的困惑。
 */
class MediaRelayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watchJob: Job? = null
    private var reconnectJob: Job? = null

    /** 已连续重连次数，用来算退避；连上就清零 */
    private var retryCount = 0

    /** 通知里显示的连接文案，断线重连时复用 */
    @Volatile
    private var statusText: String = "准备中…"

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Log.d(TAG, "用户从通知里停止中继")
            stopSelf()
            return START_NOT_STICKY
        }

        statusText = if (BleManager.connectionState.value == BleConnectionState.CONNECTED) {
            "已连接 ${BleManager.connectedDevice.value?.name ?: "设备"}"
        } else {
            "正在连接设备…"
        }
        startForegroundCompat()
        MediaRepository.startRelay()

        // 丢掉 StartForeground 之后 5 秒内因权限/机型问题弹的前台服务异常提示
        watchJob?.cancel()
        watchJob = scope.launch {
            BleManager.connectionState.collect { state ->
                when (state) {
                    BleConnectionState.CONNECTED -> {
                        retryCount = 0
                        statusText = "已连接 ${BleManager.connectedDevice.value?.name ?: "设备"}"
                        cancelReconnect()
                    }

                    BleConnectionState.DISCONNECTED -> {
                        statusText = "未连接"
                        scheduleReconnect()
                    }

                    BleConnectionState.CONNECTING -> statusText = "正在连接设备…"
                    BleConnectionState.SCANNING -> statusText = "正在扫描…"
                }
                updateNotification()
            }
        }

        // 服务起来时若本来就没连，主动连一次上次的设备（用户点「开启中继」的语义
        // 就是"让这条路通"，不该要求他先回设备页手动连一遍）
        if (BleManager.connectionState.value != BleConnectionState.CONNECTED) {
            BleManager.reconnectLast()
        }

        // 不要 START_STICKY：被系统杀掉就让它死，别在后台自己诈尸重连
        return START_NOT_STICKY
    }

    /**
     * 用户从最近任务里划掉 → 立刻停。
     *
     * 这里只调 stopSelf，真正的清理都在 onDestroy 里做（一条路径，不会漏）。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.d(TAG, "任务被划掉，停止中继")
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        cancelReconnect()
        watchJob?.cancel()
        watchJob = null
        // 先停业务再注销前台：顺序反了的话，业务里可能还会往一个已注销的通道写
        MediaRepository.stopRelay()
        scope.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        Log.d(TAG, "中继服务已销毁")
        super.onDestroy()
    }

    // ============================ 重连 ============================

    /**
     * 断线退避重连：1s → 2s → 4s → 8s → 16s → 30s 封顶。
     *
     * 为什么不用固定间隔：固定 2 秒在设备真的关机时会一直空转扫蓝牙，
     * 一晚上几千次。指数退避既能覆盖"走动掉线马上回来"，又不会在真断电时空耗。
     */
    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            val backoff = (1_000L shl retryCount.coerceAtMost(4)).coerceAtMost(30_000L)
            delay(backoff)
            if (BleManager.connectionState.value == BleConnectionState.CONNECTED) return@launch
            retryCount++
            Log.d(TAG, "第 $retryCount 次尝试重连（退避 ${backoff}ms）")
            if (!BleManager.reconnectLast()) {
                // 没有可连的设备（进程重启过、用户从没连过）：不空转，等用户手动连
                statusText = "未连接"
                updateNotification()
            }
        }
    }

    private fun cancelReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
    }

    // ============================ 通知 ============================

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "媒体中继",
            NotificationManager.IMPORTANCE_LOW,  // LOW：常驻但不响不弹，符合"状态指示"的定位
        ).apply {
            description = "通过蓝牙把电脑的播放控制转发到手机"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, MediaRelayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_media_relay)
            .setContentTitle("媒体网关")
            .setContentText(statusText)
            .setContentIntent(open)
            .setOngoing(true)                 // 划不掉：要停只能点「断开」
            .setOnlyAlertOnce(true)           // 状态变化不重复鸣响
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "断开", stop)
            .build()
    }

    private fun startForegroundCompat() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), type)
        }.onFailure {
            // 没给 POST_NOTIFICATIONS 时个别 ROM 会在这里抛，服务本身还得活着
            Log.w(TAG, "startForeground 失败: ${it.message}")
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.notify(NOTIF_ID, buildNotification()) }
    }

    companion object {
        private const val TAG = "MediaRelayService"
        private const val CHANNEL_ID = "media_relay"
        private const val NOTIF_ID = 0x4D31
        const val ACTION_STOP = "com.electry.myapplication.action.MEDIA_RELAY_STOP"

        /**
         * 拉起中继。
         *
         * 用 startForegroundService：Android 12+ 不允许后台直接起前台服务，
         * 而这里的调用点永远是"用户点了开启中继"（App 在前台），所以合法。
         * **不要**在开机广播 / JobScheduler 里去拉它 —— 那正是清单禁止的做法。
         */
        fun start(context: Context) {
            val intent = Intent(context, MediaRelayService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Log.w(TAG, "拉起中继服务失败: ${it.message}") }
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, MediaRelayService::class.java).setAction(ACTION_STOP),
                )
            }
        }
    }
}
