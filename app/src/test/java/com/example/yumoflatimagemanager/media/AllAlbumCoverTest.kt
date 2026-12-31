package com.example.yumoflatimagemanager.media

import android.net.Uri
import com.example.yumoflatimagemanager.data.CloudState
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
 * 另一条真机反馈：云端图片"跳过"——拼图取图不含云图，纯云/云图多的用户封面永远出不来云照片。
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

    /** 构造一张纯云端图（isCloudOnly = true，uri 为 yumocloud:// 合成协议）。 */
    private fun cloud(
        name: String,
        modify: Long = 0L,
        isVideo: Boolean = false,
    ) = ImageItem(
        id = "cloud_$name",
        uri = Uri.parse("yumocloud://$name"),
        isVideo = isVideo,
        albumId = "cloudAlbum",
        name = name,
        modifyTime = modify,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = name,
    )

    @Test
    fun `未设排序时按修改时间倒序取前4`() {
        // 输入故意给"添加时间"式的乱序，且影片/私密混入，验证成图按修改时间倒序
        val images = listOf(item("a", modify = 100), item("b", modify = 500))
        val videos = listOf(item("v", modify = 300, isVideo = true))
        val privates = listOf(item("p", modify = 900))

        val tiles = AllAlbumCover.tiles(images, videos, privates, emptyList(), savedSortConfig = null)

        // 修改时间倒序：p(900) > b(500) > v(300) > a(100)
        assertThat(tiles.map { it.name }).containsExactly("p", "b", "v", "a").inOrder()
    }

    @Test
    fun `最多取4张 不满4张时全部返回`() {
        val six = (1..6).map { item("i$it", modify = it.toLong() * 100) }
        assertThat(AllAlbumCover.tiles(six, emptyList(), emptyList(), emptyList(), null)).hasSize(4)

        val two = listOf(item("x", modify = 2), item("y", modify = 1))
        val tiles = AllAlbumCover.tiles(two, emptyList(), emptyList(), emptyList(), null)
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

        val tiles = AllAlbumCover.tiles(images, emptyList(), emptyList(), emptyList(), savedSortConfig = byName)

        assertThat(tiles.map { it.name }).containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun `缺省排序配置走所有相册默认`() {
        // "所有" 不在相机白名单 → defaultSortConfigFor 给"修改时间倒序"
        val images = listOf(item("old", modify = 10), item("new", modify = 20))
        val tiles = AllAlbumCover.tiles(images, emptyList(), emptyList(), emptyList(), savedSortConfig = null)
        assertThat(tiles.map { it.name }).containsExactly("new", "old").inOrder()
    }

    @Test
    fun `本地图整体排在时间更晚的私密图之后仍按时间取`() {
        // 反例保护：若实现退回"裸拼接 take(4)"，本地图段会整段排前，私密图永远进不了封面
        val images = listOf(item("l1", modify = 1), item("l2", modify = 2), item("l3", modify = 3))
        val privates = listOf(item("p_latest", modify = 99))

        val tiles = AllAlbumCover.tiles(images, emptyList(), privates, emptyList(), savedSortConfig = null)

        assertThat(tiles.first().name).isEqualTo("p_latest")
    }

    // ── 云图纳入（真机缺陷：云端图片被"跳过"） ──

    @Test
    fun `云图纳入候选并参与排序`() {
        // 纯云图修改时间最新：若实现不含云图，封面里根本看不到它
        val images = listOf(item("local1", modify = 100), item("local2", modify = 200))
        val cloudImages = listOf(cloud("remote_newest", modify = 999))

        val tiles = AllAlbumCover.tiles(images, emptyList(), emptyList(), cloudImages, savedSortConfig = null)

        assertThat(tiles.first().name).isEqualTo("remote_newest")
        assertThat(tiles.map { it.name }).contains("remote_newest")
    }

    @Test
    fun `纯云无本地时封面全为云图`() {
        val cloudImages = listOf(cloud("c1", modify = 300), cloud("c2", modify = 200), cloud("c3", modify = 100))

        val tiles = AllAlbumCover.tiles(emptyList(), emptyList(), emptyList(), cloudImages, savedSortConfig = null)

        assertThat(tiles.map { it.name }).containsExactly("c1", "c2", "c3").inOrder()
    }

    @Test
    fun `仅同一本册内匹配本机文件的云占位暂时隐藏`() {
        // 网格同规则：本地已有真实文件，云占位不该重复出现在封面候选里
        val images = listOf(item("dup", modify = 500))
        val cloudImages = listOf(
            cloud("dup", modify = 500).copy(albumId = "a"), cloud("only_cloud", modify = 50),
            cloud("dup", modify = 500), cloud("dup", modify = 500).copy(albumId = "a", size = 10L)
        )

        val candidates = AllAlbumCover.mergeCandidates(images, emptyList(), emptyList(), cloudImages)

        assertThat(candidates).containsExactly(images.first(), *cloudImages.drop(1).toTypedArray()).inOrder()
    }

    @Test
    fun `拼接顺序为 图 视频 私密 云`() {
        // RANDOM 排序的洗牌基于拼接顺序；顺序漂移会让既有随机封面结果变化
        val images = listOf(item("img", modify = 1))
        val videos = listOf(item("vid", isVideo = true, modify = 1))
        val privates = listOf(item("priv", modify = 1))
        val cloudImages = listOf(cloud("cloudImg", modify = 1))

        val candidates = AllAlbumCover.mergeCandidates(images, videos, privates, cloudImages)

        assertThat(candidates.map { it.name }).containsExactly("img", "vid", "priv", "cloudImg").inOrder()
    }
}
