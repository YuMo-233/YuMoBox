package com.example.yumoflatimagemanager.ui.cloud

import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 接入云盘时的账号选择判定（Item 405）：0/1/多账号分支、非 ACTIVE 剔除、
 * 私密相册 OneDrive 置顶推荐与阿里云盘风险提示（单账号自动选中也不能省）。
 * 纯 Kotlin，不依赖 Robolectric。
 */
class CloudAttachDecisionTest {

    private fun account(
        id: String,
        provider: CloudProvider = CloudProvider.ONEDRIVE,
        name: String = "账号",
        status: CloudAccountStatus = CloudAccountStatus.ACTIVE,
    ) = cloudAccountUi(
        CloudAccount(
            id = id,
            provider = provider,
            providerAccountId = "pa-" + id,
            displayName = name,
            emailOrPhone = "a@b.com",
            quotaBytes = 1024L * 1024L * 1024L,
            usedBytes = 0L,
            status = status,
        )
    )

    @Test
    fun `没有可用账号时提示去云盘中心`() {
        assertEquals(
            CloudAttachDecision.NeedCloudAccount,
            cloudAttachDecision(emptyList(), privateAlbum = false),
        )
        assertEquals(
            CloudAttachDecision.NeedCloudAccount,
            cloudAttachDecision(
                listOf(
                    account("acc-1", status = CloudAccountStatus.NEEDS_REAUTH),
                    account("acc-2", provider = CloudProvider.ALIYUN, status = CloudAccountStatus.REMOVED),
                ),
                privateAlbum = true,
            ),
        )
    }

    @Test
    fun `单账号自动选中不弹选择器`() {
        val decision = cloudAttachDecision(
            listOf(
                account("acc-1"),
                account("acc-2", status = CloudAccountStatus.NEEDS_REAUTH),
                account("acc-3", status = CloudAccountStatus.REMOVED),
            ),
            privateAlbum = false,
        )
        assertTrue(decision is CloudAttachDecision.AutoSelected)
        val auto = decision as CloudAttachDecision.AutoSelected
        assertEquals("acc-1", auto.accountId)
        assertNull(auto.privacyHint)
    }

    @Test
    fun `单账号私密相册选阿里云盘仍给风险提示`() {
        val decision = cloudAttachDecision(
            listOf(account("acc-3", provider = CloudProvider.ALIYUN, name = "阿里云盘备份")),
            privateAlbum = true,
        )
        val auto = decision as CloudAttachDecision.AutoSelected
        assertEquals("acc-3", auto.accountId)
        assertEquals(CLOUD_PRIVACY_HINT, auto.privacyHint)
    }

    @Test
    fun `单账号私密相册选 OneDrive 无风险提示`() {
        val decision = cloudAttachDecision(
            listOf(account("acc-1")),
            privateAlbum = true,
        )
        val auto = decision as CloudAttachDecision.AutoSelected
        assertEquals("acc-1", auto.accountId)
        assertNull(auto.privacyHint)
    }

    @Test
    fun `多账号弹选择器且非 ACTIVE 不出现`() {
        val decision = cloudAttachDecision(
            listOf(
                account("acc-1"),
                account("acc-2", name = "工作账号"),
                account("acc-9", status = CloudAccountStatus.NEEDS_REAUTH),
            ),
            privateAlbum = false,
        )
        val pick = decision as CloudAttachDecision.PickAccount
        assertEquals(listOf("acc-1", "acc-2"), pick.items.map { it.accountId })
        assertTrue(pick.items.all { it.enabled })
        assertNull(pick.hint)
    }

    @Test
    fun `私密相册多账号时 OneDrive 置顶推荐且带隐私提示`() {
        val decision = cloudAttachDecision(
            listOf(
                account("acc-3", provider = CloudProvider.ALIYUN, name = "阿里云盘备份"),
                account("acc-1", name = "小明的 OneDrive"),
            ),
            privateAlbum = true,
        )
        val pick = decision as CloudAttachDecision.PickAccount
        assertEquals(listOf("acc-1", "acc-3"), pick.items.map { it.accountId })
        assertTrue(pick.items.first().recommended)
        assertEquals(CloudProvider.ONEDRIVE, pick.items.first().provider)
        assertEquals(CloudProvider.ALIYUN, pick.items.last().provider)
        assertEquals(CLOUD_PRIVACY_HINT, pick.hint)
    }

    @Test
    fun `私密相册选中阿里云盘的风险提示判定`() {
        assertEquals(CLOUD_PRIVACY_HINT, cloudPickRiskHint(CloudProvider.ALIYUN, true))
        assertNull(cloudPickRiskHint(CloudProvider.ALIYUN, false))
        assertNull(cloudPickRiskHint(CloudProvider.ONEDRIVE, true))
    }
}
