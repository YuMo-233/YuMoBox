package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.yumoflatimagemanager.ui.cloud.cloudProviderGroups
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 云盘中心「通过 OpenList 访问阿里云盘」入口（Item 388 第 4 步）：可点、指向 WebDAV 连接页、不再置灰。 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class CloudCenterAddAliyunTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `阿里云盘添加入口可点击且不再显示待接入说明`() {
        val clicked = IntArray(1)
        compose.setContent {
            CloudCenterContent(
                groups = cloudProviderGroups(emptyList()),
                onReauth = {},
                onSignOut = {},
                onDeleteLogin = {},
                onAddOneDrive = {},
                onAddAliyun = { clicked[0]++ },
                onOpenCloudMedia = {},
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag("cloudcenter_add_aliyun").assertIsEnabled().performClick()
        assertEquals(1, clicked[0])
        compose.onNodeWithText("通过 OpenList 访问阿里云盘").assertIsDisplayed()
        compose.onNodeWithTag("cloudcenter_add_aliyun_note").assertDoesNotExist()
        compose.onNodeWithTag("cloudcenter_add_aliyun_disabled").assertDoesNotExist()
    }
}
