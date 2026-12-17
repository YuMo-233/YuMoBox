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
import com.example.yumoflatimagemanager.ui.components.AlbumFilterGuideExitTiming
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
 * Item 385 视觉基线：相册/云相册提示条重设计。
 *
 * album_guide_01_list_end_visible      —— ① 列表末尾提示条完整可见（滚动到底）
 * album_guide_02_bottom_button_occlusion —— ② 留足余量对照：同一列表，底部操作条贴底，提示条仍完整
 * album_guide_03_flash_instant        —— ③ 点击后「先闪一下」瞬间帧（闪脉冲峰值）
 * album_guide_04_fade_mid             —— ④ 点击后「慢慢淡出」中段帧
 * album_guide_05_reduce_motion_static —— ⑤ 减少动效时静态态（不闪不抖）
 * album_guide_06_all_absent           —— 附加：筛选态 ALL 时引导条整条消失、不留占位
 * album_guide_07_flash_border         —— 附加：回位后筛选行的静态描边态
 *
 * 录制：ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests *AlbumFilterGuideScreenshotTest*
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class AlbumFilterGuideScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun 一列表末尾提示条完整可见() {
        RoborazziMode
        showListEnd(CustomAlbumFilter.LOCAL, hiddenCount = 3, showBottomBar = false)
        capture("album_guide_01_list_end_visible.png")
    }

    @Test
    fun 二留足余量不被底部按钮遮挡对照() {
        RoborazziMode
        showListEnd(CustomAlbumFilter.LOCAL, hiddenCount = 3, showBottomBar = true)
        capture("album_guide_02_bottom_button_occlusion.png")
    }

    @Test
    fun 三点击后先闪一下瞬间帧() {
        RoborazziMode
        compose.mainClock.autoAdvance = false
        showExitingBar(exiting = true)
        compose.mainClock.advanceTimeBy(AlbumFilterGuideExitTiming.FLASH_MILLIS / 2)
        capture("album_guide_03_flash_instant.png")
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun 四点击后慢慢淡出中段帧() {
        RoborazziMode
        compose.mainClock.autoAdvance = false
        showExitingBar(exiting = true)
        compose.mainClock.advanceTimeBy(AlbumFilterGuideExitTiming.FLASH_MILLIS + AlbumFilterGuideExitTiming.FADE_MILLIS / 2)
        capture("album_guide_04_fade_mid.png")
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun 五减少动效时静态态() {
        RoborazziMode
        compose.mainClock.autoAdvance = false
        showExitingBar(exiting = true, reduceMotion = true)
        compose.mainClock.advanceTimeBy(AlbumFilterGuideExitTiming.STATIC_MILLIS / 2)
        capture("album_guide_05_reduce_motion_static.png")
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun 筛选态ALL时引导条消失() {
        RoborazziMode
        showListEnd(CustomAlbumFilter.ALL, hiddenCount = 3, showBottomBar = false)
        capture("album_guide_06_all_absent.png")
    }

    @Test
    fun 回位后筛选行静态描边基线() {
        RoborazziMode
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
            RoborazziMode.baselineFile("album_guide_07_flash_border.png"),
        )
        compose.mainClock.autoAdvance = true
    }

    private fun capture(name: String) {
        compose.onNodeWithTag(HOST_TAG).captureRoboImage(RoborazziMode.baselineFile(name))
    }

    /** 模拟「相册列表滚到最底」：三行占位 + 列表末尾的提示条（提示条即为列表最后一项）。 */
    private fun showListEnd(state: CustomAlbumFilter, hiddenCount: Int, showBottomBar: Boolean) {
        compose.setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Box(
                        modifier = Modifier
                            .testTag(HOST_TAG)
                            .width(411.dp)
                            .height(891.dp)
                            .background(MaterialTheme.colorScheme.surface),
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
                                .padding(horizontal = 16.dp),
                        )
                        if (showBottomBar) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(48.dp),
                            ) {
                                Box(modifier = Modifier.fillMaxWidth().height(48.dp))
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val expectation = AlbumFilterGuide.isVisible(state)
        val nodes = compose.onAllNodesWithText(AlbumFilterGuide.SHOW_ALL_LABEL).fetchSemanticsNodes()
        check(nodes.isNotEmpty() == expectation) {
            "引导条显隐与筛选态不一致：state=$state expectVisible=$expectation"
        }
    }

    /** 退出态：exiting=true。reduceMotion=true 取静态帧，否则取闪/淡帧。 */
    private fun showExitingBar(exiting: Boolean, reduceMotion: Boolean = false) {
        compose.setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Box(
                        modifier = Modifier
                            .testTag(HOST_TAG)
                            .width(411.dp)
                            .height(200.dp),
                    ) {
                        AlbumFilterGuideBar(
                            state = CustomAlbumFilter.LOCAL,
                            hiddenCount = 3,
                            onShowAll = {},
                            reduceMotion = reduceMotion,
                            exiting = exiting,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 16.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private companion object {
        const val HOST_TAG = "album_filter_guide_host"
    }
}