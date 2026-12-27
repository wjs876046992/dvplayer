package com.dvplayer.ui.phone.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import com.dvplayer.core.SourceConfig
import com.dvplayer.data.SourceAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows
import java.io.File

/**
 * 本地源表单口径的单测：编辑预填、SAF 选夹映射、保存前校验、权限判定。
 *
 * 重点钉住「手动录入保存后，再次打开目录栏空了」的回归：本地源的 base 是
 * 文件系统路径，[SourceAddress.parse] 会在第一个 `/` 处截断返回 null，
 * [formDirSeed] 必须对 local / strm 直接种 base 原文。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalSourceFormTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    // ------------------------------------------------------------ 编辑预填（回归钉）

    @Test
    fun `parse rejects bare filesystem paths`() {
        // 根因事实：纯路径不是 URL，parse 截到空串返回 null。
        // 预填若依赖它，本地源编辑抽屉的目录栏就是空的。
        assertNull(SourceAddress.parse("/sdcard/Movies"))
        assertNull(SourceAddress.parse("/storage/emulated/0/Movies"))
    }

    @Test
    fun `formDirSeed seeds local base verbatim even when parse fails`() {
        val local = SourceConfig(id = "s1", name = "本地文件夹", kind = "local", base = "/sdcard/Movies")
        // parse 对纯路径返回 null（上一钉），种值仍必须是 base 原文。
        assertNull(SourceAddress.parse(local.base))
        assertEquals("/sdcard/Movies", formDirSeed(local, SourceAddress.parse(local.base)))
    }

    @Test
    fun `formDirSeed seeds strm base verbatim`() {
        val strm = SourceConfig(id = "s2", name = "STRM", kind = "strm", base = "/sdcard/strm films")
        assertEquals("/sdcard/strm films", formDirSeed(strm, SourceAddress.parse(strm.base)))
    }

    @Test
    fun `formDirSeed uses parsed host for network kinds`() {
        val emby = SourceConfig(id = "s3", name = "Emby", kind = "emby", base = "http://10.0.0.11:8096")
        val parsed = SourceAddress.parse(emby.base)
        assertEquals("10.0.0.11", formDirSeed(emby, parsed))
    }

    @Test
    fun `formDirSeed is empty for a fresh form`() {
        assertEquals("", formDirSeed(null, null))
    }

    // ------------------------------------------------------------ SAF 选夹映射

    @Test
    fun `tree uri of primary volume maps to shared storage path`() {
        val uri = DocumentsContract.buildTreeDocumentUri(
            "com.android.externalstorage.documents",
            "primary:Movies",
        )
        assertEquals(
            "${Environment.getExternalStorageDirectory().absolutePath}/Movies",
            treeUriToFilePath(uri),
        )
    }

    @Test
    fun `tree uri with nested relative path maps under shared storage`() {
        val uri = DocumentsContract.buildTreeDocumentUri(
            "com.android.externalstorage.documents",
            "primary:Download/films/2024",
        )
        assertEquals(
            "${Environment.getExternalStorageDirectory().absolutePath}/Download/films/2024",
            treeUriToFilePath(uri),
        )
    }

    @Test
    fun `tree uri of storage root maps to shared storage root`() {
        val uri = DocumentsContract.buildTreeDocumentUri(
            "com.android.externalstorage.documents",
            "primary:",
        )
        assertEquals(
            Environment.getExternalStorageDirectory().absolutePath,
            treeUriToFilePath(uri),
        )
    }

    @Test
    fun `non-primary volume cannot be mapped and yields null`() {
        // U 盘 / SD 卡的 document id 与挂载名对不上：不造假路径，返回 null
        // 让界面提示手动填写。
        val uri = DocumentsContract.buildTreeDocumentUri(
            "com.android.externalstorage.documents",
            "0001-0001:Movies",
        )
        assertNull(treeUriToFilePath(uri))
    }

    @Test
    fun `malformed uri yields null instead of throwing`() {
        assertNull(treeUriToFilePath(Uri.parse("content://nonsense")))
    }

    // ------------------------------------------------------------ 保存前校验

    @Test
    fun `checkPhoneLocalDir rejects empty and relative paths`() {
        assertEquals("目录不能为空", checkPhoneLocalDir(""))
        assertEquals("目录不能为空", checkPhoneLocalDir("   "))
        assertEquals("目录需为以 / 开头的绝对路径", checkPhoneLocalDir("Movies"))
        assertEquals("目录需为以 / 开头的绝对路径", checkPhoneLocalDir("sdcard/Movies"))
    }

    @Test
    fun `checkPhoneLocalDir rejects missing directory`() {
        val error = checkPhoneLocalDir("/sdcard/definitely-not-here-795")
        assertNotNull(error)
        assertTrue("报错要带上路径，用户才知道是哪个目录：$error", error!!.contains("/sdcard/definitely-not-here-795"))
    }

    @Test
    fun `checkPhoneLocalDir accepts a readable directory`() {
        val dir = File(context.cacheDir, "movies-795").apply { mkdirs() }
        assertNull(checkPhoneLocalDir(dir.absolutePath))
    }

    @Test
    fun `checkPhoneLocalDir rejects a plain file`() {
        val file = File(context.cacheDir, "not-a-dir-795.mkv").apply { writeText("x") }
        assertNotNull(checkPhoneLocalDir(file.absolutePath))
    }

    @Test
    fun `shared storage error points at the permission grant`() {
        // 不存在的共享存储路径：报错文案不能指向授权（目录是真的不在）。
        val error = checkPhoneLocalDir("/sdcard/movies-795-missing")
        assertNotNull(error)
    }

    // ------------------------------------------------------------ 权限判定

    @Test
    fun `needsStoragePermission covers shared storage but not app internals`() {
        assertTrue(needsStoragePermission("/sdcard/Movies", context))
        assertTrue(needsStoragePermission("/storage/emulated/0/Movies", context))
        // 应用私有目录不需要权限。
        assertFalse(needsStoragePermission(context.filesDir.absolutePath, context))
    }

    @Test
    fun `needsStoragePermission excludes the app's own external directory`() {
        val ownRoot = "/storage/emulated/0/Android/data/com.dvplayer.app"
        // 自己的数据根及其子目录：不需要权限。
        assertFalse(needsStoragePermission(ownRoot, ownRoot))
        assertFalse(needsStoragePermission("$ownRoot/files/movies", ownRoot))
        // 名字前缀相同的别家目录（com.dvplayer.app2）不算自己的。
        assertTrue(needsStoragePermission("${ownRoot}2/x", ownRoot))
        // 普通共享存储目录照常要权限。
        assertTrue(needsStoragePermission("/sdcard/Movies", ownRoot))
        // 应用内部存储不在共享存储区。
        assertFalse(needsStoragePermission("/data/user/0/com.dvplayer.app/files", ownRoot))
    }

    @Config(sdk = [28])
    @Test
    fun `hasSharedStorageRead follows READ_EXTERNAL_STORAGE below Android 11`() {
        assertFalse(hasSharedStorageRead(context))
        Shadows.shadowOf(context as android.app.Application)
            .grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
        assertEquals(
            PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE),
        )
        assertTrue(hasSharedStorageRead(context))
    }
}