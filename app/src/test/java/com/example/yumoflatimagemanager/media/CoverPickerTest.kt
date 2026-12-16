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
 * 单图封面选取规则（相册卡 / 标签卡共用）。
 *
 * 为什么值得测：这是"排除平凡代码"的典型——排序后优先非视频、全视频退首张。写错不会崩，
 * 只会让封面变成一块视频占位或空，人眼才看得出。两处（相册 / 标签）共用，错一处等于两处错。
 */
@RunWith(RobolectricTestRunner::class)
class CoverPickerTest {

    private fun item(name: String, isVideo: Boolean = false) = ImageItem(
        id = name,
        uri = Uri.parse("content://x/$name"),
        isVideo = isVideo,
        albumId = "a",
        name = name,
    )

    @Test
    fun `优先取第一张非视频`() {
        // 首项是视频，封面应跳过它取后面第一张图片
        val sorted = listOf(item("v1", isVideo = true), item("p1"), item("p2"))
        assertThat(CoverPicker.pickFirstFromSorted(sorted)?.toString()).isEqualTo("content://x/p1")
    }

    @Test
    fun `全是视频时退回第一张`() {
        val sorted = listOf(item("v1", isVideo = true), item("v2", isVideo = true))
        assertThat(CoverPicker.pickFirstFromSorted(sorted)?.toString()).isEqualTo("content://x/v1")
    }

    @Test
    fun `空列表返回 null`() {
        assertThat(CoverPicker.pickFirstFromSorted(emptyList())).isNull()
        assertThat(CoverPicker.pickFirstImage(emptyList())).isNull()
    }

    @Test
    fun `pickFirstImage 返回的是条目本身`() {
        val sorted = listOf(item("v1", isVideo = true), item("p1"))
        assertThat(CoverPicker.pickFirstImage(sorted)?.name).isEqualTo("p1")
    }

    @Test
    fun `sortConfig 为 null 时保持原顺序`() {
        // 原顺序首项即非视频 → 选中它，不做重新排序
        val items = listOf(item("b"), item("a"))
        assertThat(CoverPicker.pickFirstCover(items, null)?.toString()).isEqualTo("content://x/b")
    }

    @Test
    fun `给定排序时先排序再取`() {
        // 名称升序 → a 在前
        val items = listOf(item("c"), item("a"), item("b"))
        val byName = SortConfig(SortType.NAME, SortDirection.ASCENDING)
        assertThat(CoverPicker.pickFirstCover(items, byName)?.toString()).isEqualTo("content://x/a")
    }

    @Test
    fun `pickFirstItem 按排序返回条目本身（视频卡借它抽帧）`() {
        // 视频相册卡封面要给"条目"而非 uri，才能走 MediaThumb 抽帧（真机缺陷：给 uri 抽帧失败黑屏）
        val items = listOf(item("v1", isVideo = true), item("v2", isVideo = true))
        val byNameDesc = SortConfig(SortType.NAME, SortDirection.DESCENDING)
        val picked = CoverPicker.pickFirstItem(items, byNameDesc)
        assertThat(picked?.name).isEqualTo("v2")
        assertThat(picked?.isVideo).isTrue()
    }

    @Test
    fun `pickFirstItem 空列表返回 null`() {
        assertThat(CoverPicker.pickFirstItem(emptyList(), null)).isNull()
    }
}
