package com.dvplayer.ui.tv

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.robolectric.RuntimeEnvironment

/**
 * TV 屏幕 Robolectric 测试的共享底座：组合规则 + 应用上下文 + 时序助手。
 *
 * 时钟口径（实测定型）：一律用默认自动时钟；渲染收敛走 [settle]，
 * 虚拟时间推进走 `compose.mainClock.advanceTimeBy`（防抖窗口）或
 * [advanceFrames]（抽屉等补间动画）。不用手动时钟（autoAdvance=false）——
 * Robolectric 下真实屏幕上的点击在手动时钟里不生效。
 *
 * [awaitUi] 收敛后台线程（Dispatchers.IO / 加载线程）写回的状态：轮询
 * waitForIdle + 短睡直到条件成立。发现页 matchAll、资料页资料抓取、首页
 * feed 加载这类落点时机不由帧钉住，用它的超时分支报错比语义断言报错好读。
 *
 * 「所有文件访问」授权态：JVM 上没有 [android.os.Environment.isExternalStorageManager]
 * 的 shadow（真跑会抛），每个用例前经 [allFilesAccessQuery] 测试缝注入
 * 缺省未授权（新装应用的初始态），跑完还原生产缺省——组合设置页 /
 * 源表单的类不必各自记着注入。用例要授权态就在使用前改缝。
 */
abstract class TvScreenTestBase {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    protected val context: Context get() = RuntimeEnvironment.getApplication()

    /** 生产缺省实现：任何用例改动测试缝之前捕获，[tearDown] 还原用。 */
    private val productionAllFilesAccessQuery = allFilesAccessQuery

    @org.junit.Before
    fun seedUngrantedAllFilesAccess() {
        allFilesAccessQuery = { false }
    }

    @org.junit.After
    fun restoreAllFilesAccessQuery() {
        allFilesAccessQuery = productionAllFilesAccessQuery
    }

    /** 收敛渲染与挂起的工作（不动虚拟时间）。 */
    protected fun settle() = compose.waitForIdle()

    /** 推进 n 帧（默认帧长下足以走完 180ms 的抽屉进入动画）。 */
    protected fun advanceFrames(frames: Int = 25) {
        repeat(frames) { compose.mainClock.advanceTimeByFrame() }
        compose.waitForIdle()
    }

    /** 轮询等待异步落定的 UI 状态；超时直接报错。 */
    protected fun awaitUi(maxWaitMs: Long = 8_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            if (System.currentTimeMillis() >= deadline) {
                error("awaitUi 超时（${maxWaitMs}ms），条件未成立")
            }
            Thread.sleep(25)
        }
    }
}
