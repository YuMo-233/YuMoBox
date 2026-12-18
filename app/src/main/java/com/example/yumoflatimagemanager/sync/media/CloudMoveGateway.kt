package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting

/** 单次云端调用的结果：只保留「成没成 + 码/消息」。 */
internal data class CloudCallResult(val ok: Boolean, val code: Int = 0, val message: String = "") {
    companion object {
        fun of(r: CloudDriveResult<*>): CloudCallResult = when (r) {
            is CloudDriveResult.Ok -> CloudCallResult(true)
            is CloudDriveResult.Err -> CloudCallResult(false, r.error.httpCode(), r.error.describe())
        }
    }
}

/**
 * 云端侧的**可注入缝**：生产实现走 [CloudDriveClient]，测试注入假桩。
 *
 * 为什么必须有这层缝：「移动必须删源」只有在能断言「delete 被调用**恰好 1 次**、参数是源 remoteId」
 * 的时候才防得住回归；直接静态调用 GraphClientManager 时，删源那步被注释/被分支跳过，测试照样全绿。
 */
internal interface CloudMoveGateway {
    suspend fun acquireToken(): String?
    suspend fun ensureAlbumFolder(token: String, albumName: String): String?
    suspend fun moveItem(token: String, remoteId: String, targetFolderId: String, newName: String?): CloudCallResult
    suspend fun deleteItem(token: String, remoteId: String): CloudCallResult

    /** 移动后按原值回写云端时间；默认 no-op，兼容既有测试假桩。 */
    suspend fun restoreTimes(
        token: String,
        remoteId: String,
        createdMillis: Long?,
        modifiedMillis: Long?
    ): CloudCallResult = CloudCallResult(true)
}

/** 生产实现：按账号/相册归属路由 [CloudDriveClient]，不再直连 Graph。 */
internal class CloudDriveMoveGateway(
    private val accountId: String?,
    private val context: Context = AppApplication.appContext
) : CloudMoveGateway {
    private fun client(token: String?): CloudDriveClient =
        if (token.isNullOrBlank()) CloudDriveClients.forAccount(accountId, context)
        else CloudDriveClients.forAccountWithToken(accountId, token, context)

    override suspend fun acquireToken(): String? {
        val acct = accountId?.takeIf { it.isNotBlank() }
            ?: CloudAccountRouting.defaultOneDriveAccountId(context)
        return if (acct == null) MsalAuthManager.acquireTokenSilentSuspend()
        else CloudTokenSource.accessTokenOrNull(acct)
    }

    override suspend fun ensureAlbumFolder(token: String, albumName: String): String? =
        when (val r = client(token).ensureAlbumFolderId(albumName)) {
            is CloudDriveResult.Ok -> r.value
            is CloudDriveResult.Err -> null
        }

    override suspend fun moveItem(
        token: String, remoteId: String, targetFolderId: String, newName: String?
    ): CloudCallResult = CloudCallResult.of(
        client(token).move(remoteId, targetFolderId, newName)
    )

    override suspend fun deleteItem(token: String, remoteId: String): CloudCallResult =
        CloudCallResult.of(client(token).delete(remoteId))

    override suspend fun restoreTimes(
        token: String,
        remoteId: String,
        createdMillis: Long?,
        modifiedMillis: Long?
    ): CloudCallResult {
        if (createdMillis == null && modifiedMillis == null) return CloudCallResult(true)
        return CloudCallResult.of(client(token).patchFileTime(remoteId, createdMillis, modifiedMillis))
    }
}
