package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.ui.cloud.cloudAccountUi
import com.example.yumoflatimagemanager.ui.cloud.cloudProviderGroups
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 云盘中心身份口径（ADR 0060 D3/D5/D6/D7）：主账号角标、设为主账号、按服务商分池、添加账号入口。 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class CloudCenterIdentityTest {

    @get:Rule
    val compose = createComposeRule()

    private val gb = 1024L * 1024L * 1024L

    private fun ui(id: String, provider: CloudProvider, primary: Boolean = false) = cloudAccountUi(
        CloudAccount(
            id = id,
            provider = provider,
            providerAccountId = "home-" + id,
            displayName = id,
            emailOrPhone = id + "@outlook.com",
            quotaBytes = 100L * gb,
            usedBytes = 20L * gb,
            isPrimary = primary,
        )
    )

    private fun setContent(onSetPrimary: (String) -> Unit = {}, accounts: List<com.example.yumoflatimagemanager.ui.cloud.CloudAccountUi>) {
        compose.setContent {
            CloudCenterContent(
                groups = cloudProviderGroups(accounts),
                onReauth = {},
                onSignOut = {},
                onDeleteLogin = {},
                onSetPrimary = onSetPrimary,
                onAddOneDrive = {},
                onAddAliyun = {},
                onOpenCloudMedia = {},
            )
        }
        compose.waitForIdle()
    }

    @Test
    fun `主账号带角标且同组的微软小号可设为主账号`() {
        val picked = ArrayList<String>()
        setContent(
            onSetPrimary = { picked.add(it) },
            accounts = listOf(ui("od_main", CloudProvider.ONEDRIVE, primary = true), ui("od_small", CloudProvider.ONEDRIVE)),
        )
        compose.onNodeWithTag("cloudcenter_account_primary_badge_od_main").assertIsDisplayed()
        compose.onNodeWithText("主账号").assertIsDisplayed()
        // 主账号自己不再出现「设为主账号」
        compose.onNodeWithTag("cloudcenter_account_setprimary_od_main").assertDoesNotExist()
        compose.onNodeWithTag("cloudcenter_account_setprimary_od_small").performClick()
        assertEquals(listOf("od_small"), picked)
        // 容量池：两台 80 GB 剩余 = 160 GB，且与账号明细并存
        compose.onNodeWithTag("cloudcenter_pool_ONEDRIVE").assertIsDisplayed()
        compose.onNodeWithText("容量池 · 剩余 160.0 GB · 2 个账号").assertIsDisplayed()
        compose.onNodeWithText("od_main").assertIsDisplayed()
        // 两个服务商的添加入口同处页面
        compose.onNodeWithTag("cloudcenter_add_onedrive").assertIsDisplayed()
        compose.onNodeWithTag("cloudcenter_add_aliyun").assertIsDisplayed()
    }

    @Test
    fun `阿里云盘账号不提供设为主账号`() {
        setContent(accounts = listOf(ui("ali_1", CloudProvider.ALIYUN)))
        compose.onNodeWithTag("cloudcenter_account_setprimary_ali_1").assertDoesNotExist()
        compose.onNodeWithTag("cloudcenter_pool_ALIYUN").assertIsDisplayed()
        compose.onNodeWithText("通过 OpenList 访问阿里云盘").assertIsDisplayed()
    }
}
