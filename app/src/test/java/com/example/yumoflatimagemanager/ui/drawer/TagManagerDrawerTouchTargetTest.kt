package com.example.yumoflatimagemanager.ui.drawer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.model.TagGroupData
import com.example.yumoflatimagemanager.data.model.TagGroupFileManager
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.ui.theme.YuMoFlatImageManagerTheme
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 抽屉可点控件的两条硬验收：
 *
 * 1. **最小触控 40dp**：每个可点语义节点的边界（不是视觉图标，是节点实际边界）宽高都 ≥40dp；
 * 2. **互不重叠**：任意两个可点节点的矩形两两不相交（含嵌套情形——嵌套必然相交，会被抓出来）。
 *
 * 分组导航的两个固定按钮单独再断言一次：它们与胶囊列（全部组 chip）不相交，
 * 且整体落在抽屉右边界内。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class TagManagerDrawerTouchTargetTest {

    @get:Rule
    val singletons = SingletonResetRule()

    @get:Rule
    val storage = TempExternalStorageRule()

    @get:Rule
    val compose = createComposeRule()

    private val drawerWidthDp = 320

    private fun buildViewModel(): MainViewModel {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext(), false)
        runBlocking {
            listOf("风景", "旅行风景照片", "人像", "美食").forEach { vm.tagRepo.createTag(it) }
        }
        // 组数据直接同步落盘：走 viewModel.createTagGroup 是异步 IO，第三例曾因组还没写完而迟迟不出现胶囊。
        listOf("旅行", "人像合集").forEachIndexed { i, name ->
            TagGroupFileManager.writeTagGroup(
                TagGroupData(id = 1001L + i, name = name, sortOrder = (i + 1) * 1000)
            )
        }
        // 同步写组后，ViewModel 初始化可能把「上次选中的组」回退到第一个种子组，导致标签列表按该组过滤成全空；
        // 这里显式清掉组筛选，保持「全部标签」视图。
        vm.tagViewModel.setTagGroupSelection(null)
        return vm
    }

    private fun showDrawer(vm: MainViewModel) {
        // 先等 Room 真把标签吐出来，再挂 UI：录基线等慢机器上曾出现 5s 内首帧还没到（假红）。
        runBlocking { withTimeout(15_000) { vm.tagsFlow.first { it.isNotEmpty() } } }
        compose.setContent {
            YuMoFlatImageManagerTheme(selectedPresetId = "lavender_dream") {
                Box(modifier = Modifier.width(drawerWidthDp.dp).fillMaxHeight()) {
                    TagManagerDrawer(
                        viewModel = vm,
                        drawerController = DrawerController(),
                        isOpen = true,
                        onClose = {},
                        showScrim = false,
                    )
                }
            }
        }
        // 等画面真出控件（标题行 1 + 组导航 2 + 组管理 0 + 未分类 1 + 4 行标签各自 3~4 个 + 搜索 1 + 新建 1），
        // 比等某个具体文字稳：文字匹配要穿透合并后的语义树，偶发假红。
        // Robolectric 下纯 waitUntil 轮询偶发不推帧/不排空主线程消息（1374 个用例里偶挂这一处）：
        // 先手动推时钟把滑入动画走完、waitForIdle 排空消息，再交给 waitUntil 断言。
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline &&
            compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().size < 12
        ) {
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
            Thread.sleep(30)
        }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().size >= 12
        }
        compose.waitForIdle()
    }

    private data class ClickTarget(val label: String, val rect: Rect)

    private fun clickTargets(): List<ClickTarget> {
        val density = compose.density.density
        return compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().map { node ->
            val description = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            ClickTarget(
                label = description?.takeIf { it.isNotBlank() } ?: text?.takeIf { it.isNotBlank() } ?: "节点#${node.id}",
                rect = Rect(
                    left = node.boundsInRoot.left / density,
                    top = node.boundsInRoot.top / density,
                    right = node.boundsInRoot.right / density,
                    bottom = node.boundsInRoot.bottom / density,
                ),
            )
        }
    }

    private fun assertTouchTargets(stateName: String) {
        val targets = clickTargets()
        assertWithMessage("$stateName 可点控件数量").that(targets.size).isAtLeast(8)

        // ① 每个可点节点边长 ≥40dp
        targets.forEach { target ->
            val r = target.rect
            val w = r.width
            val h = r.height
            assertWithMessage("$stateName 可点控件宽度不足 40dp：${target.label}（${w}dp）")
                .that(w).isAtLeast(40f - ToleranceDp)
            assertWithMessage("$stateName 可点控件高度不足 40dp：${target.label}（${h}dp）")
                .that(h).isAtLeast(40f - ToleranceDp)
        }

        // ② 任意两个可点矩形不相交
        for (i in targets.indices) {
            for (j in i + 1 until targets.size) {
                val a = targets[i]
                val b = targets[j]
                val intersect = !(a.rect.right <= b.rect.left + OverlapToleranceDp ||
                    b.rect.right <= a.rect.left + OverlapToleranceDp ||
                    a.rect.bottom <= b.rect.top + OverlapToleranceDp ||
                    b.rect.bottom <= a.rect.top + OverlapToleranceDp)
                assertWithMessage(
                    "$stateName 可点控件矩形相交：「${a.label}」$a 与「${b.label}」$b",
                ).that(intersect).isFalse()
            }
        }
    }

    @Test
    fun `抽屉常态下所有可点控件都不小于40dp且互不重叠`() {
        showDrawer(buildViewModel())
        assertTouchTargets("常态")
    }

    @Test
    fun `展开组管理区后所有可点控件都不小于40dp且互不重叠`() {
        showDrawer(buildViewModel())
        compose.onNodeWithContentDescription("展开标签组管理").performClick()
        compose.waitForIdle()
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText("标签组管理").fetchSemanticsNodes().isNotEmpty()
        }
        assertTouchTargets("管理区展开")
    }

    @Test
    fun `组导航两个固定按钮与组胶囊不相交且不出右边界`() {
        showDrawer(buildViewModel())
        // 组是异步从库里读出来的：等胶囊真的出现再做几何断言
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)
                    ?.any { it.startsWith("标签组 ") } == true
            }
        }
        val density = compose.density.density
        fun rectOf(description: String): Rect {
            val n = compose.onNodeWithContentDescription(description).fetchSemanticsNode()
            return Rect(
                n.boundsInRoot.left / density,
                n.boundsInRoot.top / density,
                n.boundsInRoot.right / density,
                n.boundsInRoot.bottom / density,
            )
        }
        val newGroup = rectOf("新建标签组")
        val toggle = rectOf("展开标签组管理")

        // 两个按钮本身不相交
        assertThat(newGroup.right <= toggle.left + OverlapToleranceDp).isTrue()

        // 所有胶囊都在两个按钮左侧
        val chips = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
            .filter { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)
                    ?.any { it.startsWith("标签组 ") } == true
            }
            .map { node ->
                Rect(
                    node.boundsInRoot.left / density,
                    node.boundsInRoot.top / density,
                    node.boundsInRoot.right / density,
                    node.boundsInRoot.bottom / density,
                )
            }
        assertWithMessage("组胶囊数量").that(chips).isNotEmpty()
        val chipBandRight = chips.maxOf { it.right }
        assertWithMessage("胶囊列右边界应不越过「新建标签组」左边界").that(chipBandRight <= newGroup.left + OverlapToleranceDp).isTrue()

        // 两按钮都在抽屉右边界内
        assertWithMessage("收起按钮越过抽屉右边界").that(toggle.right).isAtMost(drawerWidthDp.toFloat())
        assertWithMessage("新建按钮越过抽屉右边界").that(newGroup.right).isAtMost(drawerWidthDp.toFloat())
    }

    private companion object {
        /** 像素换算到 dp 的舍入容差。 */
        const val ToleranceDp = 0.5f
        /** 相邻仅差一个像素边界的容差。 */
        const val OverlapToleranceDp = 0.01f
    }
}