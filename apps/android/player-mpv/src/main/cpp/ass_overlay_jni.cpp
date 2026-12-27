/*
 * FFmpeg pgssub 纯内存解码 JNI 桥（输出 libass_overlay.so，链接到 libmpv.so 导出的 FFmpeg 符号）。
 *
 * 定位：给 Media3 TextRenderer 的解码线程同步调用（见 player-media3 的 PgssubMemDecoderFactory）。
 * - 只做内存解码：不建网络连接、不建后台线程、不维护自己的时钟；
 * - 输入 Media3 分片送来的 PGS 原始段（上层已按规则 zlib 解压），输出最新一组显示集
 *   AVSubtitleRect 的精确矩形 (x, y, w, h) 与非预乘 0xAARRGGBB 像素，由上层包成 Media3 位图 Cue；
 * - seek/起播前的过期样本用 FeedOnly 只更新 ODS/PDS/PCS 缓存、不做 RLE 像素解码，避免解码时间债。
 */
#include <jni.h>

#include <android/log.h>

#include <algorithm>
#include <cstdarg>
#include <cstdint>
#include <cstring>
#include <new>
#include <vector>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavcodec/packet.h>
#include <libavutil/avutil.h>
#include <libavutil/error.h>
#include <libavutil/rational.h>
}

namespace {

constexpr const char *kLogTag = "DvPgssubNative";

void logI(const char *fmt, ...) {
    va_list args;
    va_start(args, fmt);
    __android_log_vprint(ANDROID_LOG_INFO, kLogTag, fmt, args);
    va_end(args);
}

void logW(const char *fmt, ...) {
    va_list args;
    va_start(args, fmt);
    __android_log_vprint(ANDROID_LOG_WARN, kLogTag, fmt, args);
    va_end(args);
}

struct PgssubMemSession {
    AVCodecContext *dec = nullptr;
    AVPacket *pkt = nullptr;
    std::vector<uint8_t> pending;  // 尚未拼到 END 的残余完整 PGS 段字节

    ~PgssubMemSession() {
        if (pkt != nullptr) av_packet_free(&pkt);
        if (dec != nullptr) avcodec_free_context(&dec);
    }
};

/** 从完整显示集列表 bytes 拼出单个完整批次的 pgssub 输入：剥掉所有 END 后末尾补一个 END。 */
bool buildBatchFeed(const std::vector<uint8_t> &src, std::vector<uint8_t> &feed,
                    size_t &consumedEnd, bool &hasCompleteSet) {
    feed.clear();
    feed.reserve(src.size());
    hasCompleteSet = false;
    consumedEnd = 0;
    size_t pos = 0;
    const size_t total = src.size();
    while (pos < total) {
        if (total - pos >= 13 && src[pos] == 'P' && src[pos + 1] == 'G') {
            pos += 13;  // 兼容 .sup 13 字节 'PG' 段头
            consumedEnd = pos;
            continue;
        }
        if (total - pos < 3) break;
        const size_t segLen = 3 + (static_cast<size_t>(src[pos + 1]) << 8) +
                              static_cast<size_t>(src[pos + 2]);
        if (pos + segLen > total) break;  // 段未收全，留给下次输入
        const uint8_t type = src[pos];
        if (type == 0x80) {
            hasCompleteSet = true;
        } else {
            feed.insert(feed.end(), src.begin() + static_cast<long>(pos),
                        src.begin() + static_cast<long>(pos + segLen));
        }
        pos += segLen;
        consumedEnd = pos;
    }
    if (hasCompleteSet) {
        feed.push_back(0x80);
        feed.push_back(0x00);
        feed.push_back(0x00);
    }
    return true;
}

void runPacket(PgssubMemSession *s, const uint8_t *data, size_t size, AVSubtitle *outSub, int *outGot) {
    *outGot = 0;
    std::memset(outSub, 0, sizeof(*outSub));
    av_packet_unref(s->pkt);
    if (av_new_packet(s->pkt, static_cast<int>(size)) < 0) return;
    std::memcpy(s->pkt->data, data, size);
    s->pkt->pts = AV_NOPTS_VALUE;
    avcodec_decode_subtitle2(s->dec, outSub, outGot, s->pkt);
    av_packet_unref(s->pkt);
}

jlong nativePgssubCreateImpl(JNIEnv *, jclass) {
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_HDMV_PGS_SUBTITLE);
    if (codec == nullptr) return 0L;
    auto *s = new (std::nothrow) PgssubMemSession();
    if (s == nullptr) return 0L;
    s->dec = avcodec_alloc_context3(codec);
    if (s->dec != nullptr) {
        s->dec->pkt_timebase = AVRational{1, 1000000};
        s->dec->thread_count = 1;
        if (avcodec_open2(s->dec, codec, nullptr) < 0) {
            avcodec_free_context(&s->dec);
        }
    }
    s->pkt = av_packet_alloc();
    if (s->dec == nullptr || s->pkt == nullptr) {
        delete s;
        logW("pgssub 纯内存解码器创建失败");
        return 0L;
    }
    logI("pgssub 纯内存解码器已创建");
    return reinterpret_cast<jlong>(s);
}

void nativePgssubCloseImpl(JNIEnv *, jclass, jlong handle) {
    if (handle == 0) return;
    delete reinterpret_cast<PgssubMemSession *>(handle);
}

void nativePgssubClearPendingImpl(JNIEnv *, jclass, jlong handle) {
    if (handle == 0) return;
    reinterpret_cast<PgssubMemSession *>(handle)->pending.clear();
}

jintArray nativePgssubDecodeImpl(JNIEnv *env, jclass, jlong handle, jbyteArray jdata, jint jlength) {
    if (handle == 0 || jdata == nullptr || jlength <= 0) return nullptr;
    auto *s = reinterpret_cast<PgssubMemSession *>(handle);
    const size_t oldSize = s->pending.size();
    s->pending.resize(oldSize + static_cast<size_t>(jlength));
    env->GetByteArrayRegion(jdata, 0, jlength, reinterpret_cast<jbyte *>(s->pending.data() + oldSize));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        s->pending.resize(oldSize);
        return nullptr;
    }

    std::vector<uint8_t> feed;
    size_t consumedEnd = 0;
    bool hasCompleteSet = false;
    buildBatchFeed(s->pending, feed, consumedEnd, hasCompleteSet);
    if (consumedEnd > 0) {
        s->pending.erase(s->pending.begin(), s->pending.begin() + static_cast<long>(consumedEnd));
    }
    if (!hasCompleteSet) {
        // 尚未凑齐一组 END：把刚取出的非 END 段放回 pending 前端，保留跨样本分片
        std::vector<uint8_t> merged = feed;
        merged.insert(merged.end(), s->pending.begin(), s->pending.end());
        s->pending.swap(merged);
        return nullptr;
    }

    AVSubtitle sub;
    int got = 0;
    runPacket(s, feed.data(), feed.size(), &sub, &got);

    jintArray result = nullptr;
    if (got > 0) {
        int validRects = 0;
        for (unsigned i = 0; i < sub.num_rects; ++i) {
            const AVSubtitleRect *r = sub.rects[i];
            if (r != nullptr && r->w > 0 && r->h > 0 && r->data[0] != nullptr && r->data[1] != nullptr) {
                ++validRects;
            }
        }
        const int planeW = s->dec->width > 0 ? s->dec->width : 1920;
        const int planeH = s->dec->height > 0 ? s->dec->height : 1080;
        std::vector<int32_t> out;
        out.reserve(4 + static_cast<size_t>(validRects) * 8);
        out.push_back(planeW);
        out.push_back(planeH);
        out.push_back(validRects);
        out.push_back(0);
        for (unsigned i = 0; i < sub.num_rects; ++i) {
            const AVSubtitleRect *r = sub.rects[i];
            if (r == nullptr || r->w <= 0 || r->h <= 0 || r->data[0] == nullptr || r->data[1] == nullptr) continue;
            out.push_back(r->x);
            out.push_back(r->y);
            out.push_back(r->w);
            out.push_back(r->h);
            const uint32_t *pal = reinterpret_cast<const uint32_t *>(r->data[1]);
            const int stride = r->linesize[0] > 0 ? r->linesize[0] : r->w;
            for (int y = 0; y < r->h; ++y) {
                const uint8_t *srow = r->data[0] + static_cast<size_t>(y) * stride;
                for (int x = 0; x < r->w; ++x) {
                    out.push_back(static_cast<int32_t>(pal[srow[x]]));
                }
            }
        }
        result = env->NewIntArray(static_cast<jsize>(out.size()));
        if (result != nullptr) {
            env->SetIntArrayRegion(result, 0, static_cast<jsize>(out.size()),
                                   reinterpret_cast<const jint *>(out.data()));
        }
    }
    avsubtitle_free(&sub);
    return result;
}

// 仅更新 pgssub 内部 ODS/PDS/PCS 缓存，不解 RLE 像素、不产输出（用于 seek 前段过期样本预喂底图）
void nativePgssubFeedOnlyImpl(JNIEnv *env, jclass, jlong handle, jbyteArray jdata, jint jlength) {
    if (handle == 0 || jdata == nullptr || jlength <= 0) return;
    auto *s = reinterpret_cast<PgssubMemSession *>(handle);
    const size_t oldSize = s->pending.size();
    s->pending.resize(oldSize + static_cast<size_t>(jlength));
    env->GetByteArrayRegion(jdata, 0, jlength, reinterpret_cast<jbyte *>(s->pending.data() + oldSize));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        s->pending.resize(oldSize);
        return;
    }

    std::vector<uint8_t> feed;
    feed.reserve(s->pending.size());
    size_t pos = 0;
    const size_t total = s->pending.size();
    while (pos < total) {
        if (total - pos >= 13 && s->pending[pos] == 'P' && s->pending[pos + 1] == 'G') {
            pos += 13;
            continue;
        }
        if (total - pos < 3) break;
        const size_t segLen = 3 + (static_cast<size_t>(s->pending[pos + 1]) << 8) +
                              static_cast<size_t>(s->pending[pos + 2]);
        if (pos + segLen > total) break;
        if (s->pending[pos] != 0x80) {
            feed.insert(feed.end(), s->pending.begin() + static_cast<long>(pos),
                        s->pending.begin() + static_cast<long>(pos + segLen));
        }
        pos += segLen;
    }
    if (pos > 0) {
        s->pending.erase(s->pending.begin(), s->pending.begin() + static_cast<long>(pos));
    }
    if (feed.empty()) return;

    AVSubtitle sub;
    int got = 0;
    runPacket(s, feed.data(), feed.size(), &sub, &got);
    if (got > 0) avsubtitle_free(&sub);
}

const JNINativeMethod kMethods[] = {
    {"nativePgssubCreate", "()J", reinterpret_cast<void *>(nativePgssubCreateImpl)},
    {"nativePgssubClose", "(J)V", reinterpret_cast<void *>(nativePgssubCloseImpl)},
    {"nativePgssubClearPending", "(J)V", reinterpret_cast<void *>(nativePgssubClearPendingImpl)},
    {"nativePgssubFeedOnly", "(J[BI)V", reinterpret_cast<void *>(nativePgssubFeedOnlyImpl)},
    {"nativePgssubDecode", "(J[BI)[I", reinterpret_cast<void *>(nativePgssubDecodeImpl)},
};

}  // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK || env == nullptr) {
        return JNI_ERR;
    }
    jclass cls = env->FindClass("com/dvplayer/player/ass/AssSubtitleNative");
    if (cls == nullptr) {
        env->ExceptionClear();
        logW("找不到 AssSubtitleNative 类，跳过 JNI 注册");
        return JNI_VERSION_1_6;
    }
    if (env->RegisterNatives(cls, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) < 0) {
        env->ExceptionClear();
        logW("AssSubtitleNative RegisterNatives 失败");
        env->DeleteLocalRef(cls);
        return JNI_ERR;
    }
    env->DeleteLocalRef(cls);
    return JNI_VERSION_1_6;
}
