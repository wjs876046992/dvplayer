package com.dvplayer.ui.tv

import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * TV 端共享存储读权限口径的单测（与手机侧 LocalSourceFormTest 同族）：
 * 共享存储路径判定、应用私有根排除、「所有文件访问」意图构造与跳转、
 * 各 API 档的授权态判定、本地源保存前的权限拦截。
 *
 * API 30+ 的授权态经 [allFilesAccessQuery] 测试缝注入（Robolectric 对
 * Environment.isExternalStorageManager 没有 shadow，真跑会抛）；API 23–29
 * 的运行时权限用 Robolectric 的 grantPermissions 真实现。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TvStoragePermissionTest {

    private val context get() = RuntimeEnvironment.getApplication()

    /** 生产缺省实现：任何用例改动测试缝之前捕获，[tearDown] 还原用。 */
    private val productionAllFilesAccessQuery = allFilesAccessQuery

    @Before
    fun setUp() {
        allFilesAccessQuery = { false }
    }

    @After
    fun tearDown() {
        allFilesAccessQuery = productionAllFilesAccessQuery
    }

    // ------------------------------------------------------------ 共享存储路径判定

    @Test
    fun `shared storage roots are recognized`() {
        assertTrue(tvLooksLikeSharedStorage("/storage/emulated/0/Movies"))
        assertTrue(tvLooksLikeSharedStorage("/sdcard/Movies"))
        assertTrue(tvLooksLikeSharedStorage("/mnt/sdcard"))
        // 带空白先修剪再判定。
        assertTrue(tvLooksLikeSharedStorage("  /sdcard/Movies  "))
    }

    @Test
    fun `app internal paths are not shared storage`() {
        assertFalse(tvLooksLikeSharedStorage(context.filesDir.absolutePath))
        assertFalse(tvLooksLikeSharedStorage("/data/user/0/com.dvplayer.app.tv/files"))
    }

    @Test
    fun `needsStoragePermission excludes the app's own external directory`() {
        val ownRoot = "/storage/emulated/0/Android/data/com.dvplayer.app.tv"
        // 自己的数据根及其子目录：不需要权限。
        assertFalse(tvNeedsStoragePermission(ownRoot, ownRoot))
        assertFalse(tvNeedsStoragePermission("$ownRoot/files/movies", ownRoot))
        // 名字前缀相同的别家目录（com.dvplayer.app.tv2）不算自己的。
        assertTrue(tvNeedsStoragePermission("${ownRoot}2/x", ownRoot))
        // 普通共享存储目录照常要权限。
        assertTrue(tvNeedsStoragePermission("/sdcard/Movies", ownRoot))
        // 应用内部存储不在共享存储区。
        assertFalse(tvNeedsStoragePermission("/data/user/0/com.dvplayer.app.tv/files", ownRoot))
    }

    @Test
    fun `needsStoragePermission with context uses the real external root`() {
        assertTrue(tvNeedsStoragePermission("/sdcard/Movies", context))
        assertFalse(tvNeedsStoragePermission(context.filesDir.absolutePath, context))
    }

    // ------------------------------------------------------------ 「所有文件访问」跳转

    @Test
    fun `all files access intents put the per-app page first`() {
        val intents = tvAllFilesAccessIntents("com.dvplayer.app.tv")
        assertEquals(2, intents.size)
        // 第一候选：本应用专属页，带 package: 数据 URI。
        assertEquals(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            intents[0].action,
        )
        assertEquals("package:com.dvplayer.app.tv", intents[0].dataString)
        // 第二候选：全量列表页，无数据（专属页打不开时的兜底）。
        assertEquals(
            Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION,
            intents[1].action,
        )
        assertNull(intents[1].data)
    }

    @Test
    fun `open all files access settings starts the per-app intent`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        assertTrue(tvOpenAllFilesAccessSettings(activity))
        val started = Shadows.shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            started.action,
        )
        assertEquals("package:${activity.packageName}", started.dataString)
    }

    // ------------------------------------------------------------ 授权态判定（分 API 档）

    @Test
    fun `hasSharedStorageRead follows all files access on Android 11 and above`() {
        // 缺省未授权：测试缝给假则判未授权。
        assertFalse(tvHasSharedStorageRead(context))
        allFilesAccessQuery = { true }
        assertTrue(tvHasSharedStorageRead(context))
    }

    @Config(sdk = [28])
    @Test
    fun `hasSharedStorageRead follows READ_EXTERNAL_STORAGE below Android 11`() {
        assertFalse(tvHasSharedStorageRead(context))
        Shadows.shadowOf(context as android.app.Application)
            .grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
        assertEquals(
            PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE),
        )
        assertTrue(tvHasSharedStorageRead(context))
    }

    // ------------------------------------------------------------ 保存前权限拦截

    @Test
    fun `local submit intercepts ungranted shared storage before existence check`() {
        // 没授权时共享存储路径对应用整体不可见（File.exists 也会报不存在）：
        // 先查权限，报错指向设置页的「存储权限」行，不误报「目录不存在」。
        val error = tvLocalSubmitError("/storage/emulated/0/Movies", granted = false)
        assertNotNull(error)
        assertTrue("报错要指向授权入口：$error", error!!.contains("存储权限"))
        assertTrue(error.contains("共享存储未授权"))
    }

    @Test
    fun `local submit falls through to readability check when granted`() {
        // 已授权：走 checkLocalDir——不存在的共享存储目录报「不存在」。
        val error = tvLocalSubmitError("/storage/emulated/0/Movies", granted = true)
        assertNotNull(error)
        assertTrue("已授权时报错不该再提权限：$error", !error!!.contains("未授权"))
    }

    @Test
    fun `local submit keeps private dirs usable without storage permission`() {
        // 应用私有目录不需要共享存储权限：没授权也放行（可读性照常校验）。
        assertNull(tvLocalSubmitError(context.filesDir.absolutePath, granted = false))
        // 空目录的拦截不受权限影响。
        assertEquals("目录不能为空", tvLocalSubmitError("  ", granted = false))
    }
}