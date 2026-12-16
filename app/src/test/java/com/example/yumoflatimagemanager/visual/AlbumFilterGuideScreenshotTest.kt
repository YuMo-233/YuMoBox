package com.example.yumoflatimagemanager.visual

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.ui.components.AlbumFilterGuide
import com.example.yumoflatimagemanager.ui.components.AlbumFilterGuideBar
import com.example.yumoflatimagemanager.ui.components.AlbumFilterHeaderRow
import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Item 354 视觉基线：筛选态底部引导条 + 回位闪光的静态描边态。
 *
 * album_filter_guide_bar_local  —— 仅本地、隐藏 3 个：贴底引导条 + 「显示全部」主按钮。
 * album_filter_guide_bar_cloud  —— 仅云端、隐藏 5 个：同一套版式换文案。
 * album_filter_guide_bar_all    —— 筛选态 ALL：引导条整条不渲染、不留占位（与上图同一套占位内容作对照）。
 * album_filter_flash_border     —— 「显示全部」回位后筛选行的静态描边态（减少动效回退形态）。
 *
 * 录制：ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*AlbumFilterGuideScreenshotTest*"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class AlbumFilterGuideScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `仅本地时底部引导条基线`() {
        RoborazziMode
        showGuideHost(CustomAlbumFilter.LOCAL, hiddenCount = 3)
        capture("album_filter_guide_bar_local.png")
    }

    @Test
    fun `仅云端时底部引导条基线`() {
        RoborazziMode
        showGuideHost(CustomAlbumFilter.CLOUD, hiddenCount = 5)
        capture("album_filter_guide_bar_cloud.png")
    }

    @Test
    fun `筛选态为ALL时引导条消失基线`() {
        RoborazziMode
        // 同一套占位内容、同一高度：对照图证明引导条整条消失且不留占位。
        showGuideHost(CustomAlbumFilter.ALL, hiddenCount = 3)
        capture("album_filter_guide_bar_all.png")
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

    /** 411dp 宽、固定 260dp 高的宿主：三行相册占位 + 贴底引导条（未筛选时没有引导条）。 */
    private fun showGuideHost(state: CustomAlbumFilter, hiddenCount: Int) {
        compose.setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Box(
                        modifier = Modifier
                            .testTag(HOST_TAG)
                            .width(411.dp)
                            .height(260.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            repeat(3) {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    repeat(3) {
                                        Box(
                                            modifier = Modifier
                                                .width(116.dp)
                                                .height(64.dp)
                                                .background(
                                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                                    shape = RoundedCornerShape(12.dp),
                                                ),
                                        )
                                    }
                                }
                            }
                        }
                        AlbumFilterGuideBar(
                            state = state,
                            hiddenCount = hiddenCount,
                            onShowAll = {},
                            reduceMotion = true,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        // 断言基线语义没有跑偏：ALL 态必须没有引导条，其余态必须有。
        val expectation = AlbumFilterGuide.isVisible(state)
        val nodes = compose.onAllNodesWithText(AlbumFilterGuide.SHOW_ALL_LABEL).fetchSemanticsNodes()
        check(nodes.isNotEmpty() == expectation) {
            "引导条显隐与筛选态不一致：state=$state expectVisible=$expectation",
        }
    }

    private companion object {
        const val HOST_TAG = "album_filter_guide_host"
    }
}
