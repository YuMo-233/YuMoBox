package com.example.yumoflatimagemanager.ui.cloud

import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.migration.MigrationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 整本相册迁移界面纯逻辑（Item 407 阶段 B）：目标账号筛选、阿里云盘风险提示、
 * 状态中文标签、仅 FAILED 可重试。纯 Kotlin，不依赖 Robolectric。
 */
class AlbumMigrationUiLogicTest {

    private fun account(
        id: String,
        provider: CloudProvider = CloudProvider.ONEDRIVE,
        status: CloudAccountStatus = CloudAccountStatus.ACTIVE,
        name: String = "账号" + id,
    ) = cloudAccountUi(
        CloudAccount(
            id = id,
            provider = provider,
            providerAccountId = "pa-" + id,
            displayName = name,
            emailOrPhone = id + "@b.com",
            quotaBytes = 1024L * 1024L * 1024L,
            usedBytes = 0L,
            status = status,
        )
    )

    @Test
    fun `目标只列同服务商其他可用账号`() {
        val accounts = listOf(
            account("src"),
            account("dst"),
            account("ali-target", provider = CloudProvider.ALIYUN),
            account("reauth", status = CloudAccountStatus.NEEDS_REAUTH),
            account("removed", status = CloudAccountStatus.REMOVED),
        )
        val targets = eligibleTargets("src", CloudProvider.ONEDRIVE, accounts)
        assertEquals(listOf("dst"), targets.map { it.id })
        assertTrue(targets.none { it.id == "src" })
        assertTrue(targets.none { it.provider != CloudProvider.ONEDRIVE })
        assertTrue(targets.none { it.id == "ali-target" })
    }

    @Test
    fun `阿里云盘源账号也不会把 OneDrive 账号列为目标`() {
        val accounts = listOf(
            account("ali-src", provider = CloudProvider.ALIYUN),
            account("ali-dst", provider = CloudProvider.ALIYUN),
            account("od-other", provider = CloudProvider.ONEDRIVE),
        )
        val targets = eligibleTargets("ali-src", CloudProvider.ALIYUN, accounts)
        assertEquals(listOf("ali-dst"), targets.map { it.id })
    }

    @Test
    fun `阿里云盘目标给出检测封号风险提示`() {
        val warning = riskWarning(CloudProvider.ALIYUN)
        assertNotNull(warning)
        assertTrue(warning!!.contains("检测"))
        assertTrue(warning.contains("封号"))
        assertNull(riskWarning(CloudProvider.ONEDRIVE))
    }

    @Test
    fun `只有失败态可以重试`() {
        assertTrue(canRecover(MigrationState.FAILED))
        val others = listOf(
            MigrationState.COPYING,
            MigrationState.VERIFYING,
            MigrationState.SWITCHING,
            MigrationState.CLEANING,
            MigrationState.DONE,
        )
        for (state in others) {
            assertFalse("状态 " + state + " 不应可重试", canRecover(state))
        }
    }

    @Test
    fun `六个状态都有中文标签`() {
        assertEquals("复制中", stateLabel(MigrationState.COPYING))
        assertEquals("校验中", stateLabel(MigrationState.VERIFYING))
        assertEquals("切换归属中", stateLabel(MigrationState.SWITCHING))
        assertEquals("清理源文件", stateLabel(MigrationState.CLEANING))
        assertEquals("已完成", stateLabel(MigrationState.DONE))
        assertEquals("迁移失败", stateLabel(MigrationState.FAILED))
    }
}
