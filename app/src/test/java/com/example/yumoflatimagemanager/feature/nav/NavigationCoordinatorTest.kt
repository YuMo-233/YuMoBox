package com.example.yumoflatimagemanager.feature.nav

import com.example.yumoflatimagemanager.ui.BackAction
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 返回键编排：优先级计算在纯函数 [com.example.yumoflatimagemanager.ui.resolveBackAction]，
 * 本类只验证「resolve → 分派」的接线：ViewModel 侧动作被正确触发，UI 侧动作不误触发。
 */
class NavigationCoordinatorTest {

    /** 记录哪些宿主方法被调用（顺序也记录，便于断言先刷新再返回）。 */
    private class FakeHost(
        var selectionMode: Boolean = false,
        var dialogVisible: Boolean = false,
        var inAlbumDetail: Boolean = false,
    ) : NavigationCoordinator.NavigationHost {
        val calls = mutableListOf<String>()
        override fun isSelectionMode() = selectionMode
        override fun clearSelectionAndExitSelectionMode() { calls.add("exitSelection") }
        override fun isCreateAlbumDialogVisible() = dialogVisible
        override fun hideCreateAlbumDialog() { calls.add("hideDialog") }
        override fun isInAlbumDetail() = inAlbumDetail
        override fun refreshSelectionMode() { calls.add("refreshSelection") }
        override fun screenBack() { calls.add("screenBack") }
    }

    private fun state(
        virtual: Boolean = false,
        subTag: Boolean = false,
        tagManager: Boolean = false,
        atRoot: Boolean = true,
    ) = NavigationCoordinator.BackLayerState(virtual, subTag, tagManager, atRoot)

    @Test
    fun `选择态时退出选择 且不做屏幕返回`() {
        val host = FakeHost(selectionMode = true, inAlbumDetail = true)
        val action = NavigationCoordinator(host).handleBackPress(state(atRoot = false))
        assertEquals(BackAction.EXIT_SELECTION, action)
        assertEquals(listOf("exitSelection"), host.calls)
    }

    @Test
    fun `创建相册对话框可见时关闭对话框`() {
        val host = FakeHost(dialogVisible = true, selectionMode = true)
        val action = NavigationCoordinator(host).handleBackPress(state(atRoot = false))
        assertEquals(BackAction.CLOSE_CREATE_ALBUM_DIALOG, action)
        assertEquals(listOf("hideDialog"), host.calls)
    }

    @Test
    fun `相册详情屏幕返回时先刷新选择再返回`() {
        val host = FakeHost(inAlbumDetail = true)
        val action = NavigationCoordinator(host).handleBackPress(state(atRoot = false))
        assertEquals(BackAction.SCREEN_BACK, action)
        assertEquals(listOf("refreshSelection", "screenBack"), host.calls)
    }

    @Test
    fun `非相册详情屏幕返回不刷新选择`() {
        val host = FakeHost(inAlbumDetail = false)
        val action = NavigationCoordinator(host).handleBackPress(state(atRoot = false))
        assertEquals(BackAction.SCREEN_BACK, action)
        assertEquals(listOf("screenBack"), host.calls)
    }

    @Test
    fun `覆盖层动作不在协调器内执行`() {
        val host = FakeHost()
        val action = NavigationCoordinator(host).handleBackPress(state(virtual = true, atRoot = false))
        assertEquals(BackAction.CLOSE_VIRTUAL_ALBUM, action)
        assertEquals(emptyList<String>(), host.calls)
    }

    @Test
    fun `根屏无层返回退后台 且不触发任何宿主动作`() {
        val host = FakeHost()
        val action = NavigationCoordinator(host).handleBackPress(state(atRoot = true))
        assertEquals(BackAction.EXIT_TO_BACKGROUND, action)
        assertEquals(emptyList<String>(), host.calls)
    }
}
