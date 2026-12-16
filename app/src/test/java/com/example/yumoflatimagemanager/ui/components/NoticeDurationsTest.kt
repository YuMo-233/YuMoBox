package com.example.yumoflatimagemanager.ui.components

import com.example.yumoflatimagemanager.DebugEnv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 提示条存活时长 = 撤回窗口（单一事实源）。
 *
 * 锁住两件事：
 * 1. 时长必须是"debug 长、release 短"两档——否则 debug 下 4 秒一闪而过没法观察/截图，
 *    或 release 下赖着 30 秒不走。
 * 2. 删除撤回窗口直接读这个常量（DeleteOperations / TagCrudManager），所以它变了撤回也同步变，
 *    不会出现"提示条 4 秒没、撤回 5 秒有效"的错位。
 */
@RunWith(RobolectricTestRunner::class)
class NoticeDurationsTest {

    @Test
    fun `时长按构建类型分两档`() {
        val expected = if (DebugEnv.isDebug) 30_000L else 4_000L
        assertEquals(expected, NoticeDurations.countdownMillis)
    }

    @Test
    fun `时长恒为正数`() {
        assertTrue(NoticeDurations.countdownMillis > 0L)
    }
}
