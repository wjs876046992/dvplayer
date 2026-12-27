package com.dvplayer.player.ass

import android.util.Log

/** `libass_overlay.so` 的 JNI 本体（仅纯内存 pgssub 解码接口），方法名与 `ass_overlay_jni.cpp` 的注册表一一对应。 */
internal object AssSubtitleNative {
    @Volatile private var attempted = false
    @Volatile private var loaded = false

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (attempted) return loaded
        attempted = true
        loaded = runCatching {
            System.loadLibrary("ass_overlay")
            true
        }.onFailure { t ->
            Log.w(TAG, "libass_overlay.so 加载失败", t)
        }.getOrDefault(false)
        return loaded
    }

    external fun nativePgssubCreate(): Long
    external fun nativePgssubClose(handle: Long)
    external fun nativePgssubClearPending(handle: Long)
    external fun nativePgssubFeedOnly(handle: Long, data: ByteArray, length: Int)
    external fun nativePgssubDecode(handle: Long, data: ByteArray, length: Int): IntArray?

    private const val TAG = "DvPgssubNative"
}

/** 对纯内存 FFmpeg pgssub 解码 JNI 的公开跨模块桥接（供 `:player-media3` 调用）。 */
object AssSubtitleNativeBridge {
    fun openPgssub(): Long {
        if (!AssSubtitleNative.ensureLoaded()) return 0L
        return runCatching { AssSubtitleNative.nativePgssubCreate() }.getOrDefault(0L)
    }

    fun decodePgssubLatest(handle: Long, data: ByteArray, length: Int): IntArray? {
        if (handle == 0L) return null
        return runCatching { AssSubtitleNative.nativePgssubDecode(handle, data, length) }.getOrNull()
    }

    fun clearPendingPgssub(handle: Long) {
        if (handle == 0L) return
        runCatching { AssSubtitleNative.nativePgssubClearPending(handle) }
    }

    fun feedOnlyPgssub(handle: Long, data: ByteArray, length: Int) {
        if (handle == 0L) return
        runCatching { AssSubtitleNative.nativePgssubFeedOnly(handle, data, length) }
    }

    fun closePgssub(handle: Long) {
        if (handle == 0L) return
        runCatching { AssSubtitleNative.nativePgssubClose(handle) }
    }
}
