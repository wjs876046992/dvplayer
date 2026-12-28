package com.dvplayer.data

import android.content.Context
import com.dvplayer.core.MediaLibrary
import com.dvplayer.core.SourceConfig
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 源删除时库失败原因（[DvRepository.libraryErrors]）的清理回归。
 *
 * 库列表读取失败的源会在 [DvRepository.libraryErrors] 里留一条原因（首页错误态
 * 据此解释「已连接却没内容」）；[DvRepository.removeSource] 删源时若不清对应条目，
 * 已删除源的原因会一直留在表里——之后重新添加同 id 的源（还没连上）时，首页错误态
 * 会拿着旧原因报「加载失败」。库列表本身同轮过滤，两者必须一起清。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DvRepositoryLibraryErrorsTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    /** 测试替身：[DvRepository.libraries] / [DvRepository.libraryErrors] 的 setter
     *  是 protected，只在子类体内可见，注入走这里。 */
    private class SeedRepo(context: Context) : DvRepository(context) {
        fun seed(libraries: List<MediaLibrary>, errors: Map<String, String>) {
            this.libraries = libraries
            this.libraryErrors = errors
        }
    }

    @Before
    fun clearStore() {
        context.getSharedPreferences("dv_sources", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun removeSourceDropsItsLibrariesAndErrorReasons() {
        val repo = SeedRepo(context)
        repo.addSource(SourceConfig(id = "s1", name = "源一", kind = "emby", base = "http://a"))
        repo.addSource(SourceConfig(id = "s2", name = "源二", kind = "emby", base = "http://b"))
        repo.seed(
            libraries = listOf(
                MediaLibrary(id = "s1:lib-1", title = "电影", sourceId = "s1"),
                MediaLibrary(id = "s2:lib-1", title = "剧集", sourceId = "s2"),
            ),
            errors = mapOf("s1" to "库列表被服务端拒绝（HTTP 403）"),
        )

        repo.removeSource("s1")

        // 被删源的库与失败原因一起清，别的源不受影响。
        assertEquals(listOf("s2:lib-1"), repo.libraries.map { it.id })
        assertEquals(emptyMap<String, String>(), repo.libraryErrors)
    }

    @Test
    fun removeSourceKeepsOtherSourcesErrorReasons() {
        val repo = SeedRepo(context)
        repo.addSource(SourceConfig(id = "s1", name = "源一", kind = "emby", base = "http://a"))
        repo.addSource(SourceConfig(id = "s2", name = "源二", kind = "emby", base = "http://b"))
        repo.seed(
            libraries = emptyList(),
            errors = mapOf(
                "s1" to "库列表被服务端拒绝（HTTP 403）",
                "s2" to "接口 503",
            ),
        )

        repo.removeSource("s1")

        assertEquals(mapOf("s2" to "接口 503"), repo.libraryErrors)
    }
}