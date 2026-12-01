package com.electry.myapplication

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 启动入场闸门：决定主页的入场动画「什么时候可以开始跑」。
 *
 * ── 为什么需要它 ─────────────────────────────────────────────────────
 * 启动窗（AndroidX SplashScreen）只是盖在 Activity 内容之上的一层系统窗口，
 * 它**不会暂停**下层的 Compose 组合与动画。冷启动时首帧一画完，
 * HomeScreen 里那几个 LaunchedEffect 就已经起跑了：
 *   液柱填充 1400ms / 数字滚动 1400ms / 柱状图 700ms+错峰 / 设备卡辐射 1200ms
 * 而启动窗至少要挡 450ms（themes.xml 的 windowSplashScreenAnimationDuration），
 * 冷启动慢的机器上实际遮盖 1~2 秒。等启动窗撤掉时，动画早就跑完甚至跑了两轮，
 * 眼睛看到的就是「液柱、柱子一瞬间跳到终点」。
 *
 * ── 做法 ─────────────────────────────────────────────────────────────
 * [open] 由 MainActivity 在**启动窗被撤下的那一刻**打开
 * （SplashScreen.setOnExitAnimationListener，这是唯一准确的时点：
 *  setKeepOnScreenCondition 只是决定"什么时候可以退"，不等于"已经退了"）。
 * 主页所有入场动画都订阅 [open]，闸门没开就停在起点（0），开了才从 0 起跑。
 *
 * 时序刻意做成「先消失、后起跑」：
 *   1. 启动图标 AVD 播完（450ms，以进程创建时刻为基准计时）
 *   2. 启动窗整块瞬间移除，不做淡出（淡出会让图标半透明地叠在主页上）
 *   3. 下一帧才开闸，主页液柱从 0 开始涨
 * 不是"重叠过渡"——重叠会看到图标和液柱同时动，像两套界面在打架。
 *
 * ── 边界 ─────────────────────────────────────────────────────────────
 * 进程级一次性状态：一旦打开永久为 true。之后切页返回的行为完全不变
 * （每次回到主页仍然重播动画，因为那时 isActive 会重新变为 true）。
 * [openGate] 幂等，重复调用无副作用（超时兜底会重复调）。
 */
object AppIntro {

    private var _open by mutableStateOf(false)

    /** 启动窗是否已退出。Compose 读到它会自动订阅并重组。 */
    val open: Boolean get() = _open

    /** 打开闸门。幂等。 */
    fun openGate() {
        _open = true
    }
}
