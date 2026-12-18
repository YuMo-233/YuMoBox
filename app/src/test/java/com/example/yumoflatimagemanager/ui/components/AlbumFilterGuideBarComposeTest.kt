package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 底部引导条的 Compose 渲染/交互测试（Item 354）。
 *
 * 全部用 `reduceMotion = true` 跑：进出场退化为瞬切，断言与动画时序无关，稳定不抖。
 * 动效本身（80~150ms、三角波形状）在 [AlbumFilterGuideTest] 里按纯逻辑验。
 */
@RunWith(RobolectricTestRunner::class)
class AlbumFilterGuideBarComposeTest {

    @get:Rule
    val compose = createComposeRule()

    private fun showBar(
        state: CustomAlbumFilter,
        hiddenCount: Int,
        onShowAll: () -> Unit = {},
    ) {
        compose.setContent {
            MaterialTheme {
                Box(modifier = Modifier.fillMaxWidth()) {
                    AlbumFilterGuideBar(
                        state = state,
                        hiddenCount = hiddenCount,
                        onShowAll = onShowAll,
                        reduceMotion = true,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `筛选态为ALL时引导条不渲染`() {
        showBar(CustomAlbumFilter.ALL, hiddenCount = 3)

        assertThat(compose.onAllNodesWithText("显示全部").fetchSemanticsNodes()).isEmpty()
        assertThat(compose.onAllNodesWithText("当前仅显示 本地相册 · 有 3 个相册被隐藏").fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun `仅本地时渲染引导条与正确文案`() {
        showBar(CustomAlbumFilter.LOCAL, hiddenCount = 3)

        // Item 385：两行版式——主标题只讲模式，次行讲数量，不再是一句拼死的单行长句。
        compose.onNodeWithText("当前仅显示 本地相册").assertIsDisplayed()
        compose.onNodeWithText("有 3 个相册被隐藏").assertIsDisplayed()
        compose.onNodeWithText("显示全部").assertIsDisplayed()
    }

    @Test
    fun `仅云端时渲染引导条与正确文案`() {
        showBar(CustomAlbumFilter.CLOUD, hiddenCount = 2)

        compose.onNodeWithText("当前仅显示 云端相册").assertIsDisplayed()
        compose.onNodeWithText("有 2 个相册被隐藏").assertIsDisplayed()
        compose.onNodeWithText("显示全部").assertIsDisplayed()
    }

    @Test
    fun `点击显示全部后筛选态回到ALL且引导条消失`() {
        compose.setContent {
            MaterialTheme {
                var state by remember { mutableStateOf(CustomAlbumFilter.LOCAL) }
                Box(modifier = Modifier.fillMaxWidth()) {
                    AlbumFilterGuideBar(
                        state = state,
                        hiddenCount = 2,
                        onShowAll = { state = CustomAlbumFilter.ALL },
                        reduceMotion = true,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("显示全部").assertIsDisplayed()

        compose.onNodeWithText("显示全部").performClick()
        compose.waitForIdle()

        assertThat(compose.onAllNodesWithText("显示全部").fetchSemanticsNodes()).isEmpty()
        assertThat(compose.onAllNodesWithText("当前仅显示 本地相册").fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun `点击后先闪后淡在动画结束前不回调`() {
        var called = false
        compose.setContent {
            MaterialTheme {
                AlbumFilterGuideBar(
                    state = CustomAlbumFilter.LOCAL,
                    hiddenCount = 3,
                    onShowAll = { called = true },
                    reduceMotion = false,
                )
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("显示全部").performClick()

        // 脉冲峰值（30ms）：先闪一下，此时绝不能已经回调。
        compose.mainClock.advanceTimeBy(30)
        compose.runOnIdle { assertThat(called).isFalse() }

        // 淡出中段（FLASH 240 + FADE/2 200 = 440ms）：仍在淡，不应回调。
        compose.mainClock.advanceTimeBy(410)
        compose.runOnIdle { assertThat(called).isFalse() }

        // 越过总时长（> 640ms）：退场结束，回调。
        compose.mainClock.advanceTimeBy(250)
        compose.runOnIdle { assertThat(called).isTrue() }
    }

    @Test
    fun `筛选行只在闪光计数大于零时给位置提示`() {
        compose.setContent {
            MaterialTheme {
                AlbumFilterHeaderRow(
                    state = CustomAlbumFilter.ALL,
                    hasCloudAlbum = true,
                    showToggleHint = false,
                    flashCount = 0,
                    showFilterHint = false,
                    onToggle = {},
                    reduceMotion = true,
                )
            }
        }
        compose.waitForIdle()
        assertThat(compose.onAllNodesWithText("筛选开关").fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun `闪光时筛选行给出文字位置提示而不只靠颜色`() {
        compose.setContent {
            MaterialTheme {
                AlbumFilterHeaderRow(
                    state = CustomAlbumFilter.ALL,
                    hasCloudAlbum = true,
                    showToggleHint = false,
                    flashCount = 1,
                    showFilterHint = true,
                    onToggle = {},
                    reduceMotion = true,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("筛选开关").assertIsDisplayed()
    }

    @Test
    fun `筛选行整行点击切到下一态`() {
        var next: CustomAlbumFilter? = null
        compose.setContent {
            MaterialTheme {
                AlbumFilterHeaderRow(
                    state = CustomAlbumFilter.ALL,
                    hasCloudAlbum = true,
                    showToggleHint = true,
                    flashCount = 0,
                    showFilterHint = false,
                    onToggle = { next = CustomAlbumFilter.LOCAL },
                    reduceMotion = true,
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("我的相册").performClick()
        assertThat(next).isEqualTo(CustomAlbumFilter.LOCAL)
    }

    @Test
    fun `点击显示全部后闪光计数递增且引导条消失`() {
        // 复刻页面 onShowAllAlbums 的顺序：单击 → 计数 +1 → 清筛选；这里用轻量宿主承载，
        // 只验「计数递增」与「引导条随之消失」两个可观测点（滚动/延时在真机流程里）。
        var flashCount = 0
        compose.setContent {
            MaterialTheme {
                var state by remember { mutableStateOf(CustomAlbumFilter.LOCAL) }
                Box(modifier = Modifier.fillMaxWidth()) {
                    AlbumFilterGuideBar(
                        state = state,
                        hiddenCount = 1,
                        onShowAll = {
                            flashCount += 1
                            state = CustomAlbumFilter.ALL
                        },
                        reduceMotion = true,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertThat(flashCount).isEqualTo(0)

        compose.onNodeWithText("显示全部").performClick()
        compose.waitForIdle()

        assertThat(flashCount).isEqualTo(1)
        assertThat(compose.onAllNodesWithText("显示全部").fetchSemanticsNodes()).isEmpty()
    }
}
