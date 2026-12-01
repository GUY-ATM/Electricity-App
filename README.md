<p align="center">
  <img src=".github/assets/banner.png" alt="媒体中转、主页电池液面与媒体播放三机位" width="100%">
</p>

<p align="center">
  <img src=".github/assets/shot-media.png" alt="媒体中转与主页" width="24%">
  <img src=".github/assets/shot-device.png" alt="设备信息与主页" width="24%">
  <img src=".github/assets/shot-esp32.png" alt="ESP32S3 摆件设置与媒体" width="24%">
  <img src=".github/assets/shot-settings.png" alt="设置页与主页" width="24%">
</p>

<h1 align="center">🔌 宿舍电量</h1>

<p align="center">
  把宿舍剩余电量做成一颗能摸得到的电池 —— 手机看数据，桌面摆件看液面<br>
  App ⇄ 蓝牙 ⇄ ESP32-S3 ⇄ 宿舍电量接口，全程不需要登录第三方小程序
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/github/license/GUY-ATM/Electricity-App?style=for-the-badge&color=2ecc71" alt="开源协议"></a>
  <a href="https://github.com/GUY-ATM/Electricity-App/releases/latest"><img src="https://img.shields.io/github/v/release/GUY-ATM/Electricity-App?style=for-the-badge&color=ff6b81&label=%E4%B8%8B%E8%BD%BD%20APK" alt="下载 APK"></a>
  <img src="https://img.shields.io/badge/platform-Android-3ddc84?style=for-the-badge&logo=android" alt="Android">
  <img src="https://img.shields.io/badge/Kotlin-2.4-7f52ff?style=for-the-badge&logo=kotlin" alt="Kotlin">
  <img src="https://img.shields.io/badge/Compose-Material%203%20Expressive-4285f4?style=for-the-badge&logo=jetpackcompose" alt="Compose">
  <img src="https://img.shields.io/badge/BLE-ESP32--S3-e7352c?style=for-the-badge&logo=espressif" alt="ESP32-S3">
</p>

> 这是一个**配套 App**：真正去查电量的是 ESP32-S3 桌面摆件（它连 WiFi、按固定频率请求学校的电量接口），
> 手机通过低功耗蓝牙连上摆件，把「剩余多少度、还能用几天、屏幕怎么显示」读回来、把「亮度、配色、房间、壁纸」写下去。
> 固件不在本仓库，协议契约见 [`docs/BLE_PROTOCOL.md`](docs/BLE_PROTOCOL.md)。

## ✨ 做了什么

| | 说明 |
|---|---|
| 🔋 **电池液面** | 主页一颗会波动的电池：剩余度数、百分比、预计可用天数。液面颜色是全局唯一色源，连上摆件后自动同步到它的屏幕 |
| 📟 **摆件设置** | 屏幕亮度、电量拉取间隔、宿舍电量上限、屏幕颜色校准（sRGB → RGB565 的 gamma / 白平衡纠偏）、氛围灯、静态与动态壁纸上传 |
| 🏠 **查询房间** | 楼栋 / 编号 / 门牌号三项，改完立刻下发；摆件写进 NVS，掉电不丢，并马上重新拉一次电量 |
| 🎵 **媒体中转** | 摆件同时是媒体中继：App 里能看到当前播放与歌词，切歌 / 音量经它转发给手机，桌面端 [PhoneMusicController](https://github.com/GUY-ATM/PhoneMusicController) 也能共用这块屏。需要系统「通知使用权」，且**只读取音乐播放器的通知，其他应用的通知不读取** |
| 🎨 **Material 3 Expressive** | 主题、调色板、页面缩放、动画曲线都可调；深色为主，液态玻璃与模糊背景按桌面端风格重做过 |

## 🧩 它是怎么连起来的

```text
┌──────────────┐   WiFi / HTTPS    ┌────────────────────┐   BLE GATT     ┌──────────────┐
│ 宿舍电量接口  │ ◄──────────────── │  ESP32-S3 桌面摆件  │ ◄────────────► │ Android App  │
│（第三方平台） │   按周期拉取电量   │  缓存 + LVGL 渲染   │  data/cmd/ack  │  本仓库       │
└──────────────┘                   └────────────────────┘                └──────────────┘
```

- **接口地址与字段是固件的编译期常量**，App 不知道也不需要知道——它只负责「房间号」这三个数。
- 一帧 `data` 里带 `kwh / percent / days / bright / poll / color / cal / bld / flr / room / vbat / disp`，
  App 用它回显所有控件；一帧 `ack` 回传硬件真正生效的值（含「只写进 NVS、屏幕还没变」的 `pending` 标记）。
- BLE 服务 `0xB470`，数据 `0xB471`、指令 `0xB472`、应答 `0xB473`、壁纸 `0xB474/0xB475`——细节都在协议文档里。

## 📸 界面

底部四个页签，一屏一件事：

| 页签 | 里面有什么 |
|---|---|
| 🏠 **主页** | 电池液面（剩余度数 / 百分比 / 预计可用天数）、本周剩余电量柱状图、摆件连接状态 |
| 📟 **设备** | 连接状态与电压、查询房间、状态同步频率、宿舍电量上限、屏幕亮度与配色、屏保、壁纸、动画 |
| 🎵 **媒体** | 媒体中继开关、当前曲目与歌词、同步频率、歌词字体 |
| ⚙️ **设置** | 统计周期、主题与调色板、动画开关、只看 ESP32、演示模式、关于与开源许可 |

## 🛠️ 构建

需要 JDK 17 与 Android SDK（`compileSdk 37`，`minSdk 33`）。

不想自己编译的话，直接下 [Releases](https://github.com/GUY-ATM/Electricity-App/releases/latest) 里的 APK 装上就能用（调试密钥签名，侧载安装）。

```sh
git clone https://github.com/GUY-ATM/Electricity-App.git
cd Electricity-App
./gradlew assembleDebug          # 产物在 app/build/outputs/apk/debug/
```

装到手机上后：

1. 打开摆件电源，进「设备」页授权蓝牙（Android 12+ 需要 `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT`）；
2. 扫描列表里挑广播名以 `BATT` 开头的设备，连上后主页立刻出现电量；
3. 在「查询房间」里填自己的楼栋 / 编号 / 门牌号，摆件会自动重新拉一次。

## 🔧 换一所学校要改什么

本仓库把「宿舍电量接口」当成外部黑盒，所以适配另一所学校只涉及三处常量（都在
`app/src/main/java/com/electry/myapplication/ble/BleProtocol.kt`）：

| 常量 | 作用 | 怎么定 |
|---|---|---|
| `ROOM_BUILDING_DEFAULT` / `ROOM_CODE_DEFAULT` / `ROOM_NUMBER_DEFAULT` | 首次连接前界面上的占位房间 | 填一个演示值即可，连上后以固件回显为准 |
| `ROOM_BUILDING_OPTIONS` | 「楼栋」下拉的选项范围 | 按学校的楼栋数改 |
| `BUILDING_MAP_OFFSET` / `BUILDING_MAP_MAX_RAW` | 楼栋牌号与接口参数之间的固定偏移 | 用学校接口的 roomlist 逐条核对；没有偏移就置 0 |
| `RoomConfig.roomverify` 的拼接格式 | 接口用 `roomverify` 定位房间时的串格式 | 按目标系统的实际格式改 |

固件侧要同步同样的规则（`map_building()` / `build_roomverify()`），否则两端会各算一遍。

> ⚠️ 本仓库不含任何真实房间号、学校名称或接口地址；示例中的「1 号楼 101 室」是占位值。

## 📚 文档

| 文档 | 内容 |
|---|---|
| [`docs/BLE_PROTOCOL.md`](docs/BLE_PROTOCOL.md) | BLE 服务/特征、data / cmd / ack 帧、亮度与房间的写入语义、休眠与心跳 |
| [`docs/MEDIA_PROTOCOL.md`](docs/MEDIA_PROTOCOL.md) | 媒体中继：播放状态、歌词、封面、控制指令 |
| [`docs/WALLPAPER_PROTOCOL.md`](docs/WALLPAPER_PROTOCOL.md) | 壁纸分片上传、WPAK 头、进度流控 |
| [`docs/COMMUNICATION_REPORT.md`](docs/COMMUNICATION_REPORT.md) | 一次端到端联调的静态比对报告（含未实机验证的项） |
| [`FONT_LICENSES.md`](FONT_LICENSES.md) | 打包字体的授权声明 |

## 📄 License

**GPL-3.0**，见 [`LICENSE`](LICENSE)。

`app/src/main/java/com/sukisu/ultra/**` 下的 UI 组件改编自
[SukiSU-Ultra](https://github.com/SukiSU-Ultra/SukiSU-Ultra)（GPL-3.0），液态玻璃部分改编自
[Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)（Apache-2.0）。
完整署名见 [`NOTICE.md`](NOTICE.md)。

<p align="center"><em>电量少一点，心里有数一点。</em></p>
