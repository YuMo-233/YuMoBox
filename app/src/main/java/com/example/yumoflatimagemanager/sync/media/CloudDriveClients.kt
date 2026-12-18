package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.auth.TokenOutcome
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting

/** 按 [CloudProvider] 选具体云盘客户端（阶段 4a：仅分发，不改任何调用点）。 */
object CloudDriveClients {
    /** 旧单账号（库里还没有账号行）走默认 MSAL 令牌的占位账号 id，不写入库。 */
    internal const val LEGACY_ACCOUNT_ID = "legacy-onedrive"

    fun forProvider(
        provider: CloudProvider,
        accountId: String,
        tokenSource: CloudDriveTokenSource = DefaultCloudDriveTokenSource
    ): CloudDriveClient = when (provider) {
        CloudProvider.ONEDRIVE -> OneDriveCloudDriveClient(accountId, tokenSource)
        CloudProvider.ALIYUN -> AliyunCloudDriveClient(accountId = accountId, tokenSource = tokenSource)
    }

    /**
     * 按归属账号取客户端：provider/accountId 来自 CloudStore + CloudAccountRouting。
     * accountId=null 时先落到默认 OneDrive 账号；库里完全没有账号行才走旧单账号 MSAL。
     */
    fun forAccount(
        accountId: String?,
        context: Context = AppApplication.appContext
    ): CloudDriveClient {
        val resolved = accountId?.takeIf { it.isNotBlank() }
            ?: CloudAccountRouting.defaultOneDriveAccountId(context)
            ?: return forProvider(CloudProvider.ONEDRIVE, LEGACY_ACCOUNT_ID, LegacyOneDriveTokenSource)
        val provider = CloudAccountRouting.providerOf(resolved, context) ?: CloudProvider.ONEDRIVE
        return forProvider(provider, resolved)
    }

    /** 已知当前令牌时取客户端（保留 SyncEngine/mover 的显式令牌与 401 重试语义）。 */
    internal fun forAccountWithToken(
        accountId: String?,
        token: String,
        context: Context = AppApplication.appContext
    ): CloudDriveClient {
        val resolved = accountId?.takeIf { it.isNotBlank() }
        val provider = if (resolved == null) CloudProvider.ONEDRIVE
        else CloudAccountRouting.providerOf(resolved, context) ?: CloudProvider.ONEDRIVE
        return forProvider(
            provider,
            resolved ?: LEGACY_ACCOUNT_ID,
            StaticTokenSource(token)
        )
    }
}

/** 旧单账号（库里无账号行）令牌桥接：行为与阶段 4b 的兼容路径一致。 */
internal object LegacyOneDriveTokenSource : CloudDriveTokenSource {
    override suspend fun accessToken(accountId: String): TokenOutcome {
        val token = MsalAuthManager.acquireTokenSilentSuspend()
        return if (token != null) TokenOutcome.Success(token) else TokenOutcome.NeedsReauth
    }

    override suspend fun refreshAccessToken(accountId: String, provider: CloudProvider): TokenOutcome =
        TokenOutcome.TransientFailure("旧单账号模式不支持刷新")
}

/** 显式令牌桥接：用于已拿到令牌且自行处理 401 重试的旧链路，不另存令牌。 */
private class StaticTokenSource(private val token: String) : CloudDriveTokenSource {
    override suspend fun accessToken(accountId: String): TokenOutcome = TokenOutcome.Success(token)

    override suspend fun refreshAccessToken(accountId: String, provider: CloudProvider): TokenOutcome =
        TokenOutcome.TransientFailure("显式令牌链路不支持自动刷新")
}
