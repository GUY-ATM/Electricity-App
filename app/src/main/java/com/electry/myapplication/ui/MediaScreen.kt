package com.electry.myapplication.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.electry.myapplication.ble.BleConnectionState
import com.electry.myapplication.ble.BleManager
import com.electry.myapplication.feature.media.LyricFont
import com.electry.myapplication.feature.media.MediaRepository
import com.electry.myapplication.feature.media.MediaSettingsStore
import com.electry.myapplication.feature.media.NowPlayingBridge
import com.electry.myapplication.feature.media.NowPlayingState
import com.electry.myapplication.service.MediaRelayService
import com.electry.myapplication.ui.component.LocalBottomBarInset
import com.sukisu.ultra.ui.component.material.SegmentedColumn
import com.sukisu.ultra.ui.component.material.SegmentedDropdownItem
import com.sukisu.ultra.ui.component.material.TonalCard
import kotlinx.coroutines.delay

/**
 * 媒体子页。
 *
 * 这一页做两件事，**顺序上先做第一件**（清单第七节联调土办法 ①）：
 *   1. 直接驱动 [NowPlayingBridge] 读全局媒体、发控制命令 —— 完全不需要 ESP 和电脑，
 *      用界面上的四个键就能验证"手机端这条控制链路通不通"；
 *   2. 在它之上开中继（[MediaRelayService]），让电脑的热键能落到手机上。
 *
 * 之所以先保证第 1 件事：控制链路的坑（通知使用权、会话挑错、封面拿不到）
 * 全在手机本地，调试时不该被 BLE 和电脑端的问题盖住。
 */
@Composable
fun MediaScreen(isActive: Boolean = true) {
    val context = LocalContext.current

    val connection by BleManager.connectionState.collectAsState()
    val device by BleManager.connectedDevice.collectAsState()
    val mediaReady by BleManager.mediaChannelReady.collectAsState()
    val granted by NowPlayingBridge.accessGranted.collectAsState()
    val running by MediaRepository.running.collectAsState()

    // 进页面才开始跟进会话：离开就停（除非中继还开着，那个开关在 Repository 里）
    DisposableEffect(isActive) {
        NowPlayingBridge.setUiVisible(isActive)
        onDispose { NowPlayingBridge.setUiVisible(false) }
    }

    // 用户去系统里开了「通知使用权」再回来：必须重新探测，否则页面一直停在引导页
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) NowPlayingBridge.onAccessMaybeChanged()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 通知权限：中继的常驻通知要它才显示得出来（不给也能跑，只是看不见）
    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 结果不影响中继启动，只影响通知可见性 */ }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            // 浮岛底栏盖在内容上，底部要让出它的高度
            .padding(bottom = LocalBottomBarInset.current + 16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "媒体",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            if (running) {
                Text(
                    "中继运行中",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        // ① 硬前提：没有通知使用权就什么都读不到，先把它解决掉
        if (!granted) {
            AccessPrompt(onOpen = { NowPlayingBridge.openAccessSettings() })
            Spacer(Modifier.height(13.dp))
        }

        // ② 中继开关 + 链路状态
        RelayCard(
            running = running,
            connected = connection == BleConnectionState.CONNECTED,
            deviceName = device?.name,
            mediaReady = mediaReady,
            onStart = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                MediaRelayService.start(context)
            },
            onStop = { MediaRelayService.stop(context) },
        )
        Spacer(Modifier.height(13.dp))

        // ③ 当前播放（自己订阅状态，进度每 500ms 刷新也不会让整页重组）
        NowPlayingCard()

        // ④ 偏好项：沿用设置页的写法，不新开设置页（清单 E6）
        //
        // 两项都**不带 summary**：档位名（较高/适中/较低）和字体名（黑体/楷体/…）
        // 已经说明一切，右边还有当前值回显；下面再堆一行解释只会让人多读字。
        // 说明性文字留在代码注释里，不占到界面上。
        // 已删掉的项：媒体来源 / 断线自动重连（2026-11-23）—— 前者永远自动跟
        // 正在播放的、后者永远开，行为见 NowPlayingBridge.pickTarget /
        // MediaRelayService.scheduleReconnect。
        Spacer(Modifier.height(16.dp))
        SegmentedColumn(
            content = listOf(
                {
                    val opts = MediaSettingsStore.INTERVAL_OPTIONS
                    SegmentedDropdownItem(
                        icon = Icons.Rounded.GraphicEq,
                        title = "状态同步频率",
                        items = opts.map { MediaSettingsStore.intervalLabel(it) },
                        selectedIndex = opts.indexOf(MediaSettingsStore.reportIntervalMs).coerceAtLeast(0),
                        onItemSelected = { MediaSettingsStore.setReportIntervalMs(opts[it]) },
                    )
                },
                {
                    // 只换屏上字形：折行行数八款完全一致（全角 1em、5 字/行），
                    // 字节数只差行高（见 LyricFont 的表），所以不影响同步率档位。
                    val fonts = LyricFont.entries
                    SegmentedDropdownItem(
                        icon = Icons.Rounded.TextFields,
                        title = "歌词字体",
                        items = fonts.map { it.label },
                        selectedIndex = fonts.indexOf(MediaSettingsStore.lyricFont).coerceAtLeast(0),
                        onItemSelected = { MediaSettingsStore.setLyricFont(fonts[it]) },
                    )
                },
            ),
        )

        Spacer(Modifier.height(16.dp))
        RelayFooter()
    }
}

// ============================ 授权引导 ============================

@Composable
private fun AccessPrompt(onOpen: () -> Unit) {
    TonalCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.NotificationsActive,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    "需要「通知使用权」",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "系统只允许拿到通知使用权的应用读取其他播放器正在放什么，也才能控制它们。" +
                    "这是 Android 的限制，绕不过去。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            /* 隐私边界写清楚：这条权限在系统里意味着"能读所有通知"，
             * 而实现上只放行音乐播放器的包（见 NowPlayingListenerService.isKnownMediaPackage），
             * 别的通知连正文都不会被打开。用户看到"通知使用权"容易起疑，这里要主动说。 */
            Text(
                "本应用只处理音乐播放器的通知，其他通知不读取。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
                Text("去开启")
            }
        }
    }
}

// ============================ 中继卡 ============================

@Composable
private fun RelayCard(
    running: Boolean,
    connected: Boolean,
    deviceName: String?,
    mediaReady: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val statusText = when {
        running && connected && mediaReady -> "已连接 ${deviceName ?: "设备"}，电脑可以控制这台手机"
        running && connected && !mediaReady -> "设备没有媒体服务（固件需更新）"
        running && !connected -> "中继已开启，正在等设备连接（可先去「蓝牙」页连接）"
        connected -> "设备已连接，中继未开启"
        else -> "未连接设备"
    }
    val statusColor = when {
        running && connected && mediaReady -> MaterialTheme.colorScheme.primary
        running -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    TonalCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "媒体中继",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                statusText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (running && connected && !mediaReady) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "电量功能不受影响；刷入带 FFF0 媒体服务的新固件后这里会自动可用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
            if (running) {
                FilledTonalButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                    Text("停止中继")
                }
            } else {
                Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) {
                    Text("开启中继")
                }
            }
        }
    }
}

// ============================ 当前播放 ============================

/**
 * 播放卡自己订阅状态。
 *
 * 不让 MediaScreen 顶层收：播放中这张卡每 500ms 要刷新一次进度，
 * 若状态在顶层 collect，下面三个下拉项、中继卡会跟着一起重组。
 */
@Composable
private fun NowPlayingCard() {
    val np by NowPlayingBridge.state.collectAsState()
    val granted by NowPlayingBridge.accessGranted.collectAsState()

    // 只在播放中推进进度条；暂停时不空转（也避免 500ms 一次的无效重组）
    LaunchedEffect(np.playing, np.hasSession) {
        if (!np.playing) return@LaunchedEffect
        while (true) {
            NowPlayingBridge.publish()
            delay(500L)
        }
    }

    TonalCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(20.dp)) {
            if (!np.hasContent) {
                EmptyNowPlaying(granted = granted)
            } else {
                NowPlayingBody(np)
            }
        }
    }
}

@Composable
private fun EmptyNowPlaying(granted: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "当前没有正在播放的内容",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (granted) "在任意播放器里放一首歌，这里就会出现封面和控制键"
                else "先开启通知使用权，才能读到播放器的状态",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NowPlayingBody(np: NowPlayingState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CoverBox(np)
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                np.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                buildString {
                    if (np.artist.isNotEmpty()) append(np.artist) else append("未知歌手")
                    if (np.appLabel.isNotEmpty()) append(" · ").append(np.appLabel)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    Spacer(Modifier.height(16.dp))
    LinearProgressIndicator(
        progress = { np.progress },
        modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(CircleShape),
    )
    Spacer(Modifier.height(6.dp))
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            formatTime(np.positionMs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        Text(
            if (np.durationMs > 0) formatTime(np.durationMs) else "--:--",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Spacer(Modifier.height(12.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalIconButton(
            onClick = { NowPlayingBridge.previous() },
            enabled = np.canPrev,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一曲")
        }
        Spacer(Modifier.width(20.dp))
        FilledTonalIconButton(
            onClick = { NowPlayingBridge.togglePlayPause() },
            enabled = np.canPlayPause,
            modifier = Modifier.size(64.dp),
        ) {
            Icon(
                if (np.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (np.playing) "暂停" else "播放",
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(Modifier.width(20.dp))
        FilledTonalIconButton(
            onClick = { NowPlayingBridge.next() },
            enabled = np.canNext,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(Icons.Rounded.SkipNext, contentDescription = "下一曲")
        }
    }
}

@Composable
private fun CoverBox(np: NowPlayingState) {
    val art = np.art
    // 只在位图真的换了才重新包一层：asImageBitmap() 每次调用都会新建包装对象，
    // 而这张卡每 500ms 重组一次 —— 不 remember 的话等于每秒白造两个对象 + 一次无效重绘
    val image = remember(art) { art?.asImageBitmap() }
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = "封面",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(88.dp)
                .clip(RoundedCornerShape(16.dp)),
        )
    } else {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(30.dp),
            )
        }
    }
}

// ============================ 音量 ============================

@Composable
private fun RelayFooter() {
    val connection by BleManager.connectionState.collectAsState()
    val device by BleManager.connectedDevice.collectAsState()
    val running by MediaRepository.running.collectAsState()

    /* 这里**故意不显示** lastEvent / lastCommand / 上报帧数。
     *
     * 它们每句歌词都会刷新一次（「歌词已上屏（156×38 / 1001 字节 / 3 片 / 42ms）」），
     * 手机屏幕上一直闪，人的注意力就被拽回手机了 —— 而这块屏的意义是把歌词送到
     * 墙上那块 2.4 寸的屏。2026-11-23 按用户要求整段撤掉，App 只留稳定的链路状态，
     * 让"歌词在变"这件事只发生在固件屏上。
     *
     * 排障要看这些就去 logcat 抓 `mrelay` / `MediaRepository` 标签，数据一个没少。
     */
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            "链路",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
        Text(
            when {
                !running -> "中继未运行"
                connection == BleConnectionState.CONNECTED -> "已连接 ${device?.name ?: "设备"}"
                connection == BleConnectionState.CONNECTING -> "正在连接设备…"
                connection == BleConnectionState.SCANNING -> "正在扫描…"
                else -> "中继已开启，等待设备连接"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "中继只在你点「开启中继」后运行；从最近任务里划掉本应用即停止。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ============================ 工具 ============================

/** 毫秒 → m:ss（超过一小时 → h:mm:ss） */
private fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
