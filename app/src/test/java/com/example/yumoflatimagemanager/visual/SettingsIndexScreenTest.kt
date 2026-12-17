package com.example.yumoflatimagemanager.visual

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.yumoflatimagemanager.ui.screens.CloudMediaContent
import com.example.yumoflatimagemanager.ui.screens.CloudMediaEntry
import com.example.yumoflatimagemanager.ui.screens.SettingsEntry
import com.example.yumoflatimagemanager.ui.screens.SettingsGroups
import com.example.yumoflatimagemanager.ui.screens.SettingsIndexContent
import com.example.yumoflatimagemanager.ui.screens.SettingsIndexState
import com.example.yumoflatimagemanager.ui.screens.SettingsSubPage
import androidx.compose.material3.Text
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 设置一级页与二级页外壳的渲染断言（Item 349 方案 B）。
 *
 * 全部喂纯输入（[SettingsIndexState] / [CloudMediaContent]），不碰 ViewModel：
 * 这些界面本身就是纯渲染，脱离状态源才能稳定断言。
 */
// 固定高一点的窗口：默认 320x470dp 会把第 6 行「外观与显示」的副标题裁到屏幕外，
// assertIsDisplayed 只认真正落在窗口里的节点，与视觉基线用同一尺寸。
@Config(qualifiers = "w411dp-h891dp")
@RunWith(RobolectricTestRunner::class)
class SettingsIndexScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private fun sampleState() = SettingsIndexState(
        accountSummary = "已登录 demo@outlook.com · 自动同步已开启",
        cloudCenterSummary = "已接入 2 个云盘账号",
        cloudMediaSummary = "3 个相册 · 占用 3.2 GB",
        randomSortSummary = "开启 · 完全随机",
        tagRecycleSummary = "保留 7 天",
        pixelArtSummary = "阈值 64 px",
        appearanceSummary = "暖阳 · 滚动条常驻",
    )

    @Test
    fun 一级页渲染出七行入口且每行都有副标题() {
        var opened: SettingsEntry? = null
        compose.setContent {
            SettingsIndexContent(
                state = sampleState(),
                onBack = {},
                onOpen = { opened = it },
            )
        }

        assertEquals("一级页恰好 7 个入口", 7, SettingsEntry.entries.size)
        // 分组：3 个组标题都要在，且组内入口合计仍为 7（分组只是视觉层次）
        assertEquals(3, SettingsGroups.size)
        assertEquals(7, SettingsGroups.sumOf { it.second.size })
        SettingsGroups.forEach { (groupTitle, _) ->
            compose.onNodeWithTag("settings_group_" + groupTitle, useUnmergedTree = true)
                .assertIsDisplayed()
        }
        SettingsEntry.entries.forEach { entry ->
            compose.onNodeWithTag("settings_entry_row_" + entry.name).assertIsDisplayed()
            // 整行可点会合并子节点语义，副标题的 testTag 只在未合并树里可见。
            compose.onNodeWithTag("settings_entry_subtitle_" + entry.name, useUnmergedTree = true)
                .assertIsDisplayed()
        }

        // 点第一行应把入口抛给调用方（一级页 → 二级页的接线）
        compose.onNodeWithTag("settings_entry_row_" + SettingsEntry.ACCOUNT.name).performClick()
        assertEquals(SettingsEntry.ACCOUNT, opened)
    }

    @Test
    fun 二级页顶部返回按钮触发回一级页() {
        var backCount = 0
        compose.setContent {
            SettingsSubPage(title = "云媒体", onBack = { backCount++ }) {
                Text("内容")
            }
        }

        compose.onNodeWithTag("settings_top_bar_title").assertIsDisplayed()
        compose.onNodeWithTag("settings_top_bar_back").performClick()
        assertEquals("点左上角返回应回到一级页", 1, backCount)
    }

    @Test
    fun 云媒体删除云端备份必须先二次确认() {
        val deleted = mutableListOf<CloudMediaEntry>()
        compose.setContent {
            CloudMediaContent(
                albums = listOf(CloudMediaEntry("旅行", 12), CloudMediaEntry("工作", 3)),
                deleting = emptySet(),
                onDelete = { deleted += it },
            )
        }

        // 行内没有并排的删除按钮：先点行打开菜单，再点危险色菜单项 → 弹二次确认
        compose.onNodeWithTag("cloud_media_row_旅行").performClick()
        compose.onNodeWithTag("cloud_media_delete_menu_item").performClick()
        compose.onNodeWithTag("cloud_media_delete_confirm").assertIsDisplayed()
        assertEquals("确认前不得执行删除", 0, deleted.size)

        // 取消 → 依旧不删
        compose.onNodeWithTag("cloud_media_delete_cancel").performClick()
        assertEquals("取消后不得执行删除", 0, deleted.size)

        // 再来一次，这次确认 → 才真正删除该行
        compose.onNodeWithTag("cloud_media_row_旅行").performClick()
        compose.onNodeWithTag("cloud_media_delete_menu_item").performClick()
        compose.onNodeWithTag("cloud_media_delete_confirm").performClick()
        assertEquals(1, deleted.size)
        assertEquals("旅行", deleted.first().name)
    }
}
