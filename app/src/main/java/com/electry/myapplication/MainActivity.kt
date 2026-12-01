package com.electry.myapplication

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.electry.myapplication.ble.BleManager
import com.electry.myapplication.ui.MainScreen
import com.sukisu.ultra.ui.LocalUiMode
import com.sukisu.ultra.ui.UiMode
import com.sukisu.ultra.ui.theme.KernelSUTheme

class MainActivity : ComponentActivity() {

    /**
     * 进程创建时刻。
     *
     * 启动窗（StartingWindow）是系统在进程起来的同时挂上屏幕的，
     * 而 `installSplashScreen()` 已经晚于那一刻（Activity.onCreate 之前，
     * 进程 fork、Application 初始化都还要时间）。用 onCreate 计时，
     * 会把这段"进程启动"的时间也算进动画时长里 —— 结果就是
     * AVD 早就播完了，窗口却还要再定格几百毫秒。
     * `Process.getStartUptimeMillis()` 是最接近"启动窗出现那一刻"的公开时间戳。
     */
    private val processStartUptime = Process.getStartUptimeMillis()

    /** 超时兜底、撤窗后开闸、以及下面那次"强制打帧"都走主线程，统一一个 Handler */
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 启动窗是否已经撤掉（撤掉后就不必再强制打帧） */
    @Volatile
    private var splashGone = false

    /**
     * 是否已经有过一次"绘制尝试"。
     *
     * 只有已经尝试过绘制，才说明组合与布局都完成了、只差最后那一下绘制被
     * pre-draw 监听取消掉。在这之前主动 invalidate 只会把一张空背景画上去
     * （那时撤窗会看到一片纯色），所以必须等它出现。
     */
    @Volatile
    private var sawDrawPass = false

    /**
     * 到动画结束时刻**主动打一帧**。
     *
     * ── 为什么必须这么做（这是"第 4 格填满后还卡 0.5s"的真正原因）────────
     * core-splashscreen 在 API 31+ 上没有"定时撤窗"这种能力：它注册的是
     * `android.R.id.content` 的 **OnPreDrawListener**（见 SplashScreen.kt 的 Impl31）：
     *
     *     onPreDraw() { if (keepOnScreen()) return false; ... }
     *
     * 返回 false 会让 ViewRootImpl **取消这一帧的绘制**（cancelDraw），
     * 于是"应用首帧还没画过"，系统就一直拿启动窗挡着。
     * 关键在于：**这个判断只在"发生一次绘制"时才会执行**。
     * AVD 播完（450ms）之后若界面没有任何东西触发重绘，就没入去问它
     * 一句"现在可以走了吗"，窗口只能一直立着 —— 直到下一次重绘碰巧发生。
     *
     * 而实测那"下一次重绘"恰好是 `contentReady`（pager 预组合其余三页）带来的
     * 重组帧，它自己又要跑几百毫秒，于是就成了"播完 + 定格几百毫秒"。
     *
     * 所以：到点自己 invalidate，给判定一次机会。这一帧没有重组，
     * 只做首次绘制（组合/布局早在 450ms 前就完成了），开销很小。
     * 每 80ms 补一次、直到撤窗成功或到 1s 上限，防止某一帧被系统丢掉。
     */
    private val kickDraw = object : Runnable {
        override fun run() {
            if (splashGone) return
            val decor = window?.decorView
            if (decor != null && decor.isAttachedToWindow && sawDrawPass) {
                log("kick draw @${elapsed()}")
                decor.invalidate()
            }
            if (!splashGone && elapsed() < KICK_UNTIL_MS) {
                mainHandler.postDelayed(this, KICK_INTERVAL_MS)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 必须早于 super.onCreate：只有这时才拿得到启动窗，才能接管它的去留
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        log("onCreate @${elapsed()}")

        // ── 撤窗条件：只看动画时长，不等首帧 ──────────────────────────────
        // 条件为 true 时，上面那个 pre-draw 监听会取消绘制，所以"首帧"被推到
        // 450ms 之后 —— 这是系统的设计（宁可挡着也不能露出半成品）。
        // 我们能做的是让 450ms 那一刻的重绘足够便宜（kickDraw + MainScreen 的延迟预组合）。
        splashScreen.setKeepOnScreenCondition {
            SystemClock.uptimeMillis() - processStartUptime < SPLASH_ANIM_MS
        }

        // 只做观测：记录每一次"绘制机会"，能直接看出时间花在哪一帧
        attachDrawProbe()

        splashScreen.setOnExitAnimationListener { provider ->
            splashGone = true
            log("splash exit @${elapsed()}")
            mainHandler.removeCallbacks(kickDraw)
            // 一帧淡出都不做，整块窗口直接消失。
            // 之前的 180ms alpha 淡出会让图标半透明地叠在已经画好的主页上 ——
            // 那就是"主页上层还留着 0.3s 图标"。
            provider.remove()

            // 窗口先消失，下一帧才放行主页动画。
            // post 而不是就地调用：就地调用的话开闸与撤窗在同一帧发生，
            // 视觉上是"图标还在、液柱已经开始涨"；post 到下一帧才是纯粹的
            // 「入场窗没了 → 主页动画开始」。
            mainHandler.post { AppIntro.openGate() }
        }

        // 动画一结束就要有"一次绘制"，否则撤窗判定根本没有机会执行
        mainHandler.postDelayed(kickDraw, SPLASH_ANIM_MS)

        // 兜底：个别 ROM 不回调退出监听。那种情况下闸门必须自己打开，
        // 否则液柱永远停在 0 —— 比"动画早播"糟糕得多。
        mainHandler.postDelayed({ AppIntro.openGate() }, INTRO_GATE_TIMEOUT_MS)

        enableEdgeToEdge()
        setContent {
            // 读取主题设置（单一 state，改动时自动重组，主题即时生效）
            val themeState = AppThemeStore.state
            val appSettings = themeState.toAppSettings()
            val pageScale = themeState.pageScale

            // 页面缩放：用 LocalDensity 缩放整个界面（照搬 SukiSU）
            val systemDensity = LocalDensity.current
            val density = remember(systemDensity, pageScale) {
                Density(systemDensity.density * pageScale, systemDensity.fontScale)
            }

            // 关键：默认是 Miuix 小米主题，必须切到 Material 才是 MD3 Expressive
            CompositionLocalProvider(
                LocalDensity provides density,
                LocalUiMode provides UiMode.Material,
            ) {
                KernelSUTheme(appSettings = appSettings) {
                    MainScreen()
                }
            }
        }
    }

    /**
     * App 进入前台 -> 开 BLE 心跳。
     *
     * 固件的休眠判据是"App 连续 2 分钟没有下发任何数据"，所以在用户还看着界面
     * 的时候必须每 60s 说一句话，否则设备会在正常使用中途睡过去，之后所有改动
     * 都变 pending（要重新上电），表现就是"点了没反应"。
     *
     * 放 onStart/onStop 而不是 onResume/onPause：切到系统对话框、下拉通知栏
     * 这类"部分遮挡"不该停心跳（那期间用户还会回来点两下），
     * 只有真正离开 App 才停。
     */
    override fun onStart() {
        super.onStart()
        BleManager.setAppForeground(true)
    }

    override fun onStop() {
        BleManager.setAppForeground(false)
        super.onStop()
    }

    override fun onDestroy() {
        // 闸门超时兜底与强制打帧都不该在 Activity 已销毁后还挂着
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /**
     * 只做观测、不改变行为：把每次 pre-draw（= 系统给过一次"现在能画了吗"的机会）
     * 的时刻打出来。450ms 之后迟迟没有这条日志，就说明界面没人触发重绘，
     * 启动窗只能干等 —— 也就是用户看到的那段定格。
     *
     * 记满 [PROBE_FRAMES] 帧后自己摘掉，正常运行不留任何额外开销。
     */
    private fun attachDrawProbe() {
        val content = findViewById<View>(android.R.id.content) ?: return
        var count = 0
        val probe = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                count++
                sawDrawPass = true
                // 只在观测窗口内打日志：这条日志每帧写一次 logcat，本身就要几毫秒，
                // 留着会拖慢启动后那几百毫秒里的每一帧。
                if (count <= PROBE_FRAMES) log("preDraw #$count @${elapsed()}")
                if (count >= PROBE_FRAMES) {
                    // 必须现取 viewTreeObserver，不能用 attach 时缓存的引用：
                    // ViewRootImpl 重新 attach 时会把监听器迁到**新的** VTO，
                    // 旧引用 isAlive 变 false，检查通过后跳过移除 —— 监听器却还活着，
                    // 于是每帧继续回调（实测刷到 200+ 条，白烧 main thread）。
                    content.viewTreeObserver.removeOnPreDrawListener(this)
                }
                return true
            }
        }
        content.viewTreeObserver.addOnPreDrawListener(probe)
    }

    private fun elapsed(): Long = SystemClock.uptimeMillis() - processStartUptime

    private fun log(msg: String) = Log.d(TAG, msg)

    private companion object {
        const val TAG = "SplashTiming"

        /**
         * 启动图标 AVD 的时长，必须与 themes.xml 的
         * `windowSplashScreenAnimationDuration` 一致（450）。
         *
         * 这个值是"第 4 格刚填满的那一刻"，也是我们第一次请求撤窗的时刻：
         * 再短会把动画切在半路，再长就是白白定格。
         */
        const val SPLASH_ANIM_MS = 450L

        /** 闸门超时兜底：正常路径下 450ms 就会被打开，这里只防 ROM 不回调 */
        const val INTRO_GATE_TIMEOUT_MS = 3000L

        /** 强制打帧的补发间隔：一帧被系统丢掉时，80ms 后还有下一次机会 */
        const val KICK_INTERVAL_MS = 80L

        /** 强制打帧的终止时刻。超过它还不撤窗，说明问题不在"没人重绘"，别再空转 */
        const val KICK_UNTIL_MS = 1000L

        /** 观测探针最多记几帧（够看启动过程就行，之后自动摘掉） */
        const val PROBE_FRAMES = 6
    }
}
