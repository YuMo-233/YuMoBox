package com.example.yumoflatimagemanager.sync.media

import android.net.Uri
import com.example.yumoflatimagemanager.data.ImageItem
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 媒体删除墓碑（真机缺陷"删了又回来"的根治手段）纯逻辑。
 */
@RunWith(RobolectricTestRunner::class)
class MediaDeletionTombTest {

    private fun img(album: String, name: String?) = ImageItem(
        id = name ?: "x", uri = Uri.parse("content://x/$name"),
        albumId = album, name = name
    )

    @Test
    fun `key 由相册名与文件名拼成`() {
        assertThat(MediaDeletionTomb.keyOf("旅行", "a.jpg")).isEqualTo("旅行/a.jpg")
    }

    @Test
    fun `文件名为空不可作墓碑`() {
        assertThat(MediaDeletionTomb.keyOf("旅行", null)).isNull()
        assertThat(MediaDeletionTomb.keyOf("旅行", "")).isNull()
        assertThat(MediaDeletionTomb.keyOf(img("旅行", null))).isNull()
    }

    @Test
    fun `extended 写入删除时刻并保留旧墓碑`() {
        val existing = mapOf("旧/x.jpg" to 100L)
        val out = MediaDeletionTomb.extended(existing, listOf(img("旅行", "a.jpg")), now = 999L)
        assertThat(out).containsEntry("旅行/a.jpg", 999L)
        assertThat(out).containsEntry("旧/x.jpg", 100L)
    }

    @Test
    fun `pruned 清掉过期墓碑`() {
        val now = 100_000_000L
        val m = mapOf(
            "old" to now - MediaDeletionTomb.DEFAULT_TTL_MS - 1, // 过期
            "fresh" to now - 1_000L // 未过期
        )
        val out = MediaDeletionTomb.pruned(m, now)
        assertThat(out).doesNotContainKey("old")
        assertThat(out).containsKey("fresh")
    }

    @Test
    fun `isTombstoned 命中已删图`() {
        val m = mapOf("旅行/a.jpg" to 1L)
        assertThat(MediaDeletionTomb.isTombstoned(m, img("旅行", "a.jpg"))).isTrue()
        assertThat(MediaDeletionTomb.isTombstoned(m, img("旅行", "b.jpg"))).isFalse()
        assertThat(MediaDeletionTomb.isTombstoned(m, "旅行", "a.jpg")).isTrue()
    }

    @Test
    fun `keysForAlbum 只取该册的文件名`() {
        val m = mapOf("旅行/a.jpg" to 1L, "旅行/b.jpg" to 1L, "工作/c.jpg" to 1L)
        assertThat(MediaDeletionTomb.keysForAlbum(m, "旅行"))
            .containsExactly("a.jpg", "b.jpg")
    }
}
