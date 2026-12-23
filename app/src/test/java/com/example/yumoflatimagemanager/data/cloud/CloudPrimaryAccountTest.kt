package com.example.yumoflatimagemanager.data.cloud

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.auth.OneDriveAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 主账号（ADR 0060 D2/D3）：配置同步唯一绑定的微软账号。
 * 覆盖设/切换/唯一性、非微软与已登出拒绝、登出释放、首次登录自动成为主账号、旧库升级补主账号。
 */
@RunWith(RobolectricTestRunner::class)
class CloudPrimaryAccountTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun account(
        id: String,
        provider: CloudProvider = CloudProvider.ONEDRIVE,
        status: CloudAccountStatus = CloudAccountStatus.ACTIVE,
    ) = CloudAccount(
        id = id,
        provider = provider,
        providerAccountId = "home-$id",
        displayName = id,
        emailOrPhone = "$id@outlook.com",
        status = status,
    )

    @Test
    fun `设为主账号并切换后库里至多一个主账号`() {
        val store = CloudStore(context, "cloud_primary_switch.db")
        try {
            store.insertAccount(account("od_a"))
            store.insertAccount(account("od_b"))
            assertTrue(store.setPrimaryAccount("od_a"))
            assertEquals("od_a", store.primaryAccount()?.id)
            assertTrue(store.setPrimaryAccount("od_b"))
            assertEquals("od_b", store.primaryAccount()?.id)
            assertEquals(1, store.accounts().count { it.isPrimary })
            assertFalse(store.accounts().first { it.id == "od_a" }.isPrimary)
        } finally {
            store.close()
        }
    }

    @Test
    fun `非微软账号与已登出账号不能设为主账号`() {
        val store = CloudStore(context, "cloud_primary_reject.db")
        try {
            store.insertAccount(account("od_a"))
            store.insertAccount(account("ali_1", provider = CloudProvider.ALIYUN))
            store.insertAccount(account("od_gone", status = CloudAccountStatus.REMOVED))
            assertFalse(store.setPrimaryAccount("ali_1"))
            assertFalse(store.setPrimaryAccount("od_gone"))
            assertFalse(store.setPrimaryAccount("missing"))
            assertNull(store.primaryAccount())
        } finally {
            store.close()
        }
    }

    @Test
    fun `主账号登出即释放主账号位且不自动提升其它账号`() {
        val store = CloudStore(context, "cloud_primary_signout.db")
        try {
            store.insertAccount(account("od_a"))
            store.insertAccount(account("od_b"))
            assertTrue(store.setPrimaryAccount("od_a"))
            store.updateAccountStatus("od_a", CloudAccountStatus.REMOVED)
            assertNull(store.primaryAccount())
            assertTrue(store.setPrimaryAccount("od_b"))
            assertEquals("od_b", store.primaryAccount()?.id)
        } finally {
            store.close()
        }
    }

    @Test
    fun `首次登录的微软账号自动成为主账号且小号不抢占`() {
        val store = CloudStore(context, "cloud_primary_linker.db")
        try {
            val first = OneDriveAccountLinker.onSignedIn(
                store,
                OneDriveAccount(homeAccountId = "home-first", username = "first@outlook.com", displayName = "First"),
                now = 1000L,
            )
            assertEquals(first, store.primaryAccount()?.id)
            val second = OneDriveAccountLinker.onSignedIn(
                store,
                OneDriveAccount(homeAccountId = "home-second", username = "second@outlook.com", displayName = "Second"),
                now = 2000L,
            )
            assertTrue(second != null && second != first)
            assertEquals(first, store.primaryAccount()?.id)
            assertEquals(2, store.accounts().size)
        } finally {
            store.close()
        }
    }

    @Test
    fun `旧库升级时把最早的可用微软账号补成主账号`() {
        // 用同一个库名，保证手工建的 v1 库就是 CloudStore 打开的那个文件。
        val helper = object : android.database.sqlite.SQLiteOpenHelper(context, "cloud_primary_migrate.db", null, 1) {
            override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE cloud_accounts (" +
                        "id TEXT PRIMARY KEY NOT NULL, provider TEXT NOT NULL, provider_account_id TEXT NOT NULL," +
                        "display_name TEXT NOT NULL, avatar_url TEXT, email_or_phone TEXT, auth_ref TEXT NOT NULL DEFAULT ''," +
                        "quota_bytes INTEGER, used_bytes INTEGER, status TEXT NOT NULL DEFAULT 'ACTIVE'," +
                        "sort_order INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL DEFAULT 0)"
                )
                val ins = "INSERT INTO cloud_accounts (id, provider, provider_account_id, display_name, status, created_at) VALUES (?, ?, ?, ?, ?, ?)"
                db.execSQL(ins, arrayOf("od_old", "ONEDRIVE", "home-old", "旧号", "ACTIVE", 10L))
                db.execSQL(ins, arrayOf("od_new", "ONEDRIVE", "home-new", "新号", "ACTIVE", 20L))
                db.execSQL(ins, arrayOf("ali_1", "ALIYUN", "ali-1", "阿里号", "ACTIVE", 15L))
            }

            override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, old: Int, new: Int) {}
        }
        helper.writableDatabase.close()
        helper.close()

        val store = CloudStore(context, "cloud_primary_migrate.db")
        try {
            val primary = store.primaryAccount()
            assertTrue(primary != null)
            assertEquals("od_old", primary!!.id)
            assertEquals(CloudProvider.ONEDRIVE, primary!!.provider)
            // 只补一行主账号
            assertEquals(1, store.accounts().count { it.isPrimary })
        } finally {
            store.close()
        }
    }
}
