package com.dvplayer.data.trakt

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException

/**
 * 这页详情是不是「剧集」类（剧 / 季 / 单集）——与 macOS `detailIsSeries`
 * 同口径（series / tv / season / episode）。Trakt 面板只对整部片 / 整部剧
 * 操作，剧集要按 series=true 匹配。
 */
fun isTraktSeriesKind(kind: String?): Boolean =
    kind?.lowercase() in setOf("series", "tv", "season", "episode")

/**
 * 详情页 Trakt 面板状态：匹配结果 + 评分 / 待看 / 收藏
 * （与 macOS `TraktPanel` 同一份语义）。
 *
 * 状态由页面持有（手机 [DetailState] / TV 详情页），每次打开面板重
 * [load]（同 macOS popover 的 `.task`）：匹配先走库里的 TMDB / IMDb id，
 * 没有才按标题 + 年份搜；没匹配到 [match] 保持 null，UI 不渲染操作区
 * （宁可没有也不挂错）。未登录 [error] 给一句去设置的话。
 *
 * 写操作（[setRating] / [setWatchlist] / [setCollection]）成功才改本地
 * 状态；失败抛给调用方提示，本地保持旧值（同 macOS 的 completion 时序）。
 */
class TraktPanelState(private val client: TraktClient) {

    /** 匹配结果；null = 还没匹配到（或没匹配上）。 */
    var match: TraktMatch? by mutableStateOf(null)
        private set

    /** 正在匹配（面板打开后第一次加载）。 */
    var loading: Boolean by mutableStateOf(true)
        private set

    /** 错误文案（未登录 / 网络失败）；null = 没出错。 */
    var error: String? by mutableStateOf(null)
        private set

    /** 当前评分（1–10）；null = 未评分。 */
    var rating: Int? by mutableStateOf(null)
        private set

    /** 在 Trakt 待看清单里。 */
    var inWatchlist: Boolean by mutableStateOf(false)
        private set

    /** 在 Trakt 收藏（collection）里。 */
    var inCollection: Boolean by mutableStateOf(false)
        private set

    /** 有写操作在飞：操作控件禁用，防止连点发重复请求。 */
    var busy: Boolean by mutableStateOf(false)
        private set

    /**
     * 加载面板：未登录直接给提示；匹配 → 拉评分 / 待看 / 收藏三态。
     * 单项拉取失败不连累其他项（评分拉不到就当未评分）。
     */
    suspend fun load(
        title: String,
        year: Int?,
        series: Boolean,
        tmdbId: String?,
        imdbId: String?,
    ) {
        loading = true
        error = null
        try {
            if (!client.isLoggedIn()) {
                error = NOT_LOGGED_IN
                return
            }
            val found = client.match(
                title = title,
                year = year,
                series = series,
                tmdbId = tmdbId,
                imdbId = imdbId,
            )
            match = found
            if (found == null) return
            rating = runCatching { client.rating(found.kind, found.traktId) }.getOrNull()
            inWatchlist = runCatching {
                client.isInWatchlist(found.kind, found.traktId)
            }.getOrDefault(false)
            inCollection = runCatching {
                client.isInCollection(found.kind, found.traktId)
            }.getOrDefault(false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Trakt 连接失败"
        } finally {
            loading = false
        }
    }

    /** 评分 / 清除评分（[value] = null）；失败抛异常，本地状态不变。 */
    suspend fun setRating(value: Int?) {
        val m = match ?: return
        busy = true
        try {
            client.setRating(value, kind = m.kind, traktId = m.traktId)
            rating = value
        } finally {
            busy = false
        }
    }

    /** 待看开关；失败抛异常，本地状态不变。 */
    suspend fun setWatchlist(on: Boolean) {
        val m = match ?: return
        busy = true
        try {
            client.setWatchlist(on, kind = m.kind, traktId = m.traktId)
            inWatchlist = on
        } finally {
            busy = false
        }
    }

    /** 收藏开关；失败抛异常，本地状态不变。 */
    suspend fun setCollection(on: Boolean) {
        val m = match ?: return
        busy = true
        try {
            client.setCollection(on, kind = m.kind, traktId = m.traktId)
            inCollection = on
        } finally {
            busy = false
        }
    }

    companion object {
        /** 未登录的提示文案（与 macOS TraktPanel.load 同一句）。 */
        const val NOT_LOGGED_IN = "还没连接 Trakt 账号（在「设置 → Trakt」里连接）"
    }
}