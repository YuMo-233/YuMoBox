package com.example.yumoflatimagemanager.visual

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.model.TagGroupData
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.ui.drawer.components.LocalVirtualAlbumTagFilterScope
import com.example.yumoflatimagemanager.ui.drawer.components.TagGroupChip
import com.example.yumoflatimagemanager.ui.drawer.components.TagItem
import com.example.yumoflatimagemanager.ui.drawer.components.VirtualAlbumTagFilterScope
import com.example.yumoflatimagemanager.ui.theme.YuMoFlatImageManagerTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 标签抽屉视觉基线（Item 345，方案 A 语言）。
 *
 * 覆盖三件事：
 * 1. 标签组导航条：选中 = 淡紫容器 + 主色文字，未选中 = 透明容器 + 描边；
 * 2. 标签项激活态：淡紫行容器 + 主色文字 + 尾部主色勾选；
 * 3. 标签项排除态：删除线 + 文字降灰 + 尾部红 ×，与激活态明显不同。
 *
 * 两页一致性由同一套 [TagItem] 在虚拟相册作用域 [LocalVirtualAlbumTagFilterScope] 下渲染证明。
 * 录制：ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*TagDrawerVisualTest*"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-xxhdpi")
class TagDrawerVisualTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val singletons = SingletonResetRule()

    @get:Rule
    val storage = TempExternalStorageRule()

    private fun tag(id: Long, name: String) = TagWithChildren(
        tag = TagEntity(id = id, name = name, normalGroupSortOrder = id.toInt()),
        children = emptyList(),
        referencedTags = emptyList()
    )

    private fun renderDrawer(fileName: String, content: @Composable () -> Unit) {
        compose.setContent {
            YuMoFlatImageManagerTheme(selectedPresetId = "lavender_dream") {
                Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    Surface(
                        modifier = Modifier.width(320.dp).fillMaxHeight(),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                            content()
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile(fileName))
    }

    @Test
    fun `标签组导航条选中与未选中基线`() {
        RoborazziMode
        val groups = listOf(
            TagGroupData(id = 1, name = "全部标签", sortOrder = 0, isDefault = true, tagIds = (1L..12L).toList()),
            TagGroupData(id = 2, name = "旅行", sortOrder = 1, tagIds = (1L..5L).toList()),
            TagGroupData(id = 3, name = "人像", sortOrder = 2, tagIds = (1L..3L).toList()),
            TagGroupData(id = 4, name = "美食", sortOrder = 3, tagIds = emptyList())
        )
        renderDrawer("tag_drawer_group_chips.png") {
            LazyRow(
                modifier = Modifier.fillMaxWidth().height(48.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(groups, key = { it.id }) { group ->
                    TagGroupChip(
                        tagGroup = group,
                        isSelected = group.id == 1L,
                        onClick = {}
                    )
                }
            }
        }
    }

    @Test
    fun `标签项激活态基线`() {
        RoborazziMode
        val viewModel = MainViewModel(ApplicationProvider.getApplicationContext(), false)
        compose.setContent {
            YuMoFlatImageManagerTheme(selectedPresetId = "lavender_dream") {
                CompositionLocalProvider(
                    LocalVirtualAlbumTagFilterScope provides VirtualAlbumTagFilterScope(
                        activeTagIds = setOf(1L),
                        excludedTagIds = emptySet(),
                        onToggleActive = {},
                        onToggleExclusion = {},
                        onClearAll = {}
                    )
                ) {
                    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        Surface(
                            modifier = Modifier.width(320.dp).fillMaxHeight(),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                                TagItem(tagWithChildren = tag(1L, "风景"), viewModel = viewModel)
                                TagItem(tagWithChildren = tag(2L, "旅行"), viewModel = viewModel)
                                TagItem(tagWithChildren = tag(3L, "人像"), viewModel = viewModel)
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("tag_drawer_tag_active.png"))
    }

    @Test
    fun `标签项排除态与激活态对比基线`() {
        RoborazziMode
        val viewModel = MainViewModel(ApplicationProvider.getApplicationContext(), false)
        compose.setContent {
            YuMoFlatImageManagerTheme(selectedPresetId = "lavender_dream") {
                CompositionLocalProvider(
                    LocalVirtualAlbumTagFilterScope provides VirtualAlbumTagFilterScope(
                        activeTagIds = setOf(1L),
                        excludedTagIds = setOf(2L),
                        onToggleActive = {},
                        onToggleExclusion = {},
                        onClearAll = {}
                    )
                ) {
                    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        Surface(
                            modifier = Modifier.width(320.dp).fillMaxHeight(),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                                TagItem(tagWithChildren = tag(1L, "风景"), viewModel = viewModel)
                                TagItem(tagWithChildren = tag(2L, "旅行"), viewModel = viewModel)
                                TagItem(tagWithChildren = tag(3L, "人像"), viewModel = viewModel)
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("tag_drawer_tag_excluded_vs_active.png"))
    }

    @Test
    fun `虚拟相册抽屉同一套状态基线`() {
        RoborazziMode
        val viewModel = MainViewModel(ApplicationProvider.getApplicationContext(), false)
        compose.setContent {
            YuMoFlatImageManagerTheme(selectedPresetId = "lavender_dream") {
                CompositionLocalProvider(
                    LocalVirtualAlbumTagFilterScope provides VirtualAlbumTagFilterScope(
                        activeTagIds = setOf(2L),
                        excludedTagIds = setOf(1L),
                        onToggleActive = {},
                        onToggleExclusion = {},
                        onClearAll = {}
                    )
                ) {
                    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        Surface(
                            modifier = Modifier.width(320.dp).fillMaxHeight(),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                                TagItem(tagWithChildren = tag(1L, "风景"), viewModel = viewModel)
                                TagItem(tagWithChildren = tag(2L, "旅行"), viewModel = viewModel)
                                TagItem(tagWithChildren = tag(3L, "人像"), viewModel = viewModel)
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("tag_drawer_virtual_album_tag_states.png"))
    }
}
