package com.example.yumoflatimagemanager.ui.components

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 自建图片选择器「仅可访问所选照片」提示条（PartialAccessBanner）的组件级测试。
 *
 * 覆盖范围（仅此而已）：直接渲染 PartialAccessBanner 本体，验证文案显示与「管理」点击回调。
 * **未覆盖**：ImagePickerActivity 里 `partialAccess` 为真/假时的显示门控——那需要真实
 * Activity、MediaContentManager 与系统权限状态共同参与，本测试不构造这些依赖，
 * 所以「非部分授权时不显示提示条」这一行为在这里**没有**被断言，门控逻辑请勿以本文件为准。
 * 点「管理」会跳系统权限页（依赖 FragmentActivity 宿主），故这里也不真跳系统页。
 */
@RunWith(RobolectricTestRunner::class)
class ImagePickerActivityPartialAccessTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `部分授权时显示提示条与管理入口`() {
        compose.setContent {
            PartialAccessBanner(onManageAccess = {})
        }

        compose.onNodeWithText("仅可访问你选择的照片").assertIsDisplayed()
        compose.onNodeWithText("管理").assertIsDisplayed()
    }

    @Test
    fun `部分授权点管理触发回调`() {
        var clicked = false
        compose.setContent {
            PartialAccessBanner(onManageAccess = { clicked = true })
        }

        compose.onNodeWithText("管理").performClick()
        assertThat(clicked).isTrue()
    }
}
