package com.electry.myapplication.ble

import java.util.Locale
import java.util.UUID

/**
 * BLE 通信协议常量：与 ESP32 端严格保持一致。
 * 完整契约见 docs/BLE_PROTOCOL.md。
 *
 * 注意：128bit UUID 的首段必须是 8 位合法十六进制。
 * 之前用 "0000"+8位短号 拼接会得到 12/16 位首段，UUID.fromString 会直接抛
 * IllegalArgumentException（"UUID string too large"），导致服务发现时崩溃。
 * 这里统一按标准 base UUID 拼接：0000XXXX-0000-1000-8000-00805F9B34FB。
 */
object BleProtocol {
    /** 服务 UUID：0000B470-0000-1000-8000-00805F9B34FB */
    val SERVICE_UUID: UUID = uuid16(0xB470)

    /** 电量数据特征：NOTIFY（ESP32 -> App） */
    val CHAR_DATA_UUID: UUID = uuid16(0xB471)

    /** 控制指令特征：WRITE（App -> ESP32） */
    val CHAR_CMD_UUID: UUID = uuid16(0xB472)

    /** 指令应答特征：NOTIFY（ESP32 -> App） */
    val CHAR_ACK_UUID: UUID = uuid16(0xB473)

    /**
     * 壁纸分片特征：WRITE_NO_RESPONSE（App -> ESP32），2026-11-10 新增。
     *
     * 为什么不能复用 [CHAR_CMD_UUID]：那是带响应的写，一个连接间隔只能走一包，
     * 实测约 8 KB/s，传 2 MB 要在那儿站四分钟。这个通道允许连发，
     * 配合下面那路进度通知做窗口流控，实测 25~50 KB/s。
     */
    val CHAR_WP_UUID: UUID = uuid16(0xB474)

    /** 壁纸上传进度特征：NOTIFY（ESP32 -> App） */
    val CHAR_WPSTAT_UUID: UUID = uuid16(0xB475)

    /**
     * 单个分片能带的裸数据：244（MTU 247 的载荷）− 6（seq 2 + offset 4）。
     * 必须与固件 ble_bridge.h 的 BLE_WP_CHUNK_MAX 一致。
     */
    const val WP_CHUNK_MAX = 238

    /** 广播名匹配前缀，用于过滤目标设备 */
    const val DEVICE_NAME_PREFIX = "BATT"

    /**
     * 目标设备的完整广播名（固件 `BLE_DEVICE_NAME`）。
     *
     * 与 [DEVICE_NAME_PREFIX] 的区别：前缀只用于"只看 ESP32"这个过滤开关；
     * 这个常量用于**命中即停**——扫到它就不必再把 8 秒窗口跑满。
     * 用 startsWith 匹配是为了兼容以后给多台设备加后缀（BATT-ESP32-01）。
     */
    const val DEVICE_NAME_TARGET = "BATT-ESP32"

    /**
     * ATT MTU：默认 23 时 notify 只有 20 字节，装不下电量 JSON 帧。
     * data 帧现在带 kwh/percent/days/bright/poll/color/cal/bld/flr/room/vbat/vbatp/ts，
     * 约 190 字节，所以协商到 247（载荷 244）才留得下余量。
     * 固件若仍是 185（载荷 182），协商结果会取较小值，这时帧尾仍会被切 ——
     * [BleManager] 的宽松解析能兜住被切之前的字段，但 vbat 那几个尾部字段会丢，
     * 根治要靠固件同步把 BLE_MTU_SIZE 提到 247。
     */
    const val REQUEST_MTU = 247

    /* ======================== 控制指令 action ========================
     * 与固件 ble_bridge.cpp / ble_handle_command() 严格对应。
     * 注意：api_param 已废弃——ESP32 的接口地址与字段名是编译期常量
     * （见固件 battery_data.h），App 不再下发，也不提供对应面板。
     *
     * fetch_now 不再出现在界面上：固件现在是「开机取一次，之后保持清醒到
     * App 空闲 [SLEEP_IDLE_MS] 才休眠」。窗口内这条指令其实可用，但用户没有
     * 场景需要手动拉取（唯一用途是换房间，那个由 ACTION_ROOM 自动触发），
     * 所以仍然不做按钮，避免"有时能用有时不能用"的困惑。 */
    const val ACTION_BRIGHTNESS = "brightness"
    const val ACTION_POLL_INTERVAL = "poll_interval"

    /**
     * 心跳（2026-11-06）：不改任何设置，只把固件的"空闲休眠"倒计时清零。
     *
     * 固件的休眠规则从「取到电量就睡」改成了「App 连续 [SLEEP_IDLE_MS] 没下发
     * 任何数据才睡」。固件只认"写入"这个动作，所以 App 只要在用户还看着界面时
     * 每分钟发一条 ping，设备就一直醒着；用户退到后台/关掉 App 之后自然停发，
     * 2 分钟后设备自己休眠。
     *
     * 注意：**这条指令只在 App 位于前台时发**。[BleManager.setAppForeground] 控制，
     * 否则后台挂着 App 会让设备整夜不睡，把省电设计废掉。
     */
    const val ACTION_PING = "ping"

    /** 固件的空闲休眠时长，必须与固件 battery_data.h 的 BATTERY_SLEEP_IDLE_MS 一致 */
    const val SLEEP_IDLE_MS = 120_000L

    /**
     * 心跳间隔：必须明显小于 [SLEEP_IDLE_MS]，留一次丢包/重传的余量。
     * 60s 对 120s = 丢一条也还醒着；再长就会在 App 正常使用时误睡。
     */
    const val HEARTBEAT_INTERVAL_MS = 60_000L

    /**
     * 电池配色（ear2 正极凸起 + between 电量液柱）：value 为 "#RRGGBB"。
     * 值来自 App 主页电池的液体颜色，连接设备时自动下发，用户无需（也不能）选择。
     */
    const val ACTION_COLOR = "color"

    /**
     * 屏幕颜色校准：value 为 "sat,light,gamma,r,g,b"（均为 ×1000 的整数）。
     *
     * 为什么需要它：App 给的是 sRGB，真正显示它的是 RGB565 面板，量化截断、
     * 面板 gamma/白平衡、黑底同时对比都会让同一串数值看起来不一样。
     * 固件里有一条可标定管线（OKLab 明度/色度 → 线性光 gamma → 白平衡
     * → 5/6/5 就近取整），这条指令就是它的旋钮；参数存固件 NVS，掉电保持。
     */
    const val ACTION_CAL = "cal"

    /**
     * 查询房间（楼栋/编号/房间号）：value 为 "楼栋,编号,房间号"，如 "1,1,101"。
     *
     * ！！楼栋必须是**原始楼栋号**（楼栋牌上写的那一位），不是映射后的提交值。
     * 映射只由固件的 `map_building()` 做，且只做一次；App 再映射一遍就会算两次。
     * 固件收到后写入 NVS，掉电保持，并立即重新拉取一次电量。
     */
    const val ACTION_ROOM = "room"

    /* ======================== 屏幕内容 / 壁纸上传（2026-11-10）============== */

    /**
     * 切换屏幕内容：value 为 [DISP_BATT] / [DISP_STATIC] / [DISP_ANIM]。
     *
     * 固件收到后只是"投递请求"，真正的切换在它的主循环里落地（要碰 LVGL 和 SPI），
     * 所以 ack 立刻回来、屏幕可能晚 10~20 ms 才变。最终状态看 data 帧的 `disp` 字段。
     *
     * 设备上还有一个 GPIO1 按键可以本地切换，所以这个值随时可能被硬件改掉。
     */
    const val ACTION_DISPLAY = "display"

    /** 开始一次壁纸上传，value = 本次要发的总字节数（含 32 字节 WPAK 头） */
    const val ACTION_WP_BEGIN = "wp_begin"

    /** 放弃当前上传，固件立刻作废半成品 */
    const val ACTION_WP_ABORT = "wp_abort"

    /** 屏幕内容标记（与固件 display_mode_tag() 一一对应） */
    const val DISP_BATT = "b"
    const val DISP_STATIC = "s"
    const val DISP_ANIM = "a"

    /* ---- 楼栋映射（与固件 battery_data.cpp 的 map_building() 逐字对应） ----
     * 有些学校的接口给楼栋加了固定偏移（示例：楼栋牌上的 1~13 在接口里是 28~40），
     * 这里按「偏移量 + 生效上限」两个参数表达，换学校只改这两个常量即可。
     * 这个函数在 App 侧**只用于日志核对**（[RoomConfig.roomverify]），绝不参与下发。 */
    const val BUILDING_MAP_OFFSET = 27
    const val BUILDING_MAP_MAX_RAW = 13

    fun mapBuilding(rawBuilding: Int): Int =
        if (rawBuilding in 1..BUILDING_MAP_MAX_RAW) rawBuilding + BUILDING_MAP_OFFSET else rawBuilding

    /** 可选楼栋（楼栋牌上的编号）。范围按你所在学校调整，界面只给楼号，不展示提交值。 */
    val ROOM_BUILDING_OPTIONS: List<Int> = (1..27).toList()

    /**
     * 可选「编号」—— 协议三个参数里的中间那一个。
     *
     * **它不是楼层**：接口固定为「楼栋 / 编号 / 房间号」，中间位是宿舍的一个编号值，
     * 1~12 只是它的取值域（恰好和楼层数重合，所以早期误标成了"楼层"）。
     */
    val ROOM_CODE_OPTIONS: List<Int> = (1..12).toList()

    /** 房间号取值范围（手输）。 */
    const val ROOM_NUMBER_MIN = 1
    const val ROOM_NUMBER_MAX = 9999

    /**
     * 示例默认房间（1 号楼 101 室）。只是占位值，首次连接后以固件回显为准，
     * 用户也可以在 App 的「查询房间」里改成自己的宿舍。
     * 与固件 battery_data.h 的 BATTERY_BUILDING/FLOOR/ROOM 保持一致。
     */
    const val ROOM_BUILDING_DEFAULT = 1
    const val ROOM_CODE_DEFAULT = 1
    const val ROOM_NUMBER_DEFAULT = 101

    /**
     * 固件侧默认配色 = 纯白，也就是「从没同步过颜色」时液柱的样子。
     *
     * 用户关掉「同步电池配色」后，App 会主动下发这个值把硬件打回默认：
     * 固件收到它就是个普通配色，会存进 NVS —— 所以关同步后不但屏幕立刻变白，
     * 重启也仍然是白，不会像以前那样保留上一次同步过去的颜色。
     *
     * 必须与固件 ui_theme.h 的 UI_THEME_DEFAULT_RGB / ble_bridge.h 的
     * BLE_COLOR_DEFAULT 保持一致（固件侧收到这个值同样视作"已同步的白"，
     * 视觉上与未同步完全一致）。
     */
    const val COLOR_DEFAULT = 0xFFFFFF

    /**
     * 底部氛围灯亮度（2026-11-29 新增）：value 为 0~100 的整数，0 = 关灯。
     *
     * 与 [ACTION_BRIGHTNESS]（屏幕背光）完全独立：那是 LVGL 后面那块屏的 PWM，
     * 这是媒体页时屏幕下方 6 颗 WS2812 的占空比。固件收到后**立即生效**并写 NVS，
     * 没有 pending 概念（灯只在媒体页亮，休眠时本来就不显示）。
     *
     * ack.msg 回传钳制后的真实值；但 App 侧同时把它当成本地偏好持久化，
     * 连接时主动推一次，保证"App 显示多少，灯就是多少"。
     */
    const val ACTION_AMBIENT_BRIGHT = "amb_bright"

    /** 氛围灯亮度取值范围（百分比）。**这是"调光旋钮的转角"，不是占空比**：
     *  固件过一条感知曲线才变成真正的 PWM 占空比（滑块 10% ≈ 占空比 10%，
     *  100% 只到 25%），曲线在固件 ambient_light.h 的 AMB_DUTY_MAX。 */
    const val AMBIENT_BRIGHT_MIN = 0
    const val AMBIENT_BRIGHT_MAX = 100

    /**
     * 氛围灯默认亮度，必须与固件 ambient_light.h 的 AMB_BRIGHT_PCT 一致。
     *
     * 30 在曲线上是 15.4% 占空比：比实测的舒适点（滑块 10%）亮一档，
     * 看得清颜色走向、又不至于刺眼。滑块拉到 50 也只是 18.9% 占空比。
     */
    const val AMBIENT_BRIGHT_DEFAULT = 30

    /* ── 氛围灯「流光」口味参数（2026-11-29 新增）─────────────────────────
     *
     * 这四项以前是固件里的编译期常量，改一点观感就要烧一次固件。现在各走一条
     * 单值指令（复用 sendCommand(action, value) 这个口子，不改帧格式），
     * 固件收到后**立即生效**并写 NVS，App 这边也存一份、连接时自动补推。
     *
     * 数值范围必须与固件 ambient_light.h 的 AMB_FLOW_*_MIN / MAX、
     * AMB_HUE_DEG_MIN / MAX 以及三个 DEF 保持一致，否则会出现"滑块推到 60，
     * 固件悄悄收成 40"的回弹。 */

    /** 流光强度：每颗灯亮度相对基础值的起伏百分比。
     *  0 = 完全静止的纯色；24 = 最亮 1.24×、最暗 0.76×；60 = 1.6× / 0.4×。 */
    const val ACTION_AMBIENT_FLOW_AMP = "amb_flow_amp"
    const val AMBIENT_FLOW_AMP_MIN = 0
    const val AMBIENT_FLOW_AMP_MAX = 60
    const val AMBIENT_FLOW_AMP_DEFAULT = 24

    /** 流光周期：一个完整波长走完一趟的毫秒数。数值越大越慢。 */
    const val ACTION_AMBIENT_FLOW_MS = "amb_flow_ms"
    const val AMBIENT_FLOW_MS_MIN = 1500
    const val AMBIENT_FLOW_MS_MAX = 6000
    const val AMBIENT_FLOW_MS_DEFAULT = 3700

    /** 色相摆动：颜色绕灰轴来回摆 ±N 度。0 = 只有亮度在流、颜色不变。 */
    const val ACTION_AMBIENT_HUE = "amb_hue"
    const val AMBIENT_HUE_MIN = 0
    const val AMBIENT_HUE_MAX = 40
    const val AMBIENT_HUE_DEFAULT = 12

    /** 灯带方向反转：数据链头尾和屏幕左右对调。1 = 反转，0 = 正序。
     *  装反了拨一下就行，不用重新接线、也不用改固件里的 AMB_REVERSE_DEF。 */
    const val ACTION_AMBIENT_REVERSE = "amb_rev"

    /** 屏幕亮度取值范围（百分比）。固件侧按 0~100 截断，越界会被钳制。 */
    const val BRIGHTNESS_MIN = 0
    const val BRIGHTNESS_MAX = 100
    const val BRIGHTNESS_DEFAULT = 100

    /**
     * 电量获取频率的可选档位：1~12 小时（毫秒）。
     *
     * 只给整小时档位——让用户填毫秒既无意义，又容易和固件的钳制范围打架。
     * 固件侧上限（BATTERY/BLE 的 *_POLL_INTERVAL_MAX_MS）已同步放宽到 12 小时，
     * 否则选 12 小时会被悄悄压回 1 小时。
     */
    val POLL_INTERVAL_OPTIONS: List<Long> = (1..12).map { it * 3_600_000L }

    /** 固件上电默认的拉取间隔（1 小时，与档位第一项一致）。固件把它写进 NVS，改过之后掉电保持。 */
    const val POLL_INTERVAL_DEFAULT_MS = 3_600_000L

    /** 固件硬件：ESP32-S3，背光 LEDC PWM 输出在 GPIO39（仅作说明，不影响协议）。 */
    const val HARDWARE_BACKLIGHT_PIN = 39

    /**
     * 宿舍电量容量上限的**默认值**（度）。
     *
     * 各宿舍的免费额度并不一样，写死一个值就永远有人对不上。
     * 现在这个数由用户在「ESP32S3」页里自己设（见 `Esp32SettingsStore.dormCapacityKwh`），
     * App 收到 kwh 后按 `kwh / 上限 × 100` 现算百分比 —— 不再用固件上报的 percent。
     * 这里只保留"出厂默认 80 度"这一个用途。
     */
    const val DORM_CAPACITY_KWH = 80f

    /** 容量上限可调范围（度）。下限 20 度是"最小可住人宿舍"，上限 500 度留给大套间。 */
    const val DORM_CAPACITY_MIN_KWH = 20f
    const val DORM_CAPACITY_MAX_KWH = 500f

    /**
     * 把 App 里的「度」下发到固件（`cap` 指令）。
     *
     * 固件那边存的就是度数本身（`BATTERY_CAPACITY_KWH`，默认 80 度），
     * 下发时**不做任何单位换算**，直接把整数度数发过去。
     *
     * 历史坑：最早那版固件是 `quantity / 200.0f`（注释写"额定容量按 200 度估算"），
     * 那个 200 是**200 度**，跟 80 度之间没有倍率关系。曾经一度误以为
     * "固件 200 = 80 度"而要乘 2.5，会把额度放大成 2.5 倍，百分比全错。
     */
    const val ACTION_DORM_CAPACITY = "cap"

    /** 由 16bit 短号拼出完整 128bit UUID，首段补足 8 位十六进制。 */
    private fun uuid16(id: Int): UUID =
        UUID.fromString(String.format("0000%04X-0000-1000-8000-00805F9B34FB", id and 0xFFFF))

    /* ======================== 颜色工具 ======================== */

    /**
     * 0xRRGGBB -> "#RRGGBB"。
     * 固件只会解析 6 位十六进制，所以这里必须去掉 alpha 通道。
     */
    fun rgbToHex(rgb: Int): String =
        String.format(Locale.US, "#%06X", rgb and 0xFFFFFF)

    /**
     * 解析固件回传的颜色串（"#RRGGBB" / "RRGGBB"），失败返回 null。
     * 旧固件不返回 color 字段时上层会拿到 null，走"未知"分支。
     */
    fun parseHexColor(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val hex = text.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
        if (hex.length != 6) return null
        return hex.toIntOrNull(16)?.let { it and 0xFFFFFF }
    }
}

/**
 * 屏幕颜色校准参数（与固件 ui_theme_cal_t 一一对应，均为 ×1000 的整数）。
 *
 * 用途：解决"App 里的液体蓝和 ESP32 屏上的蓝肉眼不一致"。
 * 数值不是颜色本身，而是**同一串 sRGB 值在这块面板上该怎么显示**的修正量：
 *
 *  - sat    色度增益：屏幕比 App 发灰就调大（1050~1150）
 *  - light  明度增益：整体偏暗就调大
 *  - gamma  显示 gamma：中间调偏暗调小（900~950），偏亮调大
 *  - gainR/G/B 白平衡：偏青降绿、偏紫降蓝
 *
 * 默认全 1000 = 不做主观补偿，只保留固件里的量化修正（565 就近取整）。
 * 标定结果存固件 NVS，重连/重启后由 data 帧回传，滑块以硬件值为准。
 */
data class ScreenCal(
    val sat: Int = 1000,
    val light: Int = 1000,
    val gamma: Int = 1000,
    val gainR: Int = 1000,
    val gainG: Int = 1000,
    val gainB: Int = 1000,
) {
    /** 是否等同于"不补偿" */
    val isNeutral: Boolean
        get() = sat == 1000 && light == 1000 && gamma == 1000 &&
            gainR == 1000 && gainG == 1000 && gainB == 1000

    /** 序列化成固件要的 "sat,light,gamma,r,g,b" */
    fun toWire(): String = "$sat,$light,$gamma,$gainR,$gainG,$gainB"

    companion object {
        /** 解析固件回传的 "sat,light,gamma,r,g,b"；缺项沿用 [fallback]，格式错返回 null。 */
        fun parse(text: String?, fallback: ScreenCal = ScreenCal()): ScreenCal? {
            if (text.isNullOrBlank()) return null
            val parts = text.trim().split(',').map { it.trim() }
            if (parts.isEmpty() || parts.size > 6) return null

            // 先整体校验，避免"前几项合法、后面是乱码"时静默用上脏值
            val v = IntArray(parts.size)
            for (i in parts.indices) {
                v[i] = parts[i].toIntOrNull() ?: return null
            }
            return ScreenCal(
                sat = if (parts.size > 0) v[0] else fallback.sat,
                light = if (parts.size > 1) v[1] else fallback.light,
                gamma = if (parts.size > 2) v[2] else fallback.gamma,
                gainR = if (parts.size > 3) v[3] else fallback.gainR,
                gainG = if (parts.size > 4) v[4] else fallback.gainG,
                gainB = if (parts.size > 5) v[5] else fallback.gainB,
            )
        }
    }
}

/**
 * 要查询的宿舍房间：楼栋 / 编号 / 房间号。
 *
 * **[building] 永远是原始楼栋号**（楼栋牌上写的那一位），不是接口参数。
 * 下发时也只发原始值，映射由固件的 `map_building()` 做一次（见 [BleProtocol.mapBuilding]）。
 * [roomverify] 只用于日志核对，不出现在界面上。
 *
 * **[code] 是协议里的中间参数，语义是「编号」，不是楼层**。1~12 只是取值域，
 * 与楼层数重合纯属巧合；早期把它叫 floor 造成了长期误解，这里按真实语义命名。
 *
 * 房间校验串（部分学校的接口用这串定位房间，固件 build_roomverify 与之完全一致）：
 * ```
 * roomverify = "1-" + 映射后楼栋 + "--" + 编号 + "-" + 房间号
 * ```
 * 注意楼栋与编号之间是**两个连字符**（中间那个字段恒为空），只有一个连字符会查不到房间。
 * 不同学校的格式不一样，接入别人的系统时改这里。
 */
data class RoomConfig(
    val building: Int = BleProtocol.ROOM_BUILDING_DEFAULT,
    val code: Int = BleProtocol.ROOM_CODE_DEFAULT,
    val room: Int = BleProtocol.ROOM_NUMBER_DEFAULT,
) {
    /** 楼栋映射后真正提交给接口的值 */
    val mappedBuilding: Int
        get() = BleProtocol.mapBuilding(building)

    /**
     * 下发给固件的字符串："原始楼栋,编号,房间号"。
     * 楼栋用原始值——固件会自己映射，这里绝不能再映射一遍。
     */
    fun toWire(): String = "$building,$code,$room"

    /** 接口里 `roomverify` 的真实内容，仅用于日志核对（固件内部会算出同一个串） */
    val roomverify: String
        get() = "1-$mappedBuilding--$code-$room"

    /** 界面显示："1 号楼 101 室" */
    fun label(): String = "$building 号楼 $room 室"

    companion object {
        /**
         * 解析 "1,1,101"（固件 data 帧的 bld/flr/room 或 room 指令的 ack.msg）。
         * 必须三项齐全且在合法范围内，否则返回 null —— 宁可不显示，也不要显示错的房间。
         */
        fun parse(text: String?): RoomConfig? {
            if (text.isNullOrBlank()) return null
            val parts = text.trim().split(',').map { it.trim() }
            if (parts.size != 3) return null
            val v = parts.map { it.toIntOrNull() ?: return null }
            // 楼栋允许 1~99：固件里可能还是旧值（例如刷机前存过 32），照实显示比丢掉好
            if (v[0] !in 1..99) return null
            if (v[1] !in 1..99) return null
            if (v[2] !in BleProtocol.ROOM_NUMBER_MIN..BleProtocol.ROOM_NUMBER_MAX) return null
            return RoomConfig(building = v[0], code = v[1], room = v[2])
        }
    }
}
