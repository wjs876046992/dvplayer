package com.dvplayer.player.media3

import android.graphics.Bitmap
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.exoplayer.text.SubtitleDecoderFactory
import androidx.media3.extractor.text.Subtitle
import androidx.media3.extractor.text.SubtitleDecoder
import androidx.media3.extractor.text.SubtitleDecoderException
import androidx.media3.extractor.text.SubtitleInputBuffer
import androidx.media3.extractor.text.SubtitleOutputBuffer
import com.dvplayer.player.ass.AssSubtitleNativeBridge
import java.util.zip.Inflater

/**
 * FFmpeg `pgssub` 纯内存解码 → Media3 标准位图 `Cue`，完全基于官方 `SimpleDecoder` 线程与队列模型
 * （一输入样本对应一输出缓冲，时间戳严格取 `input.timeUs`，由 Media3 `TextRenderer` 主时钟调度、`SubtitleView` 绘制）。
 *
 * 对 seek/起播时排在目标位置之前、`SimpleDecoder` 标记为 `output.shouldBeSkipped=true` 的历史样本：
 * 只喂给 `pgssub` 非 `END` 段更新 ODS/PDS/PCS 缓存，不做 RLE 像素解码与 Bitmap 分配，几十毫秒即可补齐 epoch 底图，
 * 避免 `SimpleSubtitleDecoder` 逐个全量解码 5~8 秒历史位图导致的时间债与字幕滞后。
 */
@UnstableApi
class PgssubMemDecoderFactory : SubtitleDecoderFactory {

    override fun supportsFormat(format: Format): Boolean =
        format.sampleMimeType == MimeTypes.APPLICATION_PGS ||
            SubtitleDecoderFactory.DEFAULT.supportsFormat(format)

    override fun createDecoder(format: Format): SubtitleDecoder {
        if (format.sampleMimeType != MimeTypes.APPLICATION_PGS) {
            return SubtitleDecoderFactory.DEFAULT.createDecoder(format)
        }
        val handle = AssSubtitleNativeBridge.openPgssub()
        if (handle == 0L) {
            Log.w(TAG, "pgssub native 不可用，回退 Media3 默认解码器")
            return SubtitleDecoderFactory.DEFAULT.createDecoder(format)
        }
        Log.i(TAG, "PGS 启用 pgssub 官方 SimpleDecoder 模式 handle=$handle")
        return PgssubSimpleDecoder(handle)
    }

    private class PgssubSimpleDecoder(handle: Long) :
        SimpleDecoder<SubtitleInputBuffer, SubtitleOutputBuffer, SubtitleDecoderException>(
            arrayOfNulls<SubtitleInputBuffer>(4) as Array<SubtitleInputBuffer>,
            arrayOfNulls<SubtitleOutputBuffer>(4) as Array<SubtitleOutputBuffer>,
        ), SubtitleDecoder {

        private val nativeHandle: Long = handle
        private val pb = ParsableByteArray()
        private val inflatedPb = ParsableByteArray()
        private val inflater = Inflater()

        init {
            setInitialInputBufferSize(256 * 1024)
        }

        private inner class DecOutBuffer : SubtitleOutputBuffer() {
            override fun release() {
                releaseOutputBuffer(this)
            }
        }

        override fun createInputBuffer(): SubtitleInputBuffer = SubtitleInputBuffer()

        override fun createOutputBuffer(): SubtitleOutputBuffer = DecOutBuffer()

        override fun createUnexpectedDecodeException(e: Throwable): SubtitleDecoderException =
            SubtitleDecoderException(e)

        override fun setPositionUs(positionUs: Long) {}

        override fun getName(): String = "PgssubOfficialDecoder"

        private fun maybeInflate(arr: ByteArray): ByteArray {
            if (arr.isEmpty() || (arr[0].toInt() and 0xff) != 0x78) return arr
            pb.reset(arr, arr.size)
            pb.setPosition(0)
            return if (Util.maybeInflate(pb, inflatedPb, inflater)) {
                val start = inflatedPb.getPosition()
                val end = inflatedPb.limit()
                if (end > start) inflatedPb.data.copyOfRange(start, end) else inflatedPb.data
            } else {
                arr
            }
        }

        override fun decode(
            input: SubtitleInputBuffer,
            output: SubtitleOutputBuffer,
            reset: Boolean,
        ): SubtitleDecoderException? {
            try {
                if (reset) AssSubtitleNativeBridge.clearPendingPgssub(nativeHandle)
                val buf = input.data
                val raw = ByteArray(0)
                val bytes: ByteArray = if (buf != null) {
                    val dup = buf.duplicate()
                    val n = dup.remaining()
                    if (n > 0) {
                        val b = ByteArray(n)
                        dup.get(b)
                        maybeInflate(b)
                    } else raw
                } else raw

                if (output.shouldBeSkipped || input.isEndOfStream || bytes.isEmpty()) {
                    // 早于 seek 目标注定被跳过的历史样本 / EOS：只喂缓存补齐 epoch 位图与调色板，不做像素解码
                    if (!input.isEndOfStream && bytes.isNotEmpty()) {
                        AssSubtitleNativeBridge.feedOnlyPgssub(nativeHandle, bytes, bytes.size)
                    }
                    output.setContent(input.timeUs, SingleEventSubtitle(input.timeUs, emptyList()), 0L)
                    output.shouldBeSkipped = true
                    return null
                }

                val arr = AssSubtitleNativeBridge.decodePgssubLatest(nativeHandle, bytes, bytes.size)
                if (arr == null) {
                    // 未产出完整显示集（非清屏指令）不动屏幕
                    output.setContent(input.timeUs, SingleEventSubtitle(input.timeUs, emptyList()), 0L)
                    output.shouldBeSkipped = true
                    return null
                }
                val cues = toCues(arr)
                if (cues.isEmpty()) {
                    // 零时长/极短「假清屏」显示集过滤（基于 479 条真实 PGS 样本验证：假清屏的下一显示集
                    // 常与清屏共享完全相同的 PTS（dt=0）或间隔 <=250ms，而真结束清屏后下一组间隔均 >1s）：
                    // 跳过输出让旧字幕保留至下一组原生 PTS 无缝替换；真清屏则按原 PTS 输出，0ms 额外尾延。
                    if (shouldSkipTransientClear(peekNextInputTimeUsWithWait(60), input.timeUs)) {
                        output.setContent(input.timeUs, SingleEventSubtitle(input.timeUs, emptyList()), 0L)
                        output.shouldBeSkipped = true
                        return null
                    }
                }
                output.setContent(input.timeUs, SingleEventSubtitle(input.timeUs, cues), 0L)
                output.shouldBeSkipped = false
            } catch (t: Throwable) {
                Log.w(TAG, "pgssub decode 单样本异常（跳过）: ${t.message}")
                output.timeUs = input.timeUs
                output.shouldBeSkipped = true
            }
            return null
        }

        override fun release() {
            try {
                super.release()
            } finally {
                AssSubtitleNativeBridge.closePgssub(nativeHandle)
            }
        }

        private fun peekNextInputTimeUsWithWait(maxWaitMs: Int): Long? {
            val deadline = System.currentTimeMillis() + maxWaitMs
            while (true) {
                peekNextInputTimeUs()?.let { return it }
                if (System.currentTimeMillis() >= deadline) return null
                try { Thread.sleep(5) } catch (_: InterruptedException) { return null }
            }
        }

        /** 只读偷看 SimpleDecoder 输入队列中下一样本的 PTS（加 SimpleDecoder 锁防并发读越界）。 */
        private fun peekNextInputTimeUs(): Long? {
            return try {
                val field = inputQueueField ?: return null
                val monitor = decoderLockField?.get(this) ?: return null
                synchronized(monitor) {
                    val dq = field.get(this) as? java.util.ArrayDeque<*> ?: return null
                    val next = dq.peekFirst() as? androidx.media3.decoder.DecoderInputBuffer ?: return null
                    if (next.isEndOfStream) null else next.timeUs
                }
            } catch (_: Throwable) {
                null
            }
        }

        private fun toCues(arr: IntArray): List<Cue> {
            if (arr.size < 4) return emptyList()
            val planeW = if (arr[0] > 0) arr[0] else 1920
            val planeH = if (arr[1] > 0) arr[1] else 1080
            val rectCount = arr[2]
            val list = ArrayList<Cue>(rectCount)
            var p = 4
            repeat(rectCount) {
                if (p + 4 > arr.size) return@repeat
                val x = arr[p++]
                val y = arr[p++]
                val w = arr[p++]
                val h = arr[p++]
                val pxCount = w * h
                if (w <= 0 || h <= 0 || p + pxCount > arr.size) {
                    p = (p + pxCount).coerceAtMost(arr.size)
                    return@repeat
                }
                val pixels = IntArray(pxCount)
                System.arraycopy(arr, p, pixels, 0, pxCount)
                p += pxCount
                val bmp = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
                list.add(
                    Cue.Builder()
                        .setBitmap(bmp)
                        .setPosition(x.toFloat() / planeW)
                        .setPositionAnchor(Cue.ANCHOR_TYPE_START)
                        .setLine(y.toFloat() / planeH, Cue.LINE_TYPE_FRACTION)
                        .setLineAnchor(Cue.ANCHOR_TYPE_START)
                        .setSize(w.toFloat() / planeW)
                        .setBitmapHeight(h.toFloat() / planeH)
                        .build(),
                )
            }
            return list
        }

        private class SingleEventSubtitle(
            private val eventTimeUs: Long,
            private val cues: List<Cue>,
        ) : Subtitle {
            override fun getNextEventTimeIndex(timeUs: Long): Int = -1
            override fun getEventTimeCount(): Int = 1
            override fun getEventTime(index: Int): Long = eventTimeUs
            override fun getCues(timeUs: Long): List<Cue> = cues
        }
    }

    private companion object {
        private val inputQueueField: java.lang.reflect.Field? by lazy {
            runCatching {
                val fields = SimpleDecoder::class.java.declaredFields.filter {
                    java.util.ArrayDeque::class.java.isAssignableFrom(it.type)
                }
                (fields.firstOrNull { it.name.contains("Input", ignoreCase = true) } ?: fields.firstOrNull())
                    ?.apply { isAccessible = true }
            }.getOrNull()
        }
        private val decoderLockField: java.lang.reflect.Field? by lazy {
            runCatching {
                SimpleDecoder::class.java.getDeclaredField("lock").apply { isAccessible = true }
            }.getOrNull()
        }
        const val TAG = "DvPgssubMem"
    }
}

/**
 * 纯判定：下一样本与当前清屏集的时间间隔在 `[0, 320ms]`（含间隔为 0 的同刻清屏）视为瞬时假清屏。
 * 下一样本时间戳为 null（队列空/超时未等到）或早于当前时间则不放行跳过，按真结束清屏输出。
 */
internal fun shouldSkipTransientClear(nextTimeUs: Long?, sampleTimeUs: Long): Boolean {
    if (nextTimeUs == null) return false
    val deltaUs = nextTimeUs - sampleTimeUs
    return deltaUs >= 0L && deltaUs <= 320_000L
}
