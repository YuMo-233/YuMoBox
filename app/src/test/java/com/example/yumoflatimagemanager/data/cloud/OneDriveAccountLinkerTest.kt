package com.example.yumoflatimagemanager.data.cloud

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.auth.OneDriveAccount
import com.example.yumoflatimagemanager.auth.OneDriveAccountSession
import com.example.yumoflatimagemanager.auth.OneDriveTokenResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 登录态 ↔ cloud_accounts 联动（Item 377 阶段 2a）。
 * 全部用假会话实现，不打网络、不碰真 MSAL。
 */
@RunWith(RobolectricTestRunner::class)
class OneDriveAccountLinkerTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var store: CloudStore

    @Before
    fun setUp() {
        // dbName = null → 内存库：每个用例从零开始，互不污染，也不在设备上留文件。
        store = CloudStore(context, null)
    }

    @After
    fun tearDown() {
        store.close()
    }

    private fun account(home: String, name: String = home) =
        OneDriveAccount(homeAccountId = home, username = "$name@example.com", displayName = name)

    /** 假会话：每个账号的令牌/登出行为可单独控制。 */
    private class FakeSession(
        private val accounts: MutableList<OneDriveAccount> = mutableListOf(),
        private val tokenByAccount: MutableMap<String, OneDriveTokenResult> = mutableMapOf()
    ) : OneDriveAccountSession {
        val tokenCalls = mutableListOf<String>()
        val signOutCalls = mutableListOf<String>()

        fun addAccount(acc: OneDriveAccount, token: OneDriveTokenResult) {
            accounts += acc
            tokenByAccount[acc.homeAccountId] = token
        }

        override suspend fun listSignedInAccounts(): List<OneDriveAccount> = accounts.toList()

        override suspend fun acquireTokenSilentFor(homeAccountId: String): OneDriveTokenResult {
            tokenCalls += homeAccountId
            return tokenByAccount[homeAccountId] ?: OneDriveTokenResult.TransientFailure("no_such_account")
        }

        override suspend fun signOutAccount(homeAccountId: String): Boolean {
            signOutCalls += homeAccountId
            val removed = accounts.removeAll { it.homeAccountId == homeAccountId }
            tokenByAccount.remove(homeAccountId)
            return removed
        }
    }

    @Test
    fun `列举两个账号后各自落一行 ACTIVE`() {
        val session = FakeSession()
        session.addAccount(account("homeA", "甲"), OneDriveTokenResult.Success("tA", 0L))
        session.addAccount(account("homeB", "乙"), OneDriveTokenResult.Success("tB", 0L))

        val listed = runBlocking { session.listSignedInAccounts() }
        assertThat(listed).hasSize(2)

        val ids = OneDriveAccountLinker.syncSignedInAccounts(store, listed)
        assertThat(ids).hasSize(2)
        assertThat(ids[0]).isNotEqualTo(ids[1])

        val rows = store.accounts()
        assertThat(rows).hasSize(2)
        assertThat(rows.map { it.providerAccountId }).containsExactly("homeA", "homeB")
        assertThat(rows.all { it.status == CloudAccountStatus.ACTIVE }).isTrue()
        assertThat(rows.all { it.provider == CloudProvider.ONEDRIVE }).isTrue()
        assertThat(rows.all { it.authRef == OneDriveAccountLinker.AUTH_REF_MSAL }).isTrue()
    }

    @Test
    fun `按账号取令牌路由到对应账号且不串号`() = runBlocking {
        val session = FakeSession()
        session.addAccount(account("homeA"), OneDriveTokenResult.Success("tA", 1L))
        session.addAccount(account("homeB"), OneDriveTokenResult.Success("tB", 2L))
        OneDriveAccountLinker.syncSignedInAccounts(store, session.listSignedInAccounts())

        val a = OneDriveAccountLinker.acquireToken(session, store, "homeA")
        val b = OneDriveAccountLinker.acquireToken(session, store, "homeB")

        assertThat((a as OneDriveTokenResult.Success).accessToken).isEqualTo("tA")
        assertThat((b as OneDriveTokenResult.Success).accessToken).isEqualTo("tB")
        assertThat(session.tokenCalls).containsExactly("homeA", "homeB").inOrder()
        // 成功取令牌不改变账号状态
        assertThat(store.accounts().all { it.status == CloudAccountStatus.ACTIVE }).isTrue()
    }

    @Test
    fun `登出只影响该账号且保留落点行`() {
        OneDriveAccountLinker.syncSignedInAccounts(store, listOf(account("homeA"), account("homeB")))
        val session = FakeSession(mutableListOf(account("homeA"), account("homeB")))

        OneDriveAccountLinker.onSignedOut(store, "homeA")

        val rows = store.accounts()
        // 行数不变：登出不删行
        assertThat(rows).hasSize(2)
        assertThat(store.accountByProvider(CloudProvider.ONEDRIVE, "homeA")!!.status)
            .isEqualTo(CloudAccountStatus.REMOVED)
        assertThat(store.accountByProvider(CloudProvider.ONEDRIVE, "homeB")!!.status)
            .isEqualTo(CloudAccountStatus.ACTIVE)
        assertThat(session.signOutCalls).isEmpty() // 纯落库路径不替调用方登出别的账号
    }

    @Test
    fun `静默刷新失败置 NEEDS_REAUTH 且临时故障不改状态`() = runBlocking {
        val session = FakeSession()
        session.addAccount(account("homeA"), OneDriveTokenResult.NeedsReauth)
        session.addAccount(account("homeB"), OneDriveTokenResult.TransientFailure("network_error"))
        OneDriveAccountLinker.syncSignedInAccounts(store, session.listSignedInAccounts())

        OneDriveAccountLinker.acquireToken(session, store, "homeA")
        OneDriveAccountLinker.acquireToken(session, store, "homeB")

        assertThat(store.accountByProvider(CloudProvider.ONEDRIVE, "homeA")!!.status)
            .isEqualTo(CloudAccountStatus.NEEDS_REAUTH)
        // 网络故障不能把用户踢成要重新登录
        assertThat(store.accountByProvider(CloudProvider.ONEDRIVE, "homeB")!!.status)
            .isEqualTo(CloudAccountStatus.ACTIVE)
    }

    @Test
    fun `旧账号认领幂等`() {
        // 迁移器在未登录时建的临时行：providerAccountId 为空、status=REMOVED
        store.insertAccount(
            CloudAccount(
                id = "od_default",
                provider = CloudProvider.ONEDRIVE,
                providerAccountId = "",
                displayName = "OneDrive",
                authRef = OneDriveAccountLinker.AUTH_REF_MSAL,
                status = CloudAccountStatus.REMOVED
            )
        )

        val first = OneDriveAccountLinker.onSignedIn(store, account("homeA", "甲"))
        val second = OneDriveAccountLinker.onSignedIn(store, account("homeA", "甲"))

        // 认领同一行，不新增
        assertThat(first).isEqualTo("od_default")
        assertThat(second).isEqualTo("od_default")
        assertThat(store.accounts()).hasSize(1)

        val claimed = store.accountById("od_default")!!
        assertThat(claimed.providerAccountId).isEqualTo("homeA")
        assertThat(claimed.status).isEqualTo(CloudAccountStatus.ACTIVE)
        assertThat(claimed.displayName).isEqualTo("甲")
        assertThat(claimed.emailOrPhone).isEqualTo("甲@example.com")
    }

    @Test
    fun `多个账号时只认领一条遗留行其余新建`() {
        store.insertAccount(
            CloudAccount(id = "od_default", provider = CloudProvider.ONEDRIVE, providerAccountId = "", status = CloudAccountStatus.REMOVED)
        )

        val ids = OneDriveAccountLinker.syncSignedInAccounts(store, listOf(account("homeA"), account("homeB")))

        assertThat(ids).hasSize(2)
        assertThat(ids[0]).isEqualTo("od_default")
        assertThat(ids[1]).isNotEqualTo("od_default")
        assertThat(store.accounts()).hasSize(2)
        assertThat(store.accountByProvider(CloudProvider.ONEDRIVE, "homeA")!!.status)
            .isEqualTo(CloudAccountStatus.ACTIVE)
        assertThat(store.accountByProvider(CloudProvider.ONEDRIVE, "homeB")!!.status)
            .isEqualTo(CloudAccountStatus.ACTIVE)
    }

    @Test
    fun `重新登录已 REMOVED 的账号复用同一行`() {
        OneDriveAccountLinker.syncSignedInAccounts(store, listOf(account("homeA")))
        OneDriveAccountLinker.onSignedOut(store, "homeA")
        val before = store.accountByProvider(CloudProvider.ONEDRIVE, "homeA")!!

        val id = OneDriveAccountLinker.onSignedIn(store, account("homeA"))

        assertThat(id).isEqualTo(before.id)
        assertThat(store.accounts()).hasSize(1)
        assertThat(store.accountById(before.id)!!.status).isEqualTo(CloudAccountStatus.ACTIVE)
    }
}
