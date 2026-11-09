package com.example.yumoflatimagemanager.utils

import com.example.yumoflatimagemanager.DebugEnv
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 同步根目录隔离的核心保证（纯逻辑）。
 *
 * 验收第 1 条"Debug 读写仅在 YuMoBox_Debug、正式版保持 YuMoBox"就压在这里：
 * 只要 release 恒为 "YuMoBox"，正式版行为零变化；debug 恒为 "YuMoBox_Debug"，两版隔离。
 */
class SyncRootTest {

    @Test
    fun `正式版根名固定为 YuMoBox`() {
        assertThat(SyncRoot.RELEASE_ROOT).isEqualTo("YuMoBox")
    }

    @Test
    fun `Debug 版根名固定为 YuMoBox_Debug`() {
        assertThat(SyncRoot.DEBUG_ROOT).isEqualTo("YuMoBox_Debug")
    }

    @Test
    fun `两个根名不相同 保证隔离`() {
        assertThat(SyncRoot.DEBUG_ROOT).isNotEqualTo(SyncRoot.RELEASE_ROOT)
    }

    @Test
    fun `ROOT_NAME 与构建类型一致`() {
        val expected = if (DebugEnv.isDebug) SyncRoot.DEBUG_ROOT else SyncRoot.RELEASE_ROOT
        assertThat(SyncRoot.ROOT_NAME).isEqualTo(expected)
    }
}
