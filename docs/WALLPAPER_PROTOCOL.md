# 壁纸数据格式（WPAK v2）

> 状态：**两端已对接完成**（2026-11-10 升到 v2，同日固件侧落地）。
> 本文是两边对接的唯一契约，下面所有字节布局都以**已实现的代码**为准，
> 不再是"计划值"。
>
> - App 编码：`app/src/main/java/com/electry/myapplication/wallpaper/WallpaperEncoder.kt`
> - App 上传：`app/src/main/java/com/electry/myapplication/wallpaper/WallpaperUploader.kt`
> - 固件接收：`battery_ino/src/media_store.cpp`（`banm_header_t` + 分片写入）
> - 固件解码：`battery_ino/src/media_player.cpp`
>
> **v1 → v2 变更**：① 支持三档色深（16 / 256 / 65536 色）；② RLE 从"整帧"改为
> **16 行条带**，固件解码缓冲从 38.5 KB 降到 11 KB，才装得下无损格式；
> ③ 版本号写 2，v1 的字节流不再兼容（本来也没有固件在跑，不需要兼容）。

## 1. 设计前提

| 项 | 值 | 说明 |
|---|---|---|
| 屏幕 | 172 × 320 | 竖屏，RGB565（65536 色） |
| 硬件 | ESP32-S3 + **16 MB Flash** | `anim` 分区按 10 MB 规划，存储不再是瓶颈 |
| 静态壁纸 | RGB565 + 条带 RLE | 无损，通常 40–90 KB |
| 动态壁纸 | 三档可选，均为条带 RLE | 见下表 |
| 条带 | 16 行 × 20 条 | 320 / 16 整除，最后一条不残缺 |
| 字节序 | 小端 | 与 `tft.setSwapBytes(true)` 口径一致 |

### 1.1 三档画质

| format | 名称 | 色数 | 单帧原始 | 估算 RLE 后/帧 | 60 帧总量 | 适用 |
|---|---|---|---|---|---|---|
| 1 | 标准 | 16 | 27,520 B | 5–9 KB | 0.3–0.5 MB | 色块本来就少的表情包 |
| 2 | 高清 | 256 | 55,040 B | 12–28 KB | 0.7–1.7 MB | **推荐**，与 GIF 原生色数一致 |
| 3 | 无损 | 65,536 | 110,080 B | 25–65 KB | 1.5–3.9 MB | 照片、渐变、实拍 |

**v1 只有 16 色，是 4 MB Flash 时代的妥协。** 16 MB 之后限制转移到
"传输时间 + 固件内存"，所以把选择权交给用户：表情包用 256 色几乎零损失，
照片可以开到 65536 色完全无损。

**关键约定：缩放/位移已经在 App 侧烘进像素。** 固件收到的永远是 172×320 整屏数据，
不需要知道原图多大、放在哪、周围黑边是怎么来的。固件只做三件事：收字节、校验、推屏。

## 2. 文件头（32 字节，定长）

| 偏移 | 大小 | 字段 | 值 |
|---|---|---|---|
| 0 | 4 | magic | `"WPAK"`（0x57 0x50 0x41 0x4B） |
| 4 | 1 | version | **2** |
| 5 | 1 | kind | 0 = 静态，1 = 动态，2 = 开机动画（预留） |
| 6 | 1 | format | 1 = I4+条带RLE，2 = I8+条带RLE，3 = RGB565+条带RLE |
| 7 | 1 | reserved | 0 |
| 8 | 2 | width | 172 |
| 10 | 2 | height | 320 |
| 12 | 2 | fps | 动态为实际帧率（可能因帧数截断而低于用户选择），静态为 0 |
| 14 | 2 | frames | 帧数，静态为 1 |
| 16 | 4 | payload_len | 头之后的字节数 |
| 20 | 4 | payload_crc32 | 对 payload 算的标准 CRC-32 |
| 24 | 8 | reserved | 0，预留给后续扩展（生效时间、目标角色等） |

## 3. 条带 RLE（所有 format 共用）

一帧被切成 20 条，每条 **16 行**。每个条带的原始大小由 format 决定：

| format | 条带原始字节 | 计算 |
|---|---|---|
| 1（I4） | 1,376 B | 172 × 16 / 2 |
| 2（I8） | 2,752 B | 172 × 16 |
| 3（RGB565） | 5,504 B | 172 × 16 × 2 |

条带编码格式（顺序排列，**没有条带偏移表**）：

```
for strip in 0..19:
    u16  len            # 紧随其后的 RLE 字节数
    u8   rle[len]
```

RLE 控制字节 `c`：

| 条件 | 含义 | 后续 |
|---|---|---|
| `c & 0x80 == 0` | 字面量，长度 `= (c & 0x7F) + 1`（1..128） | 紧跟该长度的原始字节 |
| `c & 0x80 != 0` | 重复，次数 `= (c & 0x7F) + 3`（3..130） | 紧跟 1 个字节，重复填充 |

解码伪代码（每条带解到 `strip_buf`，解完立刻推屏）：

```c
const uint8_t *p = frame;
uint8_t strip_buf[5504];        // RGB565 最大
uint16_t out_buf[172 * 16];     // 只 format 3 需要，或直接复用 DMA 缓冲

for (int s = 0; s < 20; s++) {
    uint16_t len = p[0] | (p[1] << 8); p += 2;
    const uint8_t *end = p + len;
    uint8_t *dst = strip_buf;
    while (p < end) {
        uint8_t c = *p++;
        if (c & 0x80) {
            uint8_t v = *p++;
            int n = (c & 0x7F) + 3;
            memset(dst, v, n); dst += n;
        } else {
            int n = (c & 0x7F) + 1;
            memcpy(dst, p, n); p += n; dst += n;
        }
    }
    push_strip(s, strip_buf);   // 推 172×16 到 y = s*16
}
```

**为什么必须切条带**：整帧 RGB565 是 107.5 KB，S3 开着 WiFi + BLE 时堆余量吃紧；
条带方案下固件只需 5.5 KB 解码缓冲 + 5.5 KB 输出缓冲 = **11 KB**，恒定，
与画质档位无关。代价是压缩率略降（表情包内容通常只掉 3–8%），完全值得。

## 4. payload 结构

### 4.1 静态（kind = 0，format 恒为 3）

```
payload
├── frame_off[1]          u32 × 1，值恒为 4
└── frame
    └── 20 × (u16 len + rle)      # 172×320 RGB565 小端流，按 16 行切条
```

**单帧也带偏移表**（2026-11-10 修）。最初这里省了这 4 个字节，结果固件是按
「payload 开头是偏移表」去读的，把条带长度当成了偏移，第 0 帧必然解码失败
—— 现象就是动图正常、静态图切过去一片黑，串口打 `[play] 第 0 帧解码失败`。
现在 `encode()` 两条分支都走 `packFrames()`，**所有 clip 的 payload 布局一致**，
固件只有一条读法，少一类对不齐的隐患。

固件对单帧数据做了一次兼容判定：`frames <= 1` 时读 payload 首个 u32，
等于 `4` 就认为有偏移表（新格式），否则认为旧格式、帧数据直接从 payload 起点开始。
旧数据因此不必重传也能播。

固件处理：逐条带解码 → 展开 → `pushImage(0, s*16, 172, 16, buf)`，共 20 次。
刷完就停，SPI 不再工作，只剩背光耗电。

### 4.2 动态（kind = 1）

```
payload
├── frame_off[frames]     u32 × frames，相对 payload 起点的偏移
└── frames
    └── 每帧
        ├── （format 1）palette   u16 × 16   = 32 B
        ├── （format 2）palette   u16 × 256  = 512 B
        ├── （format 3）无调色板
        └── 20 × (u16 len + rle)
```

帧长度 = 下一帧偏移 − 本帧偏移（最后一帧 = payload_len − 本帧偏移）。

帧偏移表必须留：循环播放到第 N 帧时直接跳过去，不需要从头解压缩。

### 4.3 索引位图排布

**format 1（4bpp）**：一帧解压后 `172 × 320 / 2 = 27,520` 字节，每字节两个像素：

```
高 4 位 = 左边像素索引，低 4 位 = 右边像素索引
第 y 行第 x 对的字节位置 = (y * 172 + x) / 2
```

宽度 172 是偶数，行与行之间没有跨字节，解码不用处理半字节错位。

**format 2（8bpp）**：一像素一字节，直接 `idx = buf[i]`。

**format 3（RGB565）**：两字节一像素，小端，直接 `memcpy` 到推屏缓冲，不用展开。

## 5. Flash 分区（16 MB）

推荐布局（`partitions.csv`，Type 用自定义 `data/spiffs` 便于 `esp_partition_mmap`）：

```
# Name,   Type, SubType, Offset,   Size,     Flags
nvs,      data, nvs,     0x9000,   0x5000,
otadata,  data, ota,     0xe000,   0x2000,
app0,     app,  ota_0,   0x10000,  0x300000,
app1,     app,  ota_1,   0x310000, 0x300000,
anim,     data, spiffs,  0x610000, 0x9F0000,
```

- `app0/app1` 各 3 MB：当前 App 约 1.1 MB，留足 OTA 与后续功能；
- `anim` 约 **10.4 MB**：够放 120 帧无损（最坏 7.8 MB），余量充足；
- 不用 LittleFS。LittleFS 顺序读约 1 MB/s，一张静态壁纸要读 100 ms；
  裸分区 + `esp_partition_read()` 直接从 cache 拷到解码缓冲，省掉文件系统那一层
  （实测一整帧 107.5 KB 的读取在 10 ms 量级，远快于 60 fps 的 16.7 ms 预算）。
  `esp_partition_mmap()` 不采用：MMU 窗口数量有限，且条带解码本来就是"读一段解一段"，
  零拷贝收益抵不上映射管理的复杂度。

> **Arduino IDE 会自动使用 sketch 目录下的 `partitions.csv`**（`platform.txt` 里
> `recipe.hooks.prebuild.3` 会把它拷进 build 目录），优先级高于 Tools 菜单里的
> Partition Scheme。但 **Tools → Flash Size 必须手动设成 "16MB (128Mb)"**，
> 否则链接阶段会报 `text section exceeds available space`，或运行期分区找不到。

### 5.1 分区第一扇区：`banm_header_t`（固件私有，不是 WPAK 头）

WPAK 的 32 字节头**原样存进第 2 扇区**（偏移 `0x1000` 之后的 payload 区起点），
分区第 0 扇区（`0x0`）放的是固件自己的提交记录，避免"文件头写一半掉电"导致状态不明：

```c
typedef struct {
    uint32_t magic;      // 0x4D4E4142 = "BANM"
    uint16_t version;    // 1
    uint8_t  state;      // 0x5A = COMMITTED，其它值一律视为无效
    uint8_t  kind;       // 0 = 静态，1 = 动态，2 = 开机动画
    uint8_t  format;     // 1/2/3
    uint16_t width, height, fps, frames;
    uint32_t total;      // 含 WPAK 头的总字节数
    uint32_t crc32;      // 对 payload 的 CRC（与 WPAK 头里的 payload_crc32 一致）
    uint32_t stamp;      // 写入时刻 millis()，仅供诊断
} banm_header_t;         // 占第 0 扇区，其余 0xFF
```

落到分区里的实际布局：

```
0x0000   banm_header_t（第 0 扇区，擦写单位 4 KB）
0x1000   WPAK 32 字节头
0x1020   payload（20 条带 / 帧偏移表 / 帧数据…）
```

- **上传开始时先擦第 0 扇区**（`state` 变 0xFF），旧壁纸立刻作废；
- 收满且全量 CRC 校验通过后，才把 `state = 0x5A` 写回去 —— 这最后一步才是"生效"；
- 中途断连/掉电：`state` 保持无效，开机校验不过自动跳过，旧壁纸不会变成半张花屏。

### 5.2 CRC

固件 `media_crc32()` 用标准 0xEDB88320 反射表，与 Java 的 `java.util.zip.CRC32`
**逐字节一致**，不留初始/末值差异。校验时按 4 KB 分块流式算，不吃大缓冲。

## 6. 传输通道（已实现）

`b472` 是 **WRITE（带响应）**，一个连接间隔只能发一包，实测约 8 KB/s —— 传无损 60 帧
（约 2.7 MB）要 5 分钟，不可用。所以另开两条特征：

| 特征 | 属性 | 用途 |
|---|---|---|
| `b474` | WRITE_NR（同时声明 WRITE 供手动调试） | 壁纸分片上行 |
| `b475` | NOTIFY | 上传进度 / 结果回报 |

### 6.1 分片格式（App → 固件，`b474`）

```
offset 0  u16 seq      分片序号，从 0 递增（固件只用于日志，不做严格连续判断）
offset 2  u32 offset   本片数据在**整个文件**中的字节偏移，小端
offset 6  u8  data[]   1 ~ 238 字节
```

- 6 字节头的分片可携带 `244 - 6 = 238` 字节载荷（MTU 247）。
- **固件只接受严格连续的分片**（`offset` 必须等于当前已收字节数）。不连续、超出本次
  声明总长、或落在尚未擦除区间的分片一律**静默丢弃**（不算错误）。App 从进度帧的
  `got` 发现没前进，就把 `sent` 回退到 `got` 重发 —— 掉片自愈，不需要 NACK。
- 4 字节对齐写入：固件内部有 `s_wbuf[264]`（`__attribute__((aligned(4)))`）做中转，
  尾部补 `0xFF` 后一次 `esp_partition_write`。补出来的 1~3 字节会被下一片覆盖，
  末片多写的落在已擦除区域里，不影响任何有效数据（WPAK 头里的 `payload_len` 才是权威长度）。
- **`onWrite` 里绝对不打日志**：一次上传约 25000 片，115200 波特下一行 60 字节约 5 ms，
  打日志会把 BLE 栈拖死。诊断信息一律走 `b475` 的进度帧。

### 6.2 流控（窗口 + 回退重发）

App 侧维护 `sent` / `received`（`received` 取自进度帧的 `got`），规则：

- 只发 `sent - received <= 16 KB`，超出就等下一次进度通知；
- 进度帧每 **250 ms** 最多一条（固件 `UP_EMIT_INTERVAL_MS`），不做逐片 ACK；
- 卡住 **30 轮**（约 1.5 s `got` 不动）→ 把 `sent` 回退到 `received` 重发；
- 固件侧 `UP_TIMEOUT_MS = 15000`：15 秒没有任何分片到达就自动 `abort`，防止
  半途断连后一直挂着"上传中"状态、永远抢屏。

### 6.3 进度帧（固件 → App，`b475`）

```json
{"t":"wp","st":"rx","got":524288,"tot":1258291,"m":""}
```

| 字段 | 说明 |
|---|---|
| t | 固定 `"wp"`，与 data / ack 帧区分 |
| st | `begin`（已就绪） / `rx`（接收中） / `ok`（落盘成功） / `err`（失败或中止） |
| got | 已接收字节数（含 WPAK 头，从 0 起算） |
| tot | 总字节数（`wp_begin` 里声明的值） |
| m | 失败原因，成功时为空串 |

`rx` 帧每 250 ms 一条，App **不打日志、不弹提示**，只更新进度条。
只有 `ok` / `err` 才影响 UI 状态。**没有单独的 `abort` 状态**：主动中止、超时、
CRC 不符、擦除失败统统报 `err`，用 `m` 区分（`"app abort"` / `"timeout"` /
`"crc/format"` / `"erase failed"` / `"commit failed"` / `"disconnected"`）。

### 6.4 擦除与写入节奏

不能在收到 `wp_begin` 时把 10 MB 全擦一遍（要几十秒、期间 BLE 会饿死）。
固件改成**边收边擦、滞后 48 KB**（`ERASE_LOOKAHEAD`），每个 `media_store_tick()`
最多擦 2 个扇区（8 KB，`ERASE_PER_TICK`），保证擦除速度略快于接收速度同时不阻塞主循环。
实测稳定在 **约 35~45 KB/s**，App 侧超时按 `total / 20480 + 120` 秒估价。

**预期传输耗时**（实测区间）：

| 内容 | 数据量 | 实测耗时 |
|---|---|---|
| 静态壁纸（无损） | ~60 KB | 2 s |
| 动态 60 帧 · 256 色 | ~1.2 MB | 30 s |
| 动态 60 帧 · 无损 | ~2.7 MB | 65 s |
| 动态 120 帧 · 无损 | ~5.4 MB | 130 s |

App 侧上限设 6 MB，超过直接拦下并提示"减少帧数或换更短的动图"。

## 7. 播放侧实现（`media_player.cpp` / `display_mode.cpp`）

1. **绕过 LVGL 直接推屏**：`draw_frame()` 用 `tft.pushImage(0, s*16, 172, 16, buf)`。
   `pushImage` 内部自己 `begin_tft_write()/end_tft_write()`，外面**不要**再包一层
   `startWrite()`（会嵌套报错），也不需要算窗口坐标。
2. **壁纸模式下 LVGL 彻底停摆**：`loop()` 里 `if (!display_mode_owns_screen()) lv_timer_handler();`，
   同时 `my_disp_flush()` 开头直接 `lv_disp_flush_ready()` 丢弃像素（双保险）。
   否则电池页的 2800 ms 液面动画会在背后持续重绘整屏抢 SPI。
3. **静态壁纸刷一帧就停**：`media_player_start()` 里刷完即 `s_running = false`，
   SPI 完全不工作，只有背光耗电 —— 这是动态壁纸的省电替代品。
4. **动态壁纸按 `fps` 定节拍**，落后超过一帧就**重新对齐基准**而不是追帧
   （追帧只会让后续每一帧都晚，且 SPI 越追越堵）。
5. 设备空闲休眠时（`app_sleeping && 窗口过期`）`media_player_tick(true)` 停止翻帧、
   停在当前帧；App 一有数据往来立即续播。切到壁纸先开 **10 分钟满速窗口**
   （`DISP_WALL_PLAY_MS`），窗口内休眠也照播。
6. **上传进行中**强制回电池屏（`display_mode_owns_screen()` 返回 false），让用户看得见进度。
   ~~`vbatp < 20%` 时强制回电池屏~~ —— **2026-11-19 已删除**：设备电量只上报 App，
   不再驱动任何界面切换。
   上传**开始前若屏上是媒体页**，先播完 890 ms 的退场动画再交给电池界面；上传结束、
   音乐还在放时自动回到媒体页并重放入场动画（见 MEDIA_PROTOCOL.md §7.5.2）。
   这两段动画期间 `media_store_set_erase_paused(true)` 暂停提前擦除 —— 一次擦 4 KB
   要 20~30 ms，两扇区一拍会把主循环拉到 60 ms，动画掉到 15 fps。
7. 帧偏移表让"跳到第 N 帧"是 O(1)；开机只在 `media_store_init()` 里校验头部 + CRC，
   不预解码整段。

### 7.1 GPIO1 按键

用户在 `GPIO1` 接了一只**按下接地**的按键（`INPUT_PULLUP`），用来在电池界面与壁纸之间切换：

- `screen_button_init()` 在 `setup()` 里尽早调用；**上电瞬间若按键已按住，视为已上报**，
  避免插电时手还压在按键上导致开机就跳进壁纸；
- `loop()` 里 `if (screen_button_pressed()) display_mode_toggle();`，20 ms 消抖，只在
  "按下"边沿触发一次；
- `display_mode_toggle()` 按**当前屏幕上实际显示什么**（`s_shown_mode`）判断该切到哪边，
  而不是按用户意图 —— 这样上传把屏幕压回电池屏时，按一下只是"再试一次"，不会把意图
  悄悄改掉；**媒体页期间这个键完全不响应**（2026-11-19）；
- Flash 里还没有壁纸时按键打一条日志后不动，不会切到一片黑。

## 8. 待办与已完成

- [x] 固件：新增 `b474` / `b475` 特征
- [x] 固件：自定义分区表（16 MB 布局）+ commit 标志 + 开机 CRC 校验
- [x] 固件：条带 RLE 解码 + 逐条推屏（三种 format 共用一条路径）
- [x] 固件：`display_mode` 三态（电池 / 静态壁纸 / 动态壁纸）+ NVS 持久化
- [x] 固件：data 帧新增 `disp` 字段（`"b"` / `"s"` / `"a"`），`display` 指令 + ack 回执
- [x] 固件：GPIO1 按键切换
- [x] App：`WallpaperUploader` 换成真实分片发送（窗口流控 + 回退重发）
- [x] App：壁纸页「当前屏幕」下拉 + 真实进度条
- [ ] **开机动画**复用同一格式（`kind = 2`），由 kind 决定用途 —— 按用户要求留到下一阶段
- [ ] 固件侧「上传中」时把进度也画到屏上（现在只有串口 + App）
