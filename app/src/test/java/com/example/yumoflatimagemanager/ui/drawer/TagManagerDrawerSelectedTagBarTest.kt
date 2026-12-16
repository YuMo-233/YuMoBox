package com.example.yumoflatimagemanager.ui.drawer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.ui.drawer.components.LocalVirtualAlbumTagFilterScope
import com.example.yumoflatimagemanager.ui.drawer.components.VirtualAlbumTagFilterScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 标签抽屉顶部「已选标签条」（Item 344）。
 *
 * 覆盖两处数据源：
 * - 主页：读全局 activeTagFilterIds / excludedTagIds，点击走 toggleTagFilter / toggleTagExclusion；
 * - 标签虚拟相册页：读写 CompositionLocal 里的临时作用域，点击走 scope 回调、且不动全局集合。
 *
 * 断言写死 chip 数、点击后的集合内容与走的是哪条回调，不放宽阈值。
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class TagManagerDrawerSelectedTagBarTest {

    @get:Rule
    val singletons = SingletonResetRule()

    @get:Rule
    val storage = TempExternalStorageRule()

    @get:Rule
    val compose = createComposeRule()

    /** 虚拟相册页临时作用域的替身：记录回调、按需改动集合。 */
    private class ScopeState(initialActive: Set<Long>, initialExcluded: Set<Long>) {
        val active = mutableStateOf(initialActive)
        val excluded = mutableStateOf(initialExcluded)
        val toggleActiveCalls = mutableListOf<Long>()
        val toggleExclusionCalls = mutableListOf<Long>()
    }

    private fun newViewModel(): MainViewModel =
        MainViewModel(ApplicationProvider.getApplicationContext(), false)

    private fun showDrawer(viewModel: MainViewModel, scopeState: ScopeState?) {
        compose.setContent {
            val scope = scopeState?.let { state ->
                VirtualAlbumTagFilterScope(
                    activeTagIds = state.active.value,
                    excludedTagIds = state.excluded.value,
                    onToggleActive = { id ->
                        state.toggleActiveCalls.add(id)
                        state.active.value = state.active.value - id
                    },
                    onToggleExclusion = { id ->
                        state.toggleExclusionCalls.add(id)
                        state.excluded.value = state.excluded.value - id
                    },
                    onClearAll = {}
                )
            }
            Box(modifier = Modifier.width(320.dp).fillMaxHeight()) {
                if (scope == null) {
                    drawer(viewModel)
                } else {
                    CompositionLocalProvider(LocalVirtualAlbumTagFilterScope provides scope) {
                        drawer(viewModel)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun drawer(viewModel: MainViewModel) {
        TagManagerDrawer(
            viewModel = viewModel,
            drawerController = DrawerController(),
            isOpen = true,
            onClose = {},
            showScrim = false
        )
    }

    @Test
    fun `有已选时条出现且 chip 数与已选数一致`() {
        val vm = newViewModel()
        vm.toggleTagFilter(1L)
        vm.toggleTagFilter(2L)
        vm.toggleTagFilter(3L)

        showDrawer(vm, null)

        compose.onNodeWithTag("selected_tag_bar").assertIsDisplayed()
        compose.onAllNodesWithContentDescription("取消选中").assertCountEquals(3)
        compose.onAllNodesWithContentDescription("取消排除").assertCountEquals(0)
        compose.onNodeWithTag("selected_tag_chip_1").assertIsDisplayed()
        compose.onNodeWithTag("selected_tag_chip_2").assertIsDisplayed()
        compose.onNodeWithTag("selected_tag_chip_3").assertIsDisplayed()
    }

    @Test
    fun `零个已选时整条不显示`() {
        val vm = newViewModel()

        showDrawer(vm, null)

        compose.onNodeWithTag("selected_tag_bar").assertDoesNotExist()
        compose.onAllNodesWithContentDescription("取消选中").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("取消排除").assertCountEquals(0)
    }

    @Test
    fun `主页点激活 chip 从全局集合移除`() {
        val vm = newViewModel()
        vm.toggleTagFilter(1L)
        vm.toggleTagFilter(2L)

        showDrawer(vm, null)
        compose.onNodeWithTag("selected_tag_chip_1").performClick()
        compose.waitForIdle()

        assertEquals(setOf(2L), vm.tagViewModel.activeTagFilterIds)
        assertTrue(vm.tagViewModel.excludedTagIds.isEmpty())
        compose.onNodeWithTag("selected_tag_chip_1").assertDoesNotExist()
        compose.onAllNodesWithContentDescription("取消选中").assertCountEquals(1)
    }

    @Test
    fun `虚拟相册页点激活 chip 走临时作用域且不动全局集合`() {
        val vm = newViewModel()
        val state = ScopeState(initialActive = setOf(1L, 2L), initialExcluded = emptySet())

        showDrawer(vm, state)
        compose.onNodeWithTag("selected_tag_chip_1").performClick()
        compose.waitForIdle()

        assertEquals(listOf(1L), state.toggleActiveCalls)
        assertEquals(setOf(2L), state.active.value)
        assertTrue(vm.tagViewModel.activeTagFilterIds.isEmpty())
        assertTrue(vm.tagViewModel.excludedTagIds.isEmpty())
        compose.onNodeWithTag("selected_tag_chip_1").assertDoesNotExist()
    }

    @Test
    fun `排除项以区分样式出现且点击从全局集合移除`() {
        val vm = newViewModel()
        vm.toggleTagFilter(1L)
        vm.toggleTagExclusion(2L)

        showDrawer(vm, null)

        // 同一 id 只按排除样式出现一次：激活 chip 标签不存在，排除 chip 标签存在
        compose.onNodeWithTag("selected_tag_chip_excluded_2").assertIsDisplayed()
        compose.onNodeWithTag("selected_tag_chip_2").assertDoesNotExist()
        compose.onAllNodesWithContentDescription("取消排除").assertCountEquals(1)
        compose.onNodeWithTag("selected_tag_chip_1").assertIsDisplayed()

        compose.onNodeWithTag("selected_tag_chip_excluded_2").performClick()
        compose.waitForIdle()

        assertFalse(2L in vm.tagViewModel.excludedTagIds)
        assertEquals(setOf(1L), vm.tagViewModel.activeTagFilterIds)
        compose.onNodeWithTag("selected_tag_chip_excluded_2").assertDoesNotExist()
        compose.onAllNodesWithContentDescription("取消排除").assertCountEquals(0)
    }

    @Test
    fun `虚拟相册页点排除 chip 走临时作用域且不动全局集合`() {
        val vm = newViewModel()
        val state = ScopeState(initialActive = setOf(1L), initialExcluded = setOf(2L))

        showDrawer(vm, state)
        compose.onNodeWithTag("selected_tag_chip_excluded_2").performClick()
        compose.waitForIdle()

        assertEquals(listOf(2L), state.toggleExclusionCalls)
        assertTrue(state.excluded.value.isEmpty())
        assertEquals(setOf(1L), state.active.value)
        assertTrue(vm.tagViewModel.activeTagFilterIds.isEmpty())
        assertTrue(vm.tagViewModel.excludedTagIds.isEmpty())
    }
}
