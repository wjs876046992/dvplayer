package com.dvplayer.app

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.dvplayer.core.DvClientInfo
import com.dvplayer.data.trakt.TraktAccess
import com.dvplayer.ui.phone.PhoneApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Emby / Jellyfin 认证头要带设备名和应用版本：建源之前注入。
        DvClientInfo.init(this, "Android")
        // Trakt 应用凭据（打包注入的内置值）：数据层解析凭据前先交给它。
        TraktAccess.initBuiltIn(BuildConfig.TRAKT_CLIENT_ID, BuildConfig.TRAKT_CLIENT_SECRET)
        // 手机竖屏布局固定竖屏；大屏放开方向锁（见 [applyOrientation]）。
        applyOrientation()
        // 内容页是 edge-to-edge：背景自己铺满，系统栏透明，键盘 insets 才拿得到。
        // 播放页是另一个 Activity，仍是原来的全屏窗口配置。
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // 有刘海/挖孔时也让内容铺到屏幕边缘，否则全屏后两侧会留一条黑边。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applySystemBars()
        setContent {
            PhoneApp(
                onPlay = { itemId, seriesId, fromStart, title, resumeMs ->
                    startActivity(
                        Intent(this, PlaybackActivity::class.java)
                            .putExtra("item", itemId)
                            .putExtra("series", seriesId)
                            .putExtra("from_start", fromStart)
                            .putExtra("title", title)
                            // 跨源 / Trakt 续播合并意见（秒）：null = 没有意见，
                            // 播放器按自己的续播点起；0 = 从头播；>0 = 起播候选。
                            .apply { if (resumeMs != null) putExtra("resume_ms", resumeMs) },
                    )
                    // 播放页窗口淡入接管；起播不等动画。
                    PlaybackTransitions.open(this)
                },
                onPlayLive = { url, title, headersJson, proxy ->
                    startActivity(
                        Intent(this, PlaybackActivity::class.java)
                            .putExtra("live_url", url)
                            .putExtra("live_title", title)
                            .putExtra("live_headers", headersJson)
                            .putExtra("live_proxy", proxy),
                    )
                    PlaybackTransitions.open(this)
                },
            )
        }
    }

    /**
     * 每次回到前台都重新摆一次系统栏。
     *
     * 状态栏和导航条都留着（edge-to-edge，底色透明），内容页靠 `DvScaffold`
     * 让出它们的高度。从播放页返回、弹过输入法、插拔耳机都可能让系统栏状态变化，
     * 只在 onCreate 里设一次会漏这些场景。
     */
    override fun onResume() {
        super.onResume()
        // 从横屏播放页退回来：屏幕方向可能还停在横屏，这里重新按屏幅摆方向。
        applyOrientation()
    }

    /**
     * 方向策略按屏幅分档：手机（sw < 600dp）固定竖屏；大屏（平板 / 折叠屏内屏，
     * sw >= 600dp）放开方向锁、跟随设备方向。
     *
     * 锁死竖屏的应用在大屏上会被系统 letterbox，部分 OEM 还会据此把应用当
     * 「仅手机」套兼容窗；界面本就按窗口宽度分档（见 design/DvWindow.kt），
     * 大屏横竖都能铺满，放开锁才是大屏应用的正常形态。
     */
    private fun applyOrientation() {
        val largeScreen = resources.configuration.smallestScreenWidthDp >= 600
        requestedOrientation = if (largeScreen) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applySystemBars()
    }

    private fun applySystemBars() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        // 系统栏都保持可见，所以这里用默认行为：不抢边缘滑动，交还给系统手势。
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        // 状态栏保留：刘海屏把它藏掉以后，顶部会空出一条和镜头一样高的白带。
        controller.show(WindowInsetsCompat.Type.statusBars())
        // 导航条也必须保留可见。**不能隐藏**：沉浸模式下系统会把边缘滑动
        // 让给「唤出系统栏」，直接禁用返回手势——手势事件在输入分发的拦截区
        // 就被系统拿走，应用的 BackHandler / OnBackInvokedCallback 根本收不到，
        // 只剩 ColorOS 那句「再次滑动返回」的退出提示。自己写边缘手势也没用，
        // 因为应用拿不到那些触摸。edge-to-edge 下导航条是透明的，只留一根手势条，
        // 底部的浮空 tab 由 DvScaffold 的 navigationBarsPadding 抬到它上面。
        controller.show(WindowInsetsCompat.Type.navigationBars())
        // 三键导航时别给导航栏加半透明遮罩，保持内容一直铺到屏幕底。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
    }
}
