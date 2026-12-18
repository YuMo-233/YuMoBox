package com.example.yumoflatimagemanager.auth

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.data.cloud.OneDriveAccountLinker
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 按账号取令牌（Item 377 阶段 2b）：四件事——不串号、缓存语义、NeedsReauth 只动该账号、
 * 临时失败不改状态且可重试。全部用假会话 + 文件库（CloudTokenSource 用完即关，内存库会丢行）。
 */
@RunWith(RobolectricTestRunner::class)
class CloudTokenSourceTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val dbName = "cloud_token_source_test.db"

    private lateinit var fake: FakeSession
    private lateinit var accountIdA: String
    private lateinit var accountIdB: String
    private lateinit var accountIdAliyun: String

    @Before
    fun setUp() {
        context.deleteDatabase(dbName)
        fake = FakeSession()
        fake.addAccount(OneDriveAccount("home-A", "a@example.com", "账号A"), OneDriveTokenResult.Success("token-A", 0L))
        fake.addAccount(OneDriveAccount("home-B", "b@example.com", "账号B"), OneDriveTokenResult.Success("token-B", 0L))
        val store = CloudStore(context, dbName)
        val ids = OneDriveAccountLinker.syncSignedInAccounts(store, fake.accounts())
        store.close()
        accountIdA = ids[0]
        accountIdB = ids[1]
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun newSource(
        clock: () -> Long = { 1_000_000L },
        cloudAuthSourceFor: (CloudProvider) -> CloudAuthSource? = { null }
    ) =
        CloudTokenSource(
            openStore = { CloudStore(context, dbName) },
            session = fake,
            clock = clock,
            cloudAuthSourceFor = cloudAuthSourceFor
        )

    private fun accountStatus(accountId: String): CloudAccountStatus? {
        val store = CloudStore(context, dbName)
        return try {
            store.accountById(accountId)?.status
        } finally {
            store.close()
        }
    }

    /** 两个账号各拿各的令牌，绝不串号。 */
    @Test
    fun `两个账号各取各的令牌`(): Unit = runBlocking {
        val source = newSource()
        assertThat(source.tokenFor(accountIdA)).isEqualTo(TokenOutcome.Success("token-A"))
        assertThat(source.tokenFor(accountIdB)).isEqualTo(TokenOutcome.Success("token-B"))
        assertThat(fake.tokenCalls).containsExactly("home-A", "home-B")
    }

    /** 缓存命中不重复取；进入过期窗口重取；invalidate 后再取。 */
    @Test
    fun `缓存命中过期重取与invalidate`() {
        fake.setToken("home-A", OneDriveTokenResult.Success("token-A", 1_000_000L + 10 * 60 * 1000L))
        var now = 1_000_000L
        val source = newSource(clock = { now })
        runBlocking {
            source.tokenFor(accountIdA)                                  // 回源
            source.tokenFor(accountIdA)                                  // 缓存命中
            assertThat(fake.tokenCalls).containsExactly("home-A")
            now += 6 * 60 * 1000L                                        // 剩余 4 分钟 < 5 分钟窗口 → 过期重取
            fake.setToken("home-A", OneDriveTokenResult.Success("token-A", now + 10 * 60 * 1000L))
            source.tokenFor(accountIdA)
            assertThat(fake.tokenCalls).containsExactly("home-A", "home-A")
            source.tokenFor(accountIdA)                                  // 重取后再次命中
            assertThat(fake.tokenCalls).containsExactly("home-A", "home-A")
            source.invalidate(accountIdA)
            source.tokenFor(accountIdA)                                  // invalidate 后回源
            assertThat(fake.tokenCalls).containsExactly("home-A", "home-A", "home-A")
        }
    }

    /** NeedsReauth 只把该账号置 NEEDS_REAUTH，另一账号不受影响。 */
    @Test
    fun `NeedsReauth只影响该账号`(): Unit = runBlocking {
        fake.setToken("home-A", OneDriveTokenResult.NeedsReauth)
        val source = newSource()
        assertThat(source.tokenFor(accountIdA)).isEqualTo(TokenOutcome.NeedsReauth)
        assertThat(accountStatus(accountIdA)).isEqualTo(CloudAccountStatus.NEEDS_REAUTH)
        assertThat(accountStatus(accountIdB)).isEqualTo(CloudAccountStatus.ACTIVE)
        assertThat(source.tokenFor(accountIdB)).isEqualTo(TokenOutcome.Success("token-B"))
    }

    /** 临时失败不改账号状态，且下次调用能重试成功。 */
    @Test
    fun `临时失败不改状态且可重试`(): Unit = runBlocking {
        fake.setToken("home-B", OneDriveTokenResult.TransientFailure("io"))
        val source = newSource()
        assertThat(source.tokenFor(accountIdB)).isEqualTo(TokenOutcome.TransientFailure("io"))
        assertThat(accountStatus(accountIdB)).isEqualTo(CloudAccountStatus.ACTIVE)
        fake.setToken("home-B", OneDriveTokenResult.Success("token-B2", 0L))
        assertThat(source.tokenFor(accountIdB)).isEqualTo(TokenOutcome.Success("token-B2"))
    }

    /** ONEDRIVE 仍走 MSAL 原路径；非 ONEDRIVE 分派到 CloudAuthSource，且不碰 MSAL。 */
    @Test
    fun `非OneDrive走CloudAuthSource分派且OneDrive仍走原路径`(): Unit = runBlocking {
        accountIdAliyun = "ali_dispatch_test"
        val store = CloudStore(context, dbName)
        try {
            store.insertAccount(
                CloudAccount(
                    id = accountIdAliyun,
                    provider = CloudProvider.ALIYUN,
                    providerAccountId = "ali-home"
                )
            )
        } finally {
            store.close()
        }

        val fakeAliyun = FakeCloudAuthSource(CloudProvider.ALIYUN, "ali-source", "token-aliyun")
        val source = newSource(
            cloudAuthSourceFor = { if (it == CloudProvider.ALIYUN) fakeAliyun else null }
        )

        assertThat(source.tokenFor(accountIdA)).isEqualTo(TokenOutcome.Success("token-A"))
        assertThat(fake.tokenCalls).containsExactly("home-A")

        assertThat(source.tokenFor(accountIdAliyun)).isEqualTo(TokenOutcome.Success("token-aliyun"))
        assertThat(fakeAliyun.getTokenCalls).containsExactly(CloudProvider.ALIYUN.wire)
        assertThat(fake.tokenCalls).containsExactly("home-A")
    }

    /** 假会话：令牌结果可改；记录每次按哪个 home 取令牌。 */
    private class FakeSession : OneDriveAccountSession {
        val tokenCalls = mutableListOf<String>()
        private val accounts = mutableListOf<OneDriveAccount>()
        private val tokenByAccount = mutableMapOf<String, OneDriveTokenResult>()

        fun addAccount(acc: OneDriveAccount, token: OneDriveTokenResult) {
            accounts += acc
            tokenByAccount[acc.homeAccountId] = token
        }

        fun setToken(homeAccountId: String, result: OneDriveTokenResult) {
            tokenByAccount[homeAccountId] = result
        }

        fun accounts(): List<OneDriveAccount> = accounts.toList()

        override suspend fun listSignedInAccounts(): List<OneDriveAccount> = accounts()

        override suspend fun acquireTokenSilentFor(homeAccountId: String): OneDriveTokenResult {
            tokenCalls += homeAccountId
            return tokenByAccount[homeAccountId] ?: OneDriveTokenResult.TransientFailure("no_such_account")
        }

        override suspend fun signOutAccount(homeAccountId: String): Boolean {
            val removed = accounts.removeAll { it.homeAccountId == homeAccountId }
            tokenByAccount.remove(homeAccountId)
            return removed
        }
    }

    /** 未注册的非 OneDrive provider 仍保持原行为：返回 AccountNotFound。 */
    @Test
    fun `未注册provider分派返回AccountNotFound`(): Unit = runBlocking {
        val accountIdAliyun = "ali_unregistered"
        val store = CloudStore(context, dbName)
        try {
            store.insertAccount(
                CloudAccount(
                    id = accountIdAliyun,
                    provider = CloudProvider.ALIYUN,
                    providerAccountId = "ali-home-x"
                )
            )
        } finally {
            store.close()
        }
        val source = newSource(cloudAuthSourceFor = { null })
        assertThat(source.tokenFor(accountIdAliyun)).isEqualTo(TokenOutcome.AccountNotFound)
    }

    /** 阿里云盘分派：认证源健康为失效待重登时，必须显式返回 NeedsReauth（不是静默 AccountNotFound）。 */
    @Test
    fun `阿里云失效待重登时返回NeedsReauth`(): Unit = runBlocking {
        val accountIdAliyun = "ali_needs_reauth"
        val store = CloudStore(context, dbName)
        try {
            store.insertAccount(
                CloudAccount(
                    id = accountIdAliyun,
                    provider = CloudProvider.ALIYUN,
                    providerAccountId = "ali-home-r"
                )
            )
        } finally {
            store.close()
        }
        val fakeAliyun = FakeCloudAuthSource(
            provider = CloudProvider.ALIYUN,
            sourceId = "ali-source",
            token = null,
            sourceHealth = CloudAuthSource.Health.INVALID_PENDING_RESCAN
        )
        val source = newSource(cloudAuthSourceFor = { if (it == CloudProvider.ALIYUN) fakeAliyun else null })

        assertThat(source.tokenFor(accountIdAliyun)).isEqualTo(TokenOutcome.NeedsReauth)
        assertThat(fakeAliyun.getTokenCalls).containsExactly(CloudProvider.ALIYUN.wire)
    }

    /** 阿里云盘分派：冷却中必须显式返回 TransientFailure(等待重试)，不误判成账号不存在。 */
    @Test
    fun `阿里云冷却中返回TransientFailure`(): Unit = runBlocking {
        val accountIdAliyun = "ali_cooldown"
        val store = CloudStore(context, dbName)
        try {
            store.insertAccount(
                CloudAccount(
                    id = accountIdAliyun,
                    provider = CloudProvider.ALIYUN,
                    providerAccountId = "ali-home-c"
                )
            )
        } finally {
            store.close()
        }
        val fakeAliyun = FakeCloudAuthSource(
            provider = CloudProvider.ALIYUN,
            sourceId = "ali-source",
            token = null,
            sourceHealth = CloudAuthSource.Health.COOLDOWN
        )
        val source = newSource(cloudAuthSourceFor = { if (it == CloudProvider.ALIYUN) fakeAliyun else null })

        assertThat(source.tokenFor(accountIdAliyun)).isEqualTo(TokenOutcome.TransientFailure("aliyun_cooldown"))
    }

    /** 假认证源：记录 getAccessToken 调用，返回预设令牌与健康状态。 */
    private class FakeCloudAuthSource(
        override val provider: CloudProvider,
        override val sourceId: String,
        private val token: String?,
        private val sourceHealth: CloudAuthSource.Health = CloudAuthSource.Health.AVAILABLE
    ) : CloudAuthSource {
        val getTokenCalls = mutableListOf<String>()

        override val health: CloudAuthSource.Health = sourceHealth

        override suspend fun isAuthorized(): Boolean = token != null

        override suspend fun getAccessToken(): String? {
            getTokenCalls += provider.wire
            return token
        }

        override suspend fun refresh(): CloudAuthSource.RefreshResult =
            CloudAuthSource.RefreshResult.TransientFailure("unused")

        override suspend fun signOut(): Boolean = true
    }
}
