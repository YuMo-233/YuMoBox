package com.example.yumoflatimagemanager.feature.tag.manager

import com.example.yumoflatimagemanager.data.model.TagData
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 分级回写（哈希 > 大小 > 地址）的纯函数用例。
 *
 * 锁死的关键不变量：
 * - 幂等：数据完整时返回 false（→ 过滤热路径不写盘）；
 * - size 覆盖语义：观测到真值即覆盖坏值（不是只补空缺）；
 * - 红线：绝不新增 `images` 的 key（地址/大小都不许造身份卡）；
 * - 地址入槽按形态分发，且已相同则不写。
 */
class TagIdentityBackfillTest {

    private val h = "a".repeat(64)

    private fun tag(vararg identities: Pair<String, TagData.ImageIdentity>) =
        TagData(id = 1, name = "t").apply {
            images = identities.toMap().toMutableMap()
        }

    // ==================== 幂等 ====================

    @Test
    fun `数据已完整时不写返回false`() {
        val t = tag(h to TagData.ImageIdentity(uri = "content://m/1", size = 100L))
        val changed = TagIdentityBackfill.backfillConfirmed(t, h, 100L, "content://m/1")
        assertThat(changed).isFalse()
        assertThat(t.images[h]!!.size).isEqualTo(100L)
    }

    // ==================== size 覆盖语义 ====================

    @Test
    fun `补齐缺失的大小`() {
        val t = tag(h to TagData.ImageIdentity(uri = "content://m/1", size = null))
        assertThat(TagIdentityBackfill.backfillConfirmed(t, h, 100L, "content://m/1")).isTrue()
        assertThat(t.images[h]!!.size).isEqualTo(100L)
    }

    @Test
    fun `大小坏掉时用观测值覆盖`() {
        // 用户拍板：走到哈希这一步，覆盖大小更准确（视频被改写导致档案大小失真）
        val t = tag(h to TagData.ImageIdentity(path = "/a.jpg", size = 999L))
        assertThat(TagIdentityBackfill.backfillConfirmed(t, h, 100L, "/a.jpg")).isTrue()
        assertThat(t.images[h]!!.size).isEqualTo(100L)
    }

    @Test
    fun `大小为零视为未知_观测真值覆盖`() {
        val t = tag(h to TagData.ImageIdentity(path = "/a.jpg", size = 0L))
        assertThat(TagIdentityBackfill.backfillConfirmed(t, h, 100L, "/a.jpg")).isTrue()
        assertThat(t.images[h]!!.size).isEqualTo(100L)
    }

    @Test
    fun `观测大小无效时不写大小`() {
        val t = tag(h to TagData.ImageIdentity(path = "/a.jpg", size = null))
        val changed = TagIdentityBackfill.backfillConfirmed(t, h, -1L, null)
        assertThat(changed).isFalse()
        assertThat(t.images[h]!!.size).isNull()
    }

    // ==================== 地址入槽 ====================

    @Test
    fun `content地址入uri槽`() {
        val t = tag(h to TagData.ImageIdentity(size = 100L))
        assertThat(TagIdentityBackfill.backfillConfirmed(t, h, 100L, "content://media/1")).isTrue()
        assertThat(t.images[h]!!.uri).isEqualTo("content://media/1")
    }

    @Test
    fun `文件路径入path槽`() {
        val t = tag(h to TagData.ImageIdentity(size = 100L))
        assertThat(TagIdentityBackfill.backfillConfirmed(t, h, 100L, "/storage/a.jpg")).isTrue()
        assertThat(t.images[h]!!.path).isEqualTo("/storage/a.jpg")
    }

    @Test
    fun `云图地址入cloudId槽`() {
        val t = tag(h to TagData.ImageIdentity(size = 100L))
        assertThat(TagIdentityBackfill.backfillConfirmed(t, h, 100L, "yumocloud://abc")).isTrue()
        assertThat(t.images[h]!!.cloudId).isEqualTo("yumocloud://abc")
    }

    @Test
    fun `地址槽已相同则不写`() {
        val t = tag(h to TagData.ImageIdentity(uri = "content://media/1", size = 100L))
        assertThat(TagIdentityBackfill.backfillConfirmed(t, h, 100L, "content://media/1")).isFalse()
    }

    // ==================== 红线：绝不造新身份卡 ====================

    @Test
    fun `哈希不在档案时不新增身份卡`() {
        val t = tag() // images 空
        val changed = TagIdentityBackfill.backfillConfirmed(t, h, 100L, "content://media/1")
        assertThat(changed).isFalse()
        assertThat(t.images).isEmpty()
    }

    @Test
    fun `只碰命中哈希_不动其他身份`() {
        val other = "b".repeat(64)
        val t = tag(
            h to TagData.ImageIdentity(path = "/a.jpg", size = null),
            other to TagData.ImageIdentity(path = "/b.jpg", size = 222L)
        )
        TagIdentityBackfill.backfillConfirmed(t, h, 100L, "/a.jpg")
        assertThat(t.images[h]!!.size).isEqualTo(100L)
        assertThat(t.images[other]!!.size).isEqualTo(222L) // 未被波及
    }

    // ==================== 槽位分发 ====================

    @Test
    fun `槽位按地址形态分发`() {
        assertThat(TagIdentityBackfill.slotFor("yumocloud://x")).isEqualTo(TagIdentityBackfill.Slot.CLOUD)
        assertThat(TagIdentityBackfill.slotFor("content://x")).isEqualTo(TagIdentityBackfill.Slot.URI)
        assertThat(TagIdentityBackfill.slotFor("/storage/x.jpg")).isEqualTo(TagIdentityBackfill.Slot.PATH)
        assertThat(TagIdentityBackfill.slotFor("file:///storage/x.jpg")).isEqualTo(TagIdentityBackfill.Slot.PATH)
    }
}
