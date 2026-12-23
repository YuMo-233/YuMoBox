package com.example.yumoflatimagemanager.ui.cloud

import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 云盘中心展示逻辑（ADR 0057 阶段 3）：配额换算、分组、选择列表排序/置灰原因。
 * 纯 Kotlin，不依赖 Robolectric。
 */
class CloudCenterModelsTest {

    private val gb = 1024L * 1024L * 1024L

    private fun account(
        id: String,
        provider: CloudProvider = CloudProvider.ONEDRIVE,
        name: String = "账号",
        email: String = "a@b.com",
        quotaGb: Long? = 1024L,
        usedGb: Long? = 0L,
        status: CloudAccountStatus = CloudAccountStatus.ACTIVE,
    ) = CloudAccount(
        id = id,
        provider = provider,
        providerAccountId = "pa-" + id,
        displayName = name,
        emailOrPhone = email,
        quotaBytes = quotaGb?.times(gb),
        usedBytes = usedGb?.times(gb),
        status = status,
    )

    @Test
    fun `配额换算与剩余文案`() {
        val ui = cloudAccountUi(account("acc-1", name = "我的 OneDrive", email = "ming@outlook.com", quotaGb = 1024L, usedGb = 300L))
        assertEquals(724L * gb, ui.remainingBytes)
        assertEquals(300f / 1024f, ui.usedFraction, 0.001f)
        assertEquals("剩余 724.0 GB", ui.remainingLabel)
        assertEquals("我的 OneDrive", ui.displayName)
        assertEquals("ming@outlook.com", ui.accountLabel)
    }

    @Test
    fun `未知配额兜底`() {
        val ui = cloudAccountUi(account("acc-3", provider = CloudProvider.ALIYUN, name = "阿里云盘备份", email = "138****0000", quotaGb = null, usedGb = null))
        assertNull(ui.remainingBytes)
        assertEquals(0f, ui.usedFraction)
        assertEquals("剩余空间未知", ui.remainingLabel)
    }

    @Test
    fun `用量超配额时钳制`() {
        val ui = cloudAccountUi(account("acc-2", name = "工作账号", email = "work@contoso.com", quotaGb = 100L, usedGb = 160L))
        assertEquals(0L, ui.remainingBytes)
        assertEquals(1f, ui.usedFraction, 0.001f)
        assertEquals("剩余 0 MB", ui.remainingLabel)
    }

    @Test
    fun `MB 级用量用 MB 文案`() {
        assertEquals("5 MB", formatCloudSize(5L * 1024L * 1024L))
    }

    @Test
    fun `展示态名与账号标签回落`() {
        val ui = cloudAccountUi(account("acc-9", name = "", email = ""))
        assertEquals("OneDrive", ui.displayName)
        assertEquals("pa-acc-9", ui.accountLabel)
    }

    @Test
    fun `状态文案`() {
        assertEquals("已连接", cloudAccountStatusLabel(CloudAccountStatus.ACTIVE))
        assertEquals("需重新授权", cloudAccountStatusLabel(CloudAccountStatus.NEEDS_REAUTH))
        assertEquals("已登出", cloudAccountStatusLabel(CloudAccountStatus.REMOVED))
    }

    @Test
    fun `分组按服务商且空组保留`() {
        val groups = cloudProviderGroups(
            listOf(
                cloudAccountUi(account("acc-1", provider = CloudProvider.ONEDRIVE)),
                cloudAccountUi(account("acc-2", provider = CloudProvider.ALIYUN)),
            )
        )
        assertEquals(listOf(CloudProvider.ONEDRIVE, CloudProvider.ALIYUN), groups.map { it.provider })
        assertEquals(listOf(1, 1), groups.map { it.accounts.size })
        assertEquals("OneDrive", groups.first().providerLabel)

        val empty = cloudProviderGroups(emptyList())
        assertEquals(2, empty.size)
        assertTrue(empty.all { it.accounts.isEmpty() })
    }

    @Test
    fun `选择列表私密相册 OneDrive 靠前且推荐`() {
        val items = buildCloudPickItems(
            accounts = listOf(
                cloudAccountUi(account("acc-3", provider = CloudProvider.ALIYUN, name = "阿里云盘备份", email = "138****0000")),
                cloudAccountUi(account("acc-1", name = "小明的 OneDrive", email = "ming@outlook.com")),
            ),
            privateAlbum = true,
        )
        assertEquals(listOf("acc-1", "acc-3"), items.map { it.accountId })
        assertTrue(items.first().recommended)
        assertEquals("OneDrive", items.first().providerLabel)
        // 阿里云盘：应用内网页登录已接入，不再因服务商置灰；私密相册也不推荐
        assertTrue(items.last().enabled)
        assertEquals(null, items.last().disabledReason)
        assertFalse(items.last().recommended)
    }

    @Test
    fun `选择列表非私密相册不推荐且按需置灰`() {
        val items = buildCloudPickItems(
            accounts = listOf(
                cloudAccountUi(account("acc-1", name = "小明的 OneDrive", email = "ming@outlook.com", quotaGb = 1024L, usedGb = 300L)),
                cloudAccountUi(account("acc-2", name = "工作账号", email = "work@contoso.com", quotaGb = 100L, usedGb = 99L)),
                cloudAccountUi(account("acc-9", name = "旧账号", email = "old@outlook.com", status = CloudAccountStatus.NEEDS_REAUTH)),
            ),
            privateAlbum = false,
            requiredBytes = 10L * gb,
        )
        assertTrue(items.none { it.recommended })
        val byId = items.associateBy { it.accountId }
        assertTrue(byId["acc-1"]!!.enabled)
        assertEquals("剩余空间不足", byId["acc-2"]!!.disabledReason)
        assertEquals("需重新授权", byId["acc-9"]!!.disabledReason)
    }

    @Test
    fun `容量池按服务商分开算不跨服务商求和`() {
        val accounts = listOf(
            cloudAccountUi(account("od-1", provider = CloudProvider.ONEDRIVE, quotaGb = 100L, usedGb = 40L)),
            cloudAccountUi(account("od-2", provider = CloudProvider.ONEDRIVE, quotaGb = 1024L, usedGb = 24L)),
            cloudAccountUi(account("ali-1", provider = CloudProvider.ALIYUN, quotaGb = 2048L, usedGb = 48L)),
        )
        val pools = cloudProviderPools(accounts).associateBy { it.provider }
        val oneDrive = pools.getValue(CloudProvider.ONEDRIVE)
        assertEquals(2, oneDrive.accountCount)
        assertEquals(60L * gb + 1000L * gb, oneDrive.remainingBytes)
        assertEquals("容量池 · 剩余 1060.0 GB · 2 个账号", oneDrive.remainingLabel)
        val aliyun = pools.getValue(CloudProvider.ALIYUN)
        assertEquals(1, aliyun.accountCount)
        assertEquals(2000L * gb, aliyun.remainingBytes)
        // 不跨服务商求和：OneDrive 池不含阿里账号的空间
        assertTrue(oneDrive.remainingBytes!! < 1061L * gb)
    }

    @Test
    fun `容量池没有已知剩余空间时显示未知且账号仍计数`() {
        val accounts = listOf(cloudAccountUi(account("od-1", provider = CloudProvider.ONEDRIVE, quotaGb = null, usedGb = null)))
        val pool = cloudProviderPool(CloudProvider.ONEDRIVE, accounts)
        assertEquals(1, pool.accountCount)
        assertNull(pool.remainingBytes)
        assertEquals("容量池 · 剩余空间未知 · 1 个账号", pool.remainingLabel)
    }

    @Test
    fun `账号映射带主账号标记`() {
        assertTrue(cloudAccountUi(account("od_main", name = "主号")).isPrimary.not())
        val main = cloudAccountUi(account("od_main").copy(isPrimary = true))
        assertTrue(main.isPrimary)
    }

    @Test
    fun `私密相册提示只出现在私密场景`() {
        val hint = cloudPickHint(true)
        assertTrue(hint != null && hint.contains("OneDrive"))
        assertNull(cloudPickHint(false))
    }
}
