package com.electry.myapplication.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.electry.myapplication.Esp32SettingsStore
import com.electry.myapplication.R
import com.electry.myapplication.ble.BleConnectionState
import com.electry.myapplication.ble.BleManager
import com.electry.myapplication.ble.BleProtocol
import com.electry.myapplication.ble.ScreenCal
import com.electry.myapplication.ui.component.LocalBottomBarInset
import com.sukisu.ultra.ui.component.material.SegmentedColumn
import com.sukisu.ultra.ui.component.material.SegmentedListItem
import com.sukisu.ultra.ui.component.material.TonalCard

/**
 * ESP32S3 标签页：硬件侧的连接状态与全部可调参数。
 *
 * 内容是从「设置 → ESP32S3」那个二级页整体搬过来的，改成底部标签页后：
 * - 不再是压栈页面，所以去掉返回按钮和独立 Scaffold，标题写法与设备页一致；
 * - 顺序：未连接卡片 → 休眠提示（仅休眠时出现）→ 查询房间 → 获取频率
 *   → 宿舍电量上限 → 同步电池配色 → 屏幕屏保 → 屏幕亮度 → 氛围灯开关 → 氛围灯亮度（开关关着时隐藏）
 *   → 氛围灯流动（强度 / 周期 / 色彩流动）→ 灯带方向反转
 *   → 屏幕颜色校准（校准固定放最后，它是需要盯着实体屏调的）。
 *
 * 2026-11-06 起固件的取数/休眠策略改了：开机取一次电量后**继续清醒**，
 * 直到 App 连续 2 分钟没有下发任何数据才关 WiFi 休眠（之前是"取到就睡"）。
 * 于是：
 * - 上电后有 2 分钟窗口，改动立即生效；App 在前台时还会每 60s 发一条 ping
 *   把窗口续上，所以"用户还在看界面"期间设备不会睡；
 * - 设备睡下去之后，改动先写 NVS、ack 带 pending；**但只要 App 还在发东西
 *   （心跳/任意指令），固件会重新打开 WiFi 并把这些暂存值提成生效值**，
 *   所以 pending 只是"醒来前那一瞬"的过渡，不再需要用户拔电重插；
 * - 「立即获取一次电量」按钮依然不提供：窗口太短，做出来只会让人以为随时能刷。
 *
 * 所有指令都经 BleManager 下发，未连接时滑块/按钮自动置灰。
 * 亮度与校准以硬件为准：滑块初始值来自固件上报（data 帧 bright / ack 回传的生效值），
 * 松手才下发，避免把拖动过程中的中间值逐帧刷给固件。
 */
@Composable
fun Esp32Screen(onOpenWallpaper: () -> Unit = {}) {
    val bleState by BleManager.connectionState.collectAsState()
    val ack by BleManager.commandAck.collectAsState()
    val hwBright by BleManager.hardwareBrightness.collectAsState()
    val hwPoll by BleManager.hardwarePollInterval.collectAsState()
    val hwCal by BleManager.hardwareCal.collectAsState()
    // 设备自身电池（分压 + ADC），随 data 帧上报；与宿舍电量无关
    val battery by BleManager.batteryData.collectAsState()
    // 固件当前查询的房间（楼栋为原始值，界面只显示楼号）
    val hwRoom by BleManager.hardwareRoom.collectAsState()

    // 乐鑫品牌 logo：与底栏「ESP32S3」用的是同一个 vector drawable。
    // 连接卡片原本是通用的 Memory 芯片图标，换成厂商标之后，"这一整页是那台
    // ESP32 的事"这件事不靠文字也能读出来。Icon 的 tint 会把它染成主题色，
    // 和旁边的图标观感一致（logo 本身是单 path 实心图形，染色后轮廓不变）。
    val espressifIcon = ImageVector.vectorResource(R.drawable.ic_espressif)

    // 亮度以硬件为准：未拿到硬件值前用固件默认值占位
    var brightness by remember { mutableStateOf(BleProtocol.BRIGHTNESS_DEFAULT.toFloat()) }
    var brightnessDragging by remember { mutableStateOf(false) }
    var lastAck by remember { mutableStateOf("") }

    // 屏幕颜色校准滑块（×1000）：未拿到固件回显前用中性值 1000
    var calSat by remember { mutableStateOf(1000f) }
    var calLight by remember { mutableStateOf(1000f) }
    var calGamma by remember { mutableStateOf(1000f) }
    var calDragging by remember { mutableStateOf(false) }

    // 氛围灯亮度（0~100 线性占空比）：App 侧是权威值，存 SharedPreferences。
    // 拖动只改本地，松手才落盘 + 下发 —— 与屏幕亮度同样的节流理由。
    var ambBright by remember { mutableStateOf(Esp32SettingsStore.ambientBright.toFloat()) }
    var ambDragging by remember { mutableStateOf(false) }

    // 流动三参数（强度 / 周期 / 色相）：同样是"拖动只改本地、松手才下发"。
    // 目的是不用为了换个感觉重烧固件 —— 松手那一刻灯就变，肉眼立刻能判断好坏。
    var flowAmp by remember { mutableStateOf(Esp32SettingsStore.ambientFlowAmp.toFloat()) }
    var flowMs by remember { mutableStateOf(Esp32SettingsStore.ambientFlowMs.toFloat()) }
    var flowHue by remember { mutableStateOf(Esp32SettingsStore.ambientHue.toFloat()) }

    // 休眠期间下发的档位只进固件 NVS，固件回显的"当前值"不会跟着变，
    // 这里留一份"我刚选的"，界面才不会看起来点了没反应。
    var stagedPoll by remember { mutableStateOf<Long?>(null) }

    // 宿舍电量上限（度）：纯 App 侧参数，不下发给固件 ——
    // 它只决定「剩余度数 → 百分比」怎么除，固件那边连这个字段都没有。
    //
    // 值本身存在 Esp32SettingsStore（mutableState 支撑），改完界面直接跟着变，
    // 所以这里不需要镜像变量，只要一个"输入框开着没"的开关。
    // 用输入框而不是滑杆：额度是个精确数字（80 / 120 / 200），
    // 滑杆既拖不准又要来回试，直接敲数字最快。
    var capacityDialog by remember { mutableStateOf(false) }

    val connected = bleState == BleConnectionState.CONNECTED
    // 设备已休眠：屏幕还亮着、还显示最后一次电量，但改什么都只能暂存
    val asleep = connected && battery?.asleep == true

    // 用户没在 App 里设过房间时，采纳硬件回显 —— 这样界面显示的是硬件真实值，
    // 而且不会因为"App 有个默认值"就在连接时把硬件配置覆盖掉。
    LaunchedEffect(hwRoom) {
        hwRoom?.let { Esp32SettingsStore.adoptHardwareRoom(it) }
    }

    /** 当前 App 液面颜色：与主页绘制、BLE 下发同一个来源 */
    val liquidColor = BatteryLiquidStyle.liquidColor(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.surfaceContainer,
    )
    val liquidHex = BleProtocol.rgbToHex(liquidColor.toArgb())

    /** 关掉同步时推给固件的颜色（固件自带默认蓝，与 Designer 里 ear2/between 的底色一致） */
    val defaultColorHex = BleProtocol.rgbToHex(BleProtocol.COLOR_DEFAULT)

    // 是否让硬件跟随 App 液面颜色；关掉后硬件保持默认蓝
    val colorSync = Esp32SettingsStore.colorSync

    // 「播放音乐时开启氛围灯」总开关；关着时亮度卡片整张不显示
    val ambientEnabled = Esp32SettingsStore.ambientEnabled

    // 灯带方向（数据链头尾对调）。装反了拨一下，不必重接线也不必改固件常量。
    val ambientReverse = Esp32SettingsStore.ambientReverse

    // 硬件上报的亮度回流到滑块（拖动过程中不打断用户操作）
    LaunchedEffect(hwBright) {
        hwBright?.let { if (!brightnessDragging) brightness = it.toFloat() }
    }

    // 固件回显的校准参数回流到滑块（同上，拖动中不打断）
    LaunchedEffect(hwCal) {
        hwCal?.let {
            if (!calDragging) {
                calSat = it.sat.toFloat()
                calLight = it.light.toFloat()
                calGamma = it.gamma.toFloat()
            }
        }
    }

    // 氛围灯亮度：别的入口（以后可能有）改了 store 也要回流到滑块
    LaunchedEffect(Esp32SettingsStore.ambientBright) {
        if (!ambDragging) ambBright = Esp32SettingsStore.ambientBright.toFloat()
    }

    // 收到指令回执时提示。
    // pending = 指令先写进了固件 NVS（此刻设备还在休眠），唤醒后固件会把暂存值提上来。
    LaunchedEffect(ack) {
        ack?.let {
            // 心跳回执每 60 秒一条，绝不能弹提示 —— 否则设置页会一直闪
            if (it.action == BleProtocol.ACTION_PING) return@let
            lastAck = when {
                it.pending ->
                    "⏳ ${it.action} 已暂存，设备唤醒后自动生效" +
                        if (it.msg.isNotEmpty()) "（${it.msg}）" else ""
                it.ok ->
                    "✓ ${it.action} 已执行" + if (it.msg.isNotEmpty()) "（${it.msg}）" else ""
                else ->
                    "✗ ${it.action} 失败" + if (it.msg.isNotEmpty()) ": ${it.msg}" else ""
            }
        }
    }

    // 固件回显追上了刚选的档位（上电/重连后），暂存标记就没用了
    LaunchedEffect(hwPoll) {
        if (stagedPoll != null && hwPoll == stagedPoll) stagedPoll = null
    }

    /** 把三个滑块（其余通道保持固件当前值）一起下发 */
    fun pushCal(sat: Float, light: Float, gamma: Float) {
        if (!connected) return
        BleManager.sendCal(
            ScreenCal(
                sat = sat.toInt(),
                light = light.toInt(),
                gamma = gamma.toInt(),
                gainR = hwCal?.gainR ?: 1000,
                gainG = hwCal?.gainG ?: 1000,
                gainB = hwCal?.gainB ?: 1000,
            ),
        )
    }

    /** 切换「同步电池配色」：落盘 + 已连接时立刻下发对应颜色（开→液面色，关→固件默认白） */
    fun applyColorSync(on: Boolean) {
        Esp32SettingsStore.setColorSync(on)
        if (!connected) return
        BleManager.sendCommand(
            BleProtocol.ACTION_COLOR,
            if (on) liquidHex else defaultColorHex,
        )
    }

    /** 切换「播放音乐时开启氛围灯」：落盘 + 已连接时立刻下发（关→0，开→记住的亮度） */
    fun applyAmbientEnabled(on: Boolean) {
        Esp32SettingsStore.setAmbientEnabled(on)
        // 亮度被拖到过 0，再打开开关时不能推 0 —— 否则界面显示"开"，灯还是黑的，
        // 用户会以为开关坏了。这里回落到默认亮度，并把滑块一起拉上来。
        if (on && Esp32SettingsStore.ambientBright <= 0) {
            Esp32SettingsStore.setAmbientBright(BleProtocol.AMBIENT_BRIGHT_DEFAULT)
            ambBright = BleProtocol.AMBIENT_BRIGHT_DEFAULT.toFloat()
        }
        if (!connected) return
        BleManager.sendCommand(
            BleProtocol.ACTION_AMBIENT_BRIGHT,
            Esp32SettingsStore.ambientEffectiveBright,
        )
    }

    /** 切换灯带方向：落盘 + 已连接时立刻下发（下一帧灯带就换向） */
    fun applyAmbientReverse(rev: Boolean) {
        Esp32SettingsStore.setAmbientReverse(rev)
        if (!connected) return
        BleManager.sendCommand(BleProtocol.ACTION_AMBIENT_REVERSE, if (rev) 1 else 0)
    }

    /** 下发一条流动参数。值已经由调用方落盘，这里只管发。 */
    fun pushAmbientTune(action: String, value: Int) {
        if (!connected) return
        BleManager.sendCommand(action, value)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 页标题：与设备页/主页保持同一写法
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = "ESP32S3",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            // 最近一次指令回执：暂存类指令必须让用户看见「重新上电才生效」，
            // 否则拖着滑块、屏幕却没反应，会被当成坏了。
            if (lastAck.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = lastAck,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (lastAck.startsWith("✗")) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            // 浮岛底栏盖在内容上，列表底部要让出它的高度，最后一张卡片才不会被挡
            contentPadding = PaddingValues(
                bottom = LocalBottomBarInset.current + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            // ① 连接状态卡片
            item {
                SegmentedColumn(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    content = listOf(
                        {
                            SegmentedListItem(
                                onClick = { },
                                headlineContent = {
                                    Text(if (connected) "已连接" else "未连接")
                                },
                                leadingContent = {
                                    Icon(espressifIcon, if (connected) "已连接" else "未连接")
                                },
                                trailingContent = {
                                    // 设备自身电池（分压 + ADC），是数据不是说明，保留
                                    if (connected && battery?.vbatMv != null) {
                                        Text(
                                            deviceBatteryLabel(battery, withHint = false),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                },
                            )
                        },
                    ),
                )
            }

            // ② 休眠提示：App 连续 2 分钟没下发数据（且已退出前台）后出现。
            //    屏幕仍然亮着（显示最后一次读数），但设备不再联网，任何改动都只能
            //    写进 NVS，重新上电才会应用 —— 这条提示就是唯一能让用户明白
            //    「为什么我改了屏幕没变」的地方。
            if (asleep) {
                item {
                    TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                Icons.Rounded.Bedtime,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "设备已休眠",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "App 已 ${BleProtocol.SLEEP_IDLE_MS / 1000} 秒没有下发数据，" +
                                        "设备关闭 WiFi 省电，屏幕保持最后一次读数。" +
                                        "继续操作会自动唤醒它，唤醒前的改动先暂存、醒来即生效。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // ③ 查询房间：楼栋 / 编号 / 房间号。休眠后改动只存 NVS，下次上电取数才用新房间
            item {
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    RoomSettingCard(
                        room = Esp32SettingsStore.room,
                        // 未连接时没有硬件值可比，状态显示"未同步"
                        hardware = if (connected) hwRoom else null,
                        enabled = connected,
                        onApply = { cfg ->
                            // 先存本地（未连接时下次连上自动补发），再尝试下发
                            Esp32SettingsStore.setRoom(cfg)
                            if (connected) BleManager.sendRoom(cfg)
                        },
                    )
                }
            }

            // ④ 获取频率：设备是"开机取一次"，所以这个设置只在下次上电时起作用
            item {
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    // 不再套一层 16dp 内边距：那会让这一行比页内其他行矮一截又瘦一圈
                    PollIntervalPicker(
                        // 休眠时固件不会更新"当前值"，用本地暂存值兜住，避免点了没反应
                        selectedMs = stagedPoll ?: hwPoll,
                        enabled = connected,
                        onSelect = { ms ->
                            stagedPoll = ms
                            BleManager.sendCommand(BleProtocol.ACTION_POLL_INTERVAL, ms)
                        },
                    )
                }
            }

            // ④b 宿舍电量上限：只影响「剩余度数 → 百分比」这一步换算，不下发给固件。
            //    放在获取频率之后，因为它跟"数据怎么读"是一组，跟屏幕/灯效无关。
            //    未连接也能改：这是纯 App 侧参数，改完主页立刻按新上限重算。
            //    整页统一"单行、无副标题"：这一行也不带任何说明文字。
            item {
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    OptionRow(
                        title = "宿舍电量上限",
                        icon = Icons.Rounded.BatteryChargingFull,
                        onClick = { capacityDialog = true },
                        trailing = {
                            Text(
                                "${Esp32SettingsStore.dormCapacityKwh.toInt()} 度",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
            }

            // ⑤ 电池配色：只留一个开关，控制"要不要让硬件跟随 App 液面颜色"
            //    关掉后校准面板会隐藏，但这里不再写说明文字 —— 整页统一单行、同高
            item {
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    OptionRow(
                        title = "同步电池配色",
                        icon = Icons.Rounded.Palette,
                        onClick = { applyColorSync(!colorSync) },
                        trailing = {
                            Switch(
                                checked = colorSync,
                                onCheckedChange = { on -> applyColorSync(on) },
                            )
                        },
                    )
                }
            }

            // ⑥ 屏幕屏保：自定义静态图/动图在 172×320 屏上的位置与大小。
            //    格式由文件本身决定（选完自动识别），所以这里不再区分"静态/动态"两个入口。
            //    原先的说明文字已去掉：同一张页面里其他行都是单行 56dp，只有它带副标题会凸出来。
            item {
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    OptionRow(
                        title = "屏幕屏保",
                        icon = Icons.Rounded.Wallpaper,
                        onClick = onOpenWallpaper,
                        trailing = {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
            }

            // ⑦ 屏幕亮度
            item {
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.BrightnessMedium,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "屏幕亮度",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                "${brightness.toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Slider(
                            value = brightness,
                            onValueChange = {
                                brightnessDragging = true
                                brightness = it
                            },
                            onValueChangeFinished = {
                                brightnessDragging = false
                                if (connected) {
                                    BleManager.sendCommand(
                                        BleProtocol.ACTION_BRIGHTNESS,
                                        brightness.toInt(),
                                    )
                                }
                            },
                            valueRange = BleProtocol.BRIGHTNESS_MIN.toFloat()..BleProtocol.BRIGHTNESS_MAX.toFloat(),
                            enabled = connected,
                        )
                    }
                }
            }

            // ⑦b 氛围灯总开关：设备下方那 6 颗 WS2812 要不要在媒体页亮。
            //     关掉后 ⑦c 整张隐藏 —— 没有亮度可调的时候留一条只会让人以为它能调。
            //     实现是下发亮度 0（固件收 0 补一帧全黑后停发），不需要新协议指令。
            item {
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    OptionRow(
                        title = "播放音乐时开启氛围灯",
                        icon = Icons.Rounded.MusicNote,
                        onClick = { applyAmbientEnabled(!ambientEnabled) },
                        trailing = {
                            Switch(
                                checked = ambientEnabled,
                                onCheckedChange = { on -> applyAmbientEnabled(on) },
                            )
                        },
                    )
                }
            }

            // ⑦c 氛围灯亮度：媒体页时屏幕下方那 6 颗 WS2812 的整体占空比。
            //     和上面的屏幕亮度是两套东西（LEDC 背光 vs RMT 灯带），互不影响。
            //     0 = 关灯：固件会补一帧全黑然后停手，不再占 CPU。
            if (ambientEnabled) item {
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Lightbulb,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "氛围灯亮度",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                if (ambBright < 1f) "关" else "${ambBright.toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Slider(
                            value = ambBright,
                            onValueChange = {
                                ambDragging = true
                                ambBright = it
                            },
                            onValueChangeFinished = {
                                ambDragging = false
                                val v = ambBright.toInt()
                                // 先落本地（没连设备时也要记住），连上了再下发
                                Esp32SettingsStore.setAmbientBright(v)
                                if (connected) {
                                    BleManager.sendCommand(
                                        BleProtocol.ACTION_AMBIENT_BRIGHT,
                                        v,
                                    )
                                }
                            },
                            valueRange = BleProtocol.AMBIENT_BRIGHT_MIN.toFloat()..BleProtocol.AMBIENT_BRIGHT_MAX.toFloat(),
                            enabled = connected,
                        )
                    }
                }
            }

            // ⑦d 氛围灯流动：决定"光怎么走"的三个参数。
            //     合成一张卡（不是三张）是因为它们描述的是同一件事，
            //     排布照抄上面的「屏幕颜色校准」：卡头 + 三行滑块 + 右侧实时值。
            //     目的就是不用为了换个感觉重烧固件 —— 松手那一刻灯就变。
            if (ambientEnabled) item {
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "氛围灯流动",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(Modifier.weight(1f))
                            // 强度为 0 时整条灯是死的纯色，标题右侧直接说明，
                            // 免得用户以为滑块坏了
                            Text(
                                if (flowAmp < 1f) "静止" else "流动中",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        Spacer(Modifier.height(12.dp))
                        CalSlider(
                            label = "强度",
                            value = flowAmp,
                            range = BleProtocol.AMBIENT_FLOW_AMP_MIN.toFloat()..
                                BleProtocol.AMBIENT_FLOW_AMP_MAX.toFloat(),
                            steps = BleProtocol.AMBIENT_FLOW_AMP_MAX -
                                BleProtocol.AMBIENT_FLOW_AMP_MIN - 1,
                            valueText = if (flowAmp < 1f) "静止" else "${flowAmp.toInt()}%",
                            enabled = connected,
                            onValueChange = { flowAmp = it },
                            onFinished = {
                                // +0.5 四舍五入：滑块给的是 24.000002 / 23.999998 这种
                                // 浮点值，直接 toInt() 会差一格，回读时滑块看起来会自己跳
                                val v = (flowAmp + 0.5f).toInt()
                                Esp32SettingsStore.setAmbientFlowAmp(v)
                                pushAmbientTune(BleProtocol.ACTION_AMBIENT_FLOW_AMP, v)
                            },
                        )
                        CalSlider(
                            label = "周期",
                            value = flowMs,
                            range = BleProtocol.AMBIENT_FLOW_MS_MIN.toFloat()..
                                BleProtocol.AMBIENT_FLOW_MS_MAX.toFloat(),
                            // 100ms 一档：(6000-1500)/100 - 1 = 44 个中间点
                            steps = (BleProtocol.AMBIENT_FLOW_MS_MAX -
                                BleProtocol.AMBIENT_FLOW_MS_MIN) / 100 - 1,
                            valueText = String.format(
                                java.util.Locale.US, "%.1f s", flowMs / 1000f,
                            ),
                            enabled = connected,
                            onValueChange = { flowMs = it },
                            onFinished = {
                                // 取整到 100ms：滑块本来就是 100ms 一档，
                                // 但浮点转换可能带出 3699.999，固件存进 NVS 后
                                // 回读会和滑块的档位对不上
                                val v = ((flowMs + 50f) / 100f).toInt() * 100
                                Esp32SettingsStore.setAmbientFlowMs(v)
                                pushAmbientTune(BleProtocol.ACTION_AMBIENT_FLOW_MS, v)
                            },
                        )
                        CalSlider(
                            label = "色彩流动",
                            value = flowHue,
                            range = BleProtocol.AMBIENT_HUE_MIN.toFloat()..
                                BleProtocol.AMBIENT_HUE_MAX.toFloat(),
                            steps = BleProtocol.AMBIENT_HUE_MAX - BleProtocol.AMBIENT_HUE_MIN - 1,
                            valueText = if (flowHue < 1f) "不变色" else "±${flowHue.toInt()}°",
                            enabled = connected,
                            onValueChange = { flowHue = it },
                            onFinished = {
                                val v = (flowHue + 0.5f).toInt()
                                Esp32SettingsStore.setAmbientHue(v)
                                pushAmbientTune(BleProtocol.ACTION_AMBIENT_HUE, v)
                            },
                        )
                    }
                }
            }

            // ⑦e 灯带方向：数据链头尾和屏幕左右对调。
            //     装反的表现是"颜色左右镜像"（封面左侧的暖色跑到灯带右端），
            //     拨一下就好，不用重新接线、也不用改固件常量再烧一次。
            if (ambientEnabled) item {
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    OptionRow(
                        title = "灯带方向反转",
                        icon = Icons.Rounded.SwapHoriz,
                        onClick = { applyAmbientReverse(!ambientReverse) },
                        trailing = {
                            Switch(
                                checked = ambientReverse,
                                onCheckedChange = { applyAmbientReverse(it) },
                            )
                        },
                    )
                }
            }

            // ⑧ 屏幕颜色校准：让同一串 sRGB 值在这块面板上看起来和手机上一致
            //    放最后，因为它必须盯着实体屏、边滑边看才能调准。
            //    只在「同步电池配色」打开时出现：校正是为了让 App 传来的那个颜色
            //    在实体屏上不偏色；关掉同步后硬件回到固件自带默认色，这组滑块
            //    没有可对照的对象，留着只会让人以为它还在起作用。
            if (colorSync) item {
                TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "屏幕颜色校准",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                when {
                                    hwCal == null -> "未同步"
                                    hwCal!!.isNeutral -> "基准"
                                    else -> "已校准"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        // 对比样本：主页电池的迷你版（满电、无波浪），
                        // 滑动下面三个滑块时拿它和实体屏幕上的液柱对照
                        Spacer(Modifier.height(14.dp))
                        MiniBatteryPreview(
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        )

                        Spacer(Modifier.height(10.dp))
                        CalSlider(
                            label = "饱和度",
                            value = calSat,
                            range = 800f..1200f,
                            steps = 39,           // 每档 10（即 1%）
                            enabled = connected,
                            onValueChange = { calDragging = true; calSat = it },
                            onFinished = {
                                calDragging = false
                                pushCal(calSat, calLight, calGamma)
                            },
                        )
                        CalSlider(
                            label = "明度",
                            value = calLight,
                            range = 900f..1100f,
                            steps = 39,           // 每档 5（即 0.5%）
                            enabled = connected,
                            onValueChange = { calDragging = true; calLight = it },
                            onFinished = {
                                calDragging = false
                                pushCal(calSat, calLight, calGamma)
                            },
                        )
                        CalSlider(
                            label = "伽马",
                            value = calGamma,
                            range = 850f..1150f,
                            steps = 29,           // 每档 10
                            enabled = connected,
                            onValueChange = { calDragging = true; calGamma = it },
                            onFinished = {
                                calDragging = false
                                pushCal(calSat, calLight, calGamma)
                            },
                        )

                        Spacer(Modifier.height(4.dp))
                        FilledTonalButton(
                            onClick = {
                                calSat = 1000f
                                calLight = 1000f
                                calGamma = 1000f
                                pushCal(1000f, 1000f, 1000f)
                            },
                            enabled = connected,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("恢复基准")
                        }
                    }
                }
            }
            // 底部留白：列表最后一项不要贴着底栏
            item {
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // 容量上限的输入框：确认后落盘 + 立刻按新上限重算百分比（不等设备下次上报）
    if (capacityDialog) {
        NumberInputDialog(
            title = "宿舍电量上限",
            label = "度数",
            initial = Esp32SettingsStore.dormCapacityKwh.toInt(),
            range = BleProtocol.DORM_CAPACITY_MIN_KWH.toInt()..BleProtocol.DORM_CAPACITY_MAX_KWH.toInt(),
            maxDigits = 3,
            onDismiss = { capacityDialog = false },
            onConfirm = { value ->
                capacityDialog = false
                Esp32SettingsStore.setDormCapacityKwh(value.toFloat())
                // 已连接就同步给固件：设备屏幕上那个百分比是按它自己的容量算的，
                // 不同步的话会出现"App 45% / 屏幕 100%"这种对不上的情况。
                if (connected) BleManager.sendDormCapacity(value.toFloat())
                // 百分比是收到 data 帧时才算的，而固件一小时才拉一次数 ——
                // 不主动重算，用户会以为"改了没反应"。
                BleManager.recalcDormPercent()
            },
        )
    }
}

/**
 * 一行"标题 + 数值 + 滑块"，供屏幕颜色校准与氛围灯流动参数共用（无说明文字）。
 *
 * 拖动过程中只改本地值（onValueChange），松手才下发（onFinished）——
 * 与亮度滑块一致：BLE 单包写入有节流，逐帧下发会把写队列塞满，
 * 而且固件那边每次都要重算整条映射管线。
 *
 * @param valueText 右侧显示什么。不传则按校准的老约定显示 `value/10` 的百分比
 *                  （1000 → 100%）；流动参数传自己的单位（%、秒、度）。
 */
@Composable
private fun CalSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onFinished: () -> Unit,
    valueText: String? = null,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            Text(
                valueText ?: String.format(java.util.Locale.US, "%.0f%%", value / 10f),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onFinished,
            valueRange = range,
            steps = steps,
            enabled = enabled,
        )
        Spacer(Modifier.height(8.dp))
    }
}
