package com.example.yumoflatimagemanager.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 相册封面生效排序（真机缺陷回归）。
 *
 * 为什么值得测：虚拟相册（视频/截图/录屏/云/标签）封面原先写死 `SortConfig()` 或另一套默认，
 * 与网格取数口径不一致 → 用户改排序后"封面不是第一张"。这里锁定"封面与网格同一个生效配置"。
 */
class EffectiveSortConfigTest {

    private val modify = SortConfig(SortType.MODIFY_TIME, SortDirection.DESCENDING)

    @Test
    fun `用户设过则用保存值`() {
        val saved = mapOf("video" to SortConfig(SortType.NAME, SortDirection.ASCENDING))
        assertEquals(
            SortConfig(SortType.NAME, SortDirection.ASCENDING),
            effectiveSortConfigFor(saved, "video")
        )
    }

    @Test
    fun `未设过则按默认非相机为修改时间`() {
        assertEquals(modify, effectiveSortConfigFor(emptyMap(), "video"))
        assertEquals(modify, effectiveSortConfigFor(emptyMap(), "screenshots"))
        assertEquals(modify, effectiveSortConfigFor(emptyMap(), "cloud_abc"))
    }

    @Test
    fun `相机相册默认仍按拍摄时间`() {
        assertEquals(
            SortConfig(SortType.CAPTURE_TIME, SortDirection.DESCENDING),
            effectiveSortConfigFor(emptyMap(), "相机")
        )
    }

    @Test
    fun `保存值与默认并存时各取各的`() {
        val saved = mapOf("tag_5" to SortConfig(SortType.CAPTURE_TIME, SortDirection.ASCENDING))
        assertEquals(
            SortConfig(SortType.CAPTURE_TIME, SortDirection.ASCENDING),
            effectiveSortConfigFor(saved, "tag_5")
        )
        assertEquals(modify, effectiveSortConfigFor(saved, "tag_6"))
    }
}
