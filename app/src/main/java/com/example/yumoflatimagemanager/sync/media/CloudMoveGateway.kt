package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult

/** 单次云端调用的结果：只保留「成没成 + 码/消息」。 */
internal data class CloudCallResult(val ok: Boolean, val code: Int = 0, val message: String = "") {
    companion object {
        fun of(r: GraphResult<*>): CloudCallResult =
            if (r is GraphResult.Err) CloudCallResult(false, r.code, r.message) else CloudCallResult(true)
    }
}

/**
 * 云端侧的**可注入缝**：真实现走 Graph，测试注入假桩。
 *
 * 为什么必须有这层缝：「移动必须删源」只有在能断言「delete 被调用**恰好 1 次**、参数是源 remoteId」
 * 的时候才防得住回归；直接静态调用 GraphClientManager 时，删源那步被注释/被分支跳过，测试照样全绿。
 */
internal interface CloudMoveGateway {
    suspend fun acquireToken(): String?
    suspend fun ensureAlbumFolder(token: String, albumName: String): String?
    suspend fun moveItem(token: String, remoteId: String, targetFolderId: String, newName: String?): CloudCallResult
    suspend fun deleteItem(token: String, remoteId: String): CloudCallResult
}

/** 生产实现：全部转给 GraphClientManager / MsalAuthManager。 */
internal object GraphCloudMoveGateway : CloudMoveGateway {
    // 接口签名保持不变（测试注入假桩重写它）；生产实现走默认 OneDrive 账号的令牌源（Item 377 阶段 2b）。
    override suspend fun acquireToken(): String? {
        val acct = com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting.defaultOneDriveAccountId()
        return if (acct == null) MsalAuthManager.acquireTokenSilentSuspend()
        else com.example.yumoflatimagemanager.auth.CloudTokenSource.accessTokenOrNull(acct)
    }

    override suspend fun ensureAlbumFolder(token: String, albumName: String): String? =
        GraphClientManager.ensureAlbumFolderId(token, albumName)

    override suspend fun moveItem(
        token: String, remoteId: String, targetFolderId: String, newName: String?
    ): CloudCallResult = CloudCallResult.of(
        GraphClientManager.moveItem(token, remoteId, targetFolderId, newName = newName)
    )

    override suspend fun deleteItem(token: String, remoteId: String): CloudCallResult =
        CloudCallResult.of(GraphClientManager.deleteItem(token, remoteId))
}
