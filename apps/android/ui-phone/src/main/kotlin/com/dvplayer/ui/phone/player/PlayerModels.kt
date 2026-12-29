package com.dvplayer.ui.phone.player

/**
 * 播放页的展示模型。
 *
 * 这一层刻意不依赖 `:core` 的 `PlaySource` / `MediaDetail`：界面要能脱离设备和网络
 * 单独预览（`@Preview`、`--es mode` 静态截图），也方便先把布局定下来再接真实数据。
 * 接核心时由 `PlayerViewModel` 做一次映射，UI 不改。
 */
data class PlayerChip(val text: String, val accent: Boolean = false)

/**
 * 画面比例模式。
 *
 * - [Fit]：按视频自身比例放进屏幕，多出的留黑（默认，横屏片上下留黑）
 * - [Fill]：裁边铺满屏幕（短剧竖屏用）
 * - [Stretch]：拉伸铺满，不裁边（变形画面 / 老片）
 * - [Ratio16x9] / [Ratio4x3]：强制某个比例
 */
enum class PlayerAspect(val label: String, val hint: String) {
    Fit("适应", "完整显示，留黑边"),
    Fill("填充", "放大裁切，铺满屏幕"),
    Stretch("拉伸", "变形拉满，不裁切"),
    Ratio16x9("16:9", "强制 16:9 画幅"),
    Ratio4x3("4:3", "强制 4:3 画幅");

    /** 该模式下视频区的目标宽高比；null 表示跟随视频自身。 */
    val forcedAspect: Float?
        get() = when (this) {
            Fit, Fill -> null
            Stretch -> null
            Ratio16x9 -> 16f / 9f
            Ratio4x3 -> 4f / 3f
        }

    /**
     * 交给内核的画面比例参数，含义同 mpv 的 `keepaspect` / `panscan` /
     * `video-aspect-override`。
     *
     * mpv GL 路径下播放页的视频区是整屏，由内核按内容比例居中：这样无论屏幕
     * 多宽，至少有一边贴满，黑边只来自内容本身。只改 Compose 容器的尺寸不够 ——
     * 容器收窄后内核还会再留一圈边，手机这类超宽屏就成了四周黑边。
     *
     * Media3 / mpv embed 是直出渲染（没有 VO 缩放，scaling mode 不参与），
     * 比例由壳层按 [directOutputSizing] 给 SurfaceView 定尺寸实现。
     */
    val keepAspect: Boolean
        get() = this != Stretch

    /** 裁切量（0..1）：填充模式把画面放大到填满一个方向。 */
    val panscan: Float
        get() = if (this == Fill) 1f else 0f

    /** 强制比例；空串表示不覆盖，按片源自身比例。 */
    val aspectOverride: String
        get() = when (this) {
            Ratio16x9 -> "16:9"
            Ratio4x3 -> "4:3"
            else -> ""
        }

    /**
     * 直出渲染（无内核 VO 缩放）下壳层给 SurfaceView 定尺寸的目标；null = 整屏。
     *
     * 直出指 Media3 的裸 Surface 与 mpv `vo=mediacodec_embed`：解码帧直接铺满
     * SurfaceView，内核的缩放参数不参与。壳层按目标比例给 SurfaceView 定尺寸
     * 并居中，多出的区域露出窗口黑底（与 TV 端 `embedAspectRatio` 同一做法，
     * 手机壳层补齐这一层后五档比例在两个内核上都有真实视觉差异）。
     *
     * - [PlayerAspect.Fit] / [PlayerAspect.Fill]：跟随片源显示比例
     *   [videoAspect]（含 PAR / 旋转）；比例未知（内核还没报）时返回 null，
     *   先整屏、报出后自动收紧。Fill 额外 [DirectOutputSizing.cover] = true
     *   （放大裁切铺满）。
     * - [PlayerAspect.Ratio16x9] / [PlayerAspect.Ratio4x3]：强制指定画幅
     *   （片源被拉伸到该比例）。
     * - [PlayerAspect.Stretch]：整屏（解码直出拉伸铺满）。
     */
    fun directOutputSizing(videoAspect: Float?): DirectOutputSizing? {
        val source = videoAspect?.takeIf { it.isFinite() && it > 0f }
        return when (this) {
            PlayerAspect.Fit -> source?.let { DirectOutputSizing(it, cover = false) }
            PlayerAspect.Fill -> source?.let { DirectOutputSizing(it, cover = true) }
            PlayerAspect.Stretch -> null
            PlayerAspect.Ratio16x9 -> DirectOutputSizing(16f / 9f, cover = false)
            PlayerAspect.Ratio4x3 -> DirectOutputSizing(4f / 3f, cover = false)
        }
    }
}

/**
 * 直出壳层给 SurfaceView 定尺寸的目标：[aspect] 是 SurfaceView 的目标宽高比，
 * [cover] 表示放大裁切（SurfaceView 按该比例盖满窗口，溢出部分被窗口裁掉）。
 */
data class DirectOutputSizing(val aspect: Float, val cover: Boolean)

/** 一条音轨 / 字幕。 */
data class PlayerTrack(
    val title: String,
    /**
     * 选项的第二行说明：编码 / 声道 / 图形 / 外挂这类详情组合
     * （`DTS · 5.1`、`PGS · 图形`）。轨名里已含语言 / 标题，这里不重复。
     * 空串 = 没有详情字段，[TrackList] / PickRow 不画第二行。
     */
    val detail: String,
    val selected: Boolean = false,
    /** 内核轨道 id（mpv 的 aid / Media3 的轨道 id）；空表示只有展示数据。 */
    val id: String = "",
)

/**
 * 真内核推给界面的播放状态。
 *
 * 传 null 时播放页用 [PlayerUiModel] 里的静态值（预览 / 截图）；
 * 传入后位置、时长、暂停、倍速都以这里为准。
 */
data class PlayerPlaybackState(
    val positionMs: Long,
    val durationMs: Long,
    val paused: Boolean,
    val speed: Float = 1f,
    val ended: Boolean = false,
    /** 内核正在等缓存 / 缓冲（mpv `paused-for-cache`、Media3 `STATE_BUFFERING`）。 */
    val buffering: Boolean = false,
    /**
     * 内核已起播（Media3 `STATE_READY` / mpv 播放位置开始推进）。直播等无时长流
     * 时长恒为 0，用这个信号结束「正在加载」；一旦置真不再回退。
     */
    val started: Boolean = false,
    val bufferedMs: Long = 0,
    /** 网络缓存 / 下载速度（字节每秒）；0 = 没在缓冲（本地文件或已缓存完）。 */
    val bufferSpeedBps: Long = 0,
    /** 内核名（mpv / Media3），覆盖规格行第一个 chip。 */
    val engine: String? = null,
    /** 是不是硬解；内核还没报时为 null（规格行不显示 HW/SW）。 */
    val hardwareDecode: Boolean? = null,
    /** 视频编码（hevc / h264 …），规格行接在内核后面。 */
    val videoCodec: String? = null,
    /**
     * 内核探测值（mpv 回报的画面参数）。本地播放没有服务端 mediaInfo，
     * 媒体信息面板的视频区块逐字段回退到它（与底部规格条同源，
     * 见 [PlayerUiModelFactory.videoSheetWithProbe]）；null = 内核还没接上。
     */
    val videoProbe: PlayerVideoProbe? = null,
    val audios: List<PlayerTrack> = emptyList(),
    val subtitles: List<PlayerTrack> = emptyList(),
)

/**
 * 内核探测的视频参数：媒体信息面板视频区块的回退来源，与底部规格条同源。
 *
 * 各项由内核异步报出（轨道先到，帧率 / 码率随后），null = 对应项还没报；
 * 收集逻辑见 [com.dvplayer.app.PlaybackSession]。
 */
data class PlayerVideoProbe(
    val codec: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val frameRate: Double? = null,
    /** 码率（比特每秒）；内核没报 video-bitrate 时按文件大小 / 时长估算。 */
    val bitRate: Long? = null,
    /** 动态范围：由 mpv 的 gamma 映射（pq → HDR10、hlg → HLG 等），认不出为 null。 */
    val colorRange: String? = null,
)

/** 媒体信息面板的「视频」一页。 */
data class VideoSheet(
    val codec: String,
    val resolution: String,
    val colorRange: String,
    val frameRate: String,
    val bitRate: String,
    val bitDepth: String,
    val engine: String,
    /** 源没给、但界面需要知道时写在这里，例如「源未提供色彩范围」。 */
    val warning: String? = null,
)

/** 媒体信息面板的「源」一页。 */
data class SourceSheet(
    val name: String,
    val kind: String,
    val direct: Boolean,
    val headers: Int,
    val resumeAtMs: Long? = null,
)

data class PlayerEpisode(
    /** 条目 id：选集时用它换片；预览数据里为空。 */
    val id: String? = null,
    /** 「第 3 集」。 */
    val title: String,
    val duration: String,
    val current: Boolean = false,
    /** 分集名（「化天药阵」）；源没给就为空，卡片上退化成时长。 */
    val subtitle: String? = null,
    /**
     * 剧照路径（核心路径，不是 URL）。播放 Activity 用
     * `DvRepository.bitmap()` 换成位图；为空时卡片画一个深色占位。
     */
    val stillPath: String? = null,
    /**
     * 这一集的播放记录（与「观看」页继续观看同源，核心 `records()`）。
     * null = 没看过 / 记录没取到；选集面板据此画细进度条和「已看完」。
     */
    val record: PlayerEpisodeRecord? = null,
    /**
     * 这一集「已看」（服务器已看标记或进度 ≥ 99.5%），调用方用
     * [com.dvplayer.ui.phone.ui.isItemWatched] 从条目上算好传入；选集据此
     * 画右上角「已看」角标。预览数据默认 false。
     */
    val watched: Boolean = false,
)

data class PlayerUiModel(
    val title: String,
    /**
     * 剧名（剧集才有；电影 / 单集为 null）：[title] 里「剧名 + 第 N 集」的那一段。
     * 切集时 [PlayerUiModelFactory.episodeSwitchTitle] 用它和目标集的集号标签
     * 现拼新标题——切集意图一确定顶栏就能换新集名，不必等新集 load 完成。
     */
    val seriesTitle: String? = null,
    /** 顶栏副标题：源 · 季集。 */
    val subtitle: String? = null,
    /** 竖屏下方的简介；源没给就为空。 */
    val overview: String? = null,
    /** 规格行：内核 / 动态范围 / 分辨率 / 帧率 / 码率。 */
    val chips: List<PlayerChip> = emptyList(),
    val positionMs: Long,
    val durationMs: Long,
    val bufferedMs: Long = 0,
    /** 网络缓存 / 下载速度（字节每秒）；0 = 不显示。 */
    val bufferSpeedBps: Long = 0,
    val paused: Boolean = false,
    val speed: Float = 1f,
    val videoAspect: Float = 16f / 9f,
    val nextItemId: String? = null,
    val episodes: List<PlayerEpisode> = emptyList(),
    val video: VideoSheet,
    val audios: List<PlayerTrack>,
    val subtitles: List<PlayerTrack>,
    val source: SourceSheet,
) {
    val progress: Float
        get() = if (durationMs <= 0) 0f
        else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

/** `1:04:07` / `04:07`。 */
fun formatTime(ms: Long): String {
    val total = (ms.coerceAtLeast(0) / 1000).toInt()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

/**
 * 播放页列表面板的「直接组合所有行」上限：条目不超过它时用 Column +
 * verticalScroll（面板跟着内容收），多了才走 LazyColumn。
 * 选集列表（PlayerChrome）和章节列表（PlayerPanels）共用。
 */
internal const val EAGER_ROW_LIMIT = 10

/** 静态截图 / 预览用的假数据。同一个结构以后由核心填充。 */
object PlayerDemo {

    /** 横屏：Dolby Vision P7 的电影。 */
    val film = PlayerUiModel(
        title = "小人物 2",
        subtitle = "本地冒烟 · 4K",
        overview = "一名保险经纪人在一次失败的谈判后，被卷进一场跨城的暴力追债。他只剩下一天时间，把家人从漩涡里拉出来。",
        chips = listOf(
            PlayerChip("mpv", accent = true),
            PlayerChip("DV P7"),
            PlayerChip("4K"),
            PlayerChip("23.98 fps"),
            PlayerChip("74.8 Mbps"),
        ),
        positionMs = 19 * 60_000L + 38_000L,
        durationMs = 89 * 60_000L + 24_000L,
        bufferedMs = 40 * 60_000L,
        paused = false,
        videoAspect = 2.39f,
        video = VideoSheet(
            codec = "HEVC Main 10",
            resolution = "3840 × 2160",
            colorRange = "Dolby Vision P7 · FEL",
            frameRate = "23.98 fps",
            bitRate = "74.8 Mbps",
            bitDepth = "10 bit",
            engine = "mpv（DV 整形）",
        ),
        audios = listOf(
            PlayerTrack("国语", "DTS-HD MA · 5.1", selected = true),
            PlayerTrack("英语", "AAC · 2.0"),
        ),
        subtitles = listOf(
            PlayerTrack("简体中文", "PGS · 图形", selected = true),
            PlayerTrack("英语", "SRT · 外挂"),
        ),
        source = SourceSheet(
            name = "本地冒烟",
            kind = "local",
            direct = true,
            headers = 0,
            resumeAtMs = 19 * 60_000L + 38_000L,
        ),
    )

    /** 竖屏：带选集的剧集。 */
    val episode = PlayerUiModel(
        title = "漫长的季节 · 第 3 集",
        subtitle = "Emby · 第 1 季",
        overview = "桦林钢厂的老工人接连失踪，厂办司机王响追着线索，一路撞进十八年前的旧案。",
        chips = listOf(
            PlayerChip("Media3", accent = true),
            PlayerChip("HDR10"),
            PlayerChip("1080p"),
            PlayerChip("25 fps"),
        ),
        positionMs = 12 * 60_000L + 4_000L,
        durationMs = 46 * 60_000L,
        bufferedMs = 24 * 60_000L,
        paused = false,
        videoAspect = 16f / 9f,
        episodes = listOf(
            "桦林钢厂", "失踪的工人", "十八年前", "旧案重提",
            "王响的执念", "一辆出租车", "冬天的河", "沉默的证人",
            "破碎的时间线", "真相一角", "最后一个人", "漫长的季节",
        ).mapIndexed { index, name ->
            PlayerEpisode(
                title = "第 ${index + 1} 集",
                duration = "46 分钟",
                current = index == 2,
                subtitle = name,
            )
        },
        video = VideoSheet(
            codec = "HEVC Main 10",
            resolution = "1920 × 1080",
            colorRange = "HDR10",
            frameRate = "25 fps",
            bitRate = "18.2 Mbps",
            bitDepth = "10 bit",
            engine = "Media3（HDR10+ 动态元数据）",
            warning = "源未提供「色彩范围」，动态范围取实际输出",
        ),
        audios = listOf(
            PlayerTrack("国语", "AAC · 2.0", selected = true),
        ),
        subtitles = listOf(
            PlayerTrack("简体中文", "SRT", selected = true),
            PlayerTrack("英语", "SRT · 外挂"),
        ),
        source = SourceSheet(
            name = "客厅 Emby",
            kind = "emby",
            direct = false,
            headers = 2,
            resumeAtMs = 12 * 60_000L + 4_000L,
        ),
    )
}

/**
 * 进度条拖拽的来源，区分两种交互：
 *
 * - [GESTURE]：视频区左右横滑快进 / 快退。圆点停在真实播放位置不动，
 *   seek 目标只通过气泡提示，避免圆点跟着手指乱跳或「闪回」。
 * - [BAR]：拖动进度条本身。圆点跟手（[scrubShownPositionMs] 返回预览值）。
 *
 * null 表示没有拖拽。
 */
enum class ScrubSource { GESTURE, BAR }

/**
 * 进度条圆点应显示的位置（纯函数，便于单测）。
 *
 * - 拖进度条（[ScrubSource.BAR]）：跟手，显示拖拽预览 [seekPreviewMs]。
 * - 视频区横滑（[ScrubSource.GESTURE]）或未拖拽：停在真实播放位置——引擎位置
 *   [enginePositionMs] 优先，其次 seek 乐观值 [pendingSeekMs]，最后 demo 位置。
 *   横滑时圆点不切到 [seekPreviewMs]，目标只进气泡。
 */
fun scrubShownPositionMs(
    scrubSource: ScrubSource?,
    seekPreviewMs: Long,
    pendingSeekMs: Long?,
    enginePositionMs: Long?,
    demoPositionMs: Long,
): Long = when (scrubSource) {
    ScrubSource.BAR -> seekPreviewMs
    else -> pendingSeekMs ?: enginePositionMs ?: demoPositionMs
}

/** 编码名压短：hevc → HEVC，avc1 → H.264（规格行放得下）。 */
fun shortCodecName(raw: String): String {
    val v = raw.trim().lowercase()
    return when {
        v.isEmpty() -> return raw
        "hevc" in v || "h265" in v || "h.265" in v -> "HEVC"
        "av01" in v || "av1" in v -> "AV1"
        "vp9" in v -> "VP9"
        "vp8" in v -> "VP8"
        "avc" in v || "h264" in v || "h.264" in v -> "H.264"
        else -> raw.trim().uppercase()
    }
}
