package com.example.yumoflatimagemanager.visual

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.ui.drawer.DrawerController
import com.example.yumoflatimagemanager.ui.drawer.TagManagerDrawer
import com.example.yumoflatimagemanager.ui.drawer.components.LocalVirtualAlbumTagFilterScope
import com.example.yumoflatimagemanager.ui.drawer.components.VirtualAlbumTagFilterScope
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
 * 标签抽屉顶部「已选标签条」截图基线（Item 344）。
 *
 * tag_drawer_selected_bar_one  —— 主页已选 1 个：条在标签组导航下方、不遮挡、chip 与标签选择页同观感。
 * tag_drawer_selected_bar_four —— 已选 4 个含 1 个排除项：激活 chip 与排除 chip（删除线、降灰、错误红 ×）并排。
 *
 * 录制：ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*TagManagerDrawerSelectedTagBarScreenshotTest*"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class TagManagerDrawerSelectedTagBarScreenshotTest {

    @get:Rule
    val singletons = SingletonResetRule()

    @get:Rule
    val storage = TempExternalStorageRule()

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `抽屉已选一个标签基线`() {
        RoborazziMode
        val vm = viewModelWithTags(listOf("山", "海", "花", "云"))
        vm.toggleTagFilter(tagIds(vm)[0])

        showDrawer(vm, null)

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("山").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()

        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("tag_drawer_selected_bar_one.png"))
    }

    @Test
    fun `抽屉已选四个含排除项基线`() {
        RoborazziMode
        val vm = viewModelWithTags(listOf("山", "海", "花", "云"))
        val ids = tagIds(vm)
        vm.toggleTagFilter(ids[0])
        vm.toggleTagFilter(ids[1])
        vm.toggleTagFilter(ids[2])
        vm.toggleTagExclusion(ids[3])

        showDrawer(vm, null)

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("云").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()

        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("tag_drawer_selected_bar_four.png"))
    }

    /** 建 4 个标签，等抽屉的 tagsFlow 反映出来（截图要真名而不是「标签#id」兜底）。 */
    private fun viewModelWithTags(names: List<String>): MainViewModel {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext(), false)
        runBlocking { names.forEach { vm.tagRepo.createTag(it) } }
        return vm
    }

    /** 标签 id 按创建顺序取回（Flow 首帧即全量，避免依赖自增 id 的具体数值）。 */
    private fun tagIds(viewModel: MainViewModel): List<Long> =
        runBlocking { viewModel.tagsFlow.first().map { it.tag.id } }

    private fun showDrawer(viewModel: MainViewModel, scope: VirtualAlbumTagFilterScope?) {
        compose.setContent {
            MaterialTheme {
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
}
