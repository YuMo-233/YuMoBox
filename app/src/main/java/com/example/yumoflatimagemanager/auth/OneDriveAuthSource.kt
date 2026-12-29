package com.example.yumoflatimagemanager.auth

import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.data.cloud.OneDriveAccountLinker

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * OneDrive 授权源（MSAL 自管令牌，Item 388）。
 *
 * 复用既有 [OneDriveAccountLinker.acquireToken] 路径，**不改变 OneDrive 现有 MSAL 行为**：
 * 只把 OneDrive 令牌结果统一成 [AuthTokenOutcome]，交给 [CloudTokenSource] 按 provider 分派。
 * NeedsReauth 由 Linker 写库，TransientFailure 不改账号状态。
 */
class OneDriveAuthSource(
    private val openStore: () -> CloudStore,
    private val session: OneDriveAccountSession,
) : CloudAuthSource {

    private val mutex = Mutex()

    override val provider: CloudProvider = CloudProvider.ONEDRIVE
    override val sourceId: String = "onedrive-msal"
    override val priority: Int = 10

    override fun isAuthorized(accountId: String): Boolean = mutex.withLock {
        val store = openStore()
        return try {
            val account = store.accountById(accountId) ?: return false
            account.provider == CloudProvider.ONEDRIVE && account.providerAccountId.isNotBlank()
        } finally {
            runCatching { store.close() }
        }
    }

    override suspend fun getAccessToken(accountId: String): AuthTokenOutcome = mutex.withLock {
        val store = openStore()
        return try {
            val account = store.accountById(accountId)
            if (account == null || account.provider != CloudProvider.ONEDRIVE) {
                return AuthTokenOutcome.NotAuthorized
            }
            val homeAccountId = account.providerAccountId
            if (homeAccountId.isBlank()) return AuthTokenOutcome.NotAuthorized
            when (val result = OneDriveAccountLinker.acquireToken(session, store, homeAccountId)) {
                is OneDriveTokenResult.Success ->
                    AuthTokenOutcome.Success(result.accessToken, result.expiresAtMillis)
                OneDriveTokenResult.NeedsReauth -> AuthTokenOutcome.NeedsReauth
                is OneDriveTokenResult.TransientFailure ->
                    AuthTokenOutcome.TransientFailure(result.reason)
            }
        } finally {
            runCatching { store.close() }
        }
    }

    override suspend fun refresh(accountId: String): AuthTokenOutcome = getAccessToken(accountId)

    override suspend fun signOut(accountId: String): Boolean {
        // OneDrive 登出由 MSAL 会话与 Linker 管理；本源无自持令牌，直接返回成功。
        return true
    }

    override fun health(accountId: String, nowMillis: Long): AuthSourceHealth = AuthSourceHealth.Available
}