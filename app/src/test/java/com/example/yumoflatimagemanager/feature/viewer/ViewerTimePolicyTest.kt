package com.example.yumoflatimagemanager.feature.viewer

import com.example.yumoflatimagemanager.data.SortType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 详情页"时间"行跟随相册排序（真机缺陷回归）。
 *
 * 原实现写死展示拍摄时间，按修改时间排序时"排序与显示不一致"。这里锁定"按排序口径择一"。
 */
class ViewerTimePolicyTest {

    private val capture = 1_000L
    private val modify = 2_000L
    private val create = 3_000L

    @Test
    fun `修改时间排序显示修改时间`() {
        val (v, k) = ViewerTimePolicy.resolve(SortType.MODIFY_TIME, capture, modify, create)
        assertThat(v).isEqualTo(modify)
        assertThat(k).isEqualTo(ViewerTimePolicy.TimeKind.MODIFY)
    }

    @Test
    fun `创建时间排序显示创建时间`() {
        val (v, k) = ViewerTimePolicy.resolve(SortType.CREATE_TIME, capture, modify, create)
        assertThat(v).isEqualTo(create)
        assertThat(k).isEqualTo(ViewerTimePolicy.TimeKind.CREATE)
    }

    @Test
    fun `拍摄时间排序显示拍摄时间`() {
        val (v, k) = ViewerTimePolicy.resolve(SortType.CAPTURE_TIME, capture, modify, create)
        assertThat(v).isEqualTo(capture)
        assertThat(k).isEqualTo(ViewerTimePolicy.TimeKind.CAPTURE)
    }

    @Test
    fun `名称大小随机等非时间排序仍显示拍摄时间`() {
        listOf(SortType.NAME, SortType.SIZE, SortType.RANDOM, null).forEach { t ->
            val (v, k) = ViewerTimePolicy.resolve(t, capture, modify, create)
            assertThat(v).isEqualTo(capture)
            assertThat(k).isEqualTo(ViewerTimePolicy.TimeKind.CAPTURE)
        }
    }

    @Test
    fun `目标时间缺失时回退可用值`() {
        // 按修改排序但无修改时间 → 退拍摄
        val (v, _) = ViewerTimePolicy.resolve(SortType.MODIFY_TIME, capture, null, create)
        assertThat(v).isEqualTo(capture)
        // 全缺 → null
        val (n, _) = ViewerTimePolicy.resolve(SortType.MODIFY_TIME, null, null, null)
        assertThat(n).isNull()
    }
}
