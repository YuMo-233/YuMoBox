package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.auth.TokenOutcome
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.graph.DriveItemDto
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime

/**
 * OneDrive 适配器：只把既有 [GraphClientManager] 调用包装成 [CloudDriveClient]。
 *
 * 不修改 GraphClientManager，不改变现有 OneDrive 调用与行为；能力限制如实写进 [capabilities]。
 * 令牌仍由既有 [CloudDriveTokenSource] 按账号取（内部 OneDrive 仍走 MSAL 原路径）。
 */
class OneDriveCloudDriveClient(
    private val accountId: String,
    private val tokenSource: CloudDriveTokenSource = DefaultCloudDriveTokenSource
) : CloudDriveClient {

    override val provider: CloudProvider = CloudProvider.ONEDRIVE

    override val capabilities = CloudDriveCapabilities(
        supportsDeltaSync = true,
        supportsContentHash = false,
        supportsVideoPreview = true,
        supportsPermanentDelete = false,
        supportsThumbnail = true,
        supportsFileTimePatch = true
    )

    private suspend fun token(): CloudDriveResult<String> =
        when (val outcome = tokenSource.accessToken(accountId)) {
            is TokenOutcome.Success -> CloudDriveResult.Ok(outcome.accessToken)
            TokenOutcome.NeedsReauth -> CloudDriveResult.Err(
                CloudDriveError.NeedsReauth("OneDrive 账号需要重新登录")
            )
            is TokenOutcome.TransientFailure -> CloudDriveResult.Err(
                CloudDriveError.AuthTemporary("获取 OneDrive 令牌暂时失败: ${outcome.reason}")
            )
            TokenOutcome.AccountNotFound -> CloudDriveResult.Err(
                CloudDriveError.NeedsReauth("云盘账号不存在或不是 OneDrive 账号")
            )
        }

    override suspend fun listChildren(
        folderPath: String,
        cursor: String?,
        limit: Int
    ): CloudDriveResult<CloudDrivePage> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        // 既有 GraphClientManager 已内部跟随 nextLink 聚合全部页，这里不再另设游标。
        return when (val result = GraphClientManager.listChildren(token, folderPath)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(
                CloudDrivePage(items = result.value.map { mapItem(it) }, nextCursor = null)
            )
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun listAlbumTree(
        rootName: String,
        deltaCursor: String?
    ): CloudDriveResult<CloudDriveAlbumTree> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        return when (val result = GraphClientManager.listAlbumDelta(token, rootName, deltaCursor)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(
                CloudDriveAlbumTree(
                    items = result.value.items.map { mapItem(it) },
                    deltaLink = result.value.deltaLink,
                    scopeRootId = result.value.scopeRootId
                )
            )
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun downloadFile(fileId: String, sink: File): CloudDriveResult<Unit> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        return when (val result = GraphClientManager.downloadFile(token, fileId, sink)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(Unit)
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun readTextFile(remotePath: String): CloudDriveResult<CloudDriveTextFile?> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        val dto: DriveItemDto = when (val result = GraphClientManager.getItemByPath(token, remotePath)) {
            is GraphResult.Ok -> result.value ?: return CloudDriveResult.Ok(null)
            is GraphResult.Err -> return CloudDriveResult.Err(errorOf(result))
        }
        val id = dto.id?.takeIf { it.isNotBlank() }
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("按路径取条目缺少 id: $remotePath"))
        if (dto.folder != null) {
            return CloudDriveResult.Err(CloudDriveError.InvalidResponse("路径是目录不是文件: $remotePath"))
        }
        val tmp = File.createTempFile("cloud-text-", ".tmp")
        return try {
            when (val dl = GraphClientManager.downloadFile(token, id, tmp)) {
                is GraphResult.Err -> CloudDriveResult.Err(errorOf(dl))
                is GraphResult.Ok -> CloudDriveResult.Ok(
                    CloudDriveTextFile(
                        text = tmp.readText(Charsets.UTF_8),
                        remoteId = id,
                        eTag = dto.eTag ?: dto.cTag
                    )
                )
            }
        } catch (e: Exception) {
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("读取文本文件失败: ${e.message}"))
        } finally {
            tmp.delete()
        }
    }

    override suspend fun downloadFileRanged(fileId: String, sink: File): CloudDriveResult<Unit> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            GraphClientManager.downloadFileRangedBlocking(token, fileId, sink)
        }
        return if (ok) CloudDriveResult.Ok(Unit) else CloudDriveResult.Err(
            CloudDriveError.Http(0, "OneDrive 大原图分段下载失败", retryable = true)
        )
    }

    override suspend fun downloadThumbnail(
        fileId: String,
        size: String,
        sink: File
    ): CloudDriveResult<Unit> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        return when (val result = GraphClientManager.downloadThumbnail(token, fileId, size, sink)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(Unit)
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun getDownloadUrl(fileId: String): CloudDriveResult<String> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        val url = GraphClientManager.getDownloadUrl(token, fileId)
        return if (url.isNullOrBlank()) {
            CloudDriveResult.Err(CloudDriveError.Http(0, "OneDrive 未返回下载直链", retryable = true))
        } else {
            CloudDriveResult.Ok(url)
        }
    }

    override suspend fun itemById(fileId: String): CloudDriveResult<CloudDriveItem> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return t
        }
        return when (val result = GraphClientManager.getItemById(token, fileId)) {
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
            is GraphResult.Ok -> result.value?.let { CloudDriveResult.Ok(mapItem(it)) }
                ?: CloudDriveResult.Err(CloudDriveError.NotFound("文件不可访问"))
        }
    }

    override suspend fun createAlbum(name: String): CloudDriveResult<String> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return t
        }
        val parent = "${com.example.yumoflatimagemanager.utils.SyncRoot.ROOT_NAME}/album"
        return when (val result = GraphClientManager.createFolder(token, parent, name)) {
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
            is GraphResult.Ok -> {
                val folder = result.value
                val id = folder.id
                if (folder.folder == null || folder.name != name || id.isNullOrBlank()) {
                    CloudDriveResult.Err(CloudDriveError.InvalidResponse("新建相册身份不明确"))
                } else CloudDriveResult.Ok(id)
            }
        }
    }

    override suspend fun ensureFolder(parentPath: String, name: String): CloudDriveResult<Unit> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        return when (val result = GraphClientManager.ensureFolder(token, parentPath, name)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(Unit)
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun findAlbumFolderId(albumName: String): CloudDriveResult<String?> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        return CloudDriveResult.Ok(GraphClientManager.findAlbumFolderId(token, albumName))
    }

    override suspend fun ensureAlbumFolderId(albumName: String): CloudDriveResult<String> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        val id = GraphClientManager.ensureAlbumFolderId(token, albumName)
            ?: return CloudDriveResult.Err(CloudDriveError.Http(0, "无法解析/创建 OneDrive 云端相册目录: $albumName", true))
        return CloudDriveResult.Ok(id)
    }

    override suspend fun uploadIntoFolder(
        folderId: String, name: String, source: File
    ): CloudDriveResult<CloudDriveItem> {
        val access = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return t
        }
        val result = if (source.length() <= 4L * 1024 * 1024) {
            GraphClientManager.uploadSmallFile(access, name, source.readBytes(), "create-only", parentId = folderId)
        } else {
            GraphClientManager.uploadLargeFile(access, name, source, "create-only", parentId = folderId)
        }
        return when (result) {
            is GraphResult.Ok -> CloudDriveResult.Ok(mapItem(result.value))
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun uploadFile(
        remotePath: String,
        bytes: ByteArray,
        mimeType: String?,
        ifMatch: String?
    ): CloudDriveResult<CloudDriveItem> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        // 小文件直传的既有语义（4MB 以上由调用方选 uploadLargeFile，对照现有上传层阈值）。
        return when (val result = GraphClientManager.uploadSmallFile(token, remotePath, bytes, ifMatch)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(mapItem(result.value))
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun uploadLargeFile(
        remotePath: String,
        file: File,
        ifMatch: String?
    ): CloudDriveResult<CloudDriveItem> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        return when (val result = GraphClientManager.uploadLargeFile(token, remotePath, file, ifMatch)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(mapItem(result.value))
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun rename(fileId: String, newName: String): CloudDriveResult<CloudDriveItem> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        return when (val result = GraphClientManager.renameItem(token, fileId, newName)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(mapItem(result.value))
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun move(
        fileId: String,
        targetFolderId: String,
        newName: String?
    ): CloudDriveResult<CloudDriveItem> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        return when (val result = GraphClientManager.moveItem(token, fileId, targetFolderId, newName)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(mapItem(result.value))
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun listMembers(folderId: String): CloudDriveResult<List<CloudDriveItem>> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return t
        }
        return when (val r = GraphClientManager.listChildrenById(token, folderId)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(r.value.map(::mapItem))
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(r))
        }
    }

    override suspend fun deleteVersion(fileId: String, eTag: String): CloudDriveResult<Unit> {
        if (fileId.isBlank() || eTag.isBlank() || eTag.trim() == "*") {
            return CloudDriveResult.Err(CloudDriveError.InvalidResponse("未确认文件身份或版本"))
        }
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return t
        }
        return when (val result = GraphClientManager.deleteItem(token, fileId, eTag)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(Unit)
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun delete(fileId: String, permanent: Boolean): CloudDriveResult<Unit> {
        if (permanent) {
            return CloudDriveResult.Err(
                CloudDriveError.Http(0, "OneDrive 适配器未实现永久删除（现有 Graph DELETE 语义是移入回收站）", false)
            )
        }
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        return when (val result = GraphClientManager.deleteItem(token, fileId)) {
            is GraphResult.Ok -> CloudDriveResult.Ok(Unit)
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun patchFileTime(
        fileId: String,
        createdMillis: Long?,
        modifiedMillis: Long?
    ): CloudDriveResult<CloudDriveItem> = patchTime(fileId, null, createdMillis, modifiedMillis)

    override suspend fun patchUploadedTime(
        fileId: String, version: String, createdMillis: Long?, modifiedMillis: Long?
    ): CloudDriveResult<CloudDriveItem> = patchTime(fileId, version, createdMillis, modifiedMillis)

    private suspend fun patchTime(
        fileId: String, version: String?, createdMillis: Long?, modifiedMillis: Long?
    ): CloudDriveResult<CloudDriveItem> {
        if (createdMillis == null && modifiedMillis == null) {
            return CloudDriveResult.Err(CloudDriveError.InvalidResponse("回写文件时间至少要指定一个字段"))
        }
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        // 与既有 Graph 口径一致：createdDateTime 保序、lastModifiedDateTime 对表。
        return when (val result = GraphClientManager.patchItemFileSystem(
            token,
            fileId,
            createdDateTime = createdMillis?.let { cloudMillisToIso(it) },
            lastModifiedDateTime = modifiedMillis?.let { cloudMillisToIso(it) },
            ifMatch = version
        )) {
            is GraphResult.Ok -> CloudDriveResult.Ok(mapItem(result.value))
            is GraphResult.Err -> CloudDriveResult.Err(errorOf(result))
        }
    }

    override suspend fun patchFileTimesBatch(
        items: Map<String, CloudDriveTimePatch>
    ): CloudDriveResult<Map<String, Boolean>> {
        val entries = items.filterValues { !it.isEmpty() }
        if (entries.isEmpty()) return CloudDriveResult.Ok(emptyMap())
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        val batch = entries.mapValues { (_, patch) ->
            GraphClientManager.FsTimes(
                createdIso = patch.createdMillis?.let { cloudMillisToIso(it) },
                modifiedIso = patch.modifiedMillis?.let { cloudMillisToIso(it) }
            )
        }
        return CloudDriveResult.Ok(GraphClientManager.patchFileSystemTimesBatch(token, batch))
    }

    override suspend fun quota(): CloudDriveResult<CloudDriveQuota> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        val info = GraphClientManager.getDriveQuota(token)
            ?: return CloudDriveResult.Err(CloudDriveError.Http(0, "OneDrive 配额获取失败或响应无法解析", true))
        return CloudDriveResult.Ok(CloudDriveQuota(info.totalBytes, info.usedBytes))
    }

    override suspend fun accountInfo(): CloudDriveResult<CloudDriveAccountInfo> {
        val token = when (val t = token()) {
            is CloudDriveResult.Ok -> t.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(t.error)
        }
        val info = GraphClientManager.getUserInfo(token)
            ?: return CloudDriveResult.Err(CloudDriveError.Http(0, "OneDrive 用户信息获取失败", true))
        return CloudDriveResult.Ok(
            CloudDriveAccountInfo(
                providerAccountId = null,
                displayName = info.displayName,
                // 现有 OneDrive 头像走 GraphClientManager.getUserPhoto 二进制，不是 URL。
                avatarUrl = null
            )
        )
    }

    private fun errorOf(err: GraphResult.Err): CloudDriveError = when {
        err.code == 401 -> CloudDriveError.Unauthorized(401, err.message)
        err.code == 404 -> CloudDriveError.NotFound(err.message)
        err.code == 409 -> CloudDriveError.Conflict(err.message)
        else -> CloudDriveError.Http(err.code, err.message, err.retryable)
    }

    private fun mapItem(dto: DriveItemDto): CloudDriveItem {
        val mime = dto.file?.mimeType
        return CloudDriveItem(
            id = dto.id.orEmpty(),
            name = dto.name.orEmpty(),
            isFolder = dto.folder != null,
            sizeBytes = dto.size ?: 0L,
            // 与 MediaCloudScanner 同口径：拍摄时间优先 fileSystemInfo.createdDateTime，缺则退顶层
            // lastModifiedDateTime；修改时间优先 fileSystemInfo.lastModifiedDateTime。
            createdMillis = parseIsoMillis(dto.fileSystemInfo?.createdDateTime ?: dto.lastModifiedDateTime),
            modifiedMillis = parseIsoMillis(dto.fileSystemInfo?.lastModifiedDateTime ?: dto.lastModifiedDateTime),
            // 现有 Graph select 未取内容哈希：不假装有，留给上层按 R1 走无哈希分支。
            contentHash = null,
            hashAlgorithm = null,
            eTag = dto.eTag ?: dto.cTag,
            parentId = dto.parentReference?.id,
            mimeType = mime,
            deleted = dto.deleted != null,
            isVideo = mime?.startsWith("video/") == true,
            childCount = dto.folder?.childCount,
            captureTrusted = dto.fileSystemInfo?.createdDateTime?.let {
                runCatching { Instant.parse(it) }.isSuccess
            } == true
        )
    }

    private fun parseIsoMillis(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return runCatching { Instant.parse(raw).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
            .getOrNull()
    }
}
