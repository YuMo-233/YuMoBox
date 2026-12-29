package com.example.yumoflatimagemanager.auth

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.data.cloud.OneDriveAccountLinker
import com.microsoft.identity.client.*
import com.microsoft.identity.client.exception.MsalException
import com.microsoft.identity.client.exception.MsalUiRequiredException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * MSAL 认证管理器（多账号，ADR 0057 / Item 377 阶段 2a）。
 *
 * 与阶段 1 之前的差别：底层从 `ISingleAccountPublicClientApplication` 换成
 * `IMultipleAccountPublicClientApplication`，因此可以同时登录多个微软账号，并按账号登出/取令牌。
 * 对外保留原有单账号入口（[signIn] / [signOut] / [getCurrentAccount] / [acquireTokenSilent]），
 * 它们一律作用在**默认账号**上——默认账号只用于"预选"，不改变任何既有行为。
 *
 * 登录态变化会同步到 `cloud_accounts` 表（见 [OneDriveAccountLinker]）：
 * 登录成功 → ACTIVE（并认领迁移器遗留的临时行），登出 → REMOVED，静默刷新需重新授权 → NEEDS_REAUTH。
 */
object MsalAuthManager : OneDriveAccountSession {

    private const val TAG = "MsalAuthManager"

    // 作用域 - 根据应用需求调整
    // 注意 1：不要手动加 offline_access。MSAL 会自动请求并管理刷新令牌；手动加入时服务器
    //   会以 declined_scope_error 拒绝它（declinedScopes=[offline_access]），连带整次登录失败。
    // 注意 2：不要加 User.ReadBasic.All——它只对组织（工作/学校）账户开放，个人微软账户（MSA）不支持。
    private val SCOPES = arrayOf(
        "User.Read",
        "Files.ReadWrite.All"
    )

    private var mMultiAccountApp: IMultipleAccountPublicClientApplication? = null

    /** initialize() 传进来的应用上下文：账号落库（[OneDriveAccountLinker]）要用，持有 applicationContext 不会泄漏。 */
    @Volatile private var appContext: Context? = null

    /** 账号落库跑在 IO 线程：回调本身在主线程，不能在里面做 SQLite 写。 */
    private val linkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 客户端就绪信号：initialize() 是异步建客户端的，调用方可能在其完成前就来取 token。
     * 完成值为 true（创建成功）/ false（创建失败）。重复 initialize 只会完成一次。
     */
    private val clientReady = CompletableDeferred<Boolean>()

    // 用于监听身份验证结果的通道
    // 广播式：登录结果要同时被「账户与同步」和「云盘中心」看到（Channel 只有一个消费者会拿到事件），
    // 所以用 SharedFlow 让每个订阅者都收到同一次结果。
    private val authResultBus = MutableSharedFlow<AuthResultWrapper>(replay = 0, extraBufferCapacity = 16)
    val authResultFlow = authResultBus.asSharedFlow()

    /**
     * 身份验证结果包装类
     */
    sealed class AuthResultWrapper {
        data class Success(val result: IAuthenticationResult) : AuthResultWrapper()
        data class Error(val exception: MsalException) : AuthResultWrapper()
        object Cancelled : AuthResultWrapper()
    }

    /**
     * 初始化 MSAL 客户端（多账号模式）。
     * 注意：`auth_config.json` 的 `account_mode` 必须同为 MULTIPLE，否则 MSAL 建客户端时直接报错。
     */
    fun initialize(context: Context) {
        // 已初始化过（或正在初始化）就不再重复创建；clientReady 只会完成一次
        if (clientReady.isCompleted || mMultiAccountApp != null) return
        appContext = context.applicationContext
        try {
            PublicClientApplication.createMultipleAccountPublicClientApplication(
                context,
                R.raw.auth_config,
                object : IPublicClientApplication.IMultipleAccountApplicationCreatedListener {
                    override fun onCreated(application: IMultipleAccountPublicClientApplication) {
                        mMultiAccountApp = application
                        clientReady.complete(true)
                        Log.d(TAG, "MSAL 多账号应用实例创建成功")
                    }

                    override fun onError(exception: MsalException) {
                        clientReady.complete(false)
                        Log.e(TAG, "MSAL 应用实例创建失败: ${exception.message}")
                        Log.e(TAG, "MSAL 错误代码: ${exception.errorCode}")
                        Log.e(TAG, "MSAL 错误详情: ${exception.toString()}")
                        authResultBus.tryEmit(AuthResultWrapper.Error(exception))
                    }
                }
            )
        } catch (e: Exception) {
            clientReady.complete(false)
            Log.e(TAG, "MSAL 初始化异常: ${e.message}")
            Log.e(TAG, "异常详情: ${e.toString()}")
            if (e is MsalException) {
                authResultBus.tryEmit(AuthResultWrapper.Error(e))
            }
        }
    }

    /**
     * 等待 MSAL 客户端就绪（冷启动竞态保护）。
     * @return 客户端可用返回 true；超时或创建失败返回 false。不抛异常。
     */
    suspend fun awaitClient(timeoutMs: Long = 5_000): Boolean =
        withTimeoutOrNull(timeoutMs) { clientReady.await() } ?: false

    /** 距过期不足此值即视为需刷新（避免临界瞬间拿到已过期令牌）。 */
    private const val TOKEN_REFRESH_MARGIN_MS = 5 * 60 * 1000L

    /** 纯判定：缓存令牌能否复用（便于单测/变异测试锁定 5 分钟提前量）。 */
    internal fun shouldReuse(expiresAtMillis: Long, nowMillis: Long): Boolean =
        expiresAtMillis - nowMillis > TOKEN_REFRESH_MARGIN_MS

    /**
     * 纯判定：这个 MSAL 错误码是否意味着"必须重新交互授权"。
     * 只有这类错误才把账号标成 NEEDS_REAUTH；网络/服务端临时故障不能把用户踢成需要重新登录。
     */
    internal fun isReauthRequired(errorCode: String?): Boolean = when (errorCode?.trim()?.lowercase()) {
        "invalid_grant",
        "interaction_required",
        "consent_required",
        "login_required",
        "no_account_found",
        "no_tokens_found",
        "user_null" -> true
        else -> false
    }

    /** 单个账号的令牌缓存条目。 */
    private data class CachedToken(val accessToken: String, val expiresAtMillis: Long)

    /**
     * 令牌内存缓存，**按账号**分桶：多账号下绝不能把 A 账号的令牌给 B 用。
     * 键是 MSAL `homeAccountId`。
     */
    private val tokenCache = ConcurrentHashMap<String, CachedToken>()
    private val tokenMutex = Mutex()

    /** 主动让缓存失效（如遇到 401，说明令牌被服务端判无效）。不传账号则清空全部。 */
    fun invalidateToken(homeAccountId: String? = null) {
        if (homeAccountId == null) tokenCache.clear() else tokenCache.remove(homeAccountId)
    }

    /**
     * **默认账号**的稳定标识（MSAL `homeAccountId`，形如 `uid.utid`，账号生命周期内不变）。
     * 阶段 2a 之前这里是"当前唯一账号"；多账号后它只表示"默认选哪个"，用于预选与
     * 兼容既有单账号调用点。**媒体同步状态仍按它分片**（审查 P0-9）：
     * 绝不能把 A 账号的 deltaLink/缓存相册当成 B 账号的。
     */
    @Volatile private var defaultAccountId: String? = null

    /** 同步读取默认账号 id（供 ConfigManager 在同步上下文选分片；未登录返回 null）。 */
    fun defaultAccountIdSync(): String? = defaultAccountId

    /**
     * 记录默认账号（若有变化，清空旧账号的令牌缓存避免串号）。
     * 只在账户是"活的登录态"时调用（token 成功 / 账户加载成功）。
     */
    private fun rememberAccount(account: IAccount?) {
        // MSAL 的 IAccount.id 即 homeAccountId（形如 uid.utid），账号生命周期内稳定、跨租户唯一。
        val id = account?.id?.takeIf { it.isNotBlank() } ?: return
        if (defaultAccountId != null && defaultAccountId != id) {
            // 切号：旧 token 属于别的账号，立即失效
            invalidateToken()
        }
        defaultAccountId = id
    }

    // ==================== 多账号能力（OneDriveAccountSession） ==================== //

    /** 列举当前所有已登录账号；客户端未就绪或读取失败返回空表（不抛异常）。 */
    override suspend fun listSignedInAccounts(): List<OneDriveAccount> {
        if (!awaitClient()) return emptyList()
        val client = mMultiAccountApp ?: return emptyList()
        return withContext(Dispatchers.IO) {
            try {
                client.getAccounts().map { it.toOneDriveAccount() }
            } catch (e: MsalException) {
                Log.e(TAG, "列举已登录账号失败: ${e.message} code=${e.errorCode}")
                emptyList()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                emptyList()
            }
        }
    }

    /**
     * 指定账号静默取访问令牌（带内存缓存 + 静默刷新）。
     * 需重新授权返回 [OneDriveTokenResult.NeedsReauth]，临时故障返回
     * [OneDriveTokenResult.TransientFailure]，**任何情况都不抛异常**。
     */
    override suspend fun acquireTokenSilentFor(homeAccountId: String): OneDriveTokenResult {
        if (homeAccountId.isBlank()) return OneDriveTokenResult.TransientFailure("empty_account_id")
        tokenCache[homeAccountId]?.let { cached ->
            if (shouldReuse(cached.expiresAtMillis, System.currentTimeMillis())) {
                return OneDriveTokenResult.Success(cached.accessToken, cached.expiresAtMillis)
            }
        }
        if (!awaitClient()) return OneDriveTokenResult.TransientFailure("client_not_ready")
        val client = mMultiAccountApp ?: return OneDriveTokenResult.TransientFailure("client_not_ready")

        return tokenMutex.withLock {
            // 双检：等锁期间可能有别的协程已刷新
            tokenCache[homeAccountId]?.let { cached ->
                if (shouldReuse(cached.expiresAtMillis, System.currentTimeMillis())) {
                    return@withLock OneDriveTokenResult.Success(cached.accessToken, cached.expiresAtMillis)
                }
            }
            withContext(Dispatchers.IO) {
                try {
                    val account = client.getAccount(homeAccountId)
                        ?: return@withContext needsReauth(homeAccountId, "account_not_found")
                    val builder = AcquireTokenSilentParameters.Builder()
                        .withScopes(SCOPES.toList())
                        .forAccount(account)
                    account.authority?.takeIf { it.isNotBlank() }?.let { builder.fromAuthority(it) }
                    val result = client.acquireTokenSilent(builder.build())
                    val expiresAt = result.expiresOn?.time ?: 0L
                    tokenCache[homeAccountId] = CachedToken(result.accessToken, expiresAt)
                    if (defaultAccountId == null) defaultAccountId = homeAccountId
                    Log.d(TAG, "账号 $homeAccountId 静默取令牌成功")
                    OneDriveTokenResult.Success(result.accessToken, expiresAt)
                } catch (e: MsalUiRequiredException) {
                    Log.w(TAG, "账号 $homeAccountId 需重新授权: ${e.errorCode} ${e.message}")
                    needsReauth(homeAccountId, e.errorCode)
                } catch (e: MsalException) {
                    Log.e(TAG, "账号 $homeAccountId 静默取令牌失败: ${e.errorCode} ${e.message}")
                    if (isReauthRequired(e.errorCode)) {
                        needsReauth(homeAccountId, e.errorCode)
                    } else {
                        OneDriveTokenResult.TransientFailure(e.errorCode ?: "msal_error")
                    }
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    OneDriveTokenResult.TransientFailure("interrupted")
                } catch (e: Exception) {
                    Log.e(TAG, "账号 $homeAccountId 取令牌异常: ${e.message}")
                    OneDriveTokenResult.TransientFailure(e.message ?: "unknown")
                }
            }
        }
    }

    /** 只登出指定账号（其它账号不受影响）。成功登出返回 true。 */
    override suspend fun signOutAccount(homeAccountId: String): Boolean {
        if (homeAccountId.isBlank()) return false
        val client = mMultiAccountApp ?: run {
            Log.e(TAG, "MSAL 客户端未初始化")
            return false
        }
        val removed = withContext(Dispatchers.IO) {
            try {
                val account = client.getAccount(homeAccountId) ?: return@withContext false
                client.removeAccount(account)
            } catch (e: MsalException) {
                Log.e(TAG, "登出账号 $homeAccountId 失败: ${e.errorCode} ${e.message}")
                false
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        }
        if (removed) {
            tokenCache.remove(homeAccountId)
            CloudTokenSource.invalidateByHomeAccountId(homeAccountId)
            if (defaultAccountId == homeAccountId) defaultAccountId = null
            Log.d(TAG, "账号 $homeAccountId 已登出")
            linkSignedOut(homeAccountId)
        }
        return removed
    }

    // ==================== 兼容既有单账号调用点（一律作用在默认账号） ==================== //

    /**
     * 静默获取访问令牌的协程版本：默认账号 → 令牌；无默认账号时退化为列举到的第一个账号。
     * 客户端未就绪（或等待超时）时直接返回 null。
     *
     * **带内存缓存**：[acquireTokenSilentFor] 内部按账号命中缓存，省掉每次 2 次 MSAL 异步调用。
     */
    suspend fun acquireTokenSilentSuspend(): String? {
        val accountId = resolveDefaultAccountId() ?: return null
        return when (val result = acquireTokenSilentFor(accountId)) {
            is OneDriveTokenResult.Success -> result.accessToken
            else -> null
        }
    }

    /**
     * 交互式登录（新增/切换账号）：用 `SELECT_ACCOUNT` 让用户在微软账号选择页里挑账号或"使用其他账号"。
     * 多账号模式下这是唯一的交互入口；登录成功后新账号成为默认账号。
     */
    fun signIn(activity: android.app.Activity) {
        val msalClient = mMultiAccountApp ?: run {
            Log.e(TAG, "MSAL 客户端未初始化")
            return
        }

        msalClient.acquireToken(
            AcquireTokenParameters.Builder()
                .startAuthorizationFromActivity(activity)
                .withScopes(SCOPES.toList())
                .withPrompt(Prompt.SELECT_ACCOUNT)
                .withCallback(object : AuthenticationCallback {
                    override fun onSuccess(authenticationResult: IAuthenticationResult) {
                        Log.d(TAG, "登录成功: ${authenticationResult.account.username}")
                        val account = authenticationResult.account
                        rememberAccount(account)
                        val exp = authenticationResult.expiresOn?.time ?: 0L
                        account?.id?.let { id ->
                            tokenCache[id] = CachedToken(authenticationResult.accessToken, exp)
                            CloudTokenSource.invalidateByHomeAccountId(id)
                            linkSignedIn(account)
                        }
                        authResultBus.tryEmit(AuthResultWrapper.Success(authenticationResult))
                    }

                    override fun onError(exception: MsalException) {
                        Log.e(TAG, "登录失败: ${exception.message}")
                        Log.e(TAG, "MSAL 错误代码: ${exception.errorCode}")
                        authResultBus.tryEmit(AuthResultWrapper.Error(exception))
                    }

                    override fun onCancel() {
                        Log.d(TAG, "用户取消登录")
                        authResultBus.tryEmit(AuthResultWrapper.Cancelled)
                    }
                })
                .build()
        )
    }

    /**
     * 登出**默认账号**（保留既有单账号调用点的语义；多账号下要登出指定账号用 [signOutAccount]）。
     * 登出后默认账号置空，该账号的 cloud_accounts 行置 REMOVED。
     */
    fun signOut() {
        val target = defaultAccountId
        // 先同步清指针：UI 登出后立刻读 defaultAccountIdSync() 必须是 null（不能等异步 removeAccount）。
        // 媒体同步状态按账号分片后**不清分片**（为未来多账号号池保留数据），只清默认账号指针。
        defaultAccountId = null
        if (target == null) {
            Log.w(TAG, "没有默认账号可登出")
            return
        }
        invalidateToken(target)
        linkScope.launch {
            // 多账号模式下必须按账号 removeAccount，不能整包 signOut（那会把别的账号一起踢掉）。
            if (!signOutAccount(target)) {
                Log.w(TAG, "登出默认账号失败（可能已失效）: $target")
                linkSignedOut(target)
            }
        }
    }

    /**
     * 读取**默认账号**（兼容既有单账号调用点）。
     * 多账号下列举 + 按默认账号挑选；默认账号不在列表里就取第一个（并把它记为默认）。
     */
    fun getCurrentAccount(callback: (IAccount?) -> Unit) {
        val msalClient = mMultiAccountApp ?: run {
            Log.e(TAG, "MSAL 客户端未初始化")
            callback(null)
            return
        }
        // MSAL 的同步账号 API 不允许在主线程调用
        Thread {
            try {
                val accounts = msalClient.getAccounts()
                val preferred = accounts.firstOrNull { it.id == defaultAccountId } ?: accounts.firstOrNull()
                if (preferred != null) rememberAccount(preferred)
                callback(preferred)
            } catch (e: MsalException) {
                Log.e(TAG, "获取账户失败: ${e.message}")
                callback(null)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                callback(null)
            }
        }.start()
    }

    /** 静默获取访问令牌（默认账号）。 */
    fun acquireTokenSilent(callback: (String?) -> Unit) {
        acquireTokenSilentInternal { token, _ -> callback(token) }
    }

    /**
     * 静默获取令牌（默认账号）：除令牌外还回报过期时间（epoch ms，未知则 0），供上层缓存复用。
     * 走 [acquireTokenSilentFor]，因此同样按账号缓存、失败不抛异常。
     */
    fun acquireTokenSilentInternal(callback: (String?, Long) -> Unit) {
        linkScope.launch {
            val accountId = resolveDefaultAccountId()
            if (accountId == null) {
                Log.e(TAG, "当前没有登录账户")
                callback(null, 0L)
                return@launch
            }
            when (val result = acquireTokenSilentFor(accountId)) {
                is OneDriveTokenResult.Success -> callback(result.accessToken, result.expiresAtMillis)
                else -> callback(null, 0L)
            }
        }
    }

    /** 默认账号 id：优先取记录的默认账号，否则列举第一个可用账号（并把它记为默认）。 */
    private suspend fun resolveDefaultAccountId(): String? {
        defaultAccountId?.let { return it }
        if (!awaitClient()) return null
        val client = mMultiAccountApp ?: return null
        val first = withContext(Dispatchers.IO) {
            try {
                client.getAccounts().firstOrNull()
            } catch (e: MsalException) {
                Log.e(TAG, "列举账号失败: ${e.message}")
                null
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                null
            }
        } ?: return null
        rememberAccount(first)
        return first.id
    }

    /** MSAL 账号 → 与 MSAL 无关的纯数据模型（供 data 层落库，避免 MSAL 类型泄漏）。 */
    private fun IAccount.toOneDriveAccount(): OneDriveAccount {
        val claims: Map<String, *> = this.claims ?: emptyMap<String, Any?>()
        val displayName = (claims["name"] as? String)
            ?: (claims["given_name"] as? String)
            ?: username.orEmpty()
        return OneDriveAccount(
            homeAccountId = id,
            username = username.orEmpty(),
            displayName = displayName
        )
    }

    // ==================== 登录态 → cloud_accounts 落库 ==================== //

    /** 登录成功：写入/更新 cloud_accounts（并认领迁移器遗留的临时行）。落库失败只记日志，不影响登录。 */
    private fun linkSignedIn(account: IAccount?) {
        val ctx = appContext ?: return
        val data = account?.toOneDriveAccount() ?: return
        linkScope.launch {
            runCatching {
                OneDriveAccountLinker.linkSignedIn(ctx, data)
            }.onFailure { Log.e(TAG, "登录态落库失败: ${it.message}") }
        }
    }

    /** 登出：该账号的行置 REMOVED（不删行，保留落点历史）。 */
    private fun linkSignedOut(homeAccountId: String) {
        val ctx = appContext ?: return
        linkScope.launch {
            runCatching {
                OneDriveAccountLinker.linkSignedOut(ctx, homeAccountId)
            }.onFailure { Log.e(TAG, "登出态落库失败: ${it.message}") }
        }
    }

    /** 静默刷新需重新授权：该账号的行置 NEEDS_REAUTH，并清掉它的令牌缓存。 */
    private fun needsReauth(homeAccountId: String, errorCode: String?): OneDriveTokenResult {
        tokenCache.remove(homeAccountId)
        CloudTokenSource.invalidateByHomeAccountId(homeAccountId)
        val ctx = appContext
        if (ctx != null) {
            linkScope.launch {
                runCatching {
                    OneDriveAccountLinker.linkNeedsReauth(ctx, homeAccountId)
                }.onFailure { Log.e(TAG, "NEEDS_REAUTH 落库失败: ${it.message}") }
            }
        }
        Log.w(TAG, "账号 $homeAccountId 需要重新授权（${errorCode ?: "unknown"}）")
        return OneDriveTokenResult.NeedsReauth
    }
}
