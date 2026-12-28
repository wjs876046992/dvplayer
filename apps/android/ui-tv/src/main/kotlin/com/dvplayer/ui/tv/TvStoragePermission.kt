package com.dvplayer.ui.tv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings

/**
 * TV 端共享存储读权限口径：与手机侧 LocalSourceForm 的权限判定同族语义。
 *
 * 核心在进程内用 File API 直接扫目录（视频、.strm、.nfo 等任意文件），
 * 本地源能不能用取决于本进程读不读得到共享存储路径：
 *
 * - Android 11（API 30）起 [android.Manifest.permission.READ_EXTERNAL_STORAGE]
 *   只剩媒体文件语义，任意目录要靠「所有文件访问」
 *   （[Environment.isExternalStorageManager]）；
 * - API 23–29 运行时申请 READ_EXTERNAL_STORAGE 即可（TV minSdk 23，
 *   更老的系统不在支持范围）；
 * - TV 盒子固件差异大：部分系统没有「所有文件访问」设置页，跳转失败时
 *   调用方要如实提示用户去系统设置手动开启，不硬造路径。
 *
 * 纯函数与可注入参数的版本放这里，供界面与 JVM 单测共用。
 */

/**
 * 路径是否落在共享存储（需要存储权限才能读的区域）。
 *
 * 与手机侧 [com.dvplayer.ui.phone.screens.looksLikeSharedStorage] 同口径：
 * 只用于报错文案的指向，应用私有目录永远可读、到不了这条文案。
 */
fun tvLooksLikeSharedStorage(path: String): Boolean {
    val text = path.trim()
    return text.startsWith("/storage/") ||
        text.startsWith("/sdcard") ||
        text.startsWith("/mnt/")
}

/**
 * 读这个路径是否真的需要共享存储权限。
 *
 * 与手机侧同名判定同口径：在共享存储区域、且不是应用自己的目录才算。
 * 共享存储上的应用私有目录（`Android/data/<包名>`）不需要任何权限就能读，
 * 别把它误导向授权流。
 */
fun tvNeedsStoragePermission(path: String, context: Context): Boolean =
    tvNeedsStoragePermission(path, context.getExternalFilesDir(null)?.parentFile?.absolutePath)

/**
 * [tvNeedsStoragePermission] 的纯函数版：[ownExternalRoot] 是应用在共享存储上
 * 的数据根（`…/Android/data/<包名>`，即 getExternalFilesDir 的上一级），
 * 单测可直接注入。
 */
fun tvNeedsStoragePermission(path: String, ownExternalRoot: String?): Boolean {
    val text = path.trim()
    if (!tvLooksLikeSharedStorage(text)) return false
    if (ownExternalRoot != null &&
        (text == ownExternalRoot || text.startsWith("$ownExternalRoot/"))
    ) {
        return false
    }
    return true
}

/**
 * 「所有文件访问」授权态查询的测试缝：生产用缺省实现
 * （[Environment.isExternalStorageManager]，binder 调用）；Robolectric 的
 * JVM 环境对这个方法没有 shadow（真跑会抛），给 Environment 挂自定义
 * shadow 又会干扰内置 ShadowEnvironment 的其余拦截——单测在 setUp 里
 * 注入受控实现，跑完还原。
 */
internal var allFilesAccessQuery: () -> Boolean = { Environment.isExternalStorageManager() }

/**
 * 当前是否已持有共享存储读权限（与手机侧 hasSharedStorageRead 同口径）。
 *
 * API 30+ 看「所有文件访问」；更早的版本看 READ_EXTERNAL_STORAGE 运行时
 * 权限。binder 调用，别在每次重组里直接跑（调用方按修订号缓存）。
 */
fun tvHasSharedStorageRead(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        allFilesAccessQuery()
    } else {
        context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

/**
 * 「所有文件访问」设置页的跳转意图，按优先级给出两个候选：
 *
 * 1. 本应用专属页（带 `package:` 数据 URI）：多数系统直接落到本应用的开关；
 * 2. 全量列表页（无数据）：部分系统 / 精简固件没有专属页时的兜底。
 *
 * 纯函数：意图构造单测可直接钉 action 与数据；跳转执行见
 * [tvOpenAllFilesAccessSettings]。
 */
internal fun tvAllFilesAccessIntents(packageName: String): List<Intent> = listOf(
    Intent(
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:$packageName"),
    ),
    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
)

/**
 * 跳「所有文件访问」设置页：逐个尝试 [tvAllFilesAccessIntents] 的候选意图，
 * 全部失败（精简固件没有这个设置页）返回 false，调用方如实提示手动开启。
 */
fun tvOpenAllFilesAccessSettings(context: Context): Boolean =
    tvAllFilesAccessIntents(context.packageName).any { intent ->
        runCatching { context.startActivity(intent) }.isSuccess
    }

/**
 * TV 本地源保存前的权限拦截：null = 通过，否则一句说清缘由的报错。
 *
 * 权限判定放在 [checkLocalDir] 之前：没授权时共享存储路径对应用整体不可见，
 * File.exists() 也会报「不存在」——先查权限才不会把「没授权」误报成
 * 「目录不存在」。授权入口在设置页媒体源区块的「存储权限」行。
 */
internal fun tvLocalSubmitError(dir: String, granted: Boolean): String? {
    val text = dir.trim()
    if (!granted && tvLooksLikeSharedStorage(text)) {
        return "共享存储未授权：请先在 设置 → 媒体源 → 存储权限 授予权限"
    }
    return checkLocalDir(text)
}