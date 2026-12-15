package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.feature.tag.TagViewModelNew
import com.example.yumoflatimagemanager.feature.tag.model.TagFlashBatchState
import com.example.yumoflatimagemanager.feature.tag.model.TagFlashResult
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.utils.TagFlashTiming
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * item334 修复后的辉光批次测试：状态机 + 下发链路一起测。
 *
 * ## 覆盖的两条根因
 * - 根因①「同色不重播」：旧实现用两个 `Set` 存状态，同色重复写入 `equals` 相等 → 无任何通知，
 *   卡片动画不重启。现在改用 [TagFlashBatchState]，每次下发换新批次号，同色也有新号。
 * - 根因②「清理定时器互相踩」：旧实现每批各排一个 `delay(10700); clearTagFlash()`，无参、谁先到
 *   谁清空全局。现在定时器带批次号，`clear(batchId)` 只清自己那批，重叠批次各自播满 10500ms。
 *
 * ## 怎么驱动
 * 全部走 [StandardTestDispatcher] 的虚拟时钟：零真实等待，时间点精确到 0 / 1000 / 10699 / 10700 / 11700 ms。
 * [TagFlashBatchState] 是**生产代码**（不是替身），挂在 TagActionsImpl 的两个回调上，
 * 于是「下发 → 排定时器 → 到期按号清」整条链路都被真实跑到。
 *
 * Robolectric 的原因同 DeleteOperationsCloudUndoTest：被测代码 `withContext(Dispatchers.Main)`，
 * 需要真实 `Context` / `Uri`；主线程已换成与 runTest 同一个 StandardTestDispatcher，一起走虚拟时间。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TagFlashClearGuardTest {

    private val dispatcher = StandardTestDispatcher()
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val tagVm = mockk<TagViewModelNew>(relaxed = true)
    private val tagRepo = mockk<TagRepository>(relaxed = true)
    private lateinit var mediaContentManager: MediaContentManager

    /** 生产状态机：辉光的批次与清理都在这里面。 */
    private val flashState = TagFlashBatchState()

    private val target = ImageItem(
        id = "a",
        uri = Uri.parse("content://media/external/images/media/1"),
        albumId = "旅行",
        name = "a.jpg",
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mediaContentManager = MediaContentManager(context)
        every { tagVm.selectedTagIdsForOperation } returns setOf(1L)
    }

    @After
    fun tearDown() {
        // 收尾排空阶段可能把提示推上全局总线，清一下避免串味（同 DeleteOperationsCloudUndoTest）。
        AppMessageBus.dismiss()
        Dispatchers.resetMain()
    }

    private fun newActions(scope: CoroutineScope): TagActionsImpl = TagActionsImpl(
        contextProvider = { context },
        scopeProvider = { scope },
        tagViewModelProvider = { tagVm },
        tagRepoProvider = { tagRepo },
        selectedImagesProvider = { listOf(target) },
        tagsFlowProvider = { flowOf(emptyList<TagWithChildren>()) },
        mediaContentManagerProvider = { mediaContentManager },
        // 下发返回本批批次号；到期按号清自己那批 —— 与 MainViewModel 的接线方式一致。
        onApplyTagFlash = { green, red -> flashState.apply(green, red) },
        onApplyTagFlashClear = { batchId -> flashState.clear(batchId) },
        onInvalidateFilterCache = {},
        onRemoveTagCover = {},
        onTagGroupSwitch = { _, _ -> },
        onExitMultiSelect = {}
    )

    /** 单批：10700ms 到期才清 —— 守住「清除时机 ≥ 动画总长 10500ms」这条现状。 */
    @Test
    fun `单批闪烁在自己到期后清除`() = runTest(dispatcher) {
        coEvery { tagVm.addTagsToSelectedImagesBatch(any(), any()) } returns
            TagFlashResult(setOf("uri-a"), emptySet(), 0, listOf("风景"))
        val actions = newActions(this)

        actions.addSelectedTagsToImages()
        runCurrent()
        assertNotNull(flashState.markFor("uri-a"))

        // t=10600：动画总长 10500 已过，但还没到清理点
        advanceTimeBy(TagFlashTiming.SWEEP_MILLIS + TagFlashTiming.DISPLAY_MILLIS + 100L)
        runCurrent()
        assertNotNull(flashState.markFor("uri-a"))

        // t=10700：到期
        advanceTimeBy(100L)
        runCurrent()
        assertNull(flashState.markFor("uri-a"))
        assertEquals(0, flashState.batches.size)
    }

    /**
     * 根因②的验收闸（原 @Ignore 那条，修复后转真断言）：
     * 第 2 批 @1000 必须活满自己的 10700ms，不能被第 1 批 @10700 的定时器抹掉；
     * 而第 1 批自己的图在 10700 该清就清 —— 两批各按各的号走。
     */
    @Test
    fun `下一批的闪烁不得被上一批的定时器抹掉`() = runTest(dispatcher) {
        coEvery { tagVm.addTagsToSelectedImagesBatch(any(), any()) } returnsMany listOf(
            TagFlashResult(setOf("uri-a"), emptySet(), 0, listOf("风景")),
            TagFlashResult(setOf("uri-b"), emptySet(), 0, listOf("旅行")),
        )
        val actions = newActions(this)

        actions.addSelectedTagsToImages()          // 第 1 批 @ t=0，自己的清理点 t=10700
        runCurrent()
        advanceTimeBy(1_000L)                      // t=1000
        runCurrent()
        actions.addSelectedTagsToImages()          // 第 2 批 @ t=1000，清理点 t=11700
        runCurrent()

        advanceTimeBy(9_699L)                      // t=10699：第 2 批距自己开始才 9.699s
        runCurrent()
        assertNotNull("第 2 批不得在动画播完前消失", flashState.markFor("uri-b"))

        advanceTimeBy(1L)                          // t=10700：第 1 批到期，不得牵连第 2 批
        runCurrent()
        assertNull("第 1 批该清就清", flashState.markFor("uri-a"))
        assertNotNull("第 2 批必须还在", flashState.markFor("uri-b"))
        assertEquals(2L, flashState.markFor("uri-b")!!.id)

        advanceTimeBy(1_000L)                      // t=11700：第 2 批自己的到期点
        runCurrent()
        assertNull(flashState.markFor("uri-b"))
        assertEquals(0, flashState.batches.size)
    }

    /**
     * 根因①：同一张图、同一颜色连打两次，第二次**必须**拿到新批次号（否则卡片不重播）。
     * 这是旧实现写不出测试的那一条：两个内容相等的 Set 之间没有可观测差异。
     */
    @Test
    fun `同色第二批必然重播`() = runTest(dispatcher) {
        coEvery { tagVm.addTagsToSelectedImagesBatch(any(), any()) } returnsMany listOf(
            TagFlashResult(setOf("uri-a"), emptySet(), 0, listOf("风景")),
            TagFlashResult(setOf("uri-a"), emptySet(), 0, listOf("风景")),  // 同一张图、同一个标签
        )
        val actions = newActions(this)

        actions.addSelectedTagsToImages()          // 第 1 批 @ t=0
        runCurrent()
        val first = flashState.markFor("uri-a")
        assertNotNull(first)
        assertEquals(1L, first!!.id)

        advanceTimeBy(1_000L)                      // t=1000
        runCurrent()
        actions.addSelectedTagsToImages()          // 第 2 批 @ t=1000（绿色集合与上一批完全相同）
        runCurrent()

        val second = flashState.markFor("uri-a")
        assertNotNull(second)
        // 关键：颜色没变、内容相等，但批次号必须是新的 —— 卡片靠它重播动画
        assertEquals("同色第二批必须换号", 2L, second!!.id)
        assertEquals("本批绿色集合与上一批相同", setOf("uri-a"), second.green)
        assertEquals("首批仍在（同色不覆盖、两批并存）", 2, flashState.batches.size)
    }

    /**
     * 不同批次的图互不误闪：
     * 第 2 批下发时，第 1 批的图保持自己的批次号（不被顶成第 2 批），
     * 不在任何批次里的图始终为 null（不闪），两批颜色互不串。
     */
    @Test
    fun `不同批次的图互不误闪`() = runTest(dispatcher) {
        coEvery { tagVm.addTagsToSelectedImagesBatch(any(), any()) } returnsMany listOf(
            TagFlashResult(setOf("uri-a"), emptySet(), 0, listOf("风景")),
            TagFlashResult(emptySet(), setOf("uri-b"), 0, listOf("旅行")),  // 第 2 批是「已存在」-> 红闪
        )
        val actions = newActions(this)

        actions.addSelectedTagsToImages()          // 第 1 批 @ t=0：绿 uri-a
        runCurrent()
        assertEquals(1L, flashState.markFor("uri-a")!!.id)
        assertNull("第 2 批的图此时不该闪", flashState.markFor("uri-b"))
        assertNull("不在任何批次的图永不闪", flashState.markFor("uri-zzz"))

        advanceTimeBy(1_000L)                      // t=1000
        runCurrent()
        actions.addSelectedTagsToImages()          // 第 2 批 @ t=1000：红 uri-b
        runCurrent()

        // 各自认自己那批：a 仍是第 1 批（绿），b 是第 2 批（红），谁也不串色
        val a = flashState.markFor("uri-a")!!
        val b = flashState.markFor("uri-b")!!
        assertEquals(1L, a.id)
        assertEquals(setOf("uri-a"), a.green)
        assertEquals(2L, b.id)
        assertEquals(setOf("uri-b"), b.red)
        assertEquals("a 不该被算进第 2 批", emptySet<String>(), b.green)
        assertNull(flashState.markFor("uri-zzz"))
    }

    /**
     * 重叠批次各自播满：两批起始时间不同、内容互不相交，
     * 两批在各自窗口内都完整可见；先到期的那批只清自己，后一批跑到自己的到期点才消失。
     */
    @Test
    fun `重叠批次各自播满`() = runTest(dispatcher) {
        coEvery { tagVm.addTagsToSelectedImagesBatch(any(), any()) } returnsMany listOf(
            TagFlashResult(setOf("uri-a", "uri-b"), emptySet(), 0, listOf("风景")),
            TagFlashResult(setOf("uri-c"), emptySet(), 0, listOf("旅行")),
        )
        val actions = newActions(this)

        actions.addSelectedTagsToImages()          // 第 1 批 @ t=0：{uri-a, uri-b}
        runCurrent()
        advanceTimeBy(1_000L)                      // t=1000
        runCurrent()
        actions.addSelectedTagsToImages()          // 第 2 批 @ t=1000：{uri-c}
        runCurrent()
        assertEquals("两批同时在世", 2, flashState.batches.size)

        advanceTimeBy(9_699L)                      // t=10699：第 2 批才播了 9.699s，未到自己的清理点
        runCurrent()
        assertNotNull(flashState.markFor("uri-a"))
        assertNotNull(flashState.markFor("uri-b"))
        assertNotNull(flashState.markFor("uri-c"))

        advanceTimeBy(1L)                          // t=10700：第 1 批到期
        runCurrent()
        assertNull("第 1 批的 uri-a 清掉", flashState.markFor("uri-a"))
        assertNull("第 1 批的 uri-b 清掉", flashState.markFor("uri-b"))
        assertEquals("第 2 批还在，且仍是自己的号", 2L, flashState.markFor("uri-c")!!.id)
        assertEquals("只剩第 2 批", 1, flashState.batches.size)

        advanceTimeBy(1_000L)                      // t=11700：第 2 批自己的到期点
        runCurrent()
        assertNull(flashState.markFor("uri-c"))
        assertEquals(0, flashState.batches.size)
    }
}
