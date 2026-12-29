package com.dvplayer.ui.phone.screens

import com.dvplayer.core.MediaItem
import com.dvplayer.ui.phone.ui.WatchedProgressThreshold
import com.dvplayer.ui.phone.ui.isItemWatched
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 详情页「标记已看」钮跟选中集同步的纯逻辑（整页交互见 [DetailWatchedSyncUiTest]）。
 *
 * 回归口径（实报场景）：进入剧集详情自动选中续播集，改选一集已看过的集后，
 * 选集卡有「已看」角标、动作行钮也必须跟着显示已看态；改选未看集则回到
 * 未标记态。钮态判据与选集卡角标同一条（[isItemWatched]），翻转落地要把
 * 那一集的 isWatched / progress 一起翻对——取消已看不同时归零进度的话，
 * 残留进度 ≥ 99.5% 会让角标一直亮着。
 */
class DetailWatchedSyncTest {

    private fun episode(
        id: String,
        number: Int,
        isWatched: Boolean? = null,
        progress: Double = 0.0,
    ) = MediaItem(
        id = id,
        title = id,
        kind = "episode",
        sourceId = "s1",
        episodeNumber = number,
        isWatched = isWatched,
        progress = progress,
    )

    // —— detailWatchedActive ——

    @Test
    fun `选中集已看时钮为已看态_服务器标记或进度顶满都算`() {
        assertTrue(detailWatchedActive(episode("e1", 1, isWatched = true), itemWatched = false))
        assertTrue(
            detailWatchedActive(
                episode("e1", 1, isWatched = false, progress = WatchedProgressThreshold),
                itemWatched = false,
            ),
        )
    }

    @Test
    fun `选中集未看时钮为未标记态_条目级已看也不 leaking`() {
        // 回归核心：剧容器级 isWatched 为 true 不能把未看选中集的钮点亮。
        assertFalse(
            detailWatchedActive(
                episode("e1", 1, isWatched = false, progress = 0.3),
                itemWatched = true,
            ),
        )
        assertFalse(detailWatchedActive(episode("e1", 1), itemWatched = false))
    }

    @Test
    fun `没有选中集时钮态跟条目级`() {
        // 电影 / 单集（选集列表为空）：没有选中集，退回条目级 isWatched。
        assertTrue(detailWatchedActive(null, itemWatched = true))
        assertFalse(detailWatchedActive(null, itemWatched = false))
    }

    // —— withEpisodeWatched ——

    @Test
    fun `标记已看翻目标集_角标判据成立且其它集不动`() {
        val episodes = listOf(episode("e1", 1), episode("e2", 2, progress = 0.3))
        val flipped = withEpisodeWatched(episodes, "e1", watched = true)
        val target = flipped.first { it.id == "e1" }
        assertTrue(isItemWatched(target))
        assertEquals(1.0, target.progress, 0.0)
        // 其它集原样保留。
        assertEquals(episodes[1], flipped[1])
    }

    @Test
    fun `取消已看翻目标集_进度归零角标判据不成立`() {
        val episodes = listOf(episode("e1", 1, isWatched = true, progress = 1.0))
        val flipped = withEpisodeWatched(episodes, "e1", watched = false)
        val target = flipped.first { it.id == "e1" }
        assertFalse(isItemWatched(target))
        assertEquals(0.0, target.progress, 0.0)
    }

    @Test
    fun `翻不存在的集时列表原样`() {
        val episodes = listOf(episode("e1", 1))
        assertEquals(episodes, withEpisodeWatched(episodes, "nope", watched = true))
    }
}