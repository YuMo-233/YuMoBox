package com.example.yumoflatimagemanager.media

import android.net.Uri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 「所有」聚合相册拼图封面的取图规则（真机缺陷回归）。
 *
 * 为什么值得测：封面顺序错是**静默错误**——不崩、不报日志，只有人眼能看出"封面和有相册里
 * 第一屏对不上"。真机反馈的正是这个：用户改了「所有」的排序，网格变了、封面没变。
 *
 * 走 Robolectric 只为让 `Log.d`（验收锚点）有实现，逻辑本身是纯函数。
 */
@RunWith(RobolectricTestRunner::class)
class AllAlbumCoverTest {

    private fun item(
        name: String,
        modify: Long = 0L,
        capture: Long = 0L,
        isVideo: Boolean = false,
    ) = ImageItem(
        id = name,
        uri = Uri.parse("content://x/$name"),
        isVideo = isVideo,
        albumId = "a",
        name = name,
        captureTime = capture,
        modifyTime = modify,
    )

    @Test
    fun `未设排序时按修改时间倒序取前4`() {
        // 输入故意给"添加时间"式的乱序，且影片/私密混入，验证成图按修改时间倒序
        val images = listOf(item("a", modify = 100), item("b", modify = 500))
        val videos = listOf(item("v", modify = 300, isVideo = true))
        val privates = listOf(item("p", modify = 900))

        val tiles = AllAlbumCover.tiles(images, videos, privates, savedSortConfig = null)

        // 修改时间倒序：p(900) > b(500) > v(300) > a(100)
        assertThat(tiles.map { it.name }).containsExactly("p", "b", "v", "a").inOrder()
    }

    @Test
    fun `最多取4张 不满4张时全部返回`() {
        val six = (1..6).map { item("i$it", modify = it.toLong() * 100) }
        assertThat(AllAlbumCover.tiles(six, emptyList(), emptyList(), null)).hasSize(4)

        val two = listOf(item("x", modify = 2), item("y", modify = 1))
        val tiles = AllAlbumCover.tiles(two, emptyList(), emptyList(), null)
        assertThat(tiles.map { it.name }).containsExactly("x", "y").inOrder()
    }

    @Test
    fun `用户设过的排序优先于默认`() {
        // 用户把「所有」设成"名称升序"：封面必须跟着走名称序，而不是默认的修改时间序
        val images = listOf(
            item("c", modify = 300),
            item("a", modify = 100),
            item("b", modify = 200),
        )
        val byName = SortConfig(SortType.NAME, SortDirection.ASCENDING)

        val tiles = AllAlbumCover.tiles(images, emptyList(), emptyList(), savedSortConfig = byName)

        assertThat(tiles.map { it.name }).containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun `缺省排序配置走所有相册默认`() {
        // "所有" 不在相机白名单 → defaultSortConfigFor 给"修改时间倒序"
        val images = listOf(item("old", modify = 10), item("new", modify = 20))
        val tiles = AllAlbumCover.tiles(images, emptyList(), emptyList(), savedSortConfig = null)
        assertThat(tiles.map { it.name }).containsExactly("new", "old").inOrder()
    }

    @Test
    fun `本地图整体排在时间更晚的私密图之后仍按时间取`() {
        // 反例保护：若实现退回"裸拼接 take(4)"，本地图段会整段排前，私密图永远进不了封面
        val images = listOf(item("l1", modify = 1), item("l2", modify = 2), item("l3", modify = 3))
        val privates = listOf(item("p_latest", modify = 99))

        val tiles = AllAlbumCover.tiles(images, emptyList(), privates, savedSortConfig = null)

        assertThat(tiles.first().name).isEqualTo("p_latest")
    }
}
