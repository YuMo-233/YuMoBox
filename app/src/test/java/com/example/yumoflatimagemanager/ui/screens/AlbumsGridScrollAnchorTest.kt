package com.example.yumoflatimagemanager.ui.screens

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 「扁平 item 索引 ↔ 相册 id」换算的两条路径：
 *  - **命中**：保存时记了相册 id，恢复时按 id 在当前列表重算出正确的扁平下标——
 *    这是列数漂移（竖屏3列/横屏5列，同一裸下标指向不同相册）的修复核心。
 *  - **未命中回退**：id 为空或该相册已不在列表（被删/被过滤）时，回退到旧的下标方案，
 *    保证不会因为改了锚点而让恢复整体失效。
 */
class AlbumsGridScrollAnchorTest {

    // 布局：[0]=主要相册标题, [1..3]=main a/b/c, [4]=我的相册标题, [5..6]=custom x/y
    private val main = listOf("all", "video", "camera")     // size 3
    private val custom = listOf("x", "y")                    // size 2

    @Test
    fun `albumIdAt - 各位置映射正确、标题项返回 null`() {
        assertThat(AlbumsGridScrollAnchor.albumIdAt(0, main, custom)).isNull() // 主要相册标题
        assertThat(AlbumsGridScrollAnchor.albumIdAt(1, main, custom)).isEqualTo("all")
        assertThat(AlbumsGridScrollAnchor.albumIdAt(3, main, custom)).isEqualTo("camera")
        assertThat(AlbumsGridScrollAnchor.albumIdAt(4, main, custom)).isNull() // 我的相册标题
        assertThat(AlbumsGridScrollAnchor.albumIdAt(5, main, custom)).isEqualTo("x")
        assertThat(AlbumsGridScrollAnchor.albumIdAt(6, main, custom)).isEqualTo("y")
        assertThat(AlbumsGridScrollAnchor.albumIdAt(7, main, custom)).isNull() // 末尾新建卡/越界
        assertThat(AlbumsGridScrollAnchor.albumIdAt(-1, main, custom)).isNull()
    }

    @Test
    fun `indexOfAlbum - main 与 custom 段各自命中`() {
        assertThat(AlbumsGridScrollAnchor.indexOfAlbum("all", main, custom)).isEqualTo(1)
        assertThat(AlbumsGridScrollAnchor.indexOfAlbum("camera", main, custom)).isEqualTo(3)
        assertThat(AlbumsGridScrollAnchor.indexOfAlbum("x", main, custom)).isEqualTo(5)
        assertThat(AlbumsGridScrollAnchor.indexOfAlbum("y", main, custom)).isEqualTo(6)
    }

    @Test
    fun `indexOfAlbum - 相册被删则未命中返回 null（交回退到下标）`() {
        assertThat(AlbumsGridScrollAnchor.indexOfAlbum("deleted", main, custom)).isNull()
    }

    @Test
    fun `albumIdAt 与 indexOfAlbum 互为逆运算`() {
        // 除标题项外，任何相册位置 id→index→id 应闭环。
        for (idx in listOf(1, 2, 3, 5, 6)) {
            val id = AlbumsGridScrollAnchor.albumIdAt(idx, main, custom)!!
            assertThat(AlbumsGridScrollAnchor.indexOfAlbum(id, main, custom)).isEqualTo(idx)
        }
    }

    /**
     * 列数漂移的直观证伪：保存位「main 第 2 个相册 camera，原下标 3」。
     * 假想一份**在它前面插入了一个新相册**的新列表——裸下标 3 会指到别的相册，
     * 而按 id 求得的索引会跟着 camera 一起后移。
     */
    @Test
    fun `按 id 恢复 - 列表前插入相册后仍锁定同一张卡（裸下标已漂移）`() {
        val savedIndex = 3 // 旧列表里的 camera
        val savedId = AlbumsGridScrollAnchor.albumIdAt(savedIndex, main, custom)
        assertThat(savedId).isEqualTo("camera")

        val newMain = listOf("all", "new", "video", "camera") // 前面插了 "new"
        val newIdx = AlbumsGridScrollAnchor.indexOfAlbum(savedId!!, newMain, custom)!!
        assertThat(newIdx).isEqualTo(4) // camera 后移到 4
        assertThat(AlbumsGridScrollAnchor.albumIdAt(savedIndex, newMain, custom)).isEqualTo("video") // 裸下标 3 已漂到 video
    }
}
