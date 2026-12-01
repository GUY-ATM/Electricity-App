package com.electry.myapplication.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.util.Log
import com.electry.myapplication.DemoModeStore
import com.electry.myapplication.DemoUsage
import com.electry.myapplication.DeviceConnectionState
import com.electry.myapplication.DeviceConnectionStore
import com.electry.myapplication.DeviceScanStore
import com.electry.myapplication.Esp32SettingsStore
import com.electry.myapplication.UsageStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.UUID

/**
 * 扫描到的 BLE 设备。
 */
data class BleScanDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val device: BluetoothDevice,
)

/**
 * 设备连接状态（与 DeviceConnectionStore 的语义对齐，但这里表达 BLE 层真实状态）。
 */
enum class BleConnectionState {
    DISCONNECTED,
    SCANNING,
    CONNECTING,
    CONNECTED,
}

/**
 * 一次电量数据快照（来自 ESP32 notify 的 "data" 帧）。
 *
 * bright 是固件当前背光亮度（0~100），-1 表示该帧没带（旧固件）。
 * 亮度以硬件为准：App 只读它同步滑块，写操作走 brightness 指令。
 *
 * color 是固件当前生效的电池配色，null 表示旧固件没带该字段。
 * 颜色由 App 主页液面决定、连接时下发，这里回读只用于确认同步是否生效。
 *
 * poll 是固件当前的电量拉取间隔（毫秒），null 表示旧固件没带该字段。
 * 频率选择器用它显示选中档位，所以同样以硬件为准。
 *
 * asleep 是固件的休眠标志（2026-11-06 起：App 连续 2 分钟没有下发数据就关 WiFi 休眠；
 * 之前是"开机取到一次电量就睡"）。true 时屏幕仍然亮着、还显示最后一次电量，
 * 但**所有改动都只能暂存**，重新上电才生效 —— 界面据此显示"设备已休眠"提示。
 */
data class BatteryData(
    val kwh: Float = 0f,
    val percent: Float = 0f,
    val days: Int = 0,
    val bright: Int = -1,
    val color: Int? = null,
    val poll: Long? = null,
    val cal: ScreenCal? = null,
    /**
     * 设备自身电池电压（毫伏，分压 R3/R8 后 ADC 采样再 ×2）。
     * null = 旧固件没有该字段，或固件判定采样无效（没接电池 / 分压没焊 / 引脚选错）。
     * 注意与 [percent] 区分：[percent] 是宿舍剩余电量，这个是 ESP32 自己那颗电池。
     */
    val vbatMv: Int? = null,
    /** 设备自身电池百分比 0~100，null 同 [vbatMv] */
    val vbatPercent: Int? = null,
    /** 固件是否已休眠（WiFi 已关，重新上电才能再取数/应用设置） */
    val asleep: Boolean = false,
    val timestamp: Long = 0L,
)

/**
 * 指令执行回执（来自 ESP32 notify 的 "ack" 帧）。
 *
 * [pending] = 设备已休眠，指令只写进了固件 NVS，当前显示/背光没变，重新上电才生效。
 * 此时 [msg] 里是"暂存值"而不是"硬件当前值"——绝不能拿它去更新 hardware* 状态，
 * 否则界面会以为设置已经生效。
 */
data class CommandAck(
    val action: String,
    val ok: Boolean,
    val msg: String = "",
    val pending: Boolean = false,
)

/**
 * 壁纸上传进度（来自固件 b475 通知，2026-11-10 新增）。
 *
 * [received] 是固件**已连续收到**的字节数，不是"发出去了多少"。两者之差就是
 * 还在空中的量：上传循环用它做窗口流控，慢下来等固件消化。
 *
 * [state] 取值与固件 media_store 的事件一致：
 *   begin 会话开始 / rx 接收中 / ok 全部收完且 CRC 校验通过 / err 失败。
 * err 时 [message] 带原因（"crc/format"、"erase failed"、"timeout"、"disconnected"…）。
 */
data class WpProgress(
    val state: String,
    val received: Int,
    val total: Int,
    val message: String = "",
) {
    val done: Boolean get() = state == "ok"
    val failed: Boolean get() = state == "err"
    val fraction: Float
        get() = if (total <= 0) 0f else (received.toFloat() / total).coerceIn(0f, 1f)
}

/**
 * BLE 中心端管理器单例：负责扫描 / 连接 / GATT 读写 / 订阅通知。
 *
 * 设计原则：
 * - 通过 StateFlow 对外暴露状态，Compose 用 collectAsState 订阅。
 * - 单例持有 Context 需用 applicationContext，避免泄漏。
 * - 所有 GATT 操作在回调线程串行化，写操作用队列避免并发冲突（简化起见用 synchronized 串行）。
 */
object BleManager {
    private const val TAG = "BleManager"

    private lateinit var appContext: Context
    private var initialized = false

    private val bluetoothAdapter: BluetoothAdapter?
        get() = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    // ---- 对外状态 ----
    private val _connectionState = MutableStateFlow(BleConnectionState.DISCONNECTED)
    val connectionState: StateFlow<BleConnectionState> = _connectionState.asStateFlow()

    private val _scanResults = MutableStateFlow<List<BleScanDevice>>(emptyList())
    val scanResults: StateFlow<List<BleScanDevice>> = _scanResults.asStateFlow()

    private val _connectedDevice = MutableStateFlow<BleScanDevice?>(null)
    val connectedDevice: StateFlow<BleScanDevice?> = _connectedDevice.asStateFlow()

    private val _batteryData = MutableStateFlow<BatteryData?>(null)
    val batteryData: StateFlow<BatteryData?> = _batteryData.asStateFlow()

    private val _commandAck = MutableStateFlow<CommandAck?>(null)
    val commandAck: StateFlow<CommandAck?> = _commandAck.asStateFlow()

    /**
     * 固件实际背光亮度（0~100），null 表示尚未从硬件拿到。
     * 来源两处：data 帧的 bright 字段、brightness 指令 ack.msg 回传的生效值。
     */
    private val _hardwareBrightness = MutableStateFlow<Int?>(null)
    val hardwareBrightness: StateFlow<Int?> = _hardwareBrightness.asStateFlow()

    /**
     * 固件实际电池配色（0xRRGGBB），null 表示尚未从硬件拿到 / 旧固件不支持。
     * 来源两处：data 帧的 color 字段、color 指令 ack.msg 回传的生效值。
     * 只用于确认"App 主页液面的颜色已经落到屏幕上"，不作为选色来源。
     */
    private val _hardwareColor = MutableStateFlow<Int?>(null)
    val hardwareColor: StateFlow<Int?> = _hardwareColor.asStateFlow()

    /**
     * 固件当前的电量拉取间隔（毫秒），null 表示尚未拿到 / 旧固件不支持。
     * 来源：data 帧的 poll 字段、poll_interval 指令 ack 回传的生效值。
     * 频率选择器据此高亮档位——固件默认 1 小时（档位第一项），首次连接就会选中。
     */
    private val _hardwarePollInterval = MutableStateFlow<Long?>(null)
    val hardwarePollInterval: StateFlow<Long?> = _hardwarePollInterval.asStateFlow()

    /**
     * 固件当前的屏幕颜色校准参数，null 表示尚未拿到 / 旧固件不支持。
     * 来源：data 帧的 cal 字段、cal 指令 ack 回传的生效值（固件会钳制越界值）。
     * 校准面板的滑块以它为准——同亮度/档位的思路，硬件是唯一权威。
     */
    private val _hardwareCal = MutableStateFlow<ScreenCal?>(null)
    val hardwareCal: StateFlow<ScreenCal?> = _hardwareCal.asStateFlow()

    /**
     * 固件当前查询的房间（楼栋/楼层/房间号），null 表示尚未拿到 / 旧固件不支持。
     * 来源：data 帧的 bld/flr/room 字段、room 指令 ack 回传的生效值。
     * 注意 [RoomConfig.building] 是原始楼栋号；映射后的提交值只用 [RoomConfig.roomverify] 打日志。
     */
    private val _hardwareRoom = MutableStateFlow<RoomConfig?>(null)
    val hardwareRoom: StateFlow<RoomConfig?> = _hardwareRoom.asStateFlow()

    /**
     * 演示模式：true 时完全不碰蓝牙栈，用 [pushDemoFrame] 每 5 秒伪造一帧数据，
     * 并把连接状态直接摆成 CONNECTED，让界面各处照常渲染"已连接 + 有数据"的样子。
     */
    private val _demoMode = MutableStateFlow(false)
    val demoMode: StateFlow<Boolean> = _demoMode.asStateFlow()

    /** 同步读法，给不依赖 Compose 的守卫（扫描/连接/下发指令）用 */
    private val isDemo: Boolean get() = _demoMode.value

    /**
     * 设备当前显示的是什么：b 电池界面 / s 静态壁纸 / a 动态壁纸。
     * 来源是 data 帧的 disp 字段。null = 旧固件不带该字段。
     *
     * 这个值可能被设备本地的 GPIO1 按键改掉，所以不能当作"App 设置的回显"，
     * 只能当作"设备现在实际在显示什么"。
     */
    private val _deviceDisplay = MutableStateFlow<String?>(null)
    val deviceDisplay: StateFlow<String?> = _deviceDisplay.asStateFlow()

    /** 壁纸上传进度（b475）。null = 还没开始过 / 旧固件没有这条通道 */
    private val _wpProgress = MutableStateFlow<WpProgress?>(null)
    val wpProgress: StateFlow<WpProgress?> = _wpProgress.asStateFlow()

    private val _log = MutableStateFlow<String>("")
    val log: StateFlow<String> = _log.asStateFlow()

    private var gatt: BluetoothGatt? = null
    private var dataChar: BluetoothGattCharacteristic? = null
    private var cmdChar: BluetoothGattCharacteristic? = null
    private var ackChar: BluetoothGattCharacteristic? = null
    /* 壁纸通道（2026-11-10）。旧固件没有这两个特征，所以它们**不是必需项**：
     * 缺失时只是不能上传壁纸，其它功能照常。 */
    private var wpChar: BluetoothGattCharacteristic? = null
    private var wpStatChar: BluetoothGattCharacteristic? = null

    /* ===================== 心跳 / App 前台状态（2026-11-06） =====================
     * 固件改成「App 连续 SLEEP_IDLE_MS 没有下发数据才休眠」，所以 App 必须
     * 在用户还看着界面时定期发一条 ping，否则设备会在正常使用中途睡过去，
     * 之后所有改动都变成 pending(要重新上电) —— 那才是最难排查的"点了没反应"。
     *
     * 只在前台发：退到后台/关掉 App 就停，设备 2 分钟后自己省电。
     * 这两个字段只在主线程（gattHandler 就是 mainLooper）读写，不需要额外同步。 */
    @Volatile
    private var appForeground = false

    /** 正在跑的心跳任务；null = 没在跑 */
    private var heartbeatTask: Runnable? = null

    /** 是否正在扫（跨线程读：scanCallback 在 binder 线程回调） */
    @Volatile
    private var scanning = false
    private var scanHits = 0

    /** 已投递过"命中目标、准备收工"，避免一批重复广播各 post 一次 */
    @Volatile
    private var targetHit = false
    private var scanStartedMs = 0L

    /** 本次扫描收到的回调次数（含重复广播）。用于诊断"扫不到"卡在哪一层：0 次 = 系统没回数据 */
    private val _scanCallbackCount = MutableStateFlow(0)
    val scanCallbackCount: StateFlow<Int> = _scanCallbackCount.asStateFlow()

    /** 最近一次扫描失败原因，空串表示无错误 */
    private val _scanError = MutableStateFlow("")
    val scanError: StateFlow<String> = _scanError.asStateFlow()

    /** 扫描时系统「位置信息」开关状态（部分厂商 ROM 关闭它会导致扫不到任何设备） */
    private val _scanLocationOn = MutableStateFlow(true)
    val scanLocationOn: StateFlow<Boolean> = _scanLocationOn.asStateFlow()

    /** 是否已经完整跑完过一次扫描：用来决定重进页面时要不要自动开扫 */
    private val _scanCompleted = MutableStateFlow(false)
    val scanCompleted: StateFlow<Boolean> = _scanCompleted.asStateFlow()

    private val scanHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val scanWindowRunnable = Runnable { finishScan() }

    /**
     * 命中目标后的"确认期"：再等这么久才结束扫描。
     *
     * 原来是一命中就立刻收工。只有当附近**一定只有一块板子**时才没问题 ——
     * 一旦有两块同时上电，第一块的广播就把窗口关了，第二块根本没机会报到，
     * 界面上永远只列出一台。而 DevicesScreen 现在会在"只有一台"时自动连接，
     * 两者叠加的结果就是"必连先广播的那台，用户无法选择"，这比多点一次更糟。
     *
     * 1.5 秒足够覆盖一次 BLE 广播周期（板子用 30~100ms 广告间隔，正常机型
     * 几百毫秒内就能收到第二块），又不至于让"只有一块"的用户干等。
     */
    private val TARGET_SETTLE_MS = 1_500L
    private val targetSettleRunnable = Runnable { finishScanOnTarget() }

    /** GATT 侧延时任务（CCCD 订阅重试） */
    private val gattHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * 待写入的 CCCD 队列。Android 的 GATT 是单操作通道，
     * 写 descriptor 必须等上一个 onDescriptorWrite 回调回来才能发下一个。
     */
    private val pendingCccd = ArrayDeque<BluetoothGattDescriptor>()

    /**
     * 单次扫描窗口：跑满这一段时间后一次性出结果。
     *
     * 这是**上限**，不是固定时长：一旦扫到目标设备（[BleProtocol.DEVICE_NAME_TARGET]）
     * 就进入确认期，[TARGET_SETTLE_MS] 之后再收工，通常 1.5~2 秒出结果。
     * 留 8 秒是为了"目标不在附近"时还能把周围其它 BLE 设备列出来（目标刚上电时
     * WiFi + LVGL 初始化要 3~5 秒，8 秒足够覆盖一次完整广播周期）。
     */
    private val SCAN_WINDOW_MS = 8_000L
    /** 呈现上限：非目标设备只保留信号最强的 7 个 */
    private val SCAN_RESULT_LIMIT = 7

    /**
     * 扫描窗口内的结果缓冲：只攒不刷，窗口结束时统一排序后一次性呈现。
     *
     * 必须线程安全：写入在 `scanCallback` 的 binder 线程，读取/清空在主线程
     * （[finishScan] / [finishScanOnTarget]）。命中目标提前收工之后，
     * 主线程清缓冲的时刻正好是广播最密集的时候，普通 HashMap 会撞上
     * 并发 put —— 表现为丢结果或偶发 ConcurrentModificationException。
     */
    private val pendingResults =
        java.util.concurrent.ConcurrentHashMap<String, BleScanDevice>()
    private val loggedAddresses = HashSet<String>()

    fun init(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        initialized = true
    }

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    /**
     * 系统「位置信息」开关是否打开。
     * Android 12+ 声明了 neverForLocation 时协议上不依赖它，但部分厂商 ROM（尤其华为/荣耀）
     * 在位置服务关闭时会直接过滤掉 BLE 扫描结果 —— 表现为"开启扫描但一个设备都收不到"。
     * 这里只用于在界面上给出明确提示，不作为硬性前置条件。
     */
    fun isLocationServiceEnabled(): Boolean =
        try {
            (appContext.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager)
                ?.isLocationEnabled == true
        } catch (_: Exception) {
            false
        }

    /** 尝试拉起系统蓝牙开关（需要 BLUETOOTH_CONNECT 权限；部分机型返回 false）。 */
    @SuppressLint("MissingPermission")
    fun enableBluetooth(): Boolean =
        try {
            bluetoothAdapter?.enable() ?: false
        } catch (_: SecurityException) {
            false
        }

    // ============================ 扫描 ============================

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { handleScanResult(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            targetHit = false
            scanHandler.removeCallbacks(scanWindowRunnable)
            scanHandler.removeCallbacks(targetSettleRunnable)
            pendingResults.clear()
            val text = scanErrorText(errorCode)
            _scanError.value = text
            log("扫描失败: $text")
            _connectionState.value = BleConnectionState.DISCONNECTED
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleScanResult(result: ScanResult) {
        try {
            scanHits++
            _scanCallbackCount.value = scanHits

            // scanRecord.deviceName 不需要权限；device.name 需要 BLUETOOTH_CONNECT，
            // 权限缺失时不能让整条回调抛异常（否则一个设备都进不来）
            val name = (result.scanRecord?.deviceName
                ?: runCatching { result.device.name }.getOrNull())
                ?.takeIf { it.isNotBlank() }
                ?: "未知设备"
            val address = result.device.address

            val isTarget = name.startsWith(BleProtocol.DEVICE_NAME_PREFIX)

            // 「只看 ESP32」开启时直接丢弃非目标广播，既不进列表也不占缓冲
            if (DeviceScanStore.onlyEsp32 && !isTarget) {
                return
            }

            // 只进缓冲：同一个 MAC 后到的广播会覆盖前者，等价于"窗口内最后一次测到的 RSSI"
            pendingResults[address] = BleScanDevice(
                name = name,
                address = address,
                rssi = result.rssi,
                device = result.device,
            )

            if (loggedAddresses.add(address)) {
                log("发现设备: $name ($address) RSSI=${result.rssi}")
            }

            /* 命中目标后先等一小段确认期再收工：一是省掉跑满 8 秒，二是给附近
             * 其它同型号板子一个"报到"的机会（见 TARGET_SETTLE_MS）。
             * 回调在 binder 线程，stopScan / StateFlow 都放回主线程做（scanHandler）。
             * targetHit 是"已投递"标志：一批广播会在同一毫秒里连来十几个，
             * 没有它就会 post 十几个 finish，第一个之后全是空转。 */
            if (isTarget && name.startsWith(BleProtocol.DEVICE_NAME_TARGET, ignoreCase = true)
                && !targetHit
            ) {
                targetHit = true
                scanHandler.postDelayed(targetSettleRunnable, TARGET_SETTLE_MS)
            }
        } catch (e: Exception) {
            log("处理扫描结果异常: ${e.message}")
        }
    }

    /**
     * 窗口结束：停止扫描，把窗口内攒到的结果排一次序，一次性呈现。
     * 呈现之后列表就冻结了 —— 想要更新必须由用户再次点「重新扫描」。
     */
    @SuppressLint("MissingPermission")
    private fun finishScan() {
        runCatching { bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        /* 命中目标的确认期如果还没到，一并取消 —— 否则它会在这里之后再跑一次 */
        scanHandler.removeCallbacks(targetSettleRunnable)
        scanning = false
        targetHit = false
        val devices = buildFinalList()
        pendingResults.clear()
        _scanResults.value = devices
        _scanCompleted.value = true
        // 有结果 → 列表页；无结果 → 空闲页（带扫描诊断）
        _connectionState.value = BleConnectionState.DISCONNECTED
        log("扫描结束：${devices.size} 个设备（累计回调 $scanHits 次）")
    }

    /**
     * 命中目标后的确认期结束：停扫 + 只呈现目标，不等 8 秒窗口跑满。
     *
     * 为什么只留目标：用户点扫描的目的就是连这块板子，把周围十几个蓝牙耳机、
     * 手环一起列出来只是噪音。目标可能不止一台（多块板子同时上电），
     * 所以按 RSSI 全留下、排序后一起呈现，界面上有几个就由用户选。
     *
     * 窗口内没扫到目标时仍然走 [finishScan]（8 秒 + 完整列表），行为不变。
     */
    @SuppressLint("MissingPermission")
    private fun finishScanOnTarget() {
        if (!scanning) return          /* 窗口已经按时结束 / 被 stopScan 取消 */
        scanHandler.removeCallbacks(targetSettleRunnable)
        val hits = pendingResults.values
            .filter { it.name.startsWith(BleProtocol.DEVICE_NAME_TARGET, ignoreCase = true) }
            .sortedByDescending { it.rssi }
        if (hits.isEmpty()) {          /* 理论上走不到：命中才会 post 过来 */
            finishScan()
            return
        }
        runCatching { bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        scanHandler.removeCallbacks(scanWindowRunnable)
        scanning = false
        targetHit = false
        pendingResults.clear()
        _scanResults.value = hits
        _scanCompleted.value = true
        _connectionState.value = BleConnectionState.DISCONNECTED
        val cost = if (scanStartedMs > 0) System.currentTimeMillis() - scanStartedMs else 0L
        log("命中目标 ${BleProtocol.DEVICE_NAME_TARGET}：提前结束扫描（${hits.size} 台，耗时 ${cost}ms）")
    }

    /** 目标设备全部保留并置顶，其余只取信号最强的 7 个 —— 排序在窗口结束后做一次，之后不再变动 */
    private fun buildFinalList(): List<BleScanDevice> {
        val all = pendingResults.values.toList()
        val prefix = BleProtocol.DEVICE_NAME_PREFIX
        val target = all.filter { it.name.startsWith(prefix) }.sortedByDescending { it.rssi }
        if (DeviceScanStore.onlyEsp32) return target
        val others = all.filterNot { it.name.startsWith(prefix) }
            .sortedByDescending { it.rssi }
            .take(SCAN_RESULT_LIMIT)
        return target + others
    }

    /**
     * 开始一次扫描（单次窗口，不会自动续扫）。
     * 页面进入且从未扫过时自动调用；其余情况只由用户点「重新扫描」触发。
     */
    @SuppressLint("MissingPermission")
    fun startScan() {
        if (isDemo) {
            // 演示模式下没有"附近设备"这回事，扫描按钮直接不产生任何请求
            log("演示模式：不扫描真实设备")
            return
        }
        if (scanning) return   // 一次只跑一个窗口，重复点击忽略
        scanHits = 0
        targetHit = false
        scanStartedMs = 0L
        _scanCallbackCount.value = 0
        _scanError.value = ""
        _scanCompleted.value = false
        pendingResults.clear()
        _scanResults.value = emptyList()
        startScanInternal()
    }

    @SuppressLint("MissingPermission")
    private fun startScanInternal() {
        val adapter = bluetoothAdapter ?: run {
            log("蓝牙不可用（无适配器）")
            _scanError.value = "设备没有蓝牙适配器"
            _connectionState.value = BleConnectionState.DISCONNECTED
            return
        }
        if (!adapter.isEnabled) {
            log("蓝牙未开启，无法扫描")
            _scanError.value = "蓝牙未开启"
            _connectionState.value = BleConnectionState.DISCONNECTED
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: run {
            log("bluetoothLeScanner 不可用")
            _scanError.value = "系统扫描器不可用（蓝牙可能仍在初始化）"
            _connectionState.value = BleConnectionState.DISCONNECTED
            return
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            .setReportDelay(0L)
            .build()
        try {
            // 上一轮未必停干净，先停再起，避免 SCAN_FAILED_ALREADY_STARTED
            runCatching { scanner.stopScan(scanCallback) }
            scanner.startScan(null, settings, scanCallback)
            scanning = true
            scanStartedMs = System.currentTimeMillis()
            _scanLocationOn.value = isLocationServiceEnabled()
            _connectionState.value = BleConnectionState.SCANNING
            log("开始扫描（命中 ${BleProtocol.DEVICE_NAME_TARGET} 立即结束，最长 ${SCAN_WINDOW_MS}ms）")
            scanHandler.removeCallbacks(scanWindowRunnable)
            scanHandler.removeCallbacks(targetSettleRunnable)
            scanHandler.postDelayed(scanWindowRunnable, SCAN_WINDOW_MS)
        } catch (e: SecurityException) {
            scanning = false
            _scanError.value = "缺少蓝牙扫描权限"
            log("扫描权限被拒绝: ${e.message}")
            _connectionState.value = BleConnectionState.DISCONNECTED
        } catch (e: Exception) {
            scanning = false
            _scanError.value = "扫描启动失败: ${e.message}"
            log("扫描启动失败: ${e.message}")
            _connectionState.value = BleConnectionState.DISCONNECTED
        }
    }

    /** 取消正在进行的扫描（离开页面、开始连接）。已经呈现的结果保持不变 */
    @SuppressLint("MissingPermission")
    fun stopScan() {
        scanHandler.removeCallbacks(scanWindowRunnable)
        scanHandler.removeCallbacks(targetSettleRunnable)
        pendingResults.clear()
        if (scanning) {
            scanning = false
            targetHit = false
            runCatching { bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback) }
            log("取消扫描")
        }
        if (_connectionState.value == BleConnectionState.SCANNING) {
            _connectionState.value = BleConnectionState.DISCONNECTED
        }
    }

    private fun scanErrorText(code: Int): String = when (code) {
        ScanCallback.SCAN_FAILED_ALREADY_STARTED -> "扫描已在进行中"
        ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "应用注册失败，请重启蓝牙"
        ScanCallback.SCAN_FAILED_INTERNAL_ERROR -> "系统内部错误"
        ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> "该机型不支持此扫描模式"
        ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES -> "蓝牙硬件资源不足"
        ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY -> "扫描过于频繁，已被系统限流"
        else -> "未知错误（code=$code）"
    }

    // ============================ 连接 ============================

    /**
     * 上一次连上的物理设备，供媒体中继做自动重连。
     *
     * 只存在进程内存里、不落盘：设备对象本身不可序列化，而且"上次连的那台"
     * 在下次开机时未必还在附近。进程被杀之后中继也会跟着停（划掉即失效），
     * 所以这里不需要持久化。
     */
    @Volatile
    private var lastDevice: BluetoothDevice? = null

    /**
     * 重连上一次的设备（媒体中继服务用）。
     *
     * @return true = 已发起连接；false = 没有记录 / 已经在连或已连上 / 演示模式
     */
    @SuppressLint("MissingPermission")
    fun reconnectLast(): Boolean {
        if (isDemo) return false
        val d = lastDevice ?: return false
        val s = _connectionState.value
        if (s == BleConnectionState.CONNECTED || s == BleConnectionState.CONNECTING) return false
        if (!isBluetoothEnabled()) return false
        connect(d)
        return true
    }

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice) {
        if (isDemo) {
            log("演示模式：不连接真实设备（先在设置里关掉演示模式）")
            return
        }
        stopScan()
        lastDevice = device
        _connectionState.value = BleConnectionState.CONNECTING
        log("连接 ${device.address} …")
        // 供 UI 展示（Connected 状态读的是 connectedDevice）
        _connectedDevice.value = BleScanDevice(
            name = device.name ?: "ESP32",
            address = device.address,
            rssi = 0,
            device = device,
        )
        // 关闭旧连接
        disconnectGatt()
        gatt = device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                log("GATT 已连接，协商 MTU…")
                // 默认 MTU 23 → notify 仅 20 字节，装不下电量 JSON 帧。
                // 先协商 MTU，成功后再发现服务，保证后续 notify 不被截断。
                if (!g.requestMtu(BleProtocol.REQUEST_MTU)) {
                    log("MTU 请求发送失败，直接发现服务")
                    g.discoverServices()
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                log("GATT 已断开 (status=$status)")
                stopHeartbeat()   /* 链路没了就别再发 ping（重连上会在订阅完成后自动重开） */
                _connectionState.value = BleConnectionState.DISCONNECTED
                _connectedDevice.value = null
                dataChar = null
                cmdChar = null
                ackChar = null
                wpChar = null
                wpStatChar = null
                // 媒体通道的句柄属于这条已经没了的连接，留着会被下一次写误用
                MediaServiceHandler.unbind()
                gatt = null
                pendingCccd.clear()
                // 亮度/配色/频率/校准/房间都是硬件状态，断开后不再有效，等下次连接重新由 data 帧同步
                _hardwareBrightness.value = null
                _hardwareColor.value = null
                _hardwarePollInterval.value = null
                _hardwareCal.value = null
                _hardwareRoom.value = null
                _deviceDisplay.value = null
                // 上传进度也作废：链路没了，那个进度条再停在 63% 只会误导人
                _wpProgress.value = null
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            log("MTU = $mtu (status=$status)")
            // 无论协商成功与否都继续发现服务；MTU 未变大时短帧仍可能通过，
            // 长帧会被截断，此时日志里能直接看到 MTU 值便于定位。
            if (!g.discoverServices()) {
                log("服务发现启动失败")
                _connectionState.value = BleConnectionState.DISCONNECTED
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                log("服务发现失败: $status")
                _connectionState.value = BleConnectionState.DISCONNECTED
                return
            }
            val service: BluetoothGattService? = g.getService(BleProtocol.SERVICE_UUID)
            if (service == null) {
                log("未找到服务 ${BleProtocol.SERVICE_UUID}，请确认固件已烧录")
                _connectionState.value = BleConnectionState.DISCONNECTED
                return
            }
            dataChar = service.getCharacteristic(BleProtocol.CHAR_DATA_UUID)
            cmdChar = service.getCharacteristic(BleProtocol.CHAR_CMD_UUID)
            ackChar = service.getCharacteristic(BleProtocol.CHAR_ACK_UUID)
            // 壁纸通道是可选能力：旧固件没有 b474/b475，只是传不了壁纸
            wpChar = service.getCharacteristic(BleProtocol.CHAR_WP_UUID)
            wpStatChar = service.getCharacteristic(BleProtocol.CHAR_WPSTAT_UUID)

            // 三个特征缺一不可：缺了就说明固件 UUID 与 App 不一致，
            // 此时若仍置为已连接，界面会"假成功"但永远收不到数据。
            if (dataChar == null || cmdChar == null || ackChar == null) {
                log("特征缺失: data=${dataChar != null} cmd=${cmdChar != null} ack=${ackChar != null}")
                _connectionState.value = BleConnectionState.DISCONNECTED
                return
            }

            // 订阅电量数据通知 + 指令应答通知。
            // 注意必须**串行**写 CCCD：Android 同一时刻只允许一个未完成的 GATT 操作，
            // 连着写两个 descriptor 时第二个必然返回 false（旧代码忽略了返回值），
            // 结果就是 ack 那一路永远订阅不上 —— 改完设置收不到回执，界面一直"未同步"。
            dataChar?.let { enqueueNotification(g, it) }
            ackChar?.let { enqueueNotification(g, it) }
            wpStatChar?.let { enqueueNotification(g, it) }

            /* ── 媒体服务 FFF0（可选能力，2026-11-17）──────────────────────────
             * 与壁纸通道同一个思路：旧固件没有这个服务，缺失时只是中继用不了，
             * 电量的一切照常。所以**绝不能**因为它缺失就退回 DISCONNECTED。
             *
             * 手机在这个服务里只碰两路：订阅 EVENT（电脑的命令转发过来）、
             * 往 REPORT 写状态与封面分片。CMD / STATE 是留给电脑端的，我们不碰。 */
            val mediaService = g.getService(MediaGatt.SERVICE_UUID)
            val mediaEvent = mediaService?.let { MediaServiceHandler.bind(g, it) }
            mediaEvent?.let { enqueueNotification(g, it) }

            _connectionState.value = BleConnectionState.CONNECTED
            log(
                "服务就绪，开始订阅 ${pendingCccd.size} 路通知" +
                    if (wpChar == null || wpStatChar == null) "（本固件无屏保上传通道）" else "",
            )
            writeNextCccd(g)
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                log("订阅失败 (status=$status)")
            }
            if (pendingCccd.firstOrNull() == descriptor) {
                pendingCccd.removeFirst()
            } else {
                // 不是队首（异常情况）：按值移除，避免队列卡死
                pendingCccd.remove(descriptor)
            }
            writeNextCccd(g)
            // 两路通知都订阅完才算真正可用：这时再开心跳，
            // 避免心跳写入和 CCCD 写入抢同一个 GATT 操作位（会 GATT_BUSY）。
            // 这里跑在 binder 线程，统一 post 到 gattHandler 再动心跳状态，
            // 和 onStart 那条路径串行，不会起出两条心跳。
            if (pendingCccd.isEmpty()) {
                gattHandler.post {
                    log("通知订阅完成，心跳就绪")
                    startHeartbeat()
                }
            }
        }

        /** Android 13 (API 33) 起必须使用三参回调，值从 value 直接取。 */
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            dispatchCharacteristic(characteristic, value)
        }

        /** 旧机型兼容路径。 */
        @Suppress("DEPRECATION")
        @SuppressLint("MissingPermission")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val bytes = characteristic.value ?: return
            dispatchCharacteristic(characteristic, bytes)
        }
    }

    private fun dispatchCharacteristic(characteristic: BluetoothGattCharacteristic, bytes: ByteArray) {
        val uuid = characteristic.uuid
        // 媒体通道是**二进制帧**，必须先拦下来：下面那行 String(...) 会把任意字节
        // 当 UTF-8 解，命令帧（0x01 0x07 …）解出来是乱码，还会白白多一次分配。
        if (uuid == MediaGatt.CHAR_EVENT_UUID) {
            MediaServiceHandler.onEvent(bytes)
            return
        }
        val text = String(bytes, Charsets.UTF_8).trim()
        when (uuid) {
            BleProtocol.CHAR_DATA_UUID -> handleDataFrame(text)
            BleProtocol.CHAR_ACK_UUID -> handleAckFrame(text)
            BleProtocol.CHAR_WPSTAT_UUID -> handleWpFrame(text)
        }
    }

    /**
     * 解析壁纸上传进度帧：{"t":"wp","st":"rx","got":N,"tot":M,"m":"..."}
     *
     * got 是固件**已连续写入 flash** 的字节数，不是 App 发出的量。
     * 两者的差就是还在空中的数据，[WallpaperUploader] 用它做窗口流控。
     */
    private fun handleWpFrame(text: String) {
        try {
            val obj = JSONObject(text)
            val state = obj.optString("st", "")
            if (state.isEmpty()) return
            val progress = WpProgress(
                state = state,
                received = obj.optInt("got", 0),
                total = obj.optInt("tot", 0),
                message = obj.optString("m", ""),
            )
            _wpProgress.value = progress
            // rx 每 250 ms 一条，不逐条打日志，否则日志区会被几千行淹没
            if (state != "rx") {
                log(
                    when (state) {
                        "begin" -> "屏保上传：固件已就绪（${progress.total / 1024} KB）"
                        "ok" -> "屏保上传完成，CRC 校验通过"
                        else -> "屏保上传失败（${progress.message.ifEmpty { "未知原因" }}）"
                    },
                )
            }
        } catch (e: Exception) {
            log("屏保进度帧解析失败: ${e.message}")
        }
    }

    /** 把一路通知排进订阅队列（真正写 CCCD 由 [writeNextCccd] 一个个来） */
    @SuppressLint("MissingPermission")
    private fun enqueueNotification(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        g.setCharacteristicNotification(characteristic, true)
        val descriptor = characteristic.getDescriptor(CLIENT_CHARACTERISTIC_CONFIG_UUID)
        if (descriptor == null) {
            log("特征 ${characteristic.uuid} 没有 CCCD，无法订阅")
            return
        }
        pendingCccd.addLast(descriptor)
    }

    /**
     * 写队首的 CCCD。一次只发一个，写完在 [gattCallback.onDescriptorWrite] 里继续下一个。
     *
     * 返回 false 说明 GATT 正忙（上一个操作还没回），稍后重试；
     * 旧实现忽略了这个返回值，于是排在第二位的 ack 订阅被静默丢弃。
     */
    @SuppressLint("MissingPermission")
    private fun writeNextCccd(g: BluetoothGatt, attempt: Int = 0) {
        val descriptor = pendingCccd.firstOrNull() ?: return
        val code = g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        if (code != BluetoothStatusCodes.SUCCESS) {
            if (attempt < 5) {
                gattHandler.postDelayed({ writeNextCccd(g, attempt + 1) }, 120L)
            } else {
                log("订阅 CCCD 写入失败 (code=$code)，放弃该路通知")
                pendingCccd.removeFirst()
                writeNextCccd(g)
            }
        }
    }

    // ============================ 帧解析 ============================

    /**
     * 解析 data 帧。
     *
     * 为什么不硬依赖 JSONObject：一次 notify 的载荷上限是 MTU-3，而 data 帧带着
     * cal（6 个数字）、房间三件套、设备电池之后已经贴着上限走。一旦超了，固件只能把
     * 尾巴切掉，整段就不是合法 JSON —— 严格解析会直接抛异常，于是 poll / cal / 房间
     * 全部拿不到，设置页永远显示"未同步"。
     * 这里先试严格解析，失败就按 key 逐个抓原文，被切掉之前的字段照常生效。
     */
    private fun handleDataFrame(text: String) {
        try {
            val obj = runCatching { JSONObject(text) }.getOrNull()
            if (frameText(obj, text, "type") != "data") return

            val kwh = (frameNumber(obj, text, "kwh") ?: 0.0).toFloat()
            // 百分比一律由 App 现算：kwh ÷ 用户设的容量上限。
            //
            // 为什么不再用帧里的 percent：那个值是固件按**它自己的编译期容量**算的
            // （有的板子写 80、有的写 200），用户在 App 里把上限改成别的数之后，
            // 固件那个百分比必然对不上，界面就会出现"改了上限没反应"。
            // kwh 是唯一没被任何一端加工过的原始量，用它除以用户设的上限才自洽。
            // 例外：固件拉取失败会报 0，此时 percent 也是 0 —— 与旧行为一致，界面
            // 那边有 hasReading/首页占位兜着，不会显示成"空宿舍"。
            val percent = (kwh / Esp32SettingsStore.dormCapacityKwh * 100f).coerceIn(0f, 100f)

            val data = BatteryData(
                kwh = kwh,
                percent = percent,
                days = (frameNumber(obj, text, "days") ?: 0.0).toInt(),
                bright = (frameNumber(obj, text, "bright") ?: -1.0).toInt(),
                // 配色：固件只在支持时才带该字段，缺失就别覆盖已有状态
                color = BleProtocol.parseHexColor(frameText(obj, text, "color")),
                poll = frameNumber(obj, text, "poll")?.toLong()?.takeIf { it > 0L },
                // 校准参数：固件可能不做主观补偿（全 1000），但仍会带上，便于回显
                cal = ScreenCal.parse(frameText(obj, text, "cal"), _hardwareCal.value ?: ScreenCal()),
                // 设备自身电池：固件采样无效时给 -1，这里映射成 null 让界面显示"未知"
                vbatMv = frameNumber(obj, text, "vbat")?.toInt()?.takeIf { it > 0 },
                vbatPercent = frameNumber(obj, text, "vbatp")?.toInt()?.takeIf { it in 0..100 },
                // 休眠标志：缺失按"未休眠"处理（旧固件就是 WiFi 常开、随时能取数）
                asleep = (frameNumber(obj, text, "sleep") ?: 0.0) != 0.0,
                timestamp = frameNumber(obj, text, "ts")?.toLong() ?: 0L,
            )
            _batteryData.value = data

            // 单点落地到全局 store：主页电量、历史用电统计都从这里长出来。
            // 放在 BleManager 而不是某个界面里，是为了不依赖"用户是否打开过那个页面"。
            // 注意：GATT 回调跑在 binder 线程，而这两个 store 会在同一次写入里更新
            // Compose 状态，统一 post 到主线程，避免跨线程写状态时界面晚一帧才刷新。
            gattHandler.post {
                DeviceConnectionStore.updateBattery(data.kwh, data.percent, data.days)
                // 历史用电：只收正数读数（固件拉取失败会报 0，收下会凭空造出巨量用电）。
                // 现在设备每个上电周期只取一次数，所以"每次上电"就是一个采样点，
                // 10 分钟节流落在 UsageStore 里，不用在这里特殊处理。
                UsageStore.record(data.kwh)
            }

            if (data.bright in BleProtocol.BRIGHTNESS_MIN..BleProtocol.BRIGHTNESS_MAX) {
                _hardwareBrightness.value = data.bright
            }
            data.color?.let { _hardwareColor.value = it }
            data.poll?.let { _hardwarePollInterval.value = it }
            data.cal?.let { _hardwareCal.value = it }

            // 房间：三个字段必须齐全（固件要么都发要么都不发），缺一个就当旧固件
            val bld = frameNumber(obj, text, "bld")?.toInt()
            val flr = frameNumber(obj, text, "flr")?.toInt()
            val rm = frameNumber(obj, text, "room")?.toInt()
            if (bld != null && flr != null && rm != null) {
                RoomConfig.parse("$bld,$flr,$rm")?.let { _hardwareRoom.value = it }
            }

            // 屏幕当前显示的内容（b/s/a）。可能被设备上的 GPIO1 按键改掉，
            // 所以它是"设备在显示什么"的唯一权威来源，不是 App 设置的回显。
            frameText(obj, text, "disp")?.takeIf { it.length == 1 }?.let {
                _deviceDisplay.value = it
            }

            log(
                "收到电量${if (obj == null) "(帧不完整，按字段提取)" else ""}: ${data.kwh} 度 / ${data.percent}% / ${data.days} 天 / 背光 ${data.bright}% / 配色 ${
                    data.color?.let { BleProtocol.rgbToHex(it) } ?: "-"
                } / 频率 ${data.poll?.let { "${it}ms" } ?: "-"} / 校准 ${
                    data.cal?.toWire() ?: "-"
                } / 设备电池 ${data.vbatMv?.let { "${it}mV" } ?: "-"} / 房间 ${
                    _hardwareRoom.value?.roomverify ?: "-"
                } / ${if (data.asleep) "已休眠" else "在线"}",
            )
        } catch (e: Exception) {
            log("电量帧解析失败: ${e.message} / 原文: ${text.take(160)}")
        }
    }

    /**
     * 用户改了「宿舍电量上限」后立刻按新容量重算百分比。
     *
     * 为什么需要它：百分比只在收到 data 帧时算一次，而固件是**每小时**才拉一次数，
     * 用户把上限从 80 改成 200 之后主页要等一小时才动 —— 这是不能接受的反馈延迟。
     * 这里拿手上已有的 kwh 原地重算（不伪造新读数、不动时间戳语义），
     * 主页液面和数字当场跟着变。
     *
     * 两种数据来源都覆盖：
     *  - 正在连接：以最新的 data 帧为准；
     *  - 没连接：用冷启动恢复的缓存读数（上次连接时留下的 kwh）。
     */
    fun recalcDormPercent() {
        val capacity = Esp32SettingsStore.dormCapacityKwh.coerceAtLeast(1f)

        val live = _batteryData.value
        if (live != null) {
            val percent = (live.kwh / capacity * 100f).coerceIn(0f, 100f)
            if (percent != live.percent) _batteryData.value = live.copy(percent = percent)
            gattHandler.post {
                DeviceConnectionStore.updateBattery(
                    live.kwh, percent, live.days, keepSyncTime = true,
                )
            }
            return
        }

        val cached = DeviceConnectionStore.state
        if (!cached.hasReading) return
        val percent = (cached.remainingKwh / capacity * 100f).coerceIn(0f, 100f)
        gattHandler.post {
            DeviceConnectionStore.updateBattery(
                cached.remainingKwh, percent, cached.remainingDays, keepSyncTime = true,
            )
        }
    }

    /** 取字符串字段：严格 JSON 优先，失败时从原始文本里抓（兼容被 MTU 截断的帧） */
    private fun frameText(obj: JSONObject?, raw: String, key: String): String? {
        if (obj != null && obj.has(key)) {
            val v = obj.opt(key)
            return if (v is String) v else v?.toString()
        }
        return looseValue(raw, key)
    }

    /** 取数值字段，语义同上 */
    private fun frameNumber(obj: JSONObject?, raw: String, key: String): Double? {
        if (obj != null && obj.has(key)) {
            val v = obj.opt(key)
            if (v is Number) return v.toDouble()
            if (v is String) return v.toDoubleOrNull()
        }
        return looseValue(raw, key)?.toDoubleOrNull()
    }

    /**
     * 从原始帧文本里抓某个 key 的值（字符串去引号）。
     *
     * 只做"找 key → 找冒号 → 读到逗号/右括号"这一件事，正好覆盖固件自己的序列化格式；
     * 帧被截断时，截断点之前的字段仍然抓得到，截断点之后自然返回 null。
     */
    private fun looseValue(raw: String, key: String): String? {
        val keyIdx = raw.indexOf("\"$key\"")
        if (keyIdx < 0) return null
        val colon = raw.indexOf(':', keyIdx + key.length + 2)
        if (colon < 0) return null
        var i = colon + 1
        while (i < raw.length && raw[i].isWhitespace()) i++
        if (i >= raw.length) return null
        if (raw[i] == '"') {
            val end = raw.indexOf('"', i + 1)
            return if (end < 0) null else raw.substring(i + 1, end)
        }
        var end = i
        while (end < raw.length && raw[end] != ',' && raw[end] != '}' && raw[end] != ']') end++
        return raw.substring(i, end).trim().ifEmpty { null }
    }

    private fun handleAckFrame(text: String) {
        try {
            val obj = JSONObject(text)
            if (obj.optString("type") != "ack") return
            val ack = CommandAck(
                action = obj.optString("action"),
                ok = obj.optBoolean("ok"),
                msg = obj.optString("msg", ""),
                // 设备已休眠：只暂存进 NVS，当前显示没变
                pending = obj.optBoolean("pending", false),
            )
            _commandAck.value = ack

            /* pending 的 ack 一律不参与"硬件当前值"的同步：
             * msg 里是暂存值（下次上电才生效），拿它覆盖 hardware* 会让界面
             * 误以为设置已经落到屏幕/背光上，与实体设备对不上。
             * 下面每条都带 !ack.pending 就是这个原因。 */
            if (ack.ok && !ack.pending) {
                // 固件对 brightness 的 ack.msg 回传"实际生效值"，以硬件为准同步 UI
                if (ack.action == BleProtocol.ACTION_BRIGHTNESS) {
                    ack.msg.trim().toIntOrNull()?.let {
                        if (it in BleProtocol.BRIGHTNESS_MIN..BleProtocol.BRIGHTNESS_MAX) {
                            _hardwareBrightness.value = it
                        }
                    }
                }
                // color 同理：固件可能钳制或直接忽略非法值，以 ack 回传为准
                if (ack.action == BleProtocol.ACTION_COLOR) {
                    BleProtocol.parseHexColor(ack.msg)?.let { _hardwareColor.value = it }
                }
                // 频率同理：选 12 小时若被旧固件压回 1 小时，ack 会回真实生效值
                if (ack.action == BleProtocol.ACTION_POLL_INTERVAL) {
                    ack.msg.trim().toLongOrNull()?.takeIf { it > 0L }?.let {
                        _hardwarePollInterval.value = it
                    }
                }
                // 校准同理：固件会把越界值钳制后回传真实生效值，滑块以它为准
                if (ack.action == BleProtocol.ACTION_CAL) {
                    ScreenCal.parse(ack.msg, _hardwareCal.value ?: ScreenCal())?.let {
                        _hardwareCal.value = it
                    }
                }
                // 房间：ack.msg 是生效的 "楼栋,楼层,房间号"（楼栋为原始值）
                if (ack.action == BleProtocol.ACTION_ROOM) {
                    RoomConfig.parse(ack.msg)?.let { _hardwareRoom.value = it }
                }
            }
            log("指令回执: $ack")
        } catch (e: Exception) {
            log("应答帧解析失败: ${e.message}")
        }
    }

    // ============================ 写指令 ============================

    /**
     * 下发控制指令。成功排入写队列后返回 true。
     */
    @SuppressLint("MissingPermission")
    fun sendCommand(action: String, value: Any? = null): Boolean {
        // 演示模式没有真实 GATT 通道：指令不走蓝牙，但要在本地"假装生效"，
        // 否则点了档位/滑块菜单关了却没反应，看起来像坏了。
        if (isDemo) return applyDemoCommand(action, value)
        val g = gatt ?: return false
        val ch = cmdChar ?: return false
        if (_connectionState.value != BleConnectionState.CONNECTED) return false

        val obj = JSONObject()
        obj.put("type", "cmd")
        obj.put("action", action)
        if (value is JSONObject) {
            obj.put("param", value)
        } else if (value != null) {
            obj.put("value", value)
        }
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > 512) {
            log("指令过长，已拒绝")
            return false
        }
        // API 33+：用带 value 的重载写入，避免 setValue(byte[]) 废弃后行为不一致。
        // 注意该重载返回 int（BluetoothStatusCodes），不是 boolean。
        val status = g.writeCharacteristic(ch, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        val ok = status == BluetoothStatusCodes.SUCCESS
        log("下发指令(${if (ok) "已受理" else "失败:$status"}): ${obj}")
        return ok
    }

    /**
     * 下发屏幕颜色校准参数（序列化成 "sat,light,gamma,r,g,b"）。
     * 固件会校验并钳制越界值，真正生效值通过 ack / data 帧回传。
     */
    fun sendCal(cal: ScreenCal): Boolean =
        sendCommand(BleProtocol.ACTION_CAL, cal.toWire())
    /**
     * 下发要查询的宿舍房间。
     * 注意 room.toWire() 里是**原始楼栋号**，映射由固件做（两边都映射会变成 +54）。
     */
    fun sendRoom(room: RoomConfig): Boolean =
        sendCommand(BleProtocol.ACTION_ROOM, room.toWire())

    /**
     * 下发宿舍容量上限（度），让设备屏幕上的百分比和 App 用的是同一个基数。
     *
     * 固件存的就是度数（默认 80），所以直接把整数发过去，不做换算 ——
     * 详见 [BleProtocol.ACTION_DORM_CAPACITY] 的历史说明。
     */
    fun sendDormCapacity(kwh: Float): Boolean =
        sendCommand(BleProtocol.ACTION_DORM_CAPACITY, Math.round(kwh))

    // ============================ 屏幕内容 / 壁纸上传 ============================

    /**
     * 让设备切换屏幕内容：电池界面 / 静态壁纸 / 动态壁纸。
     *
     * 固件收到后只是"投递请求"（真正切换要碰 LVGL 与 SPI，必须回它的主循环做），
     * 所以 ack 立刻回来、屏幕可能晚十几毫秒才变。**最终状态以 data 帧的 disp 为准**——
     * 设备上还有个 GPIO1 按键能本地切换，这个值随时可能被硬件改掉。
     */
    fun sendDisplay(mode: String): Boolean =
        sendCommand(BleProtocol.ACTION_DISPLAY, mode)

    /** 当前连着的固件是否带壁纸上传通道（b474 + b475 都在才算） */
    val wallpaperChannelReady: Boolean
        get() = wpChar != null && wpStatChar != null

    /** 开始一次壁纸上传。value 是 WPAK 文件**总字节数**（含 32 字节头） */
    fun wpBegin(totalBytes: Int): Boolean =
        sendCommand(BleProtocol.ACTION_WP_BEGIN, totalBytes)

    /** 放弃当前上传：固件立刻作废半成品（它本来就没有 commit 标志，扔掉即可） */
    fun wpAbort(): Boolean =
        sendCommand(BleProtocol.ACTION_WP_ABORT)

    /** 清空上一次的进度，让界面的进度条从头开始 */
    fun resetWpProgress() {
        _wpProgress.value = null
    }

    /**
     * 发送一个分片（无响应写）。
     *
     * 分片格式：seq(u16) + offset(u32) + 最多 238 字节数据。
     * offset 是**文件内绝对偏移**，所以固件丢片后 App 只要从 "已收字节数" 重发即可，
     * 不需要固件维护乱序缓冲。
     *
     * @return true = 已交给协议栈；false = 链路忙 / 未连接 / 参数不对，调用方应退避重试
     */
    @SuppressLint("MissingPermission")
    fun wpSendChunk(seq: Int, offset: Int, data: ByteArray, length: Int): Boolean {
        if (isDemo) return false
        val g = gatt ?: return false
        val ch = wpChar ?: return false
        if (_connectionState.value != BleConnectionState.CONNECTED) return false
        if (length <= 0 || length > BleProtocol.WP_CHUNK_MAX) return false
        if (offset < 0 || offset + length > data.size) return false

        val buf = ByteArray(6 + length)
        buf[0] = (seq and 0xFF).toByte()
        buf[1] = ((seq shr 8) and 0xFF).toByte()
        buf[2] = (offset and 0xFF).toByte()
        buf[3] = ((offset shr 8) and 0xFF).toByte()
        buf[4] = ((offset shr 16) and 0xFF).toByte()
        buf[5] = ((offset shr 24) and 0xFF).toByte()
        System.arraycopy(data, offset, buf, 6, length)

        val status = g.writeCharacteristic(
            ch,
            buf,
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
        )
        return status == BluetoothStatusCodes.SUCCESS
    }

    // ============================ 媒体中继（2026-11-17） ============================

    /**
     * 当前固件是否带媒体服务（FFF0）。false 时媒体页只显示"本固件不支持"，
     * 电量那条链路不受任何影响。
     */
    val mediaChannelReady: StateFlow<Boolean> get() = MediaServiceHandler.ready

    /**
     * 写一帧上行数据（状态 JSON 或封面分片）。
     *
     * 为什么由 BleManager 代理而不是让媒体模块直接拿 [BluetoothGatt]：
     * gatt 的唯一所有权必须留在这一层（清单 0.2 的核心结论）。媒体模块只知道
     * "我要发这串字节"，不需要、也不应该知道当前是哪条连接。
     *
     * @return true = 已交给协议栈；false = 未连接 / 无媒体服务 / 链路忙
     */
    fun sendMediaReport(bytes: ByteArray): Boolean {
        if (isDemo) return false
        if (_connectionState.value != BleConnectionState.CONNECTED) return false
        return MediaServiceHandler.sendReport(gatt, bytes)
    }

    /**
     * 把 BLE 连接间隔压到最小（约 11.25~15 ms）。
     *
     * ── 为什么需要它（2026-11-18 实机现象）──────────────────────────────────
     * 歌词静默一段时间（只有 3 秒一帧的状态帧在跑）后，Android 会逐步把连接间隔
     * 放大到 30~50 ms。这时一次 no-response 写要**等一个连接事件**才会释放 GATT
     * 槽位，紧接着的第二包就拿到 `ERROR_GATT_WRITE_REQUEST_BUSY`。
     * 用户看到的现象正是：安静一会儿之后，第一句歌词报"链路忙"。
     *
     * 请求本身只是一次 L2CAP Connection Parameter Update，ESP32 侧 NimBLE 默认接受；
     * 即使被拒绝也没副作用，最多是没加速。**不要每片都调** —— Android 对参数更新
     * 有频率限制，调用方要用标志位防止连发（见 MediaRepository.bumpPriority）。
     */
    @SuppressLint("MissingPermission")
    fun requestHighPriority(): Boolean {
        if (isDemo || _connectionState.value != BleConnectionState.CONNECTED) return false
        val g = gatt ?: return false
        return runCatching {
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        }.getOrDefault(false)
    }

    /** 回落成系统默认（间隔 30~50 ms、省电）。空闲几秒后调用，别一直占着高优先级 */
    @SuppressLint("MissingPermission")
    fun requestBalancedPriority(): Boolean {
        if (isDemo || _connectionState.value != BleConnectionState.CONNECTED) return false
        val g = gatt ?: return false
        return runCatching {
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
        }.getOrDefault(false)
    }

    // ============================ 心跳 ============================

    /**
     * App 前台状态变化（MainActivity 的 onStart / onStop 调）。
     *
     * 为什么需要它：固件的休眠判据是"App 连续 2 分钟没下发数据"。
     * 如果 App 一直连着但整夜不发东西，设备就会睡 —— 这没问题；
     * 但如果用户正在看界面、设备却先睡了，之后每次改设置都会回 pending，
     * 用户看到的就是"点了没反应、要重新上电"。所以前台期间必须定期说话。
     */
    fun setAppForeground(foreground: Boolean) {
        if (appForeground == foreground) return
        appForeground = foreground
        log(
            if (foreground) "App 进入前台 -> 开始心跳（保持设备清醒）"
            else "App 退到后台 -> 停止心跳（设备 ${BleProtocol.SLEEP_IDLE_MS / 1000}s 后休眠）",
        )
        if (foreground) startHeartbeat() else stopHeartbeat()
    }

    /**
     * 开始心跳：只有「前台 + 已连接 + 非演示」时才真的启动。
     * 第一条立刻发（顺带确认 ack 通道是通的），之后每 [BleProtocol.HEARTBEAT_INTERVAL_MS] 一条。
     *
     * ！！必须在 CCCD 全部订阅完成之后才启动：Android 同一时刻只允许一个未完成的
     * GATT 操作，订阅还没写完就写特征会拿到 GATT_BUSY，反过来会把订阅队列卡死。
     * 所以调用点在 onDescriptorWrite 里"队列空了"那一刻，不是置 CONNECTED 那行。
     */
    private fun startHeartbeat() {
        stopHeartbeat()
        if (isDemo || !appForeground) return
        if (_connectionState.value != BleConnectionState.CONNECTED) return

        val task = object : Runnable {
            override fun run() {
                if (!appForeground || _connectionState.value != BleConnectionState.CONNECTED) {
                    stopHeartbeat()
                    return
                }
                // 发失败（链路忙 / 已休眠）也照常排下一次：断开时状态会翻成
                // DISCONNECTED，上面的判断自然收尾，不需要在这里特判。
                if (!sendCommand(BleProtocol.ACTION_PING)) {
                    log("心跳发送失败（设备可能已休眠或链路忙）")
                }
                gattHandler.postDelayed(this, BleProtocol.HEARTBEAT_INTERVAL_MS)
            }
        }
        heartbeatTask = task
        gattHandler.post(task)
    }

    private fun stopHeartbeat() {
        heartbeatTask?.let { gattHandler.removeCallbacks(it) }
        heartbeatTask = null
    }

    // ============================ 断开 ============================

    @SuppressLint("MissingPermission")
    fun disconnect() {
        // 演示模式下的"断开"其实就是退出演示（否则下一帧又把它拉回已连接）
        // 走 Store 而不是直接 setDemoMode(false)：设置页那个开关也要跟着关掉，
        // 否则开关亮着、界面却已断开，下次重启又莫名其妙进了演示。
        if (isDemo) {
            DemoModeStore.setEnabled(false)
            return
        }
        disconnectGatt()
        _connectionState.value = BleConnectionState.DISCONNECTED
        _connectedDevice.value = null
        _batteryData.value = null
        _hardwareBrightness.value = null
        _hardwareColor.value = null
        _hardwarePollInterval.value = null
        _hardwareCal.value = null
        _hardwareRoom.value = null
    }

    @SuppressLint("MissingPermission")
    private fun disconnectGatt() {
        stopHeartbeat()   /* 断开前先停心跳，否则会往一个已关闭的 gatt 上写 */
        gatt?.let {
            it.disconnect()
            it.close()
        }
        gatt = null
        dataChar = null
        cmdChar = null
        ackChar = null
        MediaServiceHandler.unbind()
        pendingCccd.clear()
    }

    // ============================ 演示模式 ============================

    /** 演示数据推送节奏，与固件的 5 秒一帧对齐 */
    private val DEMO_TICK_MS = 5_000L
    /** 示例读数：54.4 度（按 80 度容量算 68%）、还够 12 天。取值来自 [DemoUsage]，
     *  保证「主页大字读数」和「统计图最后一根柱子」永远一致 */
    private val DEMO_KWH = DemoUsage.NOW_KWH
    private val DEMO_DAYS = 12
    private val DEMO_VBAT_MV = 4_020
    private val DEMO_VBAT_PERCENT = 78
    private val DEMO_DEVICE_NAME = "演示模式"
    private val DEMO_DEVICE_ADDRESS = "DEMO"

    /** 进入演示前的真实电量快照，退出时原样放回（演示数据不落盘） */
    private var demoPrevConnection: DeviceConnectionState? = null

    private val demoTick = object : Runnable {
        override fun run() {
            if (!isDemo) return
            pushDemoFrame()
            gattHandler.postDelayed(this, DEMO_TICK_MS)
        }
    }

    /**
     * 切换演示模式。
     *
     * 开启：停扫描 + 断开真实连接 → 连接状态直接置 CONNECTED → 立刻推一帧伪造数据，
     *       之后每 5 秒重推（对齐固件节奏，主页「上次同步」也会跟着走）。
     * 关闭：停推送、清空硬件状态、把进入演示前的真实读数放回去。
     *
     * 全程不碰蓝牙栈，所以没有蓝牙权限、蓝牙关着也能用。
     */
    fun setDemoMode(on: Boolean) {
        // 重复置 true 时补推一帧：从设置页回来能立刻看到数据，不用等下一个 tick
        if (_demoMode.value == on) {
            if (on) pushDemoFrame()
            return
        }
        _demoMode.value = on
        if (on) {
            stopScan()
            disconnectGatt()
            _connectedDevice.value = null
            _scanResults.value = emptyList()
            demoPrevConnection = DeviceConnectionStore.state
            DeviceConnectionStore.connect(DEMO_DEVICE_NAME, DEMO_DEVICE_ADDRESS)
            _connectionState.value = BleConnectionState.CONNECTED
            pushDemoFrame()
            gattHandler.postDelayed(demoTick, DEMO_TICK_MS)
            log("演示模式已开启：不连接任何设备，展示示例数据")
        } else {
            gattHandler.removeCallbacks(demoTick)
            _connectionState.value = BleConnectionState.DISCONNECTED
            _batteryData.value = null
            _hardwareBrightness.value = null
            _hardwareColor.value = null
            _hardwarePollInterval.value = null
            _hardwareCal.value = null
            _hardwareRoom.value = null
            val prev = demoPrevConnection
            if (prev != null) {
                // 电量快照留着（主页还能显示上次读数），但连接身份必须清掉 ——
                // 演示结束并不等于设备还连着，否则主页会一直标"已连接"。
                DeviceConnectionStore.restore(
                    prev.copy(isConnected = false, deviceName = "", deviceAddress = ""),
                )
            } else {
                DeviceConnectionStore.disconnect()
            }
            demoPrevConnection = null
            log("演示模式已关闭，已恢复真实读数")
        }
    }

    /** 生成并推出一帧示例数据（不写电量缓存、不进历史统计） */
    private fun pushDemoFrame() {
        val kwh = DEMO_KWH
        val percent = (kwh / Esp32SettingsStore.dormCapacityKwh * 100f).coerceIn(0f, 100f)

        _batteryData.value = BatteryData(
            kwh = kwh,
            percent = percent,
            days = DEMO_DAYS,
            bright = BleProtocol.BRIGHTNESS_DEFAULT,
            color = BleProtocol.COLOR_DEFAULT,
            poll = BleProtocol.POLL_INTERVAL_DEFAULT_MS,
            cal = ScreenCal(),
            vbatMv = DEMO_VBAT_MV,
            vbatPercent = DEMO_VBAT_PERCENT,
            timestamp = System.currentTimeMillis(),
        )
        // 硬件侧参数也给成合法值，ESP32 设置页才不会整页"未同步"
        _hardwareBrightness.value = BleProtocol.BRIGHTNESS_DEFAULT
        _hardwareColor.value = BleProtocol.COLOR_DEFAULT
        _hardwarePollInterval.value = BleProtocol.POLL_INTERVAL_DEFAULT_MS
        _hardwareCal.value = ScreenCal()
        _hardwareRoom.value = Esp32SettingsStore.room

        // Compose 状态统一在主线程写，避免跨线程写导致界面晚一帧
        gattHandler.post {
            DeviceConnectionStore.updateBattery(kwh, percent, DEMO_DAYS, persist = false)
        }
    }

    /**
     * 演示模式下"执行"指令：只改本地状态并回一个和固件同格式的 ack，
     * 让亮度/档位/校准/房间这些控件真的会变，而不是点了没反应。
     * 返回 false 表示参数不合法（与真实固件拒绝指令的语义一致）。
     */
    private fun applyDemoCommand(action: String, value: Any?): Boolean {
        val text = value?.toString() ?: ""
        val msg: String = when (action) {
            BleProtocol.ACTION_BRIGHTNESS -> {
                val v = text.toIntOrNull()
                    ?.coerceIn(BleProtocol.BRIGHTNESS_MIN, BleProtocol.BRIGHTNESS_MAX)
                    ?: return false
                _hardwareBrightness.value = v
                v.toString()
            }

            BleProtocol.ACTION_POLL_INTERVAL -> {
                val ms = text.toLongOrNull()?.takeIf { it > 0L } ?: return false
                _hardwarePollInterval.value = ms
                ms.toString()
            }

            BleProtocol.ACTION_COLOR -> {
                val color = BleProtocol.parseHexColor(text) ?: return false
                _hardwareColor.value = color
                BleProtocol.rgbToHex(color)
            }

            BleProtocol.ACTION_CAL -> {
                val cal = ScreenCal.parse(text) ?: return false
                _hardwareCal.value = cal
                cal.toWire()
            }

            BleProtocol.ACTION_ROOM -> {
                val room = RoomConfig.parse(text) ?: return false
                _hardwareRoom.value = room
                room.toWire()
            }

            BleProtocol.ACTION_DORM_CAPACITY -> {
                // 演示模式没有固件可改，只回一个回执，让界面不显得没反应
                val kwh = text.toIntOrNull() ?: return false
                "$kwh 度"
            }

            else -> return false
        }
        _commandAck.value = CommandAck(action, ok = true, msg = msg)
        log("演示模式：$action → ${msg.ifEmpty { "已执行" }}")
        return true
    }

    private fun log(msg: String) {
        _log.value = msg
        Log.d(TAG, msg)
    }

    private val CLIENT_CHARACTERISTIC_CONFIG_UUID: UUID =
        UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
}
