package com.example.yumoflatimagemanager.visual

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.ui.components.AlbumFilterGuide
import com.example.yumoflatimagemanager.ui.components.AlbumFilterGuideBar
import com.example.yumoflatimagemanager.ui.components.AlbumFilterHeaderRow
import com.example.yumoflatimagemanager.ui.screens.AlbumsGridScrollAnchor
import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Item 385 视觉基线：引导条**作为相册列表最后一项**的形态与「先闪后淡」动效。
 *
 * 基线：
 * - album_filter_guide_end_visible   —— 列表滚到末尾，引导条**完整可见**（列表内最后一项，不是贴底浮层）。
 * - album_filter_guide_occluded      —— **对照图**：不留底部呼吸位 + 底部按钮压住，证明列表末尾留白是必要（要求 2）。
 * - album_filter_guide_flash_instant —— 点击后「强调脉冲」峰值瞬间帧（30ms，闪的那一下）。
 * - album_filter_guide_fade_mid      —— 点击后「慢变淡」中段帧（240 + 200 = 440ms）。
 * - album_filter_guide_reducemotion   —— 减少动效下退场退化为静态（不闪不抖）。
 * - album_filter_flash_border        —— 「显示全部」回位后筛选行静态描边（减少动效回退，沿用 Item 354 基线）。
 *
 * 录制：ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*AlbumFilterGuideScreenshotTest*"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class AlbumFilterGuideScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    // ---- 列表末尾：引导条是网格最后一项（要求 1 / 2） ----

    @Test
    fun `列表滚到末尾引导条完整可见`() {
        RoborazziMode
        val gridState = LazyGridState()
        compose.setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    showGridHost(gridState, trailingPaddingDp = 24.dp, bottomOverlayDp = 0.dp)
                }
            }
        }
        compose.waitForIdle()
        // 滚到列表最底部：引导条是最后一项，应完整落在视口内。
        val guideIndex = AlbumsGridScrollAnchor.filterGuideIndex(4, 3, hasCreateCard = true)
        // scrollOffset 取大值：把列表推到最底部（内容末尾贴住视口底），
        // 引导条作为最后一行的落点就由列表末尾留白决定。
        runBlocking { gridState.scrollToItem(guideIndex, scrollOffset = 5_000) }
        compose.waitForIdle()
        compose.onNodeWithTag(GUIDE_TAG).assertIsDisplayed()
        capture("album_filter_guide_end_visible.png")
    }

    @Test
    fun `无底部呼吸位时引导条被底部按钮遮挡的对照`() {
        RoborazziMode
        val gridState = LazyGridState()
        compose.setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    // 对照：contentPadding 不留尾（0），底部放一条 64dp 的操作栏压住列表末尾。
                    showGridHost(gridState, trailingPaddingDp = 0.dp, bottomOverlayDp = 64.dp)
                }
            }
        }
        compose.waitForIdle()
        val guideIndex = AlbumsGridScrollAnchor.filterGuideIndex(4, 3, hasCreateCard = true)
        // scrollOffset 取大值：把列表推到最底部（内容末尾贴住视口底），
        // 引导条作为最后一行的落点就由列表末尾留白决定。
        runBlocking { gridState.scrollToItem(guideIndex, scrollOffset = 5_000) }
        compose.waitForIdle()
        capture("album_filter_guide_occluded.png")
    }

    // ---- 点击反馈：先闪后淡（要求 4） ----

    @Test
    fun `点击后强调脉冲峰值瞬间帧`() {
        RoborazziMode
        val dismissing = mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Box(
                        modifier = Modifier
                            .testTag(HOST_TAG)
                            .width(411.dp)
                            .height(160.dp),
                    ) {
                        AlbumFilterGuideBar(
                            state = CustomAlbumFilter.LOCAL,
                            hiddenCount = 3,
                            onShowAll = { dismissing.value = true },
                            reduceMotion = false,
                            modifier = Modifier
                                .testTag(GUIDE_TAG)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(AlbumFilterGuide.SHOW_ALL_LABEL).performClick()
        // 脉冲峰值（30ms）：先闪一下。
        compose.mainClock.advanceTimeBy(30)
        compose.onNodeWithTag(GUIDE_TAG).captureRoboImage(
            RoborazziMode.baselineFile("album_filter_guide_flash_instant.png"),
        )
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun `点击后慢变淡中段帧`() {
        RoborazziMode
        val dismissing = mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Box(
                        modifier = Modifier
                            .testTag(HOST_TAG)
                            .width(411.dp)
                            .height(160.dp),
                    ) {
                        AlbumFilterGuideBar(
                            state = CustomAlbumFilter.LOCAL,
                            hiddenCount = 3,
                            onShowAll = { dismissing.value = true },
                            reduceMotion = false,
                            modifier = Modifier
                                .testTag(GUIDE_TAG)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(AlbumFilterGuide.SHOW_ALL_LABEL).performClick()
        // 闪完（240ms）后再淡 200ms：中段帧。
        compose.mainClock.advanceTimeBy(440)
        compose.onNodeWithTag(GUIDE_TAG).captureRoboImage(
            RoborazziMode.baselineFile("album_filter_guide_fade_mid.png"),
        )
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun `减少动效时引导条为静态`() {
        RoborazziMode
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Box(
                        modifier = Modifier
                            .testTag(HOST_TAG)
                            .width(411.dp)
                            .height(160.dp),
                    ) {
                        AlbumFilterGuideBar(
                            state = CustomAlbumFilter.CLOUD,
                            hiddenCount = 5,
                            onShowAll = {},
                            reduceMotion = true,
                            modifier = Modifier
                                .testTag(GUIDE_TAG)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(GUIDE_TAG).captureRoboImage(
            RoborazziMode.baselineFile("album_filter_guide_reducemotion.png"),
        )
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun `回位后筛选行静态描边基线`() {
        RoborazziMode
        // reduceMotion=true → 静态描边（不闪），取「减少动效」回退形态做基线；
        // 关掉自动推进时钟，把画面停在描边窗口内，否则 STATIC_MILLIS 后描边已收干净。
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    AlbumFilterHeaderRow(
                        state = CustomAlbumFilter.ALL,
                        hasCloudAlbum = true,
                        showToggleHint = true,
                        flashCount = 1,
                        showFilterHint = true,
                        onToggle = {},
                        reduceMotion = true,
                        modifier = Modifier
                            .testTag(HOST_TAG)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(16)
        compose.mainClock.advanceTimeBy(16)
        compose.mainClock.advanceTimeBy(16)
        compose.onNodeWithTag(HOST_TAG).captureRoboImage(
            RoborazziMode.baselineFile("album_filter_flash_border.png"),
        )
        compose.mainClock.autoAdvance = true
    }

    private fun capture(name: String) {
        compose.onNodeWithTag(HOST_TAG).captureRoboImage(RoborazziMode.baselineFile(name))
    }

    /**
     * 复刻相册列表的网格结构：主要相册标题 + 主要相册卡 + 我的相册标题 + 自定义相册卡 + 新建相册卡
     * + **引导条（最后一项，跨整行）**。用 [AlbumsGridScrollAnchor.filterGuideIndex] 算引导条下标。
     *
     * [trailingPaddingDp] 模拟列表末尾留白（要求 2 的滚动余量），[bottomOverlayDp] 为对照图的底部按钮。
     */
    @Composable
    private fun showGridHost(
        gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
        trailingPaddingDp: androidx.compose.ui.unit.Dp,
        bottomOverlayDp: androidx.compose.ui.unit.Dp,
    ) {
        val mainCount = 4
        val customCount = 3
        Box(
            modifier = Modifier
                .testTag(HOST_TAG)
                .width(411.dp)
                .height(420.dp),
        ) {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    top = 12.dp,
                    // 列表末尾留白：要求 2 的核心——引导条要能完整滚进视野。
                    bottom = 12.dp + trailingPaddingDp,
                ),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    AlbumSectionHeader("主要相册")
                }
                items(mainCount) { index ->
                    AlbumPlaceholder(index)
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    AlbumSectionHeader("我的相册")
                }
                items(customCount) { index ->
                    AlbumPlaceholder(index + mainCount)
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp)
                            .background(
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                shape = RoundedCornerShape(12.dp),
                            ),
                    )
                }
                // Item 385：引导条作为列表最后一项，跨整行、参与滚动。
                item(key = "album_filter_guide", span = { GridItemSpan(maxLineSpan) }) {
                    AlbumFilterGuideBar(
                        state = CustomAlbumFilter.LOCAL,
                        hiddenCount = 3,
                        onShowAll = {},
                        reduceMotion = true,
                        modifier = Modifier.testTag(GUIDE_TAG).padding(top = 12.dp),
                    )
                }
            }
            if (bottomOverlayDp > 0.dp) {
                // 对照图的底部按钮：压住列表末尾，证明不留尾会让引导条被遮挡。
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(bottomOverlayDp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                )
            }
        }
    }

    @Composable
    private fun AlbumSectionHeader(title: String) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp, top = 8.dp),
        ) {
            androidx.compose.material3.Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    @Composable
    private fun AlbumPlaceholder(index: Int) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp)
                .background(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(12.dp),
                ),
        )
    }

    private companion object {
        const val HOST_TAG = "album_filter_guide_host"
        const val GUIDE_TAG = "album_filter_guide"
    }
}
