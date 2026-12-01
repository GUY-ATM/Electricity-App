# 软件端 ↔ 硬件端通信情况报告

| 项目 | 内容 |
|---|---|
| 报告日期 | 2026-10-23 |
| 软件端 | 本仓库 `app/`（Kotlin + Compose，versionName 1.0，minSdk 33 / targetSdk 37） |
| 硬件端 | ESP32-S3 固件工程（Arduino core 3.3.12，LVGL 9 + TFT_eSPI；未随本仓库发布） |
| 协议文档 | `docs/BLE_PROTOCOL.md` |
| 核对方式 | 逐文件静态比对（UUID / MTU / 帧字段 / action / 边界钳制 / 生命周期）+ App 端 `compileDebugKotlin` 编译通过 |
| 实机联调 | **未执行**（固件由用户自行烧录），结论中已区分「静态一致」与「待实机确认」 |

---

## 1. 结论摘要

**协议层已完全对齐，链路具备可用性。** 两端在服务/特征 UUID、MTU、帧结构、action 命名、数值钳制范围、亮度回读机制上逐项一致，不存在此前那类"能连上但收不到数据"的结构性缺陷。

四个通道（扫描 → 连接 → 数据上报 → 指令下发）全部打通，其中最容易出错的两个点已专门处理：

1. **首帧延迟**：固件缓存最近一帧，连接后立即补发，并每 5 s 重推，不依赖 60 s 轮询周期。
2. **亮度闭环**：亮度以硬件为唯一权威，App 只发指令、只回读，不再自说自话地维护一个本地值。

需要实机确认或仍有改进空间的项共 **7 条**，见第 6 节；其中「扫描未按广播名过滤」和「无配对/无鉴权」影响体验与安全，但不阻断通信。

---

## 2. 链路组成与数据流

```
        ┌──────────────┐   WiFi/HTTPS POST   ┌────────────────┐
        │  后端电量接口 │ ◄────────────────── │                │
        │ 第三方电量接口│                     │   ESP32-S3     │
        └──────────────┘                     │  ┌──────────┐  │
                                             │  │battery_  │  │
                                             │  │data.cpp  │  │
                                             │  └────┬─────┘  │
                                             │       │ 回调   │
                                             │  ┌────▼─────┐  │
                                             │  │ble_bridge│  │
                                             │  └────┬─────┘  │
                                             └───────┼────────┘
                                                     │ BLE GATT
                                    ┌────────────────┼────────────────┐
                                    │ notify 0xB471  │ write 0xB472   │
                                    │ notify 0xB473  │                │
                              ┌─────▼────────────────▼─────┐          │
                              │      Android App           │          │
                              │  BleManager (单例/StateFlow)│          │
                              └────────────────────────────┘          │
```

**一次完整交互的时序**

1. 固件上电 → WiFi 连接 → 每 60 s（可调）POST 拉取电量 → 解析 → 回调 → 缓存快照。
2. App 进入设备页 → 申请 `BLUETOOTH_SCAN/CONNECT` → 扫描 10 s → 列出设备。
3. 点击设备 → `connectGatt` → `onConnectionStateChange(CONNECTED)` → `requestMtu(185)`。
4. `onMtuChanged` → `discoverServices()` → 校验 3 个特征齐全 → 订阅 0xB471 / 0xB473 → 置 `CONNECTED`。
5. 固件 `onConnect` 置 `g_push_pending` → `ble_bridge_tick()` 补发缓存帧；此后每 5 s 重推，WiFi 拿到新数据时立即推。
6. App 解 `data` 帧 → 更新 `batteryData` / `hardwareBrightness` → 主页与设备页展示。
7. App 调亮度/频率 → 写 `cmd` 帧 → 固件执行 → 回 `ack`（`msg` 带实际生效值）→ App 校正 UI。

---

## 3. 协议对齐核对

### 3.1 GATT 定义

| 项 | 软件端 `BleProtocol.kt` | 硬件端 `ble_bridge.h` | 结果 |
|---|---|---|---|
| 服务 | `0000B470-0000-1000-8000-00805F9B34FB` | 同（小写形式） | 一致 |
| 电量数据 | `0xB471` READ \| NOTIFY | `PROPERTY_READ \| PROPERTY_NOTIFY` + BLE2902 | 一致 |
| 控制指令 | `0xB472` WRITE | `PROPERTY_WRITE` | 一致 |
| 指令应答 | `0xB473` NOTIFY | `PROPERTY_NOTIFY` + BLE2902 | 一致 |
| 广播名 | 前缀常量 `"BATT"` | `"BATT-ESP32"` | 名称匹配，但 App 未启用过滤（见 6.1） |
| MTU | `requestMtu(185)` | `BLEDevice::setMTU(185)` | 一致 |

> UUID 采用标准 16 bit 短号嵌入 base UUID 的写法，首段补足 8 位十六进制，`UUID.fromString` 不会抛异常。此前 `0000BATT-…`（含非 hex 字符 `t`）与 `"0000"+长串` 两种非法拼法已彻底清除。

### 3.2 电量数据帧（0xB471）

| 字段 | 固件发送 | App 解析 | 结果 |
|---|---|---|---|
| `type` | `"data"` | 必须等于 `"data"`，否则丢弃 | 一致 |
| `kwh` | `g_last_battery.kwh`（剩余度数） | `optDouble("kwh")` | 一致 |
| `percent` | `g_last_battery.percent` | `optDouble("percent")` | 一致 |
| `days` | `g_last_battery.days` | `optInt("days")` | 一致 |
| `bright` | `g_brightness`（当前背光 0~100） | `optInt("bright", -1)`，落在 0~100 才采纳 | 一致 |
| `ts` | `millis()`（非 Unix 时间） | `optLong`，仅记录 | 语义已在文档标注 |

推送策略：连接后立即补发 1 帧 + 每 5 s 重推 + 新数据即时推。

### 3.3 控制指令帧（0xB472）

| action | App 下发值 | 固件处理 | 钳制 | 结果 |
|---|---|---|---|---|
| `brightness` | `Int` 0~100 | `atoi` → 0~100 → `g_brightness` → 背光回调 | 0~100 | 一致 |
| `poll_interval` | `Long` 毫秒 | `atol` → 1000~3600000 → `battery_data_set_poll_interval()` | 1 s ~ 1 h | 一致 |
| `fetch_now` | 无值 | 回调 `battery_data_fetch_now()`（非阻塞排队） | — | 一致 |
| `api_param` | **已删除** | **已删除**（未知 action 回 `ok:false`） | — | 两侧同步废弃 |

帧格式 `{"type":"cmd","action":...,"value":...}` 两端一致；固件同时兼容 `param` 对象与 `action=value` 纯文本兜底。

### 3.4 指令应答帧（0xB473）

| 字段 | 固件 | App | 结果 |
|---|---|---|---|
| `type` | `"ack"` | 必须等于 `"ack"` | 一致 |
| `action` | 原样回显 | 用于匹配 | 一致 |
| `ok` | `bool` | `optBoolean` | 一致 |
| `msg` | `brightness` / `poll_interval` 回传实际生效值 | 亮度取 `msg.toIntOrNull()` 校正滑块 | 闭环成立 |

---

## 4. 逐段核对结果

| # | 环节 | 实现要点 | 状态 |
|---|---|---|---|
| 1 | 权限声明 | Manifest 声明 `BLUETOOTH_SCAN`（`neverForLocation`）、`BLUETOOTH_CONNECT`、`BLUETOOTH(_ADMIN)`（≤API 30）、`uses-feature ble required` | 通过 |
| 2 | 运行时权限 | 进入设备页自动申请，未授权显示引导页 | 通过 |
| 3 | 蓝牙开关 | 未开启时显示开启提示，不再进"永远扫描中" | 通过 |
| 4 | 扫描 | 跟随页面可见性、**单次 8 s 窗口（不自动续扫）**、结束后按 RSSI 排序取前 7 一次性呈现、冻结结果直到用户重扫、回调计数与错误码诊断、`BATT` 前缀置顶 | 通过 |
| 5 | 连接 | `TRANSPORT_LE`、先关旧连接、补写 `_connectedDevice` 供 UI 显示 | 通过 |
| 6 | MTU | 先 `requestMtu(185)`，`onMtuChanged` 里再发现服务；请求失败则直接发现 | 通过 |
| 7 | 服务发现 | 校验服务 + 3 特征齐全，缺一即回退 DISCONNECTED，不"假连上" | 通过 |
| 8 | 通知订阅 | `setCharacteristicNotification` + `writeDescriptor(CCCD, ENABLE)` | 通过（写入结果未校验，见 6.5） |
| 9 | 回调兼容 | 提供 API 33 三参 `onCharacteristicChanged` 重载 + 旧两参兜底 | 通过 |
| 10 | 数据解析 | 按特征 UUID 分发；`try/catch` 包裹，坏帧只记日志不崩溃 | 通过 |
| 11 | 数据展示 | `batteryData` 经 `DeviceConnectionStore` 同步到主页；设备页显示度数/百分比/天数 | 通过 |
| 12 | 写指令 | `writeCharacteristic(ch, bytes, WRITE_TYPE_DEFAULT)` 返回 `BluetoothStatusCodes`，`SUCCESS` 视为已受理 | 通过 |
| 13 | 亮度闭环 | 固件 LEDC 实调 → data 帧 `bright` + ack `msg` 双路回读；App 松手才下发、拖动中不回灌 | 通过 |
| 14 | 频率联动 | 固件把 `poll_interval` 真正传给 `battery_data`，轮询间隔立即生效 | 通过 |
| 15 | 立即拉取 | App 写 `fetch_now` → 固件排队 HTTPS → 结果走数据回调再 notify | 通过 |
| 16 | 断连处理 | 固件重新广播；App 清空电量/亮度状态并回 DISCONNECTED | 通过（无自动重连，见 6.4） |

---

## 5. 已修复的阻断缺陷（本轮及此前）

| 缺陷 | 根因 | 修复 |
|---|---|---|
| 服务发现崩溃 / 连不上 | UUID 首段非 8 位十六进制、含非 hex 字符，`UUID.fromString` 抛异常；两端特征段长度还不同 | 统一 `uuid16(0xB470..B473)` 与合法 128 bit 字符串 |
| 数据帧被截断 | 默认 MTU 23 → notify 载荷仅 20 字节，帧约 60~80 字节 | 双端协商 185 |
| Android 13+ 收不到通知 | 只用废弃的两参 `onCharacteristicChanged` | 补三参重载 |
| 连上后长时间无数据 | 固件不缓存，数据早于连接产生；App 又要等一个轮询周期 | 缓存快照 + 连接补发 + 5 s 重推 |
| 亮度调节完全无效 | `TFT_eSPI::init()` 对 `TFT_BL(39)` 做 `pinMode+digitalWrite`，把 GPIO 从 LEDC 路由上解绑，`ledcWrite` 只改寄存器 | 初始化顺序改为 `拉低 → tft.init() → ledcDetach+ledcAttach → 灭 → 首帧后点亮` |
| 写入返回值类型错误 | 三参 `writeCharacteristic` 返回 `Int` 而非 `Boolean` | 改为 `status == BluetoothStatusCodes.SUCCESS` |
| 亮度/频率"设置不生效" | 固件只存值不落地；App 也无回读 | 固件真正驱动 PWM / 改轮询；ack 回传生效值 |

---

## 6. 现存风险与建议

### 6.1 扫描未按广播名过滤（体验，低风险）
`BleProtocol.DEVICE_NAME_PREFIX = "BATT"` 目前**只用于置顶**，没有硬过滤——列表里仍会出现附近的耳机、手环。这是刻意的：硬过滤会把广播名丢失的机型挡在门外。
建议：后续可加一个"只看 ESP32"开关，默认关闭。

> 2026-10-23 补充：真机实测"扫不到任何设备"，已定位并修复扫描生命周期缺陷——
> 原实现把扫描绑在 `LaunchedEffect(Unit)`，而 pager 预组合了全部页面，
> 等于 App 一启动就扫、10 秒后就停，用户切到设备页时扫描早已结束。
>
> 同日再调整交互模型：改为**单次扫描 + 结果冻结**——点进页面扫 8 秒（仅首次自动），
> 结束后按信号强度排序、非目标设备只保留最强 7 个，一次性呈现；之后列表不再变化，
> 想更新必须点「重新扫描」。这样既没有实时刷新造成的卡顿，也不会出现"列表一直在跳、选不中"的问题。
>
> 扫不到时仍会展示「扫描回调次数 / 系统错误码 / 位置信息开关」诊断，用于区分
> "系统没回广播" 与 "目标没在广播"。

### 6.2 无配对、无鉴权（安全，中风险）
GATT 明文未加密，附近任何手机连上即可写 `brightness`、`poll_interval`。当前场景（宿舍、单人）可接受。
建议：如需收紧，可在固件 `onConnect` 校验对端地址白名单，或改用 Just Works 配对 + 加密特征。

### 6.3 亮度不持久（体验，低风险）
亮度只存在固件 RAM（`g_brightness`，默认 100），断电重启回到 100%。
建议：需要记忆就用 NVS（`Preferences`）存一次，开机 `backlight_set()` 时读回。

### 6.4 无自动重连（体验，低风险）
非主动断开后 App 只回到 DISCONNECTED，需用户重进页面/点重新扫描。固件侧是"断开立即 `startAdvertising()`"，极端情况下可能因广播间隔太短被系统限流。
建议：App 侧对"意外断开"做 1~2 次带退避的自动重连；固件侧在 `onDisconnect` 后延时 300~500 ms 再广播更稳。

### 6.5 CCCD 写入结果未校验（健壮性，低风险）
`writeDescriptor(...)` 的返回与 `onDescriptorWrite` 回调都没跟踪，直接置 CONNECTED。若系统偶发丢包，会出现"已连接但收不到 notify"。
建议：以 `onDescriptorWrite` 成功作为"就绪"信号；短期可依赖固件 5 s 重推自愈。

### 6.6 百分比与天数是固件估算（数据准确性，提示）
接口只保证 `quantity`（度，且是**字符串** `"14.72"`），没有 `percent`。固件按宿舍容量上限换算：
`percent = quantity / BATTERY_CAPACITY_KWH * 100`（当前 **80 度**上限，超过按 100% 处理），
`days = quantity / 5`（按日均 5 度估算）。这两个值随实际用电习惯漂移，App 展示时应理解为"参考值"。
建议：容量上限已在 `battery_data.h` 里做成宏，换宿舍/换表只需改一处；天数若需要更准，可改为按近 7 天日均计算。

### 6.7 固件双副本（工程风险，中）
固件源码与编译用的副本是两份，本次已全量同步，但后续改动容易只改一处。
建议：用目录符号链接或 `mklink /J` 把 sketchbook 副本指向真实目录，消除手工同步。

---

## 7. 验证结论

| 层次 | 结论 |
|---|---|
| 协议一致性 | **通过** —— 3 类报文、7 个常量、3 个 action、全部边界值两端逐项对齐 |
| 编译 | **通过** —— App `:app:compileDebugKotlin` BUILD SUCCESSFUL；固件由用户自行编译 |
| 静态链路 | **通** —— 无"缺特征/缺订阅/缺补发/参数不落地"类断点 |
| 实机 | **待确认** —— 需烧录后按第 8 节自测 |

---

## 8. 实机自测清单

**固件串口（115200）应依次看到**

```
battery_ino start (ESP32-S3, BL=GPIO39)
[bl] LEDC 已接管 GPIO39 (20000Hz, 8bit)
UI loaded, screen 172x320
[battery] WiFi 已连接 / 拉取成功 ...
[ble] BLE 服务已启动，广播中...
[ble] 手机已连接
[ble] 设置亮度: 40%          ← App 拖滑块后
```

若出现 `[bl] ledcAttach(GPIO39) 失败` → 引脚被占用，亮度会退化为开关控制。

**App 通信日志（关于页 → 通信日志）应依次看到**

```
开始扫描… → 发现设备: BATT-ESP32 (xx:xx) RSSI=-55
GATT 已连接，协商 MTU… → MTU = 185 (status=0)
服务就绪，已订阅通知
收到电量: 128.5 度 / 25.0% / 3 天 / 背光 100%
指令回执: CommandAck(action=brightness, ok=true, msg=40)
```

**用例**

| # | 操作 | 期望 |
|---|---|---|
| 1 | 冷启动 App 进设备页 | 10 s 内出现 BATT-ESP32 |
| 2 | 连接 | 5 s 内出电量（不依赖 60 s 轮询） |
| 3 | 亮度拉 30% | 屏幕变暗，日志 `msg=30`，滑块停在 30 |
| 4 | 亮度拉 100% 再断开重连 | 重连后 data 帧 `bright=100`，滑块同步到 100 |
| 5 | 频率设 5000 ms | 固件日志 `设置获取间隔: 5000 ms`，data 帧刷新变快 |
| 6 | 点"立即获取一次电量" | 固件立刻 POST，App 数秒内收到新数据 |
| 7 | 关 ESP32 电源 | App 回"未连接"，不崩溃、不卡死 |
| 8 | 重开 ESP32 | 需手动重新扫描（当前无自动重连） |

---

## 9. 文件索引

| 角色 | 路径 |
|---|---|
| 协议常量（App） | `app/src/main/java/com/electry/myapplication/ble/BleProtocol.kt` |
| 连接/收发/解析（App） | `app/src/main/java/com/electry/myapplication/ble/BleManager.kt` |
| 设备页与控制卡片 | `app/.../ui/DevicesScreen.kt` |
| ESP32 设置页 | `app/.../ui/Esp32SettingsScreen.kt` |
| 协议文档 | `docs/BLE_PROTOCOL.md` |
| GATT/帧实现（固件） | `battery_ino/src/ble_bridge.h` / `ble_bridge.cpp` |
| 电量采集（固件） | `battery_ino/src/battery_data.h` / `battery_data.cpp` |
| 背光 PWM 与总装（固件） | `battery_ino/battery_ino.ino` |
