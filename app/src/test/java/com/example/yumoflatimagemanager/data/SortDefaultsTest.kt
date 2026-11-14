package com.example.yumoflatimagemanager.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * "进相册看图"的默认排序纯函数：相机 → 拍摄时间，其余 → 修改时间（用户拍板）。
 * 只作 `sortConfigs[id] ?: ...` 的兜底，用户手动设过的不受影响。
 */
class SortDefaultsTest {

    @Test
    fun `相机相册默认按拍摄时间`() {
        assertThat(defaultSortConfigFor("相机").type).isEqualTo(SortType.CAPTURE_TIME)
        assertThat(defaultSortConfigFor("Camera").type).isEqualTo(SortType.CAPTURE_TIME)
        assertThat(defaultSortConfigFor("/storage/emulated/0/DCIM/Camera").type)
            .isEqualTo(SortType.CAPTURE_TIME)
    }

    @Test
    fun `其余相册默认按修改时间`() {
        assertThat(defaultSortConfigFor("旅行").type).isEqualTo(SortType.MODIFY_TIME)
        assertThat(defaultSortConfigFor("cloud_ABC").type).isEqualTo(SortType.MODIFY_TIME)
        assertThat(defaultSortConfigFor("tag_1").type).isEqualTo(SortType.MODIFY_TIME)
        assertThat(defaultSortConfigFor("所有").type).isEqualTo(SortType.MODIFY_TIME)
    }

    @Test
    fun `方向都是倒序`() {
        assertThat(defaultSortConfigFor("旅行").direction).isEqualTo(SortDirection.DESCENDING)
        assertThat(defaultSortConfigFor("相机").direction).isEqualTo(SortDirection.DESCENDING)
    }
}
