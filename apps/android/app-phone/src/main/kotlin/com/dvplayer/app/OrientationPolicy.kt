package com.dvplayer.app

import android.content.pm.ActivityInfo

/**
 * 播放页方向与视频比例来源的决策（纯 Kotlin，无 Android 运行时依赖，可单测）。
 *
 * 背景：大屏（sw >= 600dp）上固定方向请求会被系统兼容策略 letterbox / freeform
 * 成小窗——Google 的大屏适配指引明确「锁方向的应用在大屏上会被 letterbox」，
 * Android 16 起更会在 sw>=600dp 上直接忽略方向限制。播放页以前按手机假设用
 * 视频比例强制 PORTRAIT / SENSOR_LANDSCAPE，pad 上只要视频期望方向与显示
 * 自然方向不一致，窗口就变成中间一条横带或窄竖 freeform 窗。大屏现在把方向
 * 交用户 / 系统（与 [MainActivity.applyOrientation] 同口径），手机保留按视频
 * 比例自动选择。
 *
 * 方向判定用的比例是内核算好的显示比例（含 PAR / 旋转，见 [VideoAspectGate]）：
 * 手机拍的竖屏短剧（1920×1080 帧 + 90° 旋转元数据）显示比例是 9:16 竖屏，
 * 用原始解码帧宽高会算成 16:9 被误判成横屏内容强制横放。
 */
internal object OrientationPolicy {

    /**
     * 竖 / 横判定阈值：显示比例低于它算竖屏内容（保持竖屏），否则算横屏内容。
     * 显示比例已含 PAR / 旋转，anamorphic（SAR≠1）与旋转片源在来源处就算对，
     * 阈值只兜「近方形」边界（见修复报告对方屏片源的评估）。
     */
    const val PORTRAIT_ASPECT_THRESHOLD = 0.95f

    /**
     * 按报出的显示比例决定方向请求。
     *
     * @param reportedAspect 内核报出的显示比例（含 PAR / 旋转）；null = 还没报
     *   （起播慢 / 卡缓冲 / 播放失败 / 音频流）。
     * @param largeScreen 当前窗口所在屏幅是否大屏（sw >= 600dp）。
     * @param explicitMode 启动参数显式指定了 mode（截图 / 验收）：验收方向优先，不动。
     * @param manualRotation 用户点过侧边旋转钮：手动意图优先，之后不再自动改。
     *
     * @return 目标 `requestedOrientation`；null = 本次不发请求（保持现状）。
     *  - 显式 mode / 手动旋转：不动（验收与手动意图优先）。
     *  - 大屏：UNSPECIFIED——方向交用户 / 系统；同时释放可能残留的方向锁
     *    （如折叠屏展开后 sw 从 <600 跳到 >=600，手机模式下的锁要解开）。
     *  - 比例未知：不动——宁可停传感器跟随重力，也不按错误假设强制方向；
     *    内核报出比例后 effect 会按新值重跑，不会永久失效。
     *  - 其余：竖屏内容 PORTRAIT，横屏内容 SENSOR_LANDSCAPE（翻 180° 画面跟着转）。
     */
    fun requestedOrientationFor(
        reportedAspect: Float?,
        largeScreen: Boolean,
        explicitMode: Boolean,
        manualRotation: Boolean,
    ): Int? = when {
        explicitMode -> null
        manualRotation -> null
        largeScreen -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        reportedAspect == null || reportedAspect <= 0.1f -> null
        reportedAspect < PORTRAIT_ASPECT_THRESHOLD -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
}

/**
 * 视频显示比例的更新门控（纯 Kotlin，可单测）。
 *
 * 方向判定与 PiP 窗口形状用「显示比例」（按 PAR / 旋转换算，如 2.39 宽银幕、
 * 90° 旋转的 9:16 竖屏短剧），内核算好放进 [com.dvplayer.player.PlaybackState.videoAspect]
 * （mpv 读 `video-params/aspect`，Media3 用 `media3VideoAspect` 换算）。
 * 原始解码帧宽高只是内核还没给出显示参数（起播早期 / 音频流）时的兜底：
 * 显示参数一可用就立刻覆盖兜底值，方向判定不会停在首值、更不会停在原始宽高上。
 */
internal object VideoAspectGate {

    /**
     * @param current 当前值；null = 还没报过。
     * @param displayAspect 内核报出的显示比例（含 PAR / 旋转）；null / 非法 = 还没有。
     * @param rawSize 原始解码帧宽高（兜底来源，仅 mpv 提供）；null / 非法 = 不可用。
     *
     * @return 新值；null = 继续等。显示比例优先；兜底只在当前值为空时填入
     *  （已有值不被原始宽高覆盖，显示比例到达后无条件覆盖）。
     */
    fun updated(
        current: Float?,
        displayAspect: Float?,
        rawSize: Pair<Int, Int>?,
    ): Float? {
        val display = displayAspect?.takeIf { it.isFinite() && it > 0f }
        if (display != null) return display
        if (current == null && rawSize != null) {
            val (w, h) = rawSize
            if (w > 0 && h > 0) return w.toFloat() / h
        }
        return current
    }
}