package com.example.yumoflatimagemanager.auth

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.R
import com.microsoft.identity.client.*
import com.microsoft.identity.client.exception.MsalException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * MSAL Authentication Manager - 处理 Microsoft 身份验证相关操作
 * 使用单例模式确保全局只有一个 MSAL 客户端实例
 */
object MsalAuthManager {
    
    private const val TAG = "MsalAuthManager"
    
    // 作用域 - 根据应用需求调整
    // 注意 1：不要手动加 offline_access。MSAL 会自动请求并管理刷新令牌；手动加入时服务器
    //   会以 declined_scope_error 拒绝它（declinedScopes=[offline_access]），连带整次登录失败。
    // 注意 2：不要加 User.ReadBasic.All——它只对组织（工作/学校）账户开放，个人微软账户（MSA）不支持。
    private val SCOPES = arrayOf(
        "User.Read",
        "Files.ReadWrite.All"
    )
    
    private var mSingleAccountApp: ISingleAccountPublicClientApplication? = null

    /**
     * 客户端就绪信号：initialize() 是异步建客户端的，调用方可能在其完成前就来取 token。
     * 完成值为 true（创建成功）/ false（创建失败）。重复 initialize 只会完成一次。
     */
    private val clientReady = CompletableDeferred<Boolean>()

    // 用于监听身份验证结果的通道
    private val authResultChannel = Channel<AuthResultWrapper>(Channel.UNLIMITED)
    val authResultFlow = authResultChannel.receiveAsFlow()
    
    /**
     * 身份验证结果包装类
     */
    sealed class AuthResultWrapper {
        data class Success(val result: IAuthenticationResult) : AuthResultWrapper()
        data class Error(val exception: MsalException) : AuthResultWrapper()
        object Cancelled : AuthResultWrapper()
    }
    
    /**
     * 初始化 MSAL 客户端
     */
    fun initialize(context: Context) {
        // 已初始化过（或正在初始化）就不再重复创建；clientReady 只会完成一次
        if (clientReady.isCompleted || mSingleAccountApp != null) return
        try {
            // 使用单账户模式初始化 MSAL - 从配置文件读取设置
            PublicClientApplication.createSingleAccountPublicClientApplication(
                context,
                R.raw.auth_config,
                object : IPublicClientApplication.ISingleAccountApplicationCreatedListener {
                    override fun onCreated(application: ISingleAccountPublicClientApplication) {
                        mSingleAccountApp = application
                        clientReady.complete(true)
                        Log.d(TAG, "MSAL 单账户应用实例创建成功")
                    }

                    override fun onError(exception: MsalException) {
                        clientReady.complete(false)
                        Log.e(TAG, "MSAL 应用实例创建失败: ${exception.message}")
                        Log.e(TAG, "MSAL 错误代码: ${exception.errorCode}")
                        Log.e(TAG, "MSAL 错误详情: ${exception.toString()}")
                        authResultChannel.trySend(AuthResultWrapper.Error(exception))
                    }
                }
            )
        } catch (e: Exception) {
            clientReady.complete(false)
            Log.e(TAG, "MSAL 初始化异常: ${e.message}")
            Log.e(TAG, "异常详情: ${e.toString()}")
            if (e is MsalException) {
                authResultChannel.trySend(AuthResultWrapper.Error(e))
            }
        }
    }

    /**
     * 等待 MSAL 客户端就绪（冷启动竞态保护）。
     * @return 客户端可用返回 true；超时或创建失败返回 false。不抛异常。
     */
    suspend fun awaitClient(timeoutMs: Long = 5_000): Boolean =
        withTimeoutOrNull(timeoutMs) { clientReady.await() } ?: false

    /** 令牌内存缓存：避免每张图/每个文件都走一遍 MSAL 回调（配置同步几百项 = 几百次回调）。 */
    @Volatile private var cachedToken: String? = null
    @Volatile private var cachedExpiresAt: Long = 0L
    private val tokenMutex = kotlinx.coroutines.sync.Mutex()

    /** 距过期不足此值即视为需刷新（避免临界瞬间拿到已过期令牌）。 */
    private const val TOKEN_REFRESH_MARGIN_MS = 5 * 60 * 1000L

    /** 纯判定：缓存令牌能否复用（便于单测/变异测试锁定 5 分钟提前量）。 */
    internal fun shouldReuse(expiresAtMillis: Long, nowMillis: Long): Boolean =
        expiresAtMillis - nowMillis > TOKEN_REFRESH_MARGIN_MS

    /** 主动让缓存失效（如遇到 401，说明令牌被服务端判无效）。 */
    fun invalidateToken() {
        cachedToken = null
        cachedExpiresAt = 0L
    }

    /**
     * 当前登录账号的稳定标识（MSAL `homeAccountId`，形如 `uid.utid`，账号生命周期内不变）。
     * 在每次成功拿到账户时刷新；登出置 null。**用于媒体同步状态按账号分片**（审查 P0-9）：
     * 绝不能把 A 账号的 deltaLink/缓存相册当成 B 账号的。
     */
    @Volatile private var cachedAccountId: String? = null

    /** 同步读取当前账号 id（供 ConfigManager 在同步上下文选分片；未登录返回 null）。 */
    fun currentAccountIdSync(): String? = cachedAccountId

    /**
     * 记录当前账号 id（若有变化，清空旧账号的 token 缓存避免串号）。
     * 只在账户是"活的登录态"时调用（token 成功 / 账户加载成功）。
     */
    private fun rememberAccount(account: com.microsoft.identity.client.IAccount?) {
        // MSAL 的 IAccount.id 即 homeAccountId（形如 uid.utid），账号生命周期内稳定、跨租户唯一。
        val id = account?.id?.takeIf { it.isNotBlank() } ?: return
        if (cachedAccountId != null && cachedAccountId != id) {
            // 切号：旧 token 属于别的账号，立即失效
            invalidateToken()
        }
        cachedAccountId = id
    }

    /**
     * 静默获取访问令牌的协程版本：把回调式 [acquireTokenSilent] 桥接成 suspend。
     * 客户端未就绪（或等待超时）时直接返回 null。
     *
     * **带内存缓存**：命中（未临近过期）直接返回，省掉每次 2 次 MSAL 异步调用。
     * 用 [tokenMutex] 串行化"未命中→取新"的路径，避免并发协程同时触发 MSAL。
     */
    suspend fun acquireTokenSilentSuspend(): String? {
        cachedToken?.let { t ->
            if (shouldReuse(cachedExpiresAt, System.currentTimeMillis())) return t
        }
        if (!awaitClient()) return null
        return tokenMutex.withLock {
            // 双检：等锁期间可能有别的协程已刷新
            cachedToken?.let { t ->
                if (shouldReuse(cachedExpiresAt, System.currentTimeMillis())) return@withLock t
            }
            suspendCancellableCoroutine<String?> { continuation ->
                acquireTokenSilentInternal { token, expiresAt ->
                    if (token != null) {
                        cachedToken = token
                        cachedExpiresAt = expiresAt
                    }
                    if (continuation.isActive) continuation.resume(token)
                }
            }
        }
    }
    
    /**
     * 登录 - 交互式身份验证
     */
    fun signIn(activity: android.app.Activity) {
        val msalClient = mSingleAccountApp ?: run {
            Log.e(TAG, "MSAL 客户端未初始化")
            return
        }
        
        Log.d(TAG, "开始登录流程")
        Log.d(TAG, "使用的作用域: ${SCOPES.joinToString(", ")}")
        
        try {
            // 使用单账户模式的登录方法
            msalClient.signIn(
                activity,
                null, // 额外的登录提示
                SCOPES,
                object : AuthenticationCallback {
                    override fun onSuccess(authenticationResult: IAuthenticationResult) {
                        rememberAccount(authenticationResult.account)
                        Log.d(TAG, "登录成功: ${authenticationResult.account.username}")
                        Log.d(TAG, "令牌过期时间: ${authenticationResult.expiresOn}")
                        Log.d(TAG, "登录账户: ${authenticationResult.account}")
                        Log.d(TAG, "身份验证结果: ${authenticationResult}")
                        println("MSAL[signIn] 登录成功 account=${authenticationResult.account.username}")
                        authResultChannel.trySend(AuthResultWrapper.Success(authenticationResult))
                    }

                    override fun onError(exception: MsalException) {
                        Log.e(TAG, "登录失败: ${exception.message}")
                        Log.e(TAG, "错误代码: ${exception.errorCode}")
                        Log.e(TAG, "错误详情: ${exception.toString()}")
                        Log.e(TAG, "错误原因: ${exception.cause}")
                        if (exception is com.microsoft.identity.client.exception.MsalDeclinedScopeException) {
                            println("MSAL[signIn] declinedScopes=${exception.declinedScopes} grantedScopes=${exception.grantedScopes}")
                        }
                        println("MSAL[signIn] 失败 code=${exception.errorCode} msg=${exception.message}")
                        authResultChannel.trySend(AuthResultWrapper.Error(exception))
                    }

                    override fun onCancel() {
                        Log.d(TAG, "登录已取消")
                        println("MSAL[signIn] 用户取消")
                        authResultChannel.trySend(AuthResultWrapper.Cancelled)
                    }
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "登录过程中发生异常: ${e.message}")
            Log.e(TAG, "异常详情: ${e.toString()}")
        }
    }
    
    /**
     * 登出
     */
    fun signOut() {
        invalidateToken()
        // 媒体同步状态按账号分片后，**不清分片**（为未来多账号号池保留数据），只清当前账号指针；
        // 未登录读状态时回退到最后活动账号的分片（离线优先），绝不会读到别的账号。
        cachedAccountId = null
        val msalClient = mSingleAccountApp ?: run {
            Log.e(TAG, "MSAL 客户端未初始化")
            return
        }
        
        // 使用单账户模式的登出方法
        msalClient.signOut(object : ISingleAccountPublicClientApplication.SignOutCallback {
            override fun onSignOut() {
                Log.d(TAG, "登出成功")
            }
            
            override fun onError(exception: MsalException) {
                Log.e(TAG, "登出失败: ${exception.message}")
            }
        })
    }
    
    /**
     * 获取当前登录的账户
     */
    fun getCurrentAccount(callback: (IAccount?) -> Unit) {
        val msalClient = mSingleAccountApp ?: run {
            Log.e(TAG, "MSAL 客户端未初始化")
            callback(null)
            return
        }
        
        // 使用单账户模式的获取账户方法 - MSAL 5.x 新 API
        // 必须在后台线程执行
        Thread {
            try {
                val currentAccountResult = msalClient.getCurrentAccount()
                callback(currentAccountResult.currentAccount)
            } catch (e: Exception) {
                Log.e(TAG, "获取账户失败: ${e.message}")
                callback(null)
            }
        }.start()
    }
    
    /**
     * 静默获取访问令牌
     */
    fun acquireTokenSilent(callback: (String?) -> Unit) {
        acquireTokenSilentInternal { token, _ -> callback(token) }
    }

    /**
     * 静默获取令牌的内部实现：除令牌外还回报过期时间（epoch ms，未知则 0），供上层缓存复用。
     */
    fun acquireTokenSilentInternal(callback: (String?, Long) -> Unit) {
        val msalClient = mSingleAccountApp ?: run {
            Log.e(TAG, "MSAL 客户端未初始化")
            callback(null, 0L)
            return
        }

        // MSAL 5.3.1 API: 异步静默获取令牌
        msalClient.getCurrentAccountAsync(object : ISingleAccountPublicClientApplication.CurrentAccountCallback {
            override fun onAccountLoaded(activeAccount: IAccount?) {
                if (activeAccount == null) {
                    Log.e(TAG, "当前没有登录账户")
                    callback(null, 0L)
                    return
                }
                rememberAccount(activeAccount)

                // 使用当前账户静默获取令牌
                // MSAL 5.3.1 API: acquireTokenSilentAsync(Array<String>, String, AuthenticationCallback)
                // 第二个参数是authority，对于单账户应用可以使用account.authority
                msalClient.acquireTokenSilentAsync(
                    SCOPES,
                    activeAccount.authority,
                    object : AuthenticationCallback {
                        override fun onSuccess(authenticationResult: IAuthenticationResult) {
                            Log.d(TAG, "静默获取令牌成功: ${authenticationResult.accessToken.take(20)}...")
                            val exp = authenticationResult.expiresOn?.time ?: 0L
                            callback(authenticationResult.accessToken, exp)
                        }

                        override fun onError(exception: MsalException) {
                            Log.e(TAG, "静默获取令牌失败: ${exception.message}")
                            Log.e(TAG, "MSAL 错误代码: ${exception.errorCode}")
                            Log.e(TAG, "MSAL 错误详情: ${exception.toString()}")
                            callback(null, 0L)
                        }

                        override fun onCancel() {
                            Log.e(TAG, "静默获取令牌被取消")
                            callback(null, 0L)
                        }
                    }
                )
            }

            override fun onAccountChanged(previousAccount: IAccount?, currentAccount: IAccount?) {
                Log.d(TAG, "账户已更改，重新尝试获取令牌")
                onAccountLoaded(currentAccount)
            }

            override fun onError(exception: MsalException) {
                Log.e(TAG, "获取当前账户失败: ${exception.message}")
                callback(null, 0L)
            }
        })
    }
}
