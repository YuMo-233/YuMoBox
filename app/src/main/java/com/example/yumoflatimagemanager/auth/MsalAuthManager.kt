package com.example.yumoflatimagemanager.auth

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.R
import com.microsoft.identity.client.*
import com.microsoft.identity.client.exception.MsalException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * MSAL Authentication Manager - 处理 Microsoft 身份验证相关操作
 * 使用单例模式确保全局只有一个 MSAL 客户端实例
 */
object MsalAuthManager {
    
    private const val TAG = "MsalAuthManager"
    
    // 作用域 - 根据应用需求调整
    private val SCOPES = arrayOf(
        "User.Read",
        "Files.ReadWrite.All",
        "openid",
        "profile",
        "offline_access"
    )
    
    private var mSingleAccountApp: ISingleAccountPublicClientApplication? = null
    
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
        try {
            // 使用单账户模式初始化 MSAL
            PublicClientApplication.createSingleAccountPublicClientApplication(
                context,
                R.raw.auth_config,
                object : IPublicClientApplication.ISingleAccountApplicationCreatedListener {
                    override fun onCreated(application: ISingleAccountPublicClientApplication) {
                        mSingleAccountApp = application
                        Log.d(TAG, "MSAL 单账户应用实例创建成功")
                    }
                    
                    override fun onError(exception: MsalException) {
                        Log.e(TAG, "MSAL 应用实例创建失败: ${exception.message}")
                        authResultChannel.trySend(AuthResultWrapper.Error(exception))
                    }
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "MSAL 初始化异常: ${e.message}")
            if (e is MsalException) {
                authResultChannel.trySend(AuthResultWrapper.Error(e))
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
        
        // 使用单账户模式的登录方法
        msalClient.signIn(
            activity,
            null, // 额外的登录提示
            SCOPES,
            object : AuthenticationCallback {
                override fun onSuccess(authenticationResult: IAuthenticationResult) {
                    Log.d(TAG, "登录成功: ${authenticationResult.account.username}")
                    authResultChannel.trySend(AuthResultWrapper.Success(authenticationResult))
                }
                
                override fun onError(exception: MsalException) {
                    Log.e(TAG, "登录失败: ${exception.message}")
                    authResultChannel.trySend(AuthResultWrapper.Error(exception))
                }
                
                override fun onCancel() {
                    Log.d(TAG, "登录已取消")
                    authResultChannel.trySend(AuthResultWrapper.Cancelled)
                }
            }
        )
    }
    
    /**
     * 登出
     */
    fun signOut() {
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
        try {
            val currentAccountResult = msalClient.getCurrentAccount()
            callback(currentAccountResult.currentAccount)
        } catch (e: Exception) {
            Log.e(TAG, "获取账户失败: ${e.message}")
            callback(null)
        }
    }
}
