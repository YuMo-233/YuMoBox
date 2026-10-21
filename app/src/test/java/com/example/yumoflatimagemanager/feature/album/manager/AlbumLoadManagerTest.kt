package com.example.yumoflatimagemanager.feature.album.manager

import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 相册排序的行为锁定（ADR 0022 Q3：只给真正的纯排序规则写测试）。
 * 排序配置一旦有意调整，必须同步修改本测试。
 */
class AlbumLoadManagerTest {

    private fun album(name: String, count: Int = 0) = Album(
        id = "id_$name",
        name = name,
        coverImage = 0,
        coverUri = null,
        count = count,
        type = AlbumType.CUSTOM
    )

    private fun names(albums: List<Album>) = albums.map { it.name }

    @Test
    fun `按名称升序使用自然排序而非字典序`() {
        val list = listOf(album("10"), album("2"), album("1"))
        val sorted = AlbumLoadManager.sortAlbumsPure(
            list, SortConfig(type = SortType.NAME, direction = SortDirection.ASCENDING)
        )
        // 自然排序：2 在 10 之前（字典序会得到 1,10,2）
        assertEquals(listOf("1", "2", "10"), names(sorted))
    }

    @Test
    fun `名称升序可被降序反转`() {
        val list = listOf(album("2"), album("1"), album("10"))
        val sorted = AlbumLoadManager.sortAlbumsPure(
            list, SortConfig(type = SortType.NAME, direction = SortDirection.DESCENDING)
        )
        assertEquals(listOf("10", "2", "1"), names(sorted))
    }

    @Test
    fun `按图片数量升序`() {
        val list = listOf(album("a", 30), album("b", 10), album("c", 20))
        val sorted = AlbumLoadManager.sortAlbumsPure(
            list, SortConfig(type = SortType.IMAGE_COUNT, direction = SortDirection.ASCENDING)
        )
        assertEquals(listOf("b", "c", "a"), names(sorted))
    }

    @Test
    fun `按图片数量降序`() {
        val list = listOf(album("a", 30), album("b", 10), album("c", 20))
        val sorted = AlbumLoadManager.sortAlbumsPure(
            list, SortConfig(type = SortType.IMAGE_COUNT, direction = SortDirection.DESCENDING)
        )
        assertEquals(listOf("a", "c", "b"), names(sorted))
    }

    @Test
    fun `未知或时间类排序退回名称排序`() {
        val list = listOf(album("2"), album("10"), album("1"))
        val sorted = AlbumLoadManager.sortAlbumsPure(
            list, SortConfig(type = SortType.MODIFY_TIME, direction = SortDirection.ASCENDING)
        )
        assertEquals(listOf("1", "2", "10"), names(sorted))
    }
}
