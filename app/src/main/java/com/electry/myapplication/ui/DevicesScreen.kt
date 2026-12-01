package com.electry.myapplication.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.electry.myapplication.DeviceConnectionStore
import com.electry.myapplication.DeviceScanStore
import com.electry.myapplication.Esp32SettingsStore
import com.electry.myapplication.ble.BleConnectionState
import com.electry.myapplication.ble.BleManager
import com.electry.myapplication.ble.BleProtocol
import com.electry.myapplication.ble.BleScanDevice
import com.electry.myapplication.ui.component.LocalBottomBarInset
import com.sukisu.ultra.ui.component.material.TonalCard
import kotlinx.coroutines.delay

// 蓝牙设备连接流程的状态机
private sealed class DeviceUiState {
    object Idle : DeviceUiState()
    object Scanning : DeviceUiState()
    data class Found(val devices: List<BleScanDevice>) : DeviceUiState()
    data class Connecting(val device: BleScanDevice?) : DeviceUiState()
    data class Connected(val device: BleScanDevice?) : DeviceUiState()
}

// 需要的运行时权限（Android 12+ 用 BLUETOOTH_SCAN/CONNECT；Android 11 及以下用位置）
private val requiredPermissions: Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

@Composable
fun DevicesScreen(isActive: Boolean = true) {
    val context = LocalContext.current

    // 真实 BLE 状态
    val bleState by BleManager.connectionState.collectAsState()
    val scanResults by BleManager.scanResults.collectAsState()
    // 注：这里刻意**不订阅** batteryData / DeviceConnectionStore.state。
    // 电量与连接状态只有「已连接」那张卡片在用，而它在 ConnectedView 内部自己订阅；
    // 在页面顶层再收一份会带来两个副作用：① 每次电量帧到达都让整页（含设备列表）重组一次；
    // ② 多一条永远不会被读的 StateFlow 收集协程。这两行原本就没人用，直接删掉。
    // 演示模式：不连设备、也不该要求蓝牙权限/开关，直接展示"已连接"的样子
    val demoMode by BleManager.demoMode.collectAsState()

    // 「扫过一轮」：区分"从没点过扫描"和"扫了但没找到"（两者的界面完全不同）
    val scanCompleted by BleManager.scanCompleted.collectAsState()

    /**
     * 点了「开始扫描」但发现缺权限 → 切到授权引导页。
     *
     * 注意这里刻意**不在首帧查权限**：`checkSelfPermission` 是跨进程调用，
     * 而授权引导要用的 `rememberLauncherForActivityResult` 还要向
     * ActivityResultRegistry 注册、并挂一个 lifecycle 观察者 —— 这两笔开销
     * 不该在"进页面看一眼"时付。现在权限检查和 launcher 都推迟到用户
     * 真的点了扫描才发生（见 [requestScan] 与 PermissionPrompt 内部）。
     */
    var askPermission by remember { mutableStateOf(false) }

    /**
     * 「这一轮扫描不要自动连接」。
     *
     * 只有用户主动点了「断开并重新扫描」才置位。那一轮的意图是"我要换一台"，
     * 如果这时候附近恰好只有原来那台，自动连接会立刻把它连回来 —— 按钮点了
     * 跟没点一样，看起来像卡死。手动点「开始扫描 / 重新扫描」会清掉它，
     * 所以想恢复自动连接，再点一次扫描就行。
     */
    var suppressAutoConnect by remember { mutableStateOf(false) }

    /**
     * 扫描入口：由用户点击触发（IdleView 的「开始扫描」/ 结果页的「重新扫描」）。
     *
     * 改成手动之后，进页面不再有任何 BLE 动作：不查权限、不注册 launcher、
     * 不调 `scanner.startScan()`（那是跨进程调用，冷启动首次还要唤醒蓝牙栈），
     * 也不会因为进入 SCANNING 而拉起雷达无限动画。
     */
    val requestScan: () -> Unit = {
        if (demoMode) {
            // 演示模式内部会直接返回，不必查权限
            BleManager.startScan()
        } else {
            val granted = requiredPermissions.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
            if (granted) {
                askPermission = false
                BleManager.startScan()
            } else {
                askPermission = true
            }
        }
    }

    // 一旦真实 BLE 连接成功，同步到 DeviceConnectionStore
    // （演示模式的设备身份由 BleManager 自己写，这里不能覆盖成 "ESP32"）
    LaunchedEffect(bleState, demoMode) {
        if (bleState == BleConnectionState.CONNECTED && !demoMode) {
            val dev = BleManager.connectedDevice.value
            DeviceConnectionStore.connect(dev?.name ?: "ESP32", dev?.address ?: "")
        }
    }

    // 电量写入已挪到 BleManager（收到帧就落地），不依赖这个页面是否被组合

    // 缺权限：只有"点了扫描却没授权"才会走到这里（首帧不会）
    if (askPermission) {
        // 观察者只在引导页存在时挂：用户去系统设置里手动开了权限再回来，
        // 要能自动接上扫描，否则会一直停在这一页。
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    val granted = requiredPermissions.all {
                        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
                    }
                    if (granted) {
                        askPermission = false
                        BleManager.startScan()
                    }
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        PermissionPrompt(
            onGranted = {
                askPermission = false
                BleManager.startScan()
            }
        )
        return
    }

    // 蓝牙未开启时显示提示（这是“一直搜索却扫不到”最常见的原因之一）。
    // isEnabled 是本地属性读取，几乎零成本，所以首帧保留这个前置判断。
    if (!demoMode && !BleManager.isBluetoothEnabled()) {
        BluetoothOffPrompt(onEnable = {
            // 尝试拉起系统蓝牙开关（部分机型/系统支持）
            BleManager.enableBluetooth()
        })
        return
    }

    // 根据真实 BLE 状态 + 扫描结果推导 UI 状态
    // 「只看 ESP32」在展示层再过一遍：开关切换后无需重扫就能立刻只显示目标设备
    val visibleDevices = remember(scanResults, DeviceScanStore.onlyEsp32) {
        if (DeviceScanStore.onlyEsp32) {
            scanResults.filter { it.name.startsWith(BleProtocol.DEVICE_NAME_PREFIX) }
        } else {
            scanResults
        }
    }
    // 唯一可以被自动连接的对象：恰好一台，**而且真的是目标设备**。
    // 没扫到板子时走的是 8 秒完整列表，可能只有一个蓝牙耳机 —— 那种情况绝不能
    // 替用户连上去。名字前缀由固件广播决定，和手动点列表用的是同一个判据。
    val autoConnectCandidate = visibleDevices.singleOrNull()
        ?.takeIf { it.name.startsWith(BleProtocol.DEVICE_NAME_PREFIX) }

    // ── 只发现一台就自动连接 ────────────────────────────────────────────
    // 绝大多数人身边只有一块板子，扫到了还要再点一次纯属多余。两台以上必须留给
    // 用户选：型号名一模一样，替用户挑一台等于赌，点错了还得断开重来。
    //
    // autoTried 记的是"这一轮已经替你试过的地址"，用来掐掉死循环：
    // 连不上 → 状态回 DISCONNECTED → 条件再次满足 → 又连 → 又失败……
    // 每次开始新一轮扫描（SCANNING）就清空，所以用户手动重扫还能再自动试一次。
    // 用 StateFlow 之外的普通 state 即可：它只影响本页，且要在 state 推导里被读到
    // （所以必须可观察，否则"自动连接中"那个分支不会及时刷新）。
    val autoTried = remember { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(bleState) {
        if (bleState == BleConnectionState.SCANNING) autoTried.clear()
        // 连上之后清掉抑制标记：下一次断开是新的意图，不该沿用上一轮的态度
        if (bleState == BleConnectionState.CONNECTED) suppressAutoConnect = false
    }
    LaunchedEffect(scanCompleted, autoConnectCandidate, bleState) {
        if (suppressAutoConnect) return@LaunchedEffect
        if (!scanCompleted) return@LaunchedEffect
        if (bleState != BleConnectionState.DISCONNECTED) return@LaunchedEffect
        val only = autoConnectCandidate ?: return@LaunchedEffect
        if (autoTried.containsKey(only.address)) return@LaunchedEffect
        autoTried[only.address] = true
        BleManager.connect(only.device)
    }

    val state: DeviceUiState = when {
        bleState == BleConnectionState.CONNECTED -> {
            DeviceUiState.Connected(BleManager.connectedDevice.value)
        }
        bleState == BleConnectionState.CONNECTING ->
            DeviceUiState.Connecting(BleManager.connectedDevice.value)
        bleState == BleConnectionState.SCANNING -> DeviceUiState.Scanning
        // 只有一台、这一轮还没替用户连过 → 正在自动连接。
        // 不落到 Found 是为了别先闪一下"只有一行的列表"再切到"连接中"，
        // 那一帧看起来很卡。连接失败后 autoTried 已有记录，自然落回列表让用户点。
        // suppressAutoConnect 时不走这条：那是"刚断开、想换一台"的场景，
        // 必须让用户看见设备列表。
        scanCompleted && !suppressAutoConnect && autoConnectCandidate != null &&
            !autoTried.containsKey(autoConnectCandidate.address) -> DeviceUiState.Scanning
        visibleDevices.isNotEmpty() -> DeviceUiState.Found(visibleDevices)
        else -> DeviceUiState.Idle
    }

    // 扫描完全由用户点击触发（requestScan），进页面不做任何 BLE 动作。
    // 这里只保留"离开这一页就停扫"：扫描窗开着的时候用户切走，没必要继续占
    // 蓝牙扫描回调，回来再点一次即可。
    LaunchedEffect(isActive) {
        if (!isActive) BleManager.stopScan()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                "设备",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }

        when (val s = state) {
            is DeviceUiState.Scanning -> ScanningView()
            is DeviceUiState.Found -> DeviceListView(
                devices = s.devices,
                onConnect = { BleManager.connect(it.device) },
                onRescan = {
                    // 用户主动重扫 = 想自动连接的意愿还在（比如刚才那次连失败了）
                    suppressAutoConnect = false
                    requestScan()
                },
            )
            is DeviceUiState.Connecting -> ConnectingView(device = s.device)
            is DeviceUiState.Connected -> ConnectedView(
                device = s.device,
                demoMode = demoMode,
                onDisconnect = {
                    BleManager.disconnect()
                    DeviceConnectionStore.disconnect()
                    // 按的是「断开并重新扫描」，意图是换一台 —— 这一轮不能自动连回去，
                    // 否则附近只有原来那台时会立刻重连，按钮看起来像没反应。
                    suppressAutoConnect = true
                    // 走 requestScan 而不是 startScan，是为了顺手把权限也过一遍
                    requestScan()
                },
            )
            is DeviceUiState.Idle -> IdleView(
                scanned = scanCompleted,
                onScan = {
                    suppressAutoConnect = false
                    requestScan()
                },
            )
        }
    }
}

/**
 * 未授权提示。
 *
 * `rememberLauncherForActivityResult` 放在这里（而不是 DevicesScreen 顶层）是刻意的：
 * 它要向 ActivityResultRegistry 注册、并挂一个 lifecycle 观察者，属于"进页面就付"
 * 的开销。而绝大多数用户的权限早就授予过，根本用不到它 —— 所以只在用户点了
 * 「开始扫描」又确实缺权限、这个引导页被组合出来时才创建。
 */
@Composable
private fun PermissionPrompt(onGranted: () -> Unit) {
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) onGranted()
    }
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Rounded.Bluetooth,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "需要蓝牙权限",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "用于搜索并连接宿舍电量采集设备（ESP32）。扫描只在点击时进行，不会在后台跑。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        FilledTonalButton(onClick = { launcher.launch(requiredPermissions) }) {
            Text("授权")
        }
        // 被拒绝过一次之后系统不会再弹框，此时只能去应用设置里手动开
        Spacer(Modifier.height(4.dp))
        TextButton(
            onClick = {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        )
                    )
                }
            }
        ) {
            Text("已拒绝？去系统设置开启")
        }
    }
}

// 蓝牙未开启提示
@Composable
private fun BluetoothOffPrompt(onEnable: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Rounded.Bluetooth,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "蓝牙未开启",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "请先打开手机蓝牙，再搜索附近的 ESP32 设备",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        FilledTonalButton(onClick = onEnable) {
            Text("开启蓝牙")
        }
    }
}

// 空闲态：扫不到设备时直接把诊断信息摆出来
// 「扫描回调次数」是最关键的一条：0 次 = 系统根本没回广播（权限/定位/蓝牙状态问题），
// >0 次但仍无设备 = 蓝牙硬件正常，只是目标没在广播或名字被过滤。
/** 从没点过扫描时的空态：只留一个入口，不做任何后台动作。 */
@Composable
private fun NeverScannedView(onScan: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Rounded.BluetoothSearching,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "还没搜索过设备",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "点击下方按钮搜索附近的 ESP32 电量采集设备。搜索只在点击时进行，不在后台常驻。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        FilledTonalButton(onClick = onScan) {
            Icon(
                Icons.Rounded.BluetoothSearching,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text("开始扫描")
        }
    }
}

/**
 * 设备页空态。
 *
 * [scanned] = false 时是"从没点过扫描"，只给一句说明和一个按钮 —— 此时不订阅
 * 扫描诊断用的三个 StateFlow、也不组合四行诊断，什么都不用显示。
 * 扫过一轮仍没找到，才需要那套诊断信息去排查（蓝牙/位置/广播名）。
 */
@Composable
private fun IdleView(scanned: Boolean, onScan: () -> Unit) {
    if (!scanned) {
        NeverScannedView(onScan = onScan)
        return
    }

    val context = LocalContext.current
    val hits by BleManager.scanCallbackCount.collectAsState()
    val error by BleManager.scanError.collectAsState()
    val locationOn by BleManager.scanLocationOn.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            // 浮岛底栏盖在内容上，滚动内容底部要让出它的高度
            .padding(bottom = LocalBottomBarInset.current + 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(24.dp))
        Icon(
            Icons.Rounded.Bluetooth,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "未发现设备",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(16.dp))
        TonalCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            ) {
                Text(
                    "扫描诊断",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(8.dp))
                DiagRow("蓝牙扫描回调", "$hits 次")
                DiagRow("系统扫描错误", error.ifEmpty { "无" })
                DiagRow("位置信息开关", if (locationOn) "已开启" else "已关闭")
                DiagRow("目标广播名", "${BleProtocol.DEVICE_NAME_PREFIX}-ESP32")

                Spacer(Modifier.height(10.dp))
                Text(
                    when {
                        error.isNotEmpty() -> "系统上报扫描失败：$error。可尝试关闭再打开蓝牙后重新扫描。"
                        !locationOn -> "部分机型（华为/荣耀等）在关闭「位置信息」时会直接过滤蓝牙扫描结果，" +
                            "即使应用已声明不需要定位。请打开位置信息后重新扫描。"
                        hits == 0 -> "系统一次广播都没有回传。请依次确认：手机蓝牙已开启、" +
                            "ESP32 已上电（上电后约 3~5 秒才开始广播）、系统设置里本应用的「附近的设备」权限未被限制。"
                        else -> "已收到附近设备的近 $hits 次广播，未查找到目标设备广播。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        FilledTonalButton(onClick = onScan) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("重新扫描")
        }
        if (!locationOn) {
            Spacer(Modifier.height(8.dp))
            FilledTonalButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("打开位置信息设置")
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun DiagRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
        )
    }
}

// 搜索中：雷达波纹扩散动画
@Composable
private fun ScanningView() {
    val transition = rememberInfiniteTransition(label = "scan")
    val waveProgress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
        label = "wave",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier.size(200.dp),
            contentAlignment = Alignment.Center,
        ) {
            val primary = MaterialTheme.colorScheme.primary
            repeat(3) { i ->
                val p = (waveProgress + i / 3f) % 1f
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val radius = 40.dp.toPx() + p * 60.dp.toPx()
                    drawCircle(
                        color = primary.copy(alpha = (1f - p) * 0.35f),
                        radius = radius,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.BluetoothSearching,
                    contentDescription = "搜索中",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(40.dp),
                )
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(
            "正在搜索附近设备…",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

// 设备列表：卡片从左侧依次错峰滑入
@Composable
private fun DeviceListView(
    devices: List<BleScanDevice>,
    onConnect: (BleScanDevice) -> Unit,
    onRescan: () -> Unit,
) {
    // 结果在扫描结束时一次性呈现，之后不再变动，所以这里不需要任何滚动/刷新联动
    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                // 浮岛底栏盖在内容上，列表底部要让出它的高度
                bottom = 8.dp + LocalBottomBarInset.current,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // key = address：以 MAC 作为稳定身份。这样 RSSI 每次刷新只是原地更新该行的文本，
            // 不会触发整个 LazyColumn 的增删/重排，也不会让已滑入的卡片重播入场动画。
            itemsIndexed(devices, key = { _, device -> device.address }) { index, device ->
                var visible by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay(index * 120L)
                    visible = true
                }
                AnimatedVisibility(
                    visible = visible,
                    enter = slideInHorizontally(
                        initialOffsetX = { -it },
                        animationSpec = tween(450, easing = FastOutSlowInEasing),
                    ) + fadeIn(tween(450)),
                ) {
                    DeviceCard(device = device, onClick = { onConnect(device) })
                }
            }
        }
        // 底部重新扫描
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            FilledTonalButton(onClick = onRescan) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("重新扫描")
            }
        }
    }
}

@Composable
private fun DeviceCard(
    device: BleScanDevice,
    onClick: () -> Unit,
) {
    val signalColor = when {
        device.rssi > -50 -> Color(0xFF4CAF50)
        device.rssi > -70 -> Color(0xFFFF9800)
        else -> MaterialTheme.colorScheme.error
    }

    TonalCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Bluetooth,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    device.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    device.address,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.SignalCellularAlt,
                        contentDescription = null,
                        tint = signalColor,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "${device.rssi} dBm",
                        style = MaterialTheme.typography.labelMedium,
                        color = signalColor,
                    )
                }
            }
        }
    }
}

// 连接中：旋转圆弧 + 进度（真实连接由 BleManager 驱动，这里只展示动画）
@Composable
private fun ConnectingView(device: BleScanDevice?) {
    val transition = rememberInfiniteTransition(label = "spin")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "rot",
    )
    val primary = MaterialTheme.colorScheme.primary

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier.size(120.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 6.dp.toPx()
                val inset = stroke / 2
                val size = this.size.minDimension - stroke
                drawArc(
                    color = primary.copy(alpha = 0.2f),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = androidx.compose.ui.geometry.Size(size, size),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
                drawArc(
                    color = primary,
                    startAngle = rotation,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = androidx.compose.ui.geometry.Size(size, size),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            Icon(
                Icons.Rounded.Bluetooth,
                contentDescription = "连接中",
                tint = primary,
                modifier = Modifier.size(36.dp),
            )
        }

        Spacer(Modifier.height(24.dp))
        Text(
            "正在连接 ${device?.name ?: "设备"}…",
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
    }
}

// 已连接：成功对勾 + 实时电量
@Composable
private fun ConnectedView(
    device: BleScanDevice?,
    demoMode: Boolean = false,
    onDisconnect: () -> Unit,
) {
    val battery by BleManager.batteryData.collectAsState()

    var visible by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(700, easing = FastOutSlowInEasing),
        label = "scale",
    )
    LaunchedEffect(Unit) { visible = true }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            // 浮岛底栏盖在内容上，滚动内容底部要让出它的高度
            .padding(bottom = LocalBottomBarInset.current + 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(24.dp))
        Box(
            modifier = Modifier.size(160.dp),
            contentAlignment = Alignment.Center,
        ) {
            val rippleTransition = rememberInfiniteTransition(label = "ripple")
            val rippleProgress by rippleTransition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1800, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "rippleProgress",
            )
            val rippleColor = Color(0xFF4CAF50)
            repeat(3) { i ->
                val p = (rippleProgress + i / 3f) % 1f
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val radius = 32.dp.toPx() + p * 48.dp.toPx()
                    drawCircle(
                        color = rippleColor.copy(alpha = (1f - p) * 0.35f),
                        radius = radius,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
            val pulseTransition = rememberInfiniteTransition(label = "pulse")
            val pulse by pulseTransition.animateFloat(
                initialValue = 1f,
                targetValue = 1.08f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1200, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "pulse",
            )
            Icon(
                Icons.Rounded.CheckCircle,
                contentDescription = "已连接",
                tint = Color(0xFF4CAF50),
                modifier = Modifier
                    .size(64.dp)
                    .alpha(scale)
                    .graphicsLayer {
                        scaleX = scale * pulse
                        scaleY = scale * pulse
                    },
            )
        }

        Spacer(Modifier.height(16.dp))
        Text(
            if (demoMode) "演示模式" else "连接成功",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(16.dp))

        // 设备信息 + 实时电量
        TonalCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            ) {
                InfoRow("设备名称", if (demoMode) "示例数据（未连接设备）" else (device?.name ?: "ESP32"))
                Spacer(Modifier.height(12.dp))
                InfoRow("MAC 地址", if (demoMode) "—" else (device?.address ?: "—"))
                Spacer(Modifier.height(12.dp))
                // ESP32 自己那颗电池（分压 + ADC），和下面宿舍剩余电量是两回事
                InfoRow("设备电池", deviceBatteryLabel(battery))
                Spacer(Modifier.height(12.dp))
                InfoRow("剩余电量", battery?.let { "%.1f 度".format(it.kwh) } ?: "等待数据…")
                Spacer(Modifier.height(12.dp))
                InfoRow("宿舍容量", "${Esp32SettingsStore.dormCapacityKwh.toInt()} 度")
                Spacer(Modifier.height(12.dp))
                InfoRow("剩余百分比", battery?.let { "${it.percent.toInt()}%" } ?: "—")
                Spacer(Modifier.height(12.dp))
                InfoRow("预计可用", battery?.let { "${it.days} 天" } ?: "—")
            }
        }

        Spacer(Modifier.height(24.dp))
        FilledTonalButton(onClick = onDisconnect) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (demoMode) "退出演示模式" else "断开并重新扫描")
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
        )
    }
}
