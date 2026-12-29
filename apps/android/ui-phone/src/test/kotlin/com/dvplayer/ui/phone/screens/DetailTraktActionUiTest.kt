package com.dvplayer.ui.phone.screens

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.dvplayer.core.ItemSource
import com.dvplayer.core.ListQuery
import com.dvplayer.core.MediaDetail
import com.dvplayer.core.MediaItem
import com.dvplayer.core.Page
import com.dvplayer.core.Person
import com.dvplayer.core.PlayRecord
import com.dvplayer.data.DvRepository
import com.dvplayer.design.DvTheme
import com.dvplayer.ui.phone.ui.LocalRepo
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 详情页 Trakt 入口的两态：Trakt 账号没连接时动作行**不渲染** Trakt 钮
 * （不是点了再提示去连接），登录后照常显示、点击开评分 / 待看 / 收藏弹层。
 *
 * 未登录态是 Robolectric 下的天然缺省（token 存不进 Keystore，读出来
 * 就是没有），整页渲染直证；登录态经 [DetailTraktAction] 的 loggedIn
 * 入参直证（整页的登录态取决于设备上的真实 token，不在 JVM 里伪造）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class DetailTraktActionUiTest {

    @get:Rule
    val compose = createComposeRule()

    /** 取数替身：detail 过门控，其余取数口回空（与 DetailSkeletonUiTest 同款）。 */
    private class FakeRepo(context: Context) : DvRepository(context) {
        val gate = CompletableDeferred<MediaDetail>()

        override suspend fun detail(itemId: String): MediaDetail = gate.await()

        override suspend fun children(
            parentId: String,
            page: Int,
            pageSize: Int,
            query: ListQuery?,
        ): Page<MediaItem> = Page()

        override suspend fun records(): List<PlayRecord> = emptyList()

        override suspend fun people(itemId: String): List<Person> = emptyList()

        override suspend fun detailVersions(
            itemId: String,
            currentOnly: Boolean,
        ): List<ItemSource> = emptyList()
    }

    private fun renderDetail(repo: FakeRepo, itemId: String = "item-1") {
        compose.setContent {
            DvTheme(darkTheme = true) {
                CompositionLocalProvider(LocalRepo provides repo) {
                    DetailScreen(
                        repo = repo,
                        itemId = itemId,
                        onBack = {},
                        onPlay = { _, _, _, _, _ -> },
                        onOpenDetail = {},
                    )
                }
            }
        }
    }

    // -------------------------------------------------- 钮本体两态

    @Test
    fun `未登录不渲染Trakt钮`() {
        compose.setContent {
            DvTheme(darkTheme = true) {
                DetailTraktAction(loggedIn = false, onClick = {})
            }
        }
        compose.onNodeWithText("Trakt").assertDoesNotExist()
    }

    @Test
    fun `登录显示Trakt钮且点击回调`() {
        var clicked = 0
        compose.setContent {
            DvTheme(darkTheme = true) {
                DetailTraktAction(loggedIn = true, onClick = { clicked++ })
            }
        }
        compose.onNodeWithText("Trakt").assertExists()
        compose.onNodeWithText("Trakt").performClick()
        assertEquals(1, clicked)
    }

    // -------------------------------------------------- 整页未登录态

    @Test
    fun `整页未登录时动作行没有Trakt钮`() {
        // Robolectric 下 token 存储读出来就是空（未连接），详情落地后
        // 动作行只有收藏 / 从头播放 / 标记已看，没有 Trakt。
        val repo = FakeRepo(RuntimeEnvironment.getApplication())
        renderDetail(repo)
        repo.gate.complete(
            MediaDetail(id = "item-1", title = "测试电影", kind = "movie"),
        )
        compose.waitForIdle()
        compose.onNodeWithText("测试电影").assertExists()
        compose.onNodeWithText("收藏").assertExists()
        compose.onNodeWithText("从头播放").assertExists()
        compose.onNodeWithText("标记已看").assertExists()
        compose.onNodeWithText("Trakt").assertDoesNotExist()
    }
}