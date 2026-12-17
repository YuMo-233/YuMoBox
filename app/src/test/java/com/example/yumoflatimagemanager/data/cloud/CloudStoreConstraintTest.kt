package com.example.yumoflatimagemanager.data.cloud

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** ADR 0057 数据模型约束：UNIQUE(provider, provider_account_id)、UNIQUE(account_id, remote_id)、一期同相册仅一条 PRIMARY。 */
@RunWith(RobolectricTestRunner::class)
class CloudStoreConstraintTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `同相册第二条 PRIMARY 被 partial unique index 拒绝`() {
        val store = CloudStore(context, "cloud_constraint_primary.db")
        try {
            store.insertAccount(CloudAccount(id = "od_default", provider = CloudProvider.ONEDRIVE, providerAccountId = "home1"))
            store.insertLogicalAlbum(LogicalAlbum(id = "cloud_D1", name = "旅行", type = "CLOUD"))
            store.insertLanding(
                AlbumLanding(
                    id = "ld1", albumId = "cloud_D1", accountId = "od_default",
                    provider = "ONEDRIVE", remoteDirId = "D1", role = "PRIMARY", state = "ACTIVE"
                )
            )
            try {
                store.insertLanding(
                    AlbumLanding(
                        id = "ld2", albumId = "cloud_D1", accountId = "od_default",
                        provider = "ONEDRIVE", remoteDirId = "D2", role = "PRIMARY", state = "ACTIVE"
                    )
                )
                fail("同相册第二条 PRIMARY 应被唯一索引拒绝")
            } catch (e: SQLiteConstraintException) {
                // 预期
            }
            assertEquals(1, store.landings().size)
            // 二期才有的 REPLICA 不受该索引限制
            store.insertLanding(
                AlbumLanding(
                    id = "ld3", albumId = "cloud_D1", accountId = "od_default",
                    provider = "ONEDRIVE", remoteDirId = "D3", role = "REPLICA", state = "ACTIVE"
                )
            )
            assertEquals(2, store.landings().size)
        } finally {
            store.close()
        }
    }

    @Test
    fun `同账号同远端目录重复被 UNIQUE account_id remote_dir_id 拒绝`() {
        val store = CloudStore(context, "cloud_constraint_remote.db")
        try {
            store.insertAccount(CloudAccount(id = "od_default", provider = CloudProvider.ONEDRIVE, providerAccountId = "home1"))
            store.insertLanding(
                AlbumLanding(
                    id = "ld1", albumId = "cloud_A", accountId = "od_default",
                    provider = "ONEDRIVE", remoteDirId = "DIR_1", role = "PRIMARY", state = "ACTIVE"
                )
            )
            try {
                store.insertLanding(
                    AlbumLanding(
                        id = "ld2", albumId = "cloud_B", accountId = "od_default",
                        provider = "ONEDRIVE", remoteDirId = "DIR_1", role = "PRIMARY", state = "ACTIVE"
                    )
                )
                fail("同账号同远端目录应被 UNIQUE(account_id, remote_id) 拒绝")
            } catch (e: SQLiteConstraintException) {
                // 预期
            }
            assertEquals(1, store.landings().size)
        } finally {
            store.close()
        }
    }

    @Test
    fun `同 provider 同 providerAccountId 的第二个账号被拒`() {
        val store = CloudStore(context, "cloud_constraint_account.db")
        try {
            assertTrue(
                store.insertAccount(
                    CloudAccount(id = "od_a", provider = CloudProvider.ONEDRIVE, providerAccountId = "homeX")
                )
            )
            assertFalse(
                "UNIQUE(provider, provider_account_id) 应拒绝",
                store.insertAccount(
                    CloudAccount(id = "od_b", provider = CloudProvider.ONEDRIVE, providerAccountId = "homeX")
                )
            )
            assertEquals(1, store.accounts().size)
        } finally {
            store.close()
        }
    }
}
