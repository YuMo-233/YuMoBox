package com.example.yumoflatimagemanager.visual

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.model.TagGroupData
import com.example.yumoflatimagemanager.data.model.TagGroupFileManager
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.ui.drawer.DrawerController
import com.example.yumoflatimagemanager.ui.drawer.TagManagerDrawer
import com.example.yumoflatimagemanager.ui.theme.YuMoFlatImageManagerTheme
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 标签管理抽屉整体重做后的六张截图基线。
 *
 * drawer_default       —— 默认态：标题行 / 组导航 / 未分类 / 有引用与未引用分区 / 搜索条。
 * drawer_group_nav     —— 多组时芯片横向滚动 + 右侧两个固定按钮（新建组、展开管理）不重叠。
 * drawer_group_manage  —— 组管理区展开：标题行、帮助、完成、色条 + 组名 + 数量 + 拖拽手柄。
 * drawer_tag_selected  —— 一个选中（实心勾）+ 一个排除（删除线）+ 顶部已选条。
 * drawer_search        —— 搜索「山」后的过滤结果与清除按钮。
 * drawer_empty         —— 一个标签都没有时的空状态。
 *
 * 录制：ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*TagManagerDrawerScreenshotTest*"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class TagManagerDrawerScreenshotTest {

    @get:Rule
    val singletons = SingletonResetRule()

    @get:Rule
    val storage = TempExternalStorageRule()

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `抽屉默认态基线`() {
        RoborazziMode
        val vm = viewModelWithTags(listOf("山", "海", "花", "云"))
        showDrawer(vm)
        waitForText("山")
        capture("drawer_default.png")
    }

    @Test
    fun `抽屉组导航基线`() {
        RoborazziMode
        val vm = viewModelWithTags(listOf("山", "海", "花", "云"))
        seedGroups(listOf("旅行", "人像", "美食", "风景", "宠物", "工作"))
        vm.tagViewModel.setTagGroupSelection(null)
        showDrawer(vm)
        waitForText("山")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("旅行").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        capture("drawer_group_nav.png")
    }

    @Test
    fun `抽屉组管理区基线`() {
        RoborazziMode
        val vm = viewModelWithTags(listOf("山", "海", "花", "云"))
        seedGroups(listOf("旅行", "人像", "美食"))
        vm.tagViewModel.setTagGroupSelection(null)
        showDrawer(vm)
        waitForText("山")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("旅行").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("展开标签组管理").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("标签组管理").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        capture("drawer_group_manage.png")
    }

    @Test
    fun `抽屉标签选中态基线`() {
        RoborazziMode
        val vm = viewModelWithTags(listOf("山", "海", "花", "云"))
        val ids = tagIds(vm)
        vm.toggleTagFilter(ids[0])
        vm.toggleTagExclusion(ids[1])
        showDrawer(vm)
        waitForText("山")
        capture("drawer_tag_selected.png")
    }

    @Test
    fun `抽屉搜索态基线`() {
        RoborazziMode
        val vm = viewModelWithTags(listOf("山", "海", "花", "云"))
        showDrawer(vm)
        waitForText("山")
        compose.onNode(hasSetTextAction()).performTextInput("山")
        compose.waitForIdle()
        waitForText("山")
        capture("drawer_search.png")
    }

    @Test
    fun `抽屉空状态基线`() {
        RoborazziMode
        val vm = viewModelWithTags(emptyList())
        showDrawer(vm)
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("还没有标签").fetchSemanticsNodes().isNotEmpty()
        }
        capture("drawer_empty.png")
    }

    /** 同步写组文件：异步 createTagGroup 会让截图抓到「组还没写全」的中间态，录制与复核两跑不一致。 */
    private fun seedGroups(names: List<String>) {
        names.forEachIndexed { i, name ->
            TagGroupFileManager.writeTagGroup(
                TagGroupData(id = 1001L + i, name = name, sortOrder = (i + 1) * 1000)
            )
        }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile(name))
    }

    private fun waitForText(text: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    private fun viewModelWithTags(names: List<String>): MainViewModel {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext(), false)
        runBlocking { names.forEach { vm.tagRepo.createTag(it) } }
        return vm
    }

    private fun tagIds(viewModel: MainViewModel): List<Long> =
        runBlocking { viewModel.tagsFlow.first().map { it.tag.id } }

    private fun showDrawer(viewModel: MainViewModel) {
        compose.setContent {
            YuMoFlatImageManagerTheme(selectedPresetId = "lavender_dream") {
                Box(modifier = Modifier.width(320.dp).fillMaxHeight()) {
                    TagManagerDrawer(
                        viewModel = viewModel,
                        drawerController = DrawerController(),
                        isOpen = true,
                        onClose = {},
                        showScrim = false
                    )
                }
            }
        }
    }
}