package com.dvplayer.ui.phone.screens

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import com.dvplayer.core.SourceConfig
import com.dvplayer.data.SourceAddress
import java.io.File

/**
 * 本地源（local / strm）表单口径：目录栏、选夹映射与保存前校验。
 *
 * 核心在进程内用 File API 直接扫目录（core/media `sources/local.rs`），所以
 * 本地源的目录最终必须是文件系统路径：SAF 选夹结果要映射回路径，权限也要按
 * 「进程读不读得到这个路径」来申请。纯函数放这里，供 [AddSourceSheet] 与
 * JVM 单测共用。
 */

/** 目录栏是文件系统路径（而非 URL）的源类型。 */
fun isLocalFormKind(kind: String?): Boolean {
    val normalized = kind?.trim()?.lowercase()
    return normalized == "local" || normalized == "strm"
}

/**
 * 编辑抽屉打开时目录栏的初值。
 *
 * 本地源的 base 是文件系统路径（`/sdcard/Movies`），不是 URL：
 * [SourceAddress.parse] 会在第一个 `/` 处截断，纯路径被截成空串后返回 null，
 * 拿它的 host 预填会让编辑抽屉的目录栏一片空白（保存过的目录「看起来丢了」）。
 * 本地 / STRM 直接种 base 原文（TV 端 localDir 同一口径）；网络源才用拆栏结果。
 */
fun formDirSeed(
    initial: SourceConfig?,
    parsed: SourceAddress.Parts?,
): String {
    if (initial != null && isLocalFormKind(initial.kind)) return initial.base
    return parsed?.host.orEmpty()
}

/**
 * 把 SAF 选夹结果（tree URI）映射成文件系统路径；映射不了返回 null。
 *
 * 核心按 File 路径扫描，`content://` tree URI 它用不了。系统主共享存储卷的
 * tree document id 形如 `primary:Movies/x`，按约定对应
 * `/storage/emulated/0/Movies/x`。其他卷（U 盘 / SD 卡）的 document id 与
 * 挂载名对不上，可靠映射不了——返回 null 让调用方提示手动填写，不造假路径。
 */
fun treeUriToFilePath(uri: Uri): String? {
    val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
    if (docId.isNullOrEmpty()) return null
    val volume = docId.substringBefore(':', "")
    val rel = docId.substringAfter(':', "")
    if (volume != "primary") return null
    val root = Environment.getExternalStorageDirectory()?.absolutePath ?: return null
    val cleaned = rel.trim().trim('/')
    return if (cleaned.isEmpty()) root else "$root/$cleaned"
}

/**
 * 路径是否落在共享存储（需要存储权限才能读的区域）。
 *
 * 只用于报错文案的指向：应用私有目录（filesDir / getExternalFilesDir）永远
 * 可读、到不了这条文案，不必单独排除。
 */
fun looksLikeSharedStorage(path: String): Boolean {
    val text = path.trim()
    return text.startsWith("/storage/") ||
        text.startsWith("/sdcard") ||
        text.startsWith("/mnt/")
}

/**
 * 读这个路径是否真的需要共享存储权限。
 *
 * 在共享存储区域、且不是应用自己的目录才算：共享存储上的应用私有目录
 * （`Android/data/<包名>`）不需要任何权限就能读，别把它误导向授权流。
 */
fun needsStoragePermission(path: String, context: Context): Boolean =
    needsStoragePermission(path, context.getExternalFilesDir(null)?.parentFile?.absolutePath)

/**
 * [needsStoragePermission] 的纯函数版：[ownExternalRoot] 是应用在共享存储上
 * 的数据根（`…/Android/data/<包名>`，即 getExternalFilesDir 的上一级），
 * 单测可直接注入。
 */
fun needsStoragePermission(path: String, ownExternalRoot: String?): Boolean {
    val text = path.trim()
    if (!looksLikeSharedStorage(text)) return false
    if (ownExternalRoot != null &&
        (text == ownExternalRoot || text.startsWith("$ownExternalRoot/"))
    ) {
        return false
    }
    return true
}

/**
 * 本地目录的保存前校验：null = 可用，否则一句说清缘由的报错。
 *
 * 与 TV 端 `checkLocalDir` 同口径：核心在进程内直接扫文件系统，能不能用只看
 * 本进程读不读得到——不存在 / 无权限都在保存时拦住并说明原因，不做
 * 「保存了再连失败」的假失败。共享存储读不到时文案指向授权（权限流见
 * [hasSharedStorageRead]）。
 */
fun checkPhoneLocalDir(path: String): String? {
    val text = path.trim()
    if (text.isEmpty()) return "目录不能为空"
    // Android 上是「以 / 开头」；Windows 开发机 / JVM 单测的盘符绝对路径
    // （C:\... 或 C:/...）同样算绝对路径。
    val isAbsolute = text.startsWith("/") ||
        Regex("^[A-Za-z]:[/\\\\]").containsMatchIn(text)
    if (!isAbsolute) return "目录需为以 / 开头的绝对路径"
    val file = File(text)
    if (!file.exists()) return "目录不存在：$text"
    if (!file.isDirectory || file.listFiles() == null) {
        return if (looksLikeSharedStorage(text)) {
            "目录不可读：请先授予存储权限（见下方「去授权」）"
        } else {
            "目录不可读：$text"
        }
    }
    return null
}

/**
 * 当前是否已持有共享存储读权限。
 *
 * Android 11（API 30）起 [android.Manifest.permission.READ_EXTERNAL_STORAGE]
 * 只剩媒体文件语义，任意目录（.strm / .nfo / ISO 等核心要扫的文件）要靠
 * 「所有文件访问」（[Environment.isExternalStorageManager]）；更早的版本
 * 运行时申请 READ_EXTERNAL_STORAGE 即可。
 */
fun hasSharedStorageRead(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }