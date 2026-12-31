package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.auth.TokenOutcome
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.net.StreamDownloader
import com.squareup.moshi.Json
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * 阿里云盘开放平台（OpenAPI）客户端：`https://openapi.alipan.com`，`Authorization: Bearer <token>`。
 *
 * 令牌来自既有 [CloudDriveTokenSource]（默认接 [DefaultCloudDriveTokenSource] → CloudTokenSource →
 * AliyunPanAuthSource）；401 / 令牌失效时只触发一次既有 [CloudDriveTokenSource.refreshAccessToken]，
 * 刷新仍失败则显式返回 [CloudDriveError.NeedsReauth] 或 [CloudDriveError.AuthTemporary]，不静默空成功。
 * 不自行存储/轮换 refresh_token（轮换写回由 AliyunPanAuthSource + AliyunTokenEndpointPool 负责）。
 *
 * 能力与差异：
 * - 不支持 delta / 变更游标：list 的 `marker` 只是分页游标（[CloudDrivePage.nextCursor]），不是 deltaLink；
 *   上层需要变更对比时只能全量列目录。
 * - 列目录/详情会给出 `content_hash` + `content_hash_name`（通常 SHA1）；按 ADR 0057 R1，SHA1 不等于本地
 *   SHA256 的 L1，上层不可把它当同层哈希直接比对。
 * - 没有独立视频预览接口；现有视频播放入口本来就用下载直链，[getDownloadUrl] 覆盖。
 * - 开放平台 OpenAPI 走 Bearer 鉴权；`create_session` / `x-signature` 属于网页端 `api.aliyundrive.com`，
 *   本类不实现、也不走网页接口。网页登录令牌是否能直连 openapi 尚待真机验证（见阶段报告）。
 * - 无 ETag 条件写：`ifMatch != null` 映射为 `check_name_mode = "refuse"`（远端已存在则冲突），
 *   `ifMatch == null` 映射为 `overwrite`。与 OneDrive 的 If-Match 精确乐观锁不等价。
 */
class AliyunCloudDriveClient(
    private val accountId: String,
    private val tokenSource: CloudDriveTokenSource = DefaultCloudDriveTokenSource,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    driveId: String? = null,
    private val partSizeBytes: Int = DEFAULT_PART_SIZE_BYTES
) : CloudDriveClient {

    override val provider: CloudProvider = CloudProvider.ALIYUN

    override val capabilities = CloudDriveCapabilities(
        supportsDeltaSync = false,
        supportsContentHash = true,
        supportsVideoPreview = true,
        supportsPermanentDelete = true,
        // 开放平台当前无缩略图接口（ADR 0057 D6 能力缺口），显式登记不伪造。
        supportsThumbnail = false,
        // 开放平台无 fileSystemInfo 时间回写接口（ADR 0057 D6 能力缺口），显式登记不伪造。
        supportsFileTimePatch = false
    )

    private val moshi = Moshi.Builder().build()
    private val fileAdapter: JsonAdapter<AliyunFileDto> = moshi.adapter(AliyunFileDto::class.java)
    private val errorAdapter: JsonAdapter<AliyunErrorDto> = moshi.adapter(AliyunErrorDto::class.java)
    private val listReqAdapter: JsonAdapter<AliyunListRequest> = moshi.adapter(AliyunListRequest::class.java)
    private val listRespAdapter: JsonAdapter<AliyunListResponse> = moshi.adapter(AliyunListResponse::class.java)
    private val pathReqAdapter: JsonAdapter<AliyunPathRequest> = moshi.adapter(AliyunPathRequest::class.java)
    private val fileIdReqAdapter: JsonAdapter<AliyunFileIdRequest> = moshi.adapter(AliyunFileIdRequest::class.java)
    private val createReqAdapter: JsonAdapter<AliyunCreateRequest> = moshi.adapter(AliyunCreateRequest::class.java)
    private val getUploadUrlReqAdapter: JsonAdapter<AliyunGetUploadUrlRequest> =
        moshi.adapter(AliyunGetUploadUrlRequest::class.java)
    private val getUploadUrlRespAdapter: JsonAdapter<AliyunGetUploadUrlResponse> =
        moshi.adapter(AliyunGetUploadUrlResponse::class.java)
    private val completeReqAdapter: JsonAdapter<AliyunCompleteRequest> = moshi.adapter(AliyunCompleteRequest::class.java)
    private val updateReqAdapter: JsonAdapter<AliyunUpdateRequest> = moshi.adapter(AliyunUpdateRequest::class.java)
    private val moveReqAdapter: JsonAdapter<AliyunMoveRequest> = moshi.adapter(AliyunMoveRequest::class.java)
    private val downloadRespAdapter: JsonAdapter<AliyunDownloadUrlResponse> =
        moshi.adapter(AliyunDownloadUrlResponse::class.java)
    private val spaceRespAdapter: JsonAdapter<AliyunSpaceInfoResponse> =
        moshi.adapter(AliyunSpaceInfoResponse::class.java)
    private val driveInfoAdapter: JsonAdapter<AliyunDriveInfoDto> =
        moshi.adapter(AliyunDriveInfoDto::class.java)

    @Volatile
    private var cachedDriveId: String? = driveId
    @Volatile
    private var cachedDriveInfo: AliyunDriveInfoDto? = null

    override suspend fun listChildren(
        folderPath: String,
        cursor: String?,
        limit: Int
    ): CloudDriveResult<CloudDrivePage> {
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(drive.error)
        }
        val parentId = when (val parent = resolveFolderId(folderPath, driveId)) {
            is CloudDriveResult.Ok -> parent.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(parent.error)
        }
        return listPage(driveId, parentId, cursor, limit)
    }

    private suspend fun listPage(
        driveId: String, parentId: String, cursor: String?, limit: Int
    ): CloudDriveResult<CloudDrivePage> {
        val request = AliyunListRequest(
            driveId = driveId,
            parentFileId = parentId,
            limit = limit.coerceIn(1, 200),
            marker = cursor
        )
        val raw = when (val result = postJson(PATH_LIST, listReqAdapter.toJson(request))) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val response = parseOrNull(raw, listRespAdapter)
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("openFile/list 响应为空或无法解析"))
        val items = response.items
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("openFile/list 缺少 items"))
        if (items.any { it.fileId.isNullOrBlank() || it.name.isNullOrBlank() || it.type.isNullOrBlank() ||
                (it.parentFileId != null && it.parentFileId != parentId) }) {
            return CloudDriveResult.Err(CloudDriveError.InvalidResponse("openFile/list 缺少条目身份或父目录已变化"))
        }
        return CloudDriveResult.Ok(
            CloudDrivePage(
                items = items.map { mapFile(it) },
                nextCursor = response.nextMarker?.takeIf { it.isNotBlank() }
            )
        )
    }

    /**
     * 阿里云盘无 delta：忽略 [deltaCursor]，每次返回 `{root}/album/<相册>/` 的当前全量树。
     * 只收顶层相册目录与其中的文件（不把嵌套目录当相册，与现有扫描口径一致）。
     */
    override suspend fun listAlbumTree(
        rootName: String,
        deltaCursor: String?
    ): CloudDriveResult<CloudDriveAlbumTree> = withContext(Dispatchers.IO) {
        val albumPath = "$rootName/album".trim('/')
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return@withContext drive
        }
        val rootId = when (val root = resolveFolderId(albumPath, driveId)) {
            is CloudDriveResult.Ok -> root.value
            is CloudDriveResult.Err -> return@withContext root
        }
        // 首次定位根目录后只按目录 ID 翻页，防止改名或同名目录把下一页接到另一本相册。
        val items = mutableListOf<CloudDriveItem>()
        suspend fun collect(parentId: String, folders: Boolean): CloudDriveResult.Err? {
            val markers = HashSet<String>()
            var cursor: String? = null
            do {
                val page = when (val result = listPage(driveId, parentId, cursor, CloudDriveClient.DEFAULT_PAGE_SIZE)) {
                    is CloudDriveResult.Ok -> result.value
                    is CloudDriveResult.Err -> return result
                }
                page.items.filter { it.isFolder == folders && !it.deleted }.forEach {
                    items.add(it.copy(parentId = parentId))
                }
                cursor = page.nextCursor ?: return null
                if (!markers.add(cursor) || markers.size >= MAX_LIST_PAGES) {
                    return CloudDriveResult.Err(CloudDriveError.InvalidResponse("相册清单分页游标重复或超出页数上限"))
                }
            } while (true)
        }
        collect(rootId, folders = true)?.let { return@withContext it }
        for (folder in items.toList()) {
            collect(folder.id, folders = false)?.let { return@withContext it }
        }
        CloudDriveResult.Ok(CloudDriveAlbumTree(items, scopeRootId = rootId))
    }

    override suspend fun downloadFile(fileId: String, sink: File): CloudDriveResult<Unit> {
        val url = when (val result = getDownloadUrl(fileId)) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        return when (val result = StreamDownloader.download(
            client = httpClient,
            requestBuilder = { Request.Builder().url(url).get().build() },
            sink = sink,
            op = "阿里云盘下载",
            maxAttempts = 3
        )) {
            is StreamDownloader.Result.Ok -> CloudDriveResult.Ok(Unit)
            is StreamDownloader.Result.Failed -> CloudDriveResult.Err(
                downloadErrorOf(result.code, result.message, result.retryable)
            )
        }
    }

    override suspend fun readTextFile(remotePath: String): CloudDriveResult<CloudDriveTextFile?> {
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(drive.error)
        }
        val item = when (val resolved = getByPath(driveId, remotePath)) {
            is CloudDriveResult.Ok -> resolved.value
            is CloudDriveResult.Err -> {
                // get_by_path 404/NotFound.File = 不存在，与网络/认证失败区分。
                if (resolved.error is CloudDriveError.NotFound) return CloudDriveResult.Ok(null)
                return CloudDriveResult.Err(resolved.error)
            }
        }
        if (item.isFolder) {
            return CloudDriveResult.Err(CloudDriveError.InvalidResponse("路径是目录不是文件: $remotePath"))
        }
        val id = item.id.takeIf { it.isNotBlank() }
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("按路径取条目缺少 file_id: $remotePath"))
        val tmp = File.createTempFile("cloud-text-", ".tmp")
        return try {
            when (val dl = downloadFile(id, tmp)) {
                is CloudDriveResult.Err -> CloudDriveResult.Err(dl.error)
                is CloudDriveResult.Ok -> CloudDriveResult.Ok(
                    CloudDriveTextFile(
                        text = tmp.readText(Charsets.UTF_8),
                        remoteId = id,
                        eTag = item.eTag
                    )
                )
            }
        } catch (e: Exception) {
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("读取文本文件失败: ${e.message}"))
        } finally {
            tmp.delete()
        }
    }

    override suspend fun downloadThumbnail(
        fileId: String,
        size: String,
        sink: File
    ): CloudDriveResult<Unit> = CloudDriveResult.Err(
        CloudDriveError.Http(0, "阿里云盘开放平台无缩略图接口（能力缺口，未伪造）", retryable = false)
    )

    private fun downloadErrorOf(code: Int, message: String, retryable: Boolean): CloudDriveError = when (code) {
        401 -> CloudDriveError.Unauthorized(401, message)
        404 -> CloudDriveError.NotFound(message)
        409 -> CloudDriveError.Conflict(message)
        else -> CloudDriveError.Http(code, message, retryable)
    }

    override suspend fun getDownloadUrl(fileId: String): CloudDriveResult<String> {
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(drive.error)
        }
        val raw = when (val result = postJson(
            PATH_GET_DOWNLOAD_URL,
            fileIdReqAdapter.toJson(AliyunFileIdRequest(driveId, fileId))
        )) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val response = parseOrNull(raw, downloadRespAdapter)
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("getDownloadUrl 响应为空或无法解析"))
        val url = response.url?.takeIf { it.isNotBlank() }
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("getDownloadUrl 响应缺少 url"))
        return CloudDriveResult.Ok(url)
    }

    override suspend fun itemById(fileId: String): CloudDriveResult<CloudDriveItem> {
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return drive
        }
        val request = fileIdReqAdapter.toJson(AliyunFileIdRequest(driveId, fileId))
        return when (val result = postJson("/adrive/v1.0/openFile/get", request)) {
            is CloudDriveResult.Err -> result
            is CloudDriveResult.Ok -> parseOrNull(result.value, fileAdapter)?.let { CloudDriveResult.Ok(mapFile(it)) }
                ?: CloudDriveResult.Err(CloudDriveError.InvalidResponse("无法解析文件详情"))
        }
    }

    override suspend fun createAlbum(name: String): CloudDriveResult<String> {
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return drive
        }
        val parent = "${com.example.yumoflatimagemanager.utils.SyncRoot.ROOT_NAME}/album"
        val parentId = when (val folder = resolveFolderId(parent, driveId)) {
            is CloudDriveResult.Ok -> folder.value
            is CloudDriveResult.Err -> return folder
        }
        val request = AliyunCreateRequest(
            driveId = driveId, parentFileId = parentId, name = name, type = "folder", checkNameMode = "refuse"
        )
        return when (val result = postJson(PATH_CREATE, createReqAdapter.toJson(request))) {
            is CloudDriveResult.Err -> result
            is CloudDriveResult.Ok -> {
                val dto = parseOrNull(result.value, fileAdapter)
                val id = dto?.fileId
                when {
                    dto?.exist == true -> CloudDriveResult.Err(CloudDriveError.Conflict("云端已有同名相册"))
                    id.isNullOrBlank() -> CloudDriveResult.Err(CloudDriveError.InvalidResponse("缺少新相册 ID"))
                    else -> CloudDriveResult.Ok(id)
                }
            }
        }
    }

    override suspend fun ensureFolder(parentPath: String, name: String): CloudDriveResult<Unit> {
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(drive.error)
        }
        val parentId = when (val parent = resolveFolderId(parentPath, driveId)) {
            is CloudDriveResult.Ok -> parent.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(parent.error)
        }
        val body = createReqAdapter.toJson(
            AliyunCreateRequest(
                driveId = driveId,
                parentFileId = parentId,
                name = name,
                type = "folder",
                checkNameMode = "refuse"
            )
        )
        return when (val result = postJson(PATH_CREATE, body)) {
            is CloudDriveResult.Ok -> CloudDriveResult.Ok(Unit)
            is CloudDriveResult.Err -> if (result.error is CloudDriveError.Conflict) {
                // 已存在即就绪（对齐现有 OneDrive ensureFolder 409=Ok）；再取一次确认目录可解析。
                when (val existing = getByPath(driveId, joinPath(parentPath, name))) {
                    is CloudDriveResult.Ok -> CloudDriveResult.Ok(Unit)
                    is CloudDriveResult.Err -> CloudDriveResult.Err(existing.error)
                }
            } else {
                CloudDriveResult.Err(result.error)
            }
        }
    }

    override suspend fun uploadFile(
        remotePath: String,
        bytes: ByteArray,
        mimeType: String?,
        ifMatch: String?
    ): CloudDriveResult<CloudDriveItem> {
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(drive.error)
        }
        val parentPath = parentPathOf(remotePath)
        val name = fileNameOf(remotePath)
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("远端路径缺少文件名: $remotePath"))
        val parentId = when (val parent = resolveFolderId(parentPath, driveId)) {
            is CloudDriveResult.Ok -> parent.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(parent.error)
        }
        val created = when (val result = createUploadFile(
            driveId = driveId,
            parentId = parentId,
            name = name,
            totalSize = bytes.size.toLong(),
            ifMatch = ifMatch
        )) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val urls = when (val result = fetchUploadUrls(driveId, created.fileId, created.uploadId, 1)) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        putPart(urls[0], bytes)?.let { return CloudDriveResult.Err(it) }
        return completeUpload(
            driveId = driveId,
            fileId = created.fileId,
            uploadId = created.uploadId,
            name = name,
            totalSize = bytes.size.toLong(),
            parentId = parentId,
            mimeType = mimeType
        )
    }

    override suspend fun uploadLargeFile(
        remotePath: String,
        file: File,
        ifMatch: String?
    ): CloudDriveResult<CloudDriveItem> = uploadChunks(remotePath, file, ifMatch, null)

    override suspend fun uploadIntoFolder(
        folderId: String, name: String, source: File
    ): CloudDriveResult<CloudDriveItem> = uploadChunks(name, source, "create-only", folderId)

    private suspend fun uploadChunks(
        remotePath: String, file: File, ifMatch: String?, boundParent: String?
    ): CloudDriveResult<CloudDriveItem> {
        val totalSize = file.length()
        if (totalSize <= 0L && boundParent != null) return CloudDriveResult.Err(CloudDriveError.InvalidResponse("源文件为空"))
        if (totalSize <= 0L) return uploadFile(remotePath, ByteArray(0), null, ifMatch)
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(drive.error)
        }
        val parentPath = parentPathOf(remotePath)
        val name = fileNameOf(remotePath)
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("远端路径缺少文件名: $remotePath"))
        val parentId = boundParent ?: when (val parent = resolveFolderId(parentPath, driveId)) {
            is CloudDriveResult.Ok -> parent.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(parent.error)
        }
        val partSize = partSizeBytes.coerceAtLeast(1)
        val partCount = ((totalSize + partSize - 1) / partSize).toInt()
        val created = when (val result = createUploadFile(
            driveId = driveId,
            parentId = parentId,
            name = name,
            totalSize = totalSize,
            ifMatch = ifMatch
        )) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val urls = when (val result = fetchUploadUrls(driveId, created.fileId, created.uploadId, partCount)) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        try {
            file.inputStream().use { input ->
                for (index in 0 until partCount) {
                    val remaining = totalSize - index.toLong() * partSize
                    val chunkSize = minOf(partSize.toLong(), remaining).toInt()
                    val buffer = ByteArray(chunkSize)
                    var read = 0
                    while (read < chunkSize) {
                        val n = input.read(buffer, read, chunkSize - read)
                        if (n < 0) break
                        read += n
                    }
                    val partBytes = if (read == chunkSize) buffer else buffer.copyOf(read)
                    putPart(urls[index], partBytes)?.let { return CloudDriveResult.Err(it) }
                }
            }
        } catch (e: Exception) {
            return CloudDriveResult.Err(CloudDriveError.Network("读取本地上传文件失败: ${e.message ?: e.javaClass.simpleName}"))
        }
        return completeUpload(
            driveId = driveId,
            fileId = created.fileId,
            uploadId = created.uploadId,
            name = name,
            totalSize = totalSize,
            parentId = parentId,
            mimeType = null
        )
    }

    override suspend fun rename(fileId: String, newName: String): CloudDriveResult<CloudDriveItem> {
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(drive.error)
        }
        val raw = when (val result = postJson(
            PATH_UPDATE,
            updateReqAdapter.toJson(AliyunUpdateRequest(driveId, fileId, newName))
        )) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val mapped = parseOrNull(raw, fileAdapter)?.let { mapFile(it) }
        if (mapped == null) {
            return CloudDriveResult.Ok(CloudDriveItem(id = fileId, name = newName, isFolder = false))
        }
        return CloudDriveResult.Ok(
            mapped.copy(
                id = mapped.id.ifBlank { fileId },
                name = mapped.name.ifBlank { newName }
            )
        )
    }

    override suspend fun move(
        fileId: String,
        targetFolderId: String,
        newName: String?
    ): CloudDriveResult<CloudDriveItem> {
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(drive.error)
        }
        val raw = when (val result = postJson(
            PATH_MOVE,
            moveReqAdapter.toJson(AliyunMoveRequest(driveId, fileId, targetFolderId, newName))
        )) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val mapped = parseOrNull(raw, fileAdapter)?.let { mapFile(it) }
            ?: CloudDriveItem(id = fileId, name = newName.orEmpty(), isFolder = false)
        return CloudDriveResult.Ok(
            mapped.copy(
                id = mapped.id.ifBlank { fileId },
                name = mapped.name.ifBlank { newName.orEmpty() },
                parentId = mapped.parentId ?: targetFolderId
            )
        )
    }

    override suspend fun delete(fileId: String, permanent: Boolean): CloudDriveResult<Unit> {
        val driveId = when (val drive = requireDriveId()) {
            is CloudDriveResult.Ok -> drive.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(drive.error)
        }
        val path = if (permanent) PATH_DELETE else PATH_TRASH
        return when (val result = postJson(
            path,
            fileIdReqAdapter.toJson(AliyunFileIdRequest(driveId, fileId))
        )) {
            is CloudDriveResult.Ok -> CloudDriveResult.Ok(Unit)
            is CloudDriveResult.Err -> if (result.error is CloudDriveError.NotFound) {
                // 与现有 OneDrive deleteItem 404=Ok 对齐：已不存在即达成目标。
                CloudDriveResult.Ok(Unit)
            } else {
                CloudDriveResult.Err(result.error)
            }
        }
    }

    override suspend fun patchFileTime(
        fileId: String,
        createdMillis: Long?,
        modifiedMillis: Long?
    ): CloudDriveResult<CloudDriveItem> = CloudDriveResult.Err(
        CloudDriveError.Http(0, "阿里云盘开放平台无文件时间回写接口（能力缺口，未伪造）", retryable = false)
    )

    override suspend fun patchFileTimesBatch(
        items: Map<String, CloudDriveTimePatch>
    ): CloudDriveResult<Map<String, Boolean>> = CloudDriveResult.Err(
        CloudDriveError.Http(0, "阿里云盘开放平台无文件时间回写接口（能力缺口，未伪造）", retryable = false)
    )

    override suspend fun quota(): CloudDriveResult<CloudDriveQuota> {
        val raw = when (val result = postJson(PATH_SPACE_INFO, "{}")) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val response = parseOrNull(raw, spaceRespAdapter)
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("getSpaceInfo 响应为空或无法解析"))
        val info = response.personalSpaceInfo
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("getSpaceInfo 响应缺少 personal_space_info"))
        val total = info.totalSize
        val used = info.usedSize
        if (total == null || used == null) {
            return CloudDriveResult.Err(CloudDriveError.InvalidResponse("getSpaceInfo 响应缺少 total_size/used_size"))
        }
        return CloudDriveResult.Ok(CloudDriveQuota(totalBytes = total, usedBytes = used))
    }

    override suspend fun accountInfo(): CloudDriveResult<CloudDriveAccountInfo> {
        val info = when (val result = fetchDriveInfo()) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        return CloudDriveResult.Ok(
            CloudDriveAccountInfo(
                providerAccountId = info.userId,
                displayName = info.name,
                avatarUrl = info.avatar
            )
        )
    }

    // ---- 内部请求/解析 ----

    private suspend fun requireDriveId(): CloudDriveResult<String> {
        cachedDriveId?.let { return CloudDriveResult.Ok(it) }
        return when (val info = fetchDriveInfo()) {
            is CloudDriveResult.Ok -> {
                val id = info.value.defaultDriveId?.takeIf { it.isNotBlank() }
                if (id == null) {
                    CloudDriveResult.Err(CloudDriveError.InvalidResponse("getDriveInfo 响应缺少 default_drive_id"))
                } else {
                    CloudDriveResult.Ok(id)
                }
            }
            is CloudDriveResult.Err -> CloudDriveResult.Err(info.error)
        }
    }

    private suspend fun fetchDriveInfo(): CloudDriveResult<AliyunDriveInfoDto> {
        cachedDriveInfo?.let { return CloudDriveResult.Ok(it) }
        val raw = when (val result = postJson(PATH_DRIVE_INFO, "{}")) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val info = parseOrNull(raw, driveInfoAdapter)
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("getDriveInfo 响应为空或无法解析"))
        cachedDriveInfo = info
        info.defaultDriveId?.takeIf { it.isNotBlank() }?.let { cachedDriveId = it }
        return CloudDriveResult.Ok(info)
    }

    private suspend fun getByPath(driveId: String, filePath: String): CloudDriveResult<CloudDriveItem> {
        val normalized = if (filePath.startsWith("/")) filePath else "/$filePath"
        val raw = when (val result = postJson(
            PATH_GET_BY_PATH,
            pathReqAdapter.toJson(AliyunPathRequest(driveId, normalized))
        )) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val dto = parseOrNull(raw, fileAdapter)
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("get_by_path 响应为空或无法解析"))
        return CloudDriveResult.Ok(mapFile(dto))
    }

    private suspend fun resolveFolderId(folderPath: String, driveId: String): CloudDriveResult<String> {
        val normalized = folderPath.trim().trim('/')
        if (normalized.isEmpty() || normalized.equals("root", ignoreCase = true)) {
            return CloudDriveResult.Ok("root")
        }
        return when (val resolved = getByPath(driveId, "/$normalized")) {
            is CloudDriveResult.Ok -> {
                if (!resolved.value.isFolder) {
                    CloudDriveResult.Err(CloudDriveError.InvalidResponse("路径不是目录: $folderPath"))
                } else if (resolved.value.id.isBlank()) {
                    CloudDriveResult.Err(CloudDriveError.InvalidResponse("目录响应缺少 file_id: $folderPath"))
                } else {
                    CloudDriveResult.Ok(resolved.value.id)
                }
            }
            is CloudDriveResult.Err -> CloudDriveResult.Err(resolved.error)
        }
    }

    private data class CreatedUpload(val fileId: String, val uploadId: String)

    private suspend fun createUploadFile(
        driveId: String,
        parentId: String,
        name: String,
        totalSize: Long,
        ifMatch: String?
    ): CloudDriveResult<CreatedUpload> {
        val checkNameMode = if (ifMatch != null) "refuse" else "overwrite"
        val raw = when (val result = postJson(
            PATH_CREATE,
            createReqAdapter.toJson(
                AliyunCreateRequest(
                    driveId = driveId,
                    parentFileId = parentId,
                    name = name,
                    type = "file",
                    checkNameMode = checkNameMode,
                    size = totalSize
                )
            )
        )) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val dto = parseOrNull(raw, fileAdapter)
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("openFile/create 响应为空或无法解析"))
        val fileId = dto.fileId?.takeIf { it.isNotBlank() }
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("openFile/create 响应缺少 file_id"))
        if (dto.exist == true) {
            return CloudDriveResult.Err(CloudDriveError.Conflict("远端已存在同名文件: $name"))
        }
        val uploadId = dto.uploadId?.takeIf { it.isNotBlank() }
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("openFile/create 响应缺少 upload_id"))
        return CloudDriveResult.Ok(CreatedUpload(fileId = fileId, uploadId = uploadId))
    }

    private suspend fun fetchUploadUrls(
        driveId: String,
        fileId: String,
        uploadId: String,
        partCount: Int
    ): CloudDriveResult<List<String>> {
        val request = AliyunGetUploadUrlRequest(
            driveId = driveId,
            fileId = fileId,
            uploadId = uploadId,
            partInfoList = (1..partCount).map { AliyunPartNumberDto(partNumber = it) }
        )
        val raw = when (val result = postJson(PATH_GET_UPLOAD_URL, getUploadUrlReqAdapter.toJson(request))) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val response = parseOrNull(raw, getUploadUrlRespAdapter)
            ?: return CloudDriveResult.Err(CloudDriveError.InvalidResponse("getUploadUrl 响应为空或无法解析"))
        val infos = response.partInfoList.orEmpty()
        val urls = mutableListOf<String>()
        for (partNumber in 1..partCount) {
            val info = infos.firstOrNull { it.partNumber == partNumber } ?: infos.getOrNull(partNumber - 1)
            val url = info?.uploadUrl?.takeIf { it.isNotBlank() }
                ?: return CloudDriveResult.Err(
                    CloudDriveError.InvalidResponse("getUploadUrl 响应缺少第 $partNumber 分片 upload_url")
                )
            urls.add(url)
        }
        return CloudDriveResult.Ok(urls)
    }

    private suspend fun completeUpload(
        driveId: String,
        fileId: String,
        uploadId: String,
        name: String,
        totalSize: Long,
        parentId: String,
        mimeType: String?
    ): CloudDriveResult<CloudDriveItem> {
        val raw = when (val result = postJson(
            PATH_COMPLETE,
            completeReqAdapter.toJson(AliyunCompleteRequest(driveId, fileId, uploadId))
        )) {
            is CloudDriveResult.Ok -> result.value
            is CloudDriveResult.Err -> return CloudDriveResult.Err(result.error)
        }
        val mapped = parseOrNull(raw, fileAdapter)?.let { mapFile(it) }
            ?: CloudDriveItem(id = fileId, name = name, isFolder = false, sizeBytes = totalSize)
        return CloudDriveResult.Ok(
            mapped.copy(
                id = mapped.id.ifBlank { fileId },
                name = mapped.name.ifBlank { name },
                sizeBytes = if (mapped.sizeBytes > 0L) mapped.sizeBytes else totalSize,
                parentId = mapped.parentId ?: parentId,
                mimeType = mapped.mimeType ?: mimeType
            )
        )
    }

    private suspend fun putPart(uploadUrl: String, bytes: ByteArray): CloudDriveError? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(uploadUrl)
            .put(bytes.toRequestBody(OCTET_MEDIA))
            .build()
        try {
            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    null
                } else {
                    val body = response.body?.string().orEmpty().take(300)
                    CloudDriveError.Http(
                        statusCode = response.code,
                        message = "上传分片失败 ${response.code}: $body",
                        retryable = response.code == 429 || response.code >= 500
                    )
                }
            }
        } catch (e: Exception) {
            CloudDriveError.Network("上传分片网络异常: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun postJson(path: String, jsonBody: String): CloudDriveResult<String> =
        when (val outcome = authedPost(path, jsonBody)) {
            is HttpOutcome.Success -> CloudDriveResult.Ok(outcome.body)
            is HttpOutcome.Failure -> CloudDriveResult.Err(outcome.error)
        }

    private suspend fun authedPost(path: String, jsonBody: String): HttpOutcome {
        val initial = tokenSource.accessToken(accountId)
        var token = when (initial) {
            is TokenOutcome.Success -> initial.accessToken
            TokenOutcome.NeedsReauth -> return HttpOutcome.Failure(
                CloudDriveError.NeedsReauth("阿里云盘账号需要重新登录")
            )
            is TokenOutcome.TransientFailure -> return HttpOutcome.Failure(
                CloudDriveError.AuthTemporary("获取阿里云盘令牌暂时失败: ${initial.reason}")
            )
            TokenOutcome.AccountNotFound -> return HttpOutcome.Failure(
                CloudDriveError.NeedsReauth("云盘账号不存在或不是阿里云盘账号")
            )
        }
        var refreshed = false
        while (true) {
            val outcome = withContext(Dispatchers.IO) { executePost(path, jsonBody, token) }
            if (outcome is HttpOutcome.Success) return outcome
            val failure = outcome as HttpOutcome.Failure
            if (failure.error is CloudDriveError.Unauthorized && !refreshed) {
                refreshed = true
                when (val refresh = tokenSource.refreshAccessToken(accountId, CloudProvider.ALIYUN)) {
                    is TokenOutcome.Success -> token = refresh.accessToken
                    TokenOutcome.NeedsReauth -> return HttpOutcome.Failure(
                        CloudDriveError.NeedsReauth("阿里云盘令牌刷新需要重新登录")
                    )
                    is TokenOutcome.TransientFailure -> return HttpOutcome.Failure(
                        CloudDriveError.AuthTemporary("刷新阿里云盘令牌暂时失败: ${refresh.reason}")
                    )
                    TokenOutcome.AccountNotFound -> return HttpOutcome.Failure(
                        CloudDriveError.NeedsReauth("云盘账号不存在或不是阿里云盘账号")
                    )
                }
            } else {
                return failure
            }
        }
    }

    private fun executePost(path: String, jsonBody: String, token: String): HttpOutcome {
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .addHeader("Authorization", "Bearer $token")
            .post(jsonBody.toRequestBody(JSON_MEDIA))
            .build()
        return try {
            httpClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    HttpOutcome.Success(response.code, raw)
                } else {
                    HttpOutcome.Failure(errorFromHttp(response.code, raw))
                }
            }
        } catch (e: Exception) {
            HttpOutcome.Failure(
                CloudDriveError.Network("请求阿里云盘失败: ${e.message ?: e.javaClass.simpleName}")
            )
        }
    }

    private fun errorFromHttp(statusCode: Int, rawBody: String): CloudDriveError {
        val parsed = parseOrNull(rawBody, errorAdapter)
        val code = parsed?.code?.takeIf { it.isNotBlank() }
        val message = parsed?.message?.takeIf { it.isNotBlank() } ?: rawBody.take(300)
        val detail = if (code != null && !message.contains(code)) "$code: $message" else message
        if (statusCode == 401 || (code != null && code in AUTH_ERROR_CODES)) {
            return CloudDriveError.Unauthorized(statusCode, detail)
        }
        if (statusCode == 409 || code?.startsWith("AlreadyExist") == true) {
            return CloudDriveError.Conflict(detail)
        }
        if (statusCode == 404 || code?.startsWith("NotFound") == true) {
            return CloudDriveError.NotFound(detail)
        }
        return CloudDriveError.Http(
            statusCode = statusCode,
            message = detail,
            retryable = statusCode == 429 || statusCode >= 500
        )
    }

    private fun mapFile(dto: AliyunFileDto): CloudDriveItem {
        val contentHash = dto.contentHash?.takeIf { it.isNotBlank() }
        val algorithm = CloudContentHashAlgorithm.parse(dto.contentHashName)
            ?: if (contentHash != null) CloudContentHashAlgorithm.UNKNOWN else null
        val mimeType = dto.mimeType?.takeIf { it.isNotBlank() }
        val isVideo = dto.category == "video" || mimeType?.startsWith("video/") == true
        return CloudDriveItem(
            id = dto.fileId.orEmpty(),
            name = dto.name.orEmpty(),
            isFolder = dto.type == "folder",
            sizeBytes = dto.size ?: 0L,
            createdMillis = parseIsoMillis(dto.createdAt),
            modifiedMillis = parseIsoMillis(dto.updatedAt),
            contentHash = contentHash,
            hashAlgorithm = algorithm,
            eTag = null,
            parentId = dto.parentFileId,
            mimeType = mimeType,
            deleted = false,
            isVideo = isVideo
        )
    }

    private fun parseIsoMillis(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull()
    }

    private fun parentPathOf(remotePath: String): String {
        val normalized = remotePath.trim().trim('/')
        val slash = normalized.lastIndexOf('/')
        return if (slash < 0) "" else normalized.substring(0, slash)
    }

    private fun fileNameOf(remotePath: String): String? {
        val normalized = remotePath.trim().trim('/')
        if (normalized.isEmpty()) return null
        val slash = normalized.lastIndexOf('/')
        val name = if (slash < 0) normalized else normalized.substring(slash + 1)
        return name.takeIf { it.isNotBlank() }
    }

    private fun joinPath(parentPath: String, name: String): String {
        val parent = parentPath.trim().trim('/')
        return if (parent.isEmpty() || parent.equals("root", ignoreCase = true)) "/$name" else "/$parent/$name"
    }

    private fun <T> parseOrNull(raw: String, adapter: JsonAdapter<T>): T? =
        runCatching { adapter.fromJson(raw) }.getOrNull()

    private sealed class HttpOutcome {
        data class Success(val statusCode: Int, val body: String) : HttpOutcome()
        data class Failure(val error: CloudDriveError) : HttpOutcome()
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://openapi.alipan.com"
        const val DEFAULT_PART_SIZE_BYTES = 8 * 1024 * 1024
        private const val MAX_LIST_PAGES = 10_000

        private const val PATH_GET_BY_PATH = "/adrive/v1.0/openFile/get_by_path"
        private const val PATH_LIST = "/adrive/v1.0/openFile/list"
        private const val PATH_CREATE = "/adrive/v1.0/openFile/create"
        private const val PATH_GET_UPLOAD_URL = "/adrive/v1.0/openFile/getUploadUrl"
        private const val PATH_COMPLETE = "/adrive/v1.0/openFile/complete"
        private const val PATH_GET_DOWNLOAD_URL = "/adrive/v1.0/openFile/getDownloadUrl"
        private const val PATH_UPDATE = "/adrive/v1.0/openFile/update"
        private const val PATH_MOVE = "/adrive/v1.0/openFile/move"
        private const val PATH_DELETE = "/adrive/v1.0/openFile/delete"
        private const val PATH_TRASH = "/adrive/v1.0/openFile/recyclebin/trash"
        private const val PATH_SPACE_INFO = "/adrive/v1.0/user/getSpaceInfo"
        private const val PATH_DRIVE_INFO = "/adrive/v1.0/user/getDriveInfo"

        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val OCTET_MEDIA = "application/octet-stream".toMediaType()

        private val AUTH_ERROR_CODES = setOf(
            "AccessTokenInvalid",
            "AccessTokenExpired",
            "InvalidAccessToken",
            "TokenExpired",
            "InvalidParameter.AccessToken"
        )

        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .build()
        }

        fun defaultHttpClient(): OkHttpClient = sharedClient
    }
}

// ---- OpenAPI DTO（Moshi codegen，字段按官方 SDK 响应结构可空） ----

@JsonClass(generateAdapter = true)
internal data class AliyunFileDto(
    @Json(name = "file_id") val fileId: String? = null,
    @Json(name = "name") val name: String? = null,
    @Json(name = "type") val type: String? = null,
    @Json(name = "size") val size: Long? = null,
    @Json(name = "created_at") val createdAt: String? = null,
    @Json(name = "updated_at") val updatedAt: String? = null,
    @Json(name = "content_hash") val contentHash: String? = null,
    @Json(name = "content_hash_name") val contentHashName: String? = null,
    @Json(name = "parent_file_id") val parentFileId: String? = null,
    @Json(name = "file_extension") val fileExtension: String? = null,
    @Json(name = "mime_type") val mimeType: String? = null,
    @Json(name = "category") val category: String? = null,
    @Json(name = "drive_id") val driveId: String? = null,
    @Json(name = "upload_id") val uploadId: String? = null,
    @Json(name = "part_info_list") val partInfoList: List<AliyunPartInfoDto>? = null,
    @Json(name = "exist") val exist: Boolean? = null
)

@JsonClass(generateAdapter = true)
internal data class AliyunErrorDto(
    @Json(name = "code") val code: String? = null,
    @Json(name = "message") val message: String? = null
)

@JsonClass(generateAdapter = true)
internal data class AliyunListRequest(
    @Json(name = "drive_id") val driveId: String,
    @Json(name = "parent_file_id") val parentFileId: String,
    @Json(name = "limit") val limit: Int,
    @Json(name = "marker") val marker: String? = null
)

@JsonClass(generateAdapter = true)
internal data class AliyunListResponse(
    @Json(name = "items") val items: List<AliyunFileDto>? = null,
    @Json(name = "next_marker") val nextMarker: String? = null
)

@JsonClass(generateAdapter = true)
internal data class AliyunPathRequest(
    @Json(name = "drive_id") val driveId: String,
    @Json(name = "file_path") val filePath: String
)

@JsonClass(generateAdapter = true)
internal data class AliyunFileIdRequest(
    @Json(name = "drive_id") val driveId: String,
    @Json(name = "file_id") val fileId: String
)

@JsonClass(generateAdapter = true)
internal data class AliyunCreateRequest(
    @Json(name = "drive_id") val driveId: String,
    @Json(name = "parent_file_id") val parentFileId: String,
    @Json(name = "name") val name: String,
    @Json(name = "type") val type: String,
    @Json(name = "check_name_mode") val checkNameMode: String? = null,
    @Json(name = "size") val size: Long? = null
)

@JsonClass(generateAdapter = true)
internal data class AliyunPartNumberDto(
    @Json(name = "part_number") val partNumber: Int
)

@JsonClass(generateAdapter = true)
internal data class AliyunPartInfoDto(
    @Json(name = "part_number") val partNumber: Int? = null,
    @Json(name = "upload_url") val uploadUrl: String? = null,
    @Json(name = "part_size") val partSize: Long? = null
)

@JsonClass(generateAdapter = true)
internal data class AliyunGetUploadUrlRequest(
    @Json(name = "drive_id") val driveId: String,
    @Json(name = "file_id") val fileId: String,
    @Json(name = "upload_id") val uploadId: String,
    @Json(name = "part_info_list") val partInfoList: List<AliyunPartNumberDto>
)

@JsonClass(generateAdapter = true)
internal data class AliyunGetUploadUrlResponse(
    @Json(name = "drive_id") val driveId: String? = null,
    @Json(name = "file_id") val fileId: String? = null,
    @Json(name = "upload_id") val uploadId: String? = null,
    @Json(name = "part_info_list") val partInfoList: List<AliyunPartInfoDto>? = null
)

@JsonClass(generateAdapter = true)
internal data class AliyunCompleteRequest(
    @Json(name = "drive_id") val driveId: String,
    @Json(name = "file_id") val fileId: String,
    @Json(name = "upload_id") val uploadId: String
)

@JsonClass(generateAdapter = true)
internal data class AliyunUpdateRequest(
    @Json(name = "drive_id") val driveId: String,
    @Json(name = "file_id") val fileId: String,
    @Json(name = "name") val name: String
)

@JsonClass(generateAdapter = true)
internal data class AliyunMoveRequest(
    @Json(name = "drive_id") val driveId: String,
    @Json(name = "file_id") val fileId: String,
    @Json(name = "to_parent_file_id") val toParentFileId: String,
    @Json(name = "new_name") val newName: String? = null
)

@JsonClass(generateAdapter = true)
internal data class AliyunDownloadUrlResponse(
    @Json(name = "url") val url: String? = null,
    @Json(name = "expiration") val expiration: String? = null
)

@JsonClass(generateAdapter = true)
internal data class AliyunSpaceInfoDto(
    @Json(name = "used_size") val usedSize: Long? = null,
    @Json(name = "total_size") val totalSize: Long? = null
)

@JsonClass(generateAdapter = true)
internal data class AliyunSpaceInfoResponse(
    @Json(name = "personal_space_info") val personalSpaceInfo: AliyunSpaceInfoDto? = null
)

@JsonClass(generateAdapter = true)
internal data class AliyunDriveInfoDto(
    @Json(name = "user_id") val userId: String? = null,
    @Json(name = "name") val name: String? = null,
    @Json(name = "avatar") val avatar: String? = null,
    @Json(name = "default_drive_id") val defaultDriveId: String? = null
)
