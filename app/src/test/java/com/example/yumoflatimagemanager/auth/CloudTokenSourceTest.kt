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
 *
 * Item 388：按 provider 分派到 [CloudAuthSource]——OneDrive 走假会话，阿里云盘走假源，
 * 验证换源不换账号身份（上层只看到同一个账号的 tokenFor）。
 */
@RunWith(RobolectricTestRunner::class)
class CloudTokenSourceTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val dbName = "cloud_token_source_test.db"

    private lateinit var fake: FakeSession
    private lateinit var accountIdA: String
    private lateinit var accountIdB: String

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

    private fun newStore() = CloudStore(context, dbName)

    private fun newSource(
        aliyun: CloudAuthSource = FakeAliyunSource(AuthTokenOutcome.Success("aliyun-token", 0L)),
        clock: () -> Long = { 1_000_000L },
    ) = CloudTokenSource(
        openStore = { newStore() },
        session = fake,
        clock = clock,
        registry = CloudAuthSourceRegistry(
            mapOf(
                CloudProvider.ONEDRIVE to OneDriveAuthSource({ newStore() }, fake),
                CloudProvider.ALIYUN to aliyun,
            )
        ),
    )

    private fun accountStatus(accountId: String): CloudAccountStatus? {
        val store = newStore()
        return try {
            store.accountById(accountId)?.status
        } finally {
            store.close()
        }
    }

    private fun insertAliyunAccount(id: String): String {
        val store = newStore()
        try {
            store.insertAccount(
                CloudAccount(
                    id = id,
                    provider = CloudProvider.ALIYUN,
                    providerAccountId = "openid-" + id,
                    displayName = "阿里云盘" + id,
                    status = CloudAccountStatus.ACTIVE,
                )
            )
        } finally {
            store.close()
        }
        return id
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

    /** 阿里云盘：按 provider 分派到阿里云盘源，返回源里的令牌，不碰 OneDrive 会话。 */
    @Test
    fun `阿里云盘按provider分派并取阿里云盘令牌`(): Unit = runBlocking {
        val id = insertAliyunAccount("aliyun-1")
        val source = newSource(
            aliyun = FakeAliyunSource(AuthTokenOutcome.Success("aliyun-access-token", 7_200_000L))
        )
        assertThat(source.tokenFor(id)).isEqualTo(TokenOutcome.Success("aliyun-access-token"))
        assertThat(fake.tokenCalls).isEmpty()
    }

    /** 阿里云盘未授权 → 显式 NeedsReauth，绝不静默。 */
    @Test
    fun `阿里云盘未授权映射为NeedsReauth`(): Unit = runBlocking {
        val id = insertAliyunAccount("aliyun-2")
        val source = newSource(aliyun = FakeAliyunSource(AuthTokenOutcome.NotAuthorized))
        assertThat(source.tokenFor(id)).isEqualTo(TokenOutcome.NeedsReauth)
    }

    /** 阿里云盘源临时故障 → TransientFailure，携带原因，不静默。 */
    @Test
    fun `阿里云盘源故障映射为TransientFailure`(): Unit = runBlocking {
        val id = insertAliyunAccount("aliyun-3")
        val source = newSource(
            aliyun = FakeAliyunSource(AuthTokenOutcome.TransientFailure("站点不可用"))
        )
        assertThat(source.tokenFor(id)).isEqualTo(TokenOutcome.TransientFailure("站点不可用"))
    }

    /** 账号不存在 → AccountNotFound（原第 61 行的硬阻断改为按库内账号 + 注册表分派）。 */
    @Test
    fun `账号不存在返回AccountNotFound`(): Unit = runBlocking {
        val source = newSource()
        assertThat(source.tokenFor("nope")).isEqualTo(TokenOutcome.AccountNotFound)
        assertThat(source.tokenFor("")).isEqualTo(TokenOutcome.AccountNotFound)
    }

    /** 假阿里云盘源：返回可控结果。 */
    private class FakeAliyunSource(private val outcome: AuthTokenOutcome) : CloudAuthSource {
        override val provider: CloudProvider = CloudProvider.ALIYUN
        override val sourceId: String = "fake-aliyun"
        override val priority: Int = 0
        override fun isAuthorized(accountId: String): Boolean = true
        override suspend fun getAccessToken(accountId: String): AuthTokenOutcome = outcome
        override suspend fun refresh(accountId: String): AuthTokenOutcome = outcome
        override suspend fun signOut(accountId: String): Boolean = true
        override fun health(accountId: String, nowMillis: Long): AuthSourceHealth = AuthSourceHealth.Available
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
}
