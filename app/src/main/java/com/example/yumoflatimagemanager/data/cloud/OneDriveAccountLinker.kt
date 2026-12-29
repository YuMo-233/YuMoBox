package com.example.yumoflatimagemanager.data.cloud

import android.content.Context
import com.example.yumoflatimagemanager.auth.OneDriveAccount
import com.example.yumoflatimagemanager.auth.OneDriveAccountSession
import com.example.yumoflatimagemanager.auth.OneDriveTokenResult
import java.security.MessageDigest

/**
 * 登录态 ↔ `cloud_accounts` 的联动（Item 377 阶段 2a，ADR 0057「数据模型」）。
 *
 * 职责只有一件：把 MSAL 上真实存在的账号会话，映射成 `cloud_accounts` 的一行。
 * 写库一律走 [CloudStore] 的方法，这里不拼 SQL。
 *
 * 四条规则：
 * - 登录成功 → 该 providerAccountId 的行存在则刷新为 ACTIVE；否则认领迁移器遗留的临时行；
 *   再否则新建一行。**认领与刷新都幂等**（跑两遍结果一致，不重复插行）。
 * - 登出 → 该行置 REMOVED（**不删行**，落点/相册历史要留着）。
 * - 静默刷新失败且需重新授权 → 该行置 NEEDS_REAUTH（不删行，重新登录可捞回）。
 * - 临时失败（网络等）→ 不动状态，别把账号误判成要重新登录。
 *
 * 带 [Context] 的 `linkXxx` 是给 Android 侧的薄封装：事件频率很低（登录/登出/需重授权），
 * 每次开一个 [CloudStore] 并关闭，不持有长连接。
 */
object OneDriveAccountLinker {

    /** authRef：这条账号的凭据在哪（MSAL 令牌缓存），不存令牌本身。 */
    const val AUTH_REF_MSAL = "msal"

    // ==================== 纯逻辑（单测直接打这里） ==================== //

    /**
     * 登录成功后对齐单账号：写库 + 刷新资料，返回该账号在库里的行 id（homeAccountId 为空返回 null）。
     * 幂等：同一账号重复调用只会刷新同一行。
     */
    fun onSignedIn(
        store: CloudStore,
        account: OneDriveAccount,
        now: Long = System.currentTimeMillis()
    ): String? {
        if (account.homeAccountId.isBlank()) return null
        return upsertActive(store, account, now)
    }

    /** 登出：该行置 REMOVED，保留行与落点历史。库里没有该账号的行时什么都不做。 */
    fun onSignedOut(store: CloudStore, homeAccountId: String) {
        if (homeAccountId.isBlank()) return
        val row = store.accountByProvider(CloudProvider.ONEDRIVE, homeAccountId) ?: return
        store.updateAccountStatus(row.id, CloudAccountStatus.REMOVED)
    }

    /** 令牌需重新授权：该行置 NEEDS_REAUTH，保留账号。 */
    fun onTokenNeedsReauth(store: CloudStore, homeAccountId: String) {
        if (homeAccountId.isBlank()) return
        val row = store.accountByProvider(CloudProvider.ONEDRIVE, homeAccountId) ?: return
        store.updateAccountStatus(row.id, CloudAccountStatus.NEEDS_REAUTH)
    }

    /**
     * 按账号取令牌，并把失败**同时**落到账号状态上：
     * NeedsReauth → 该行 NEEDS_REAUTH；Success / TransientFailure 不改状态。
     */
    suspend fun acquireToken(
        session: OneDriveAccountSession,
        store: CloudStore,
        homeAccountId: String
    ): OneDriveTokenResult {
        val result = session.acquireTokenSilentFor(homeAccountId)
        if (result is OneDriveTokenResult.NeedsReauth) onTokenNeedsReauth(store, homeAccountId)
        return result
    }

    /**
     * 全量对齐：列举 MSAL 上所有已登录账号，逐个 upsert 成 ACTIVE。
     * 幂等——重复调用只会刷新同一批行，不新增。返回对齐后的行 id 列表（按列举顺序）。
     */
    fun syncSignedInAccounts(
        store: CloudStore,
        accounts: List<OneDriveAccount>,
        now: Long = System.currentTimeMillis()
    ): List<String> = accounts.mapNotNull { account ->
        if (account.homeAccountId.isBlank()) null else upsertActive(store, account, now)
    }

    /** 该账号在库里的行 id（未落库返回 null）。 */
    fun linkedAccountId(store: CloudStore, homeAccountId: String): String? =
        store.accountByProvider(CloudProvider.ONEDRIVE, homeAccountId)?.id

    // ==================== Android 侧薄封装（事件级写入） ==================== //

    /** 登录成功（或令牌成功刷到账号）后调用：落 ACTIVE 行。 */
    fun linkSignedIn(context: Context, account: OneDriveAccount) = withStore(context) { store ->
        onSignedIn(store, account)
    }

    /** 登出后调用：该行置 REMOVED（不删行）。 */
    fun linkSignedOut(context: Context, homeAccountId: String) = withStore(context) { store ->
        onSignedOut(store, homeAccountId)
    }

    /** 静默刷新失败且需重新授权后调用：该行置 NEEDS_REAUTH。 */
    fun linkNeedsReauth(context: Context, homeAccountId: String) = withStore(context) { store ->
        onTokenNeedsReauth(store, homeAccountId)
    }

    private inline fun <T> withStore(context: Context, block: (CloudStore) -> T): T? =
        runCatching {
            val store = CloudStore(context)
            try {
                block(store)
            } finally {
                store.close()
            }
        }.onFailure { android.util.Log.w("OneDriveAccountLinker", "账号联动写库失败: ${it.message}") }.getOrNull()

    /**
     * 落库核心：已存在（同 providerAccountId）→ 刷新资料 + ACTIVE；
     * 否则先认领遗留临时行（providerAccountId 为空的 OneDrive 行），再否则新建。
     */
    private fun upsertActive(store: CloudStore, account: OneDriveAccount, now: Long): String {
        val displayName = account.displayName.ifBlank { account.username.ifBlank { "OneDrive" } }
        val email = account.username.ifBlank { null }

        // fresh = 这一行是这次登录才建/认领的；只有新账号才可能自动当主账号，
        // 避免「主账号登出后 App 重启把别的旧账号悄悄提成主账号」。
        var fresh = false
        val id = store.accountByProvider(CloudProvider.ONEDRIVE, account.homeAccountId)?.let { existing ->
            store.updateAccountProfile(existing.id, displayName, email)
            if (existing.status != CloudAccountStatus.ACTIVE) {
                store.updateAccountStatus(existing.id, CloudAccountStatus.ACTIVE)
            }
            existing.id
        } ?: run {
            // 旧账号认领：迁移器在未登录时建的临时行（provider_account_id 为空），补 id 并转 ACTIVE。
            // 认领后 provider_account_id 不再为空，所以再跑一遍走上面的分支 —— 天然幂等。
            store.claimableOneDriveAccount()?.let { legacy ->
                store.updateAccountIdentity(legacy.id, account.homeAccountId, CloudAccountStatus.ACTIVE)
                store.updateAccountProfile(legacy.id, displayName, email)
                fresh = true
                legacy.id
            } ?: run {
                val newId = "od_" + shortHash(account.homeAccountId)
                store.insertAccount(
                    CloudAccount(
                        id = newId,
                        provider = CloudProvider.ONEDRIVE,
                        providerAccountId = account.homeAccountId,
                        displayName = displayName,
                        emailOrPhone = email,
                        authRef = AUTH_REF_MSAL,
                        status = CloudAccountStatus.ACTIVE,
                        createdAt = now
                    )
                )
                fresh = true
                newId
            }
        }
        // ADR 0060 D3/D4：库里还没有主账号时，这次新登录的微软账号自动成为主账号
        //（配置同步的唯一绑定点）；之后的小号只作普通落点，不抢主账号位。
        if (fresh && store.primaryAccount() == null) store.setPrimaryAccount(id)
        return id
    }

    private fun shortHash(text: String, length: Int = 12): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(length)
    }
}
