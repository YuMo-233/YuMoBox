package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.feature.tag.TagViewModelNew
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
import org.junit.Before
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * item334 的确定性复现：**上一批的清理定时器会抹掉下一批的闪烁**。
 *
 * ## 缺陷形状
 * `TagActionsImpl.addSelectedTagsToImages()` 每执行一次，就在 `:101-104` 排一个
 * `launch { delay(CLEAR_AFTER_MILLIS); clearTagFlash() }`。N 批就是 N 个定时器，
 * 彼此不知道对方存在；先到期的那个把全局 flash 状态写成 `(∅, ∅)`。
 * 于是第 k 批的**可见寿命 = 10700 − (t_k − t_1)**，跟它自己的 10500ms 动画时长无关：
 * 两批相隔 ≈10.7s 时寿命 ≈ 0 —— 这正是真机上「这一批一张都没闪」。
 *
 * 全部走 [StandardTestDispatcher] 的虚拟时钟：零真实等待，断言时间点精确到 0 / 1000 / 10700 / 11700 ms。
 *
 * ## 用例分工
 * - `单批闪烁在自己到期后清除`：守住现状（单批是对的，10700 > 10500）。
 * - `特征化_上一批的定时器会抹掉下一批`：把缺陷钉成**可执行事实**（现在绿）；修复后删掉。
 * - `下一批的闪烁不得被上一批的定时器抹掉`：**验收闸**，当前必红故 `@Ignore`；
 *   修复（代次 / 单一 owner 清理，见 docs/item334-tag-flash-flake.md §5）后去掉 `@Ignore` 即转绿。
 *
 * 注：本类只覆盖「清理定时器互相踩」这一半根因；另一半「同一颜色不重播」在当前 API 下**写不出测试**
 * （状态只有两个内容相等的 `Set`，UI 侧无可观测差异），这正是修复必须引入 `TagFlashEvent.id` 的理由。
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

    private val target = ImageItem(
        id = "a",
        uri = Uri.parse("content://media/external/images/media/1"),
        albumId = "旅行",
        name = "a.jpg",
    )

    /** flash 状态的所有权在 MainViewModel；这里用 lambda 把「最后一次写入」记下来当探针。 */
    private var lastGreen: Set<String> = emptySet()
    private var lastRed: Set<String> = emptySet()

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
        onApplyTagFlash = { green, red ->
            lastGreen = green
            lastRed = red
        },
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
        assertEquals(setOf("uri-a"), lastGreen)

        // t=10600：动画总长 10500 已过，但还没到清理点
        advanceTimeBy(TagFlashTiming.SWEEP_MILLIS + TagFlashTiming.DISPLAY_MILLIS + 100L)
        runCurrent()
        assertEquals(setOf("uri-a"), lastGreen)

        // t=10700：到期
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(emptySet<String>(), lastGreen)
    }

    /**
     * 特征化：两批相隔 1s，第二批只活了 9.7s（< 10.5s 动画总长）就被第一批的定时器清掉。
     * 现在绿 —— 它描述的是**缺陷**，不是期望；修复后删除本用例。
     */
    @Test
    fun `特征化_上一批的定时器会抹掉下一批`() = runTest(dispatcher) {
        coEvery { tagVm.addTagsToSelectedImagesBatch(any(), any()) } returnsMany listOf(
            TagFlashResult(setOf("uri-a"), emptySet(), 0, listOf("风景")),
            TagFlashResult(setOf("uri-b"), emptySet(), 0, listOf("旅行")),
        )
        val actions = newActions(this)

        actions.addSelectedTagsToImages()          // 第 1 批 @ t=0，自己的清理点 t=10700
        runCurrent()
        assertEquals(setOf("uri-a"), lastGreen)

        advanceTimeBy(1_000L)                      // t=1000
        runCurrent()
        actions.addSelectedTagsToImages()          // 第 2 批 @ t=1000，清理点 t=11700
        runCurrent()
        assertEquals(setOf("uri-b"), lastGreen)

        advanceTimeBy(9_700L)                      // t=10700：第 1 批的清理点先到
        runCurrent()
        // 现状：第 2 批被抹掉 —— 距它自己开始才 9.7s，染色 + 边框都没播完
        assertEquals(emptySet<String>(), lastGreen)
    }

    /**
     * 验收闸：第 2 批必须活满自己的 10700ms，不能被第 1 批的定时器提前清掉。
     * 当前**必红**，故 @Ignore 保 CI 绿；修复后删 @Ignore 即转绿。
     *
     * 红证已实测（PR CI run 49639154312）：摘掉本注解后 `expected:<[uri-b]> but was:<[]>`，
     * 且全仓仅本类一条失败。
     */
    @Ignore("item334 修复前必红（第一批的清理定时器抹掉第二批）；修复见 docs/item334-tag-flash-flake.md §5")
    @Test
    fun `下一批的闪烁不得被上一批的定时器抹掉`() = runTest(dispatcher) {
        coEvery { tagVm.addTagsToSelectedImagesBatch(any(), any()) } returnsMany listOf(
            TagFlashResult(setOf("uri-a"), emptySet(), 0, listOf("风景")),
            TagFlashResult(setOf("uri-b"), emptySet(), 0, listOf("旅行")),
        )
        val actions = newActions(this)

        actions.addSelectedTagsToImages()          // 第 1 批 @ t=0
        runCurrent()
        advanceTimeBy(1_000L)                      // t=1000
        runCurrent()
        actions.addSelectedTagsToImages()          // 第 2 批 @ t=1000
        runCurrent()

        advanceTimeBy(9_700L)                      // t=10700：第 1 批到期，不得牵连第 2 批
        runCurrent()
        assertEquals(setOf("uri-b"), lastGreen)

        advanceTimeBy(1_000L)                      // t=11700：第 2 批自己的到期点
        runCurrent()
        assertEquals(emptySet<String>(), lastGreen)
    }
}