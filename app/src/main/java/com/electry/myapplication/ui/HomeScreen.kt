package com.electry.myapplication.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.toPath
import com.electry.myapplication.DeviceConnectionStore
import com.electry.myapplication.AnimEasing
import com.electry.myapplication.AnimationStore
import com.electry.myapplication.AppIntro
import com.electry.myapplication.DemoModeStore
import com.electry.myapplication.DemoUsage
import com.electry.myapplication.Esp32SettingsStore
import com.electry.myapplication.R
import com.electry.myapplication.StatsPeriod
import com.electry.myapplication.StatsPeriodStore
import com.electry.myapplication.UsageStore
import com.electry.myapplication.ble.BleProtocol
import com.electry.myapplication.ui.component.LocalBottomBarInset
import com.sukisu.ultra.ui.component.material.TonalCard
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 主页**入场动画**的总时长基准（ms）。整页所有入场动画共用这一个时钟：
 *
 *   - 液柱从空涨到目标水位      → 0 → [INTRO_BASE_MS]
 *   - 剩余度数 / 预计天数滚动   → 0 → [INTRO_BASE_MS]
 *   - 设备卡辐射铺色            → 0 → [INTRO_BASE_MS]（右侧徽标的形变另算，见 Badge）
 *   - 柱状图错峰生长            → 0 → [INTRO_BASE_MS]（每根柱子时长 = 总时长 − 自己的延迟）
 *
 * 这样「同步开始、同步结束」不依赖各处的巧合数字：改总时长或改速率倍数，
 * 全部动画仍在这一刻同时收尾。实际时长 = 基准 ÷ 用户在「动画 → 动画速率」里选的值。
 * 基准原来的分工是液柱 800 / 辐射 900 / 柱状图 940（末根），收尾差 140ms，
 * 看着像"液柱先停、柱子还在动"，所以统一成一条时间线。
 */
private const val INTRO_BASE_MS = AnimationStore.INTRO_BASE_MS

/**
 * 「数据跟随」时长基准：BLE 上报新电量后，液柱/数字从当前值滑到新值。
 * 这只是一次数值变化的反馈，不属于入场时间线，所以单独一条（比入场短），
 * 同样按速率倍数缩放。
 */
private const val FOLLOW_BASE_MS = AnimationStore.FOLLOW_BASE_MS

/**
 * 单根柱子的生长时长基准。柱子之间靠"延迟"错峰，而每根的时长是
 * [INTRO_BASE_MS] 减去它自己的延迟 —— 只有这样才能保证末根和液柱同时落位。
 */
private const val BAR_GROW_BASE_MS = AnimationStore.BAR_GROW_BASE_MS

/* ==================== 设备状态徽标（形变开关） ====================
 * 移植自 FlClash 仪表盘状态卡的启停按钮：圆 ↔ 九边饼干、播放键 ↔ 暂停键。
 * 它不属于入场时间线 —— 只在「连接状态真的变了」时播，所以时长单独一套。
 */

/** 开启：450ms 带回弹；关闭：300ms，收得更干脆（FlClash 的正/反向曲线分工）。 */
private const val BADGE_MORPH_BASE_MS = 450
private const val BADGE_CLOSE_BASE_MS = 300

/**
 * easeOutBack（cubic-bezier(0.34, 1.56, 0.64, 1)）：冲过终点再弹回。
 * 这条曲线的值会超过 1，形变会「多长出去一点再收回」，回弹感就来自这里。
 */
private val BadgeOpenEasing = Easing { t ->
    val x = t - 1f
    val c1 = 1.70158f
    1f + (c1 + 1f) * x * x * x + c1 * x * x
}

/** easeInCubic：起步慢、末尾加速收住。 */
private val BadgeCloseEasing = Easing { t -> t * t * t }

/** 液面波浪走完一整圈的时间（ms），相位换算直接用它，改这个数字就能调快慢。 */
private const val WAVE_PERIOD_MS = 3200f

/** 2π。预计算成常量，避免每帧重新算。 */
private const val TWO_PI_F = 6.2831855f

/**
 * 把用户在「动画 → 动画类型」里选的类型翻成 Compose 的缓动曲线。
 *
 * 只换曲线、不换时长：同样是 800ms 的液柱上涨，线性是匀速走完，
 * 贝塞尔是起步快、末尾缓慢收住。所有主页入场动画（液柱 / 数字 / 柱状图 / 辐射）
 * 都从这里取曲线，保证一个开关统一改掉整页的节奏。
 */
private fun AnimEasing.composeEasing(): Easing = when (this) {
    AnimEasing.LINEAR -> LinearEasing
    // LinearOutSlowIn 即 cubic-bezier(0, 0, 0.2, 1)：起步即满速，末尾才减速
    AnimEasing.BEZIER -> LinearOutSlowInEasing
}

// 统计卡片标题跟随周期；真实模式的柱子来自 UsageStore（设备真实上报的剩余度数），
// 演示模式来自 DemoUsage（伪造，但不写库、坐标轴一致）
private fun usageTitle(period: StatsPeriod): String = when (period) {
    StatsPeriod.DAY -> "今日剩余电量"
    StatsPeriod.WEEK -> "本周剩余电量"
    StatsPeriod.MONTH -> "近一个月剩余电量"
}

/** 度数统一保留 1 位小数：柱顶数值和量程标注共用同一套格式，避免两处写法不一致 */
private fun formatKwh(value: Float): String =
    String.format(java.util.Locale.US, "%.1f", value)

@Composable
fun HomeScreen(
    isActive: Boolean = true,
) {
    // 真实电量数据来自 DeviceConnectionStore（由 BLE 收到 ESP32 数据后写入）。
    // 数据来源优先级：
    //   1) 已连接 —— 用实时数据；
    //   2) 未连接但有上次缓存的快照 —— 用缓存（App 冷启动也能看到上次剩余电量）；
    //   3) 从未拿到过数据 —— 回退占位默认值（按 80 度容量取 43%，保持量级一致）。
    val connection = DeviceConnectionStore.state
    val hasReading = connection.hasReading
    // 占位值按用户设的容量同比例取 43%，量级才和真实读数一致（不再是写死的 80 度）
    val remainingKwh = if (hasReading) connection.remainingKwh else Esp32SettingsStore.dormCapacityKwh * 0.43f
    val remainingDays = if (hasReading) connection.remainingDays.toFloat() else 3f
    val remainingRatio = if (hasReading) {
        connection.remainingPercent / 100f
    } else {
        0.43f
    }

    // 数字滚动动画：剩余度数、预计天数首次入场从 0 涨到目标值，之后跟随数据平滑变化。
    // 关闭动画时初始值直接等于目标值，进入界面即为最终状态，无 0→目标 突变。
    // 冷启动时启动窗还盖在内容上方（Compose 不会被它暂停），必须等 AppIntro
    // 闸门打开才起跑，否则这段上涨会在遮罩背后跑完，撤窗后看到的是终态。
    val introOpen = AppIntro.open
    // 用户在「动画 → 动画类型」里选的曲线（线性 / 贝塞尔），整页共用同一套
    val easing = AnimationStore.easing.composeEasing()
    // 时长全部走 AnimationStore 的缩放：速率滑杆改的是这一个倍数，
    // 入场 / 跟随各自按基准等比缩放，所以整页动画始终同时开始、同时结束。
    val introMs = AnimationStore.scaledDuration(INTRO_BASE_MS)
    val followMs = AnimationStore.scaledDuration(FOLLOW_BASE_MS)
    val kwhAnim = remember { Animatable(if (AnimationStore.numberCount) 0f else remainingKwh) }
    val daysAnim = remember { Animatable(if (AnimationStore.numberCount) 0f else remainingDays) }

    // 与液柱同理：入场只播一次，之后是数据跟随。
    // 注意 key 里必须有 remainingKwh / remainingDays —— 之前漏了它们，
    // BLE 上报新电量后本效果不会重启，animateTo 拿到的还是首次捕获的旧值，
    // 屏幕上的数字就永远停在冷启动那一刻。
    // key 带上 easing：用户在设置里换了曲线类型，回到主页要重播一次入场，
    // 否则只能看到 600ms 的"数据跟随"，两种曲线的差别几乎看不出来。
    val introCounted = remember(AnimationStore.easing, AnimationStore.speed) { mutableStateOf(false) }

    LaunchedEffect(
        isActive, introOpen, remainingKwh, remainingDays,
        AnimationStore.numberCount, AnimationStore.speed,
    ) {
        if (!isActive) return@LaunchedEffect

        if (!AnimationStore.numberCount) {
            kwhAnim.snapTo(remainingKwh)
            daysAnim.snapTo(remainingDays)
            return@LaunchedEffect
        }

        if (!introOpen) {
            // 停在 0 等启动窗退出；闸门开了会因 introOpen 变化重新触发本效果
            kwhAnim.snapTo(0f)
            daysAnim.snapTo(0f)
            return@LaunchedEffect
        }

        if (!introCounted.value) {
            introCounted.value = true
            kwhAnim.snapTo(0f)
            daysAnim.snapTo(0f)
            launch {
                kwhAnim.animateTo(remainingKwh, tween(introMs, easing = easing))
            }
            launch {
                daysAnim.animateTo(remainingDays, tween(introMs, easing = easing))
            }
        } else {
            // 数据更新 / 切页返回：从当前数字滑到新值，不归零重播
            launch {
                kwhAnim.animateTo(remainingKwh, tween(followMs, easing = easing))
            }
            launch {
                daysAnim.animateTo(remainingDays, tween(followMs, easing = easing))
            }
        }
    }

    // 用电统计的柱子：真实模式只来自 ESP32 上报的采样点（UsageStore）；
    // 演示模式换成伪造的历史曲线（DemoUsage，同样按真实时段分桶，且不写统计库）。
    // revision 变化 = 来了新采样点（设备每次上电取到的那一帧）；period 变化 = 切换了统计周期。
    val demo = DemoModeStore.enabled
    val usageRevision by UsageStore.revision.collectAsState()
    val usageBars = remember(usageRevision, StatsPeriodStore.period, demo) {
        if (demo) {
            DemoUsage.bars(StatsPeriodStore.period)
        } else {
            UsageStore.bars(StatsPeriodStore.period)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = 24.dp,
            // 底部再让出浮岛底栏的高度：底栏是盖在内容上的，
            // 不留这段的话最后一张卡片会被胶囊压住。
            bottom = 24.dp + LocalBottomBarInset.current,
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Text(
                text = "宿舍电量",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        item {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                LiquidPowerGauge(ratio = remainingRatio, isActive = isActive)
            }
        }

        // 未连接但有历史数据：明确标注"这是上次同步的值"，别让用户以为是实时电量
        if (!connection.isConnected && hasReading) {
            item {
                Text(
                    "未连接 · 显示上次同步（${formatSyncTime(connection.lastSyncAt)}）的电量",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    textAlign = TextAlign.Center,
                )
            }
        }

        item {
            DeviceStatusCard(isActive = isActive)
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 剩余电量卡片：度数放大作为视觉焦点
                TonalCard(modifier = Modifier.weight(1f)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "剩余电量",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            AutoFitNumber(
                                text = formatOneDecimal(kwhAnim.value),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(
                                "度",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                    }
                }

                // 预计可用天数卡片
                TonalCard(modifier = Modifier.weight(1f)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "预计可用",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            AutoFitNumber(
                                text = formatInteger(daysAnim.value),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(
                                "天",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                    }
                }
            }
        }

        // 用电统计：卡片常驻（时段标签一直在），只有设备没上报过的时段不画柱子
        item {
            PowerBarChart(
                title = usageTitle(StatsPeriodStore.period),
                data = usageBars,
                isActive = isActive,
            )
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

// 保留一位小数的数字格式化（滚动动画过程中也始终一位小数）
private fun formatOneDecimal(value: Float): String {
    return String.format(java.util.Locale.US, "%.1f", value)
}

// 整数格式化（天数等不需要小数的值，滚动动画过程中始终取整）
private fun formatInteger(value: Float): String {
    return value.roundToInt().toString()
}

/**
 * 把"上次同步时间"格式化成便于扫读的短文本。
 * 今天只显示时分（HH:mm），跨天补上日期（MM-dd HH:mm），避免主页出现一长串时间。
 */
private fun formatSyncTime(epochMs: Long): String {
    if (epochMs <= 0L) return "—"
    val zone = java.time.ZoneId.systemDefault()
    val time = java.time.Instant.ofEpochMilli(epochMs).atZone(zone)
    val pattern = if (time.toLocalDate() == java.time.LocalDate.now(zone)) "HH:mm" else "MM-dd HH:mm"
    return java.time.format.DateTimeFormatter.ofPattern(pattern).format(time)
}

// 自适应字号的数字：根据可用宽度动态缩小字号，保证页面缩放最大/卡片变窄时也不撑破卡片。
// 用最宽的可能文本（888.8，三位整数+一位小数）测量，字号只随容器宽度变化，动画过程中恒定不跳变。
@Composable
private fun AutoFitNumber(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight = FontWeight.Bold,
    maxFontSizeSp: Float = 45f,
    minFontSizeSp: Float = 18f,
) {
    val textMeasurer = rememberTextMeasurer()
    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        val maxWidthPx = constraints.maxWidth
        val fontSizeSp = remember(maxWidthPx) {
            // 二分查找能放进容器的最宽数字"888.8"的最大字号
            var lo = minFontSizeSp
            var hi = maxFontSizeSp
            var best = minFontSizeSp
            repeat(12) {
                val mid = (lo + hi) / 2f
                val width = textMeasurer.measure(
                    AnnotatedString("888.8"),
                    TextStyle(fontSize = mid.sp, fontWeight = fontWeight),
                ).size.width
                if (width <= maxWidthPx) {
                    best = mid
                    lo = mid
                } else {
                    hi = mid
                }
            }
            best
        }
        Text(
            text = text,
            color = color,
            fontSize = fontSizeSp.sp,
            fontWeight = fontWeight,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LiquidPowerGauge(
    ratio: Float,
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
) {
    val surface = MaterialTheme.colorScheme.surfaceContainer
    // 液面颜色与「同步给 ESP32 的颜色」同源：见 BatteryLiquidStyle
    val liquidColor = BatteryLiquidStyle.liquidColor(MaterialTheme.colorScheme.primary, surface)

    // 时长按「动画速率」等比缩放，基准见 INTRO_BASE_MS / FOLLOW_BASE_MS
    val introMs = AnimationStore.scaledDuration(INTRO_BASE_MS)
    val followMs = AnimationStore.scaledDuration(FOLLOW_BASE_MS)

    // 液体波浪相位。
    //
    // 为什么不用 rememberInfiniteTransition：Pager 的 beyondViewportPageCount 把 4 页
    // 全部预组合了，切到「设备」页时主页仍在组合树里 —— 无限动画会继续每帧推进，
    // 驱动主页一路重组/布局/重绘，哪怕根本看不见。3200ms 一圈地白跑。
    //
    // 为什么也不简单用 LaunchedEffect(isActive) 重启一个 Animatable：那样每次切回来
    // 相位都会从某个值重新插值到 2π，接近终点时几乎不位移、被反复重启时进度被重置，
    // 波浪看起来像在抽搐（这也是之前改成"常驻"的原因）。
    //
    // 现在的做法：相位 = 恢复时的相位 + 真实经过时间换算的角度。
    // 不可见时协程直接退出，一帧都不请求；回来时从停下的相位继续，视觉上完全连续。
    val wavePhase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isActive) {
        if (!isActive) return@LaunchedEffect
        val startPhase = wavePhase.floatValue
        val startNanos = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                val elapsedMs = (now - startNanos) / 1_000_000f
                wavePhase.floatValue =
                    (startPhase + elapsedMs / WAVE_PERIOD_MS * TWO_PI_F) % TWO_PI_F
            }
        }
    }

    // 液体填充动画：首次入场从 0 升到目标水位，之后的数据变化只做平滑跟随。
    // fillRatio 同时驱动液位高度和中心百分比数字，二者实时同步。
    // 关闭动画开关时直接跳到目标水位，不播放生长过程。
    // 冷启动必须等启动窗退出（AppIntro）：这段上涨原先在遮罩背后就播完了。
    val introOpen = AppIntro.open
    // 缓动曲线（线性 / 贝塞尔）：由「动画 → 动画类型」统一切换
    val easing = AnimationStore.easing.composeEasing()
    val fillRatio = remember { Animatable(if (AnimationStore.batteryFill) 0f else ratio) }

    // 是否已经播过「0 → 水位」的入场上涨。
    // 页面在 HorizontalPager 里常驻不销毁，这个标记让入场只发生在冷启动那一次；
    // 之后无论是 BLE 数据更新还是切页返回，都从当前水位平滑过渡到新目标。
    // 之前没有这个标记，LaunchedEffect 的 key 一带上 ratio 就变成了
    // 「只要电量变了就归零重播」—— 冷启动用 0.43 占位、真实数据到达后归零再涨，
    // 屏幕上就是「涨到一半、突然掉空、又涨一遍」。
    // key 带上 easing：换曲线类型后重播一次入场，直观对比线性 / 贝塞尔
    val introFilled = remember(AnimationStore.easing, AnimationStore.speed) { mutableStateOf(false) }

    LaunchedEffect(isActive, introOpen, ratio, AnimationStore.batteryFill, AnimationStore.speed) {
        if (!isActive) return@LaunchedEffect

        if (!AnimationStore.batteryFill) {
            fillRatio.snapTo(ratio)
            return@LaunchedEffect
        }

        if (!introOpen) {
            // 启动窗还盖着：停在空水位等。闸门打开后 introOpen 变化会重启本效果。
            fillRatio.snapTo(0f)
            return@LaunchedEffect
        }

        if (!introFilled.value) {
            // 冷启动的第一次：从空涨到目标水位
            introFilled.value = true
            fillRatio.snapTo(0f)
            fillRatio.animateTo(
                targetValue = ratio,
                animationSpec = tween(
                    durationMillis = introMs,
                    easing = easing,
                ),
            )
        } else {
            // 数据更新 / 切页返回：从当前水位续涨（或回落），不复位、不重播。
            // 时长比入场短 —— 这是"数值变化"的反馈，不该让用户再等一遍入场时长。
            fillRatio.animateTo(
                targetValue = ratio,
                animationSpec = tween(
                    durationMillis = followMs,
                    easing = easing,
                ),
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(150.dp),
        contentAlignment = Alignment.Center,
    ) {
        // 横放的手机充电图标：左侧电池主体（圆角矩形 + 液体）+ 右侧极耳
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 电池主体（含液体波浪 + 百分比）
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(28.dp))
                        .background(surface, RoundedCornerShape(28.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(28.dp)),
                ) {
                    val amplitude = 7.dp.toPx()
                    val wavelength = size.height / 1.4f
                    // 液体从左向右填充：液面在右侧，x 由 fillRatio 决定
                    val liquidRight = size.width * fillRatio.value

                    // 液体主体（从左侧到右侧液面）
                    val liquidPath = Path().apply {
                        moveTo(0f, 0f)
                        // 沿右边缘从上到下画波浪
                        var y = 0f
                        while (y <= size.height) {
                            val x = liquidRight + amplitude * sin((y / wavelength * 2f * PI.toFloat()) + wavePhase.floatValue)
                            lineTo(x, y)
                            y += 4f
                        }
                        lineTo(0f, size.height)
                        close()
                    }
                    // 液体色已包含 0.9 alpha 与外壳底色的混合结果，直接不透明绘制
                    drawPath(liquidPath, liquidColor)

                    // 液面高光（右侧一条竖亮线）
                    drawPath(
                        path = Path().apply {
                            moveTo(liquidRight + amplitude, 0f)
                            var y = 0f
                            while (y <= size.height) {
                                val x = liquidRight + amplitude * sin((y / wavelength * 2f * PI.toFloat()) + wavePhase.floatValue)
                                lineTo(x, y)
                                y += 4f
                            }
                        },
                        color = Color.White.copy(alpha = 0.5f),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }

                // 中心文字：数字单独居中，百分号在数字右侧（用左侧透明占位抵消百分号宽度）
                Row(verticalAlignment = Alignment.Bottom) {
                    // 透明占位：与右侧百分号等宽等高，让数字精确居中
                    Text(
                        text = "%",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.Transparent,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    Text(
                        text = "${(fillRatio.value * 100).toInt()}",
                        fontSize = 44.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "%",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                        // 与左侧数字同色：原来用 onSurfaceVariant，在深色下偏灰，
                        // 和 44sp 的白色数字拼在一起像掉了一层
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
            }

            // 右侧极耳（充电触点）：与主体一致的极细外框
            Box(
                modifier = Modifier
                    .width(12.dp)
                    .height(52.dp)
                    .padding(start = 4.dp)
                    .clip(RoundedCornerShape(topEnd = 6.dp, bottomEnd = 6.dp))
                    .background(surface)
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(topEnd = 6.dp, bottomEnd = 6.dp)),
            )
        }
    }
}

@Composable
private fun PowerBarChart(
    title: String,
    data: List<UsageStore.Bar>,
    isActive: Boolean = true,
) {
    val primary = MaterialTheme.colorScheme.primary

    // 冷启动闸门：启动窗盖着时不跑生长动画，见文件末尾 AppIntro 的说明
    val introOpen = AppIntro.open
    // 缓动曲线（线性 / 贝塞尔）：由「动画 → 动画类型」统一切换
    val easing = AnimationStore.easing.composeEasing()

    // ── 纵轴量程：自适应 ────────────────────────────────────────────────
    // 柱子画的是「那个时刻还剩多少度」。如果纵轴从 0 度画满整个容量（80 度），
    // 宿舍一天只掉一两度，七根柱子会几乎等高、看不出任何趋势；所以量程跟着数据走：
    // 基线 = 最小值再往下留 20% 余量，顶端 = 最大值再往上留 5%，
    // 并在标题右侧把实际范围写成文字，避免被误读成「从 0 开始」。
    val values = data.mapNotNull { it.kwh }
    val hasAny = values.isNotEmpty()
    val lo = values.minOrNull() ?: 0f
    val hi = values.maxOrNull() ?: 0f
    // 读数几乎没变化时给一个最小跨度，否则柱子会把 0.01 度的抖动放大成剧烈起伏
    val span = (hi - lo).coerceAtLeast(0.5f)
    val axisBase = (lo - span * 0.2f).coerceAtLeast(0f)
    val axisTop = hi + span * 0.05f
    val axisRange = (axisTop - axisBase).coerceAtLeast(0.1f)

    // 柱顶数值要在 Canvas 里画，先用 TextMeasurer 排好版，避免每帧重新测量
    val textMeasurer = rememberTextMeasurer()
    val valueColor = MaterialTheme.colorScheme.onSurfaceVariant
    val valueLayouts = remember(data, valueColor, textMeasurer) {
        data.map { bar ->
            bar.kwh?.let { kwh ->
                textMeasurer.measure(
                    text = AnnotatedString(formatKwh(kwh)),
                    style = TextStyle(
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium,
                        color = valueColor,
                    ),
                )
            }
        }
    }

    // 每根柱子独立的生长进度（0→1），错峰启动 + 先快后慢
    // 关闭动画时初始值即为 1f，柱子进入界面直接立满。
    // 没有上报的时段（kwh == null）不参与动画，也不画柱子。
    val barProgress = remember(data) {
        data.map { Animatable(if (AnimationStore.barChart && it.kwh != null) 0f else 1f) }
    }

    // 上一次已经播过生长动画的那份数据。
    // 用来区分两种让本效果重启的原因：
    //   - isActive 变化（切页返回）→ data 没变，跳过，柱子保持立满的终态；
    //   - data 变化（来了新采样点）→ 必须重播，因为上面的 barProgress 会随
    //     remember(data) 一起重建，Animatable 又回到 0，不播就是一排 0 高度。
    // key 带上 easing：换曲线类型后把去重标记一并清掉，柱子会按新曲线重新长一遍
    val lastAnimatedData = remember(AnimationStore.easing, AnimationStore.speed) {
        mutableStateOf<List<UsageStore.Bar>?>(null)
    }

    // 与整页共用一条时间线：总时长 INTRO_BASE_MS（按速率缩放），
    // 单根柱子仍用固定时长 BAR_GROW_BASE_MS（同样缩放），
    // 错峰间隔由「总时长 − 单根时长」在可见柱子之间平分推出 ——
    // 于是末根柱子正好在总时长上落位，和液柱 / 数字 / 辐射同时收尾。
    // 柱子数量会随统计周期变（8 / 7 / 6 根），所以间隔必须现算，不能写死 70ms。
    val barTotalMs = AnimationStore.scaledDuration(INTRO_BASE_MS)
    val barGrowMs = AnimationStore.scaledDuration(BAR_GROW_BASE_MS)

    LaunchedEffect(
        isActive, introOpen, data,
        AnimationStore.barChart, AnimationStore.speed,
    ) {
        if (!isActive) return@LaunchedEffect
        if (AnimationStore.barChart) {
            // 先复位再错峰生长。这一步也会执行于 isActive 变化时，所以下面必须做去重判断。
            barProgress.forEachIndexed { index, anim ->
                anim.snapTo(if (data[index].kwh != null) 0f else 1f)
            }
            // 冷启动：停在「全部 0 高度」等启动窗退出，否则错峰生长
            // 会在遮罩背后跑完，撤窗时柱子已经立满。
            if (!introOpen) return@LaunchedEffect

            // 同一份数据、只是切页回来：保持终态，不重播入场
            if (lastAnimatedData.value == data) {
                barProgress.forEach { it.snapTo(1f) }
                return@LaunchedEffect
            }
            lastAnimatedData.value = data

            // 有数据的柱子才参与错峰，空时段（kwh == null）不占位置，
            // 否则周期一换（可见柱数变化）末根就会提前或延后收尾。
            val drawn = data.count { it.kwh != null }
            val stagger = if (drawn > 1) {
                (barTotalMs - barGrowMs).coerceAtLeast(0) / (drawn - 1)
            } else {
                0
            }

            var order = 0
            barProgress.forEachIndexed { index, anim ->
                if (data[index].kwh == null) return@forEachIndexed
                val startDelay = (order * stagger).toLong()
                order++
                launch {
                    delay(startDelay)
                    anim.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = barGrowMs,
                            easing = easing,
                        ),
                    )
                }
            }
        } else {
            barProgress.forEach { it.snapTo(1f) }
        }
    }

    TonalCard(modifier = Modifier.padding(horizontal = 16.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.DateRange,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (hasAny) {
                    Spacer(Modifier.weight(1f))
                    // 量程是自适应的，把范围写出来，柱高才不会被误读成「占满容量的比例」
                    Text(
                        "${formatKwh(axisBase)}–${formatKwh(axisTop)} 度",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 画布顶部要给柱顶数值留出空间，否则最高那根的数字会顶出卡片
            val valueHeight = valueLayouts.filterNotNull().maxOfOrNull { it.size.height } ?: 0

            if (hasAny) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                ) {
                    val slotWidth = size.width / data.size
                    val barWidth = slotWidth * 0.5f
                    val labelSpace = valueHeight + 3.dp.toPx()
                    val chartHeight = size.height - labelSpace

                    data.forEachIndexed { index, bar ->
                        // 这个时段设备没上报过 —— 留空，不画成 0 度
                        val value = bar.kwh ?: return@forEachIndexed
                        // 柱高 = 该时刻剩余度数在自适应量程里的位置
                        val fullHeight =
                            ((value - axisBase) / axisRange).coerceIn(0f, 1f) * chartHeight
                        // 当前高度 = 目标高度 × 生长进度（从底部向上长）
                        val barHeight = fullHeight * barProgress[index].value
                        val x = index * slotWidth + (slotWidth - barWidth) / 2f

                        // 柱体
                        drawRoundRect(
                            color = if (index == data.lastIndex) primary else primary.copy(alpha = 0.45f),
                            topLeft = Offset(x, size.height - barHeight),
                            size = Size(barWidth, barHeight),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()),
                        )

                        // 柱顶的剩余度数，跟着柱子一起从底部升起
                        valueLayouts[index]?.let { layout ->
                            drawText(
                                layout,
                                topLeft = Offset(
                                    x = x + (barWidth - layout.size.width) / 2f,
                                    y = size.height - barHeight - layout.size.height - 1.dp.toPx(),
                                ),
                            )
                        }
                    }
                }
            } else {
                // 一个采样点都还没有：不留一块空白画布，直接说明原因
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(80.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "暂无设备上报数据",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth()) {
                data.forEach { bar ->
                    Text(
                        text = bar.label,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * 状态卡底色的染色强度：把 primary 压到这个透明度，再盖在普通卡片的底材上。
 *
 * 原先这里是整块 `colorScheme.primary`。在 Expressive 色板 + 2025 规范下，
 * 深色模式的主色本身就是高亮度（tone 80~90）、高彩度的，一整块铺满 380×88dp，
 * 进主页第一眼就被它拽走 —— 比真正的重点（电量液柱）还抢眼。
 * 现在只保留「同一个色相」，亮度交给底材吸收：卡还是那张卡，但退到背景层。
 * 用透明度而不是 primaryContainer，是因为后者在「鲜艳 / 张扬」这些色板下
 * 依然会很跳，透明度混色在各种色板、浅色 / 深色 / 纯黑（AMOLED）下都稳定。
 */
private const val STATUS_CARD_TINT = 0.18f

// 设备状态卡片：底色是「薄薄一层主色」，不随连接状态变色 ——
// 状态由右侧徽标 + 徽标下面那行小字表达：未连接是一团浅色 + 灰字，连上转一圈、变绿。
@Composable
private fun DeviceStatusCard(isActive: Boolean = true) {
    val connection = DeviceConnectionStore.state
    val connected = connection.isConnected

    val cardColor = MaterialTheme.colorScheme.primary
        .copy(alpha = STATUS_CARD_TINT)
        .compositeOver(MaterialTheme.colorScheme.surfaceBright)
    val contentColor = MaterialTheme.colorScheme.onSurface

    // 冷启动闸门：启动窗盖着时不跑，否则徽标的形变会在遮罩背后播完
    val introOpen = AppIntro.open

    // 右上角大徽标的进度：0（浅色圆）→ 1（绿色锯齿）。初值 0：进页面先是浅的。
    val badge = remember { Animatable(0f) }

    LaunchedEffect(
        isActive, introOpen, connected,
        AnimationStore.deviceRadiation, AnimationStore.speed,
    ) {
        val morphMs = AnimationStore.scaledDuration(BADGE_MORPH_BASE_MS)
        val closeMs = AnimationStore.scaledDuration(BADGE_CLOSE_BASE_MS)

        // 不在前台就什么都不做，保持现状：等切回来再播，别在后台偷偷跑完
        if (!isActive) return@LaunchedEffect

        val target = if (connected) 1f else 0f

        // 动效总开关关掉：直接落位
        if (!AnimationStore.deviceRadiation) {
            badge.snapTo(target)
            return@LaunchedEffect
        }

        if (connected && !introOpen) {
            // 启动窗还盖着：停在浅色圆，等闸门打开再演
            badge.snapTo(0f)
            return@LaunchedEffect
        }

        // 开启用回弹曲线（会略微过冲，再收回来），关闭用 easeInCubic 收得干脆
        badge.animateTo(
            targetValue = target,
            animationSpec = tween(
                durationMillis = if (connected) morphMs else closeMs,
                easing = if (connected) BadgeOpenEasing else BadgeCloseEasing,
            ),
        )
    }

    // 卡片高度不动（88dp）。徽标改成卡片内部的一层：右侧、垂直居中、离边 12dp——
    // 之前它骑在右上角、还探出去 6dp，配上 16dp 的卡片圆角，看起来像"没对齐"。
    TonalCard(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth(),
        containerColor = cardColor,
        contentColor = contentColor,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(88.dp),
        ) {
            // 左侧：乐鑫 logo + 品牌名，下面一行连接状态（状态不能只靠形状和颜色传达）。
            // end 留 88dp = 徽标 64dp + 边距 12dp + 间隙 12dp，文字不会钻到徽标底下。
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 16.dp, end = 88.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_espressif),
                    contentDescription = "乐鑫",
                    modifier = Modifier.size(40.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = "ESPRESSIF",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp,
                        color = contentColor,
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (connected) Color(0xFF4CAF50)
                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                ),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (connected) "已连接 · 实时同步" else "未连接",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (connected) {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.86f)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }

            DeviceStatusBadge(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 12.dp),
                progress = badge.value,
                size = 64.dp,
                connected = connected,
            )
        }
    }
}

/**
 * 状态卡右侧的徽标。
 *
 * 一个进度驱动形状、旋转、缩放、颜色，彼此才不会脱节（曲线由外层给，
 * 开启带回弹、关闭收得干脆）：
 * 1. 形状 —— 圆 ↔ 九边饼干（Morph）；
 * 2. 旋转 —— 形状转 120°，绕自己的中心转，不是绕画布原点；
 * 3. 缩放 —— 0.88 → 1，连接时整体涨一下；
 * 4. 颜色 —— 未连接是一团淡色（白 22% 玻璃 + 半透明白图标），连上推到实心绿 + 纯白图标。
 *
 * 图标本身不做任何过渡：Font Awesome 的 link-slash / link 在进度过半时直接换掉，
 * 不旋转、不淡入、不形变 —— 只有外面那层形状在动。
 *
 * ⚠️ 这里**不能**假定「路径是半径 1、圆心 0,0」：MaterialShapes 给出的是归一化
 * 多边形（单位盒子里的一坨），Font Awesome 的 link 墨迹中心也在 352 而不是 320。
 * 之前按固定值平移 + 缩放，形状就整体甩到画布左上/右下，白色链接图标跑到绿色
 * 饼干外面去 —— 徽标看着像"没对齐"。现在两条路径都先量自己的包围盒，
 * 再把包围盒中心对到画布中心，换任何形状 / 图标都不会再偏。
 */
@Composable
private fun DeviceStatusBadge(
    progress: Float,
    size: Dp,
    modifier: Modifier = Modifier,
    connected: Boolean = false,
) {
    // Morph 的构造要测量两条轮廓并按弧长配对，只做一次
    val morph = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }
    // toPath 产出的是平台 Path，复用一份再包成 Compose Path，避免每帧 new
    val rawPath = remember { android.graphics.Path() }
    // 两个图标只解析一次（都是 640×640 的 Font Awesome 路径）
    val linkPath = remember { PathParser().parsePathString(ICON_LINK).toPath() }
    val linkOffPath = remember { PathParser().parsePathString(ICON_LINK_OFF).toPath() }

    val p = progress.coerceIn(0f, 1f)

    // 未连接：淡色的一团（白 22% 玻璃 + 55% 白图标），不抢卡片的色；
    // 连上：推到实心绿，图标纯白，整体再放大一点
    val fill = androidx.compose.ui.graphics.lerp(Color.White.copy(alpha = 0.22f), Color(0xFF4CAF50), p)
    val ink = androidx.compose.ui.graphics.lerp(Color.White.copy(alpha = 0.55f), Color.White, p)
    val grow = 0.88f + 0.12f * p

    Canvas(
        modifier = modifier
            .size(size)
            .semantics {
                contentDescription = if (connected) "设备已连接" else "设备未连接"
            },
    ) {
        val d = this.size.minDimension

        // ① 形状：按包围盒等比放大到目标直径，再对到画布中心
        val shapePath = morph.toPath(progress, rawPath).asComposePath()
        val sb = shapePath.getBounds()
        val shapeScale = (d * 0.94f * grow) / maxOf(sb.width, sb.height).coerceAtLeast(1f)
        withTransform({
            translate(d / 2f, d / 2f)
            // 绕画布中心（= 形状中心）转，形状才不会一边转一边绕圈
            rotate(p * 120f, pivot = Offset.Zero)
            scale(shapeScale, shapeScale, pivot = Offset.Zero)
            translate(-(sb.left + sb.width / 2f), -(sb.top + sb.height / 2f))
        }) {
            drawPath(shapePath, fill)
        }

        // ② 图标：同样按自己的包围盒居中，宽度取徽标的 46%。
        // 不跟形状一起转、不过渡，进度过半直接换一个 —— 图标本身没有任何动画
        val iconPath = if (p >= 0.5f) linkPath else linkOffPath
        val ib = iconPath.getBounds()
        val iconScale = (d * 0.46f) / maxOf(ib.width, ib.height).coerceAtLeast(1f)
        withTransform({
            translate(d / 2f, d / 2f)
            scale(iconScale, iconScale, pivot = Offset.Zero)
            translate(-(ib.left + ib.width / 2f), -(ib.top + ib.height / 2f))
        }) {
            drawPath(iconPath, ink)
        }
    }
}

// Font Awesome Free 7.3.1 的 link / link-slash（solid），viewBox 640×640。
// 路径直接内联：两个图标靠 alpha 交叉淡入，不需要各自的 composable 图片。
private const val ICON_LINK =
    "M451.5 160C434.9 160 418.8 164.5 404.7 172.7C388.9 156.7 370.5 143.3 350.2 133.2C378.4 109.2 414.3 96 451.5 96C537.9 96 608 166 608 252.5C608 294 591.5 333.8 562.2 363.1L491.1 434.2C461.8 463.5 422 480 380.5 480C294.1 480 224 410 224 323.5C224 322 224 320.5 224.1 319C224.6 301.3 239.3 287.4 257 287.9C274.7 288.4 288.6 303.1 288.1 320.8C288.1 321.7 288.1 322.6 288.1 323.4C288.1 374.5 329.5 415.9 380.6 415.9C405.1 415.9 428.6 406.2 446 388.8L517.1 317.7C534.4 300.4 544.2 276.8 544.2 252.3C544.2 201.2 502.8 159.8 451.7 159.8zM307.2 237.3C305.3 236.5 303.4 235.4 301.7 234.2C289.1 227.7 274.7 224 259.6 224C235.1 224 211.6 233.7 194.2 251.1L123.1 322.2C105.8 339.5 96 363.1 96 387.6C96 438.7 137.4 480.1 188.5 480.1C205 480.1 221.1 475.7 235.2 467.5C251 483.5 269.4 496.9 289.8 507C261.6 530.9 225.8 544.2 188.5 544.2C102.1 544.2 32 474.2 32 387.7C32 346.2 48.5 306.4 77.8 277.1L148.9 206C178.2 176.7 218 160.2 259.5 160.2C346.1 160.2 416 230.8 416 317.1C416 318.4 416 319.7 416 321C415.6 338.7 400.9 352.6 383.2 352.2C365.5 351.8 351.6 337.1 352 319.4C352 318.6 352 317.9 352 317.1C352 283.4 334 253.8 307.2 237.5z"

private const val ICON_LINK_OFF =
    "M73 39.1C63.6 29.7 48.4 29.7 39.1 39.1C29.8 48.5 29.7 63.7 39 73.1L567 601.1C576.4 610.5 591.6 610.5 600.9 601.1C610.2 591.7 610.3 576.5 600.9 567.2L478.9 445.2C483.1 441.8 487.2 438.1 491 434.3L562.1 363.2C591.4 333.9 607.9 294.1 607.9 252.6C607.9 166.2 537.9 96.1 451.4 96.1C414.1 96.1 378.3 109.4 350.1 133.3C370.4 143.4 388.8 156.8 404.6 172.8C418.7 164.5 434.8 160.1 451.4 160.1C502.5 160.1 543.9 201.5 543.9 252.6C543.9 277.1 534.2 300.6 516.8 318L445.7 389.1C441.8 393 437.6 396.5 433.1 399.6L385.6 352.1C402.1 351.2 415.3 337.7 415.8 321C415.8 319.7 415.8 318.4 415.8 317.1C415.8 230.8 345.9 160.2 259.3 160.2C240.1 160.2 221.4 163.7 203.8 170.4L73 39.1zM257.9 224C258.5 224 259 224 259.6 224C274.7 224 289.1 227.7 301.7 234.2C303.5 235.4 305.3 236.5 307.2 237.3C334 253.6 352 283.2 352 316.9C352 317.3 352 317.7 352 318.1L257.9 224zM378.2 480L224 325.8C225.2 410.4 293.6 478.7 378.1 479.9zM171.7 273.5L126.4 228.2L77.8 276.8C48.5 306.1 32 345.9 32 387.4C32 473.8 102 543.9 188.5 543.9C225.7 543.9 261.6 530.6 289.8 506.7C269.5 496.6 251 483.2 235.2 467.2C221.2 475.4 205.1 479.8 188.5 479.8C137.4 479.8 96 438.4 96 387.3C96 362.8 105.7 339.3 123.1 321.9L171.7 273.3z"
