package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.feature.tag.TagViewModelNew
import com.example.yumoflatimagemanager.feature.tag.model.TagFlashResult
import com.example.yumoflatimagemanager.feature.tag.state.TagDialogState
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * item343：「确定 / 移除」两条既有路径在「退出即清空」新语义下仍然照旧工作。
 *
 * `TagViewModelNew` 是 mockk 替身，但它读写的选择缓冲接的是**生产 [TagDialogState]**，
 * 因此能同时验证「批量操作照旧执行」与「操作完缓冲确实被清空、不会漏给下一次」。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TagSelectionResetActionsTest {

    private val dispatcher = StandardTestDispatcher()
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val tagVm = mockk<TagViewModelNew>(relaxed = true)
    private val tagRepo = mockk<TagRepository>(relaxed = true)
    private lateinit var mediaContentManager: MediaContentManager

    /** 生产状态类：选择缓冲的唯一事实源。 */
    private val dialogState = TagDialogState()

    private val target = ImageItem(
        id = "a",
        uri = Uri.parse("content://media/external/images/media/1"),
        albumId = "旅行",
        name = "a.jpg"
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mediaContentManager = MediaContentManager(context)
        // mock 的缓冲读写全部落到生产状态类上，测试断言的就是真实状态的最终值。
        every { tagVm.selectedTagIdsForOperation } answers { dialogState.selectedTagIdsForOperation }
        every { tagVm.clearTagSelection() } answers { dialogState.clearTagSelection() }
        every { tagVm.hideTagSelectionDialog() } answers { dialogState.hideTagSelection() }
    }

    @After
    fun tearDown() {
        AppMessageBus.dismiss()
        Dispatchers.resetMain()
    }

    private fun newActions(scope: CoroutineScope, images: List<ImageItem> = listOf(target)): TagActionsImpl =
        TagActionsImpl(
            contextProvider = { context },
            scopeProvider = { scope },
            tagViewModelProvider = { tagVm },
            tagRepoProvider = { tagRepo },
            selectedImagesProvider = { images },
            tagsFlowProvider = { flowOf(emptyList<TagWithChildren>()) },
            mediaContentManagerProvider = { mediaContentManager },
            onApplyTagFlash = { _, _ -> null },
            onApplyTagFlashClear = {},
            onInvalidateFilterCache = {},
            onRemoveTagCover = {},
            onTagGroupSwitch = { _, _ -> },
            onExitMultiSelect = {}
        )

    @Test
    fun `确定 仍然批量加标签并清空缓冲`() = runTest(dispatcher) {
        coEvery { tagVm.addTagsToSelectedImagesBatch(any(), any()) } returns
            TagFlashResult(setOf("uri-a"), emptySet(), 0, listOf("风景"))

        dialogState.showTagSelection()
        dialogState.toggleTagSelectionForOperation(1L)
        dialogState.toggleTagSelectionForOperation(2L)
        assertEquals(setOf(1L, 2L), dialogState.selectedTagIdsForOperation)

        val actions = newActions(this)
        actions.addSelectedTagsToImages()
        runCurrent()

        coVerify {
            tagVm.addTagsToSelectedImagesBatch(
                match { it.toSet() == setOf(1L, 2L) },
                listOf(target)
            )
        }
        assertEquals("确定成功后缓冲必须清空", emptySet<Long>(), dialogState.selectedTagIdsForOperation)
        assertFalse(dialogState.showTagSelectionDialog)
    }

    @Test
    fun `移除 仍然逐个移除并清空缓冲`() = runTest(dispatcher) {
        dialogState.showTagSelection()
        dialogState.toggleTagSelectionForOperation(3L)

        val actions = newActions(this)
        actions.removeSelectedTagsFromImages()
        runCurrent()

        verify(exactly = 1) { tagVm.removeTagFromSelectedImages(listOf(target), 3L) }
        assertEquals("移除成功后缓冲必须清空", emptySet<Long>(), dialogState.selectedTagIdsForOperation)
        assertFalse(dialogState.showTagSelectionDialog)
    }

    @Test
    fun `无选中图片时早退不动当前选择 但下一次打开必为干净起点`() = runTest(dispatcher) {
        dialogState.showTagSelection()
        dialogState.toggleTagSelectionForOperation(7L)

        // 没有选中图片 → 早退，弹窗仍开着，页面上的勾选不能被抹掉。
        val actions = newActions(this, images = emptyList())
        actions.addSelectedTagsToImages()
        runCurrent()

        assertEquals(setOf(7L), dialogState.selectedTagIdsForOperation)
        coVerify(exactly = 0) { tagVm.addTagsToSelectedImagesBatch(any(), any()) }

        // 下一次打开必须复位 —— 脏缓冲不得漏给下一次会话。
        dialogState.showTagSelection()
        assertEquals(emptySet<Long>(), dialogState.selectedTagIdsForOperation)
    }

    @Test
    fun `成功后 clear 再 hide 的双重清空幂等`() {
        dialogState.showTagSelection()
        dialogState.toggleTagSelectionForOperation(1L)

        // 与生产成功路径一致：先 clearTagSelection()，再 hideTagSelectionDialog()。
        tagVm.clearTagSelection()
        tagVm.hideTagSelectionDialog()

        assertEquals(emptySet<Long>(), dialogState.selectedTagIdsForOperation)
        assertFalse(dialogState.showTagSelectionDialog)

        // 再 hide 一次也不允许炸出非空值。
        tagVm.hideTagSelectionDialog()
        assertEquals(emptySet<Long>(), dialogState.selectedTagIdsForOperation)
    }
}