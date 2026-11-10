package com.example.yumoflatimagemanager.graph

import android.util.Log
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.pow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Graph Client Manager - 管理 Microsoft Graph API 客户端和请求
 */
object GraphClientManager {
    private const val TAG = "GraphClientManager"

    // Microsoft Graph API 端点
    private const val GRAPH_API_ENDPOINT = "https://graph.microsoft.com/v1.0"
    private const val GRAPH_API_BETA_ENDPOINT = "https://graph.microsoft.com/beta"
    private const val DRIVE_QUOTA_ENDPOINT = "$GRAPH_API_ENDPOINT/me/drive/quota"
    private const val USER_PHOTO_ENDPOINT = "$GRAPH_API_BETA_ENDPOINT/me/photo" // 个人账户需要使用beta端点
    private const val USER_ENDPOINT = "$GRAPH_API_ENDPOINT/me"

    // 共享 HTTP 客户端：连接池复用，避免每次请求 new 一个
    private val fileHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val graphMoshi: Moshi by lazy { Moshi.Builder().build() }
    private val driveItemAdapter by lazy { graphMoshi.adapter(DriveItemDto::class.java) }
    private val driveChildrenAdapter by lazy { graphMoshi.adapter(DriveChildrenDto::class.java) }
    private val createFolderAdapter by lazy { graphMoshi.adapter(CreateFolderRequest::class.java) }
    private val patchItemAdapter by lazy { graphMoshi.adapter(PatchItemRequest::class.java) }

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val OCTET_MEDIA = "application/octet-stream".toMediaType()

    /** 默认列目录查询：只取同步需要的元数据（含 folder/file，供分辨目录与文件）。 */
    private const val DEFAULT_SELECT =
        "?\$select=name,size,eTag,lastModifiedDateTime,id,folder,file&\$top=200"

    /**
     * 云媒体列目录查询：只取同步需要的字段 + 客户端文件系统时间（保序用）。
     *
     * **不再带 `$expand=thumbnails`**：该字段全代码无消费方（缩略图走 `downloadThumbnail` 按 id 现拉），
     * 白拉会让每页响应显著变大、拉长列目录耗时（真机实测因此触发 readTimeout）。删掉即提速。
     */
    private const val EXPANDED_SELECT =
        "?\$select=name,size,eTag,cTag,lastModifiedDateTime,id,file,folder,fileSystemInfo&\$top=200"

    /**
     * delta 查询的字段集：比列目录多要 `parentReference`（把文件归到所属相册目录）。
     * 不带 `$top`——delta 由服务端控制页大小；用 `$select` 限制字段即可。
     */
    private const val DELTA_SELECT =
        "?\$select=name,size,eTag,cTag,lastModifiedDateTime,id,file,folder,fileSystemInfo,parentReference,deleted"

    /** upload session 分片大小：320 KiB 的整数倍（取 5 MiB），单片 < 60 MiB。 */
    private const val CHUNK_SIZE = 5 * 1024 * 1024

    /** upload session 断点续传的最大重试次数。 */
    private const val MAX_RESUME = 3

    /** HTTP 状态码是否值得重试：429 限流、5xx 服务端、网络异常（code=0）。 */
    private fun isRetryable(code: Int): Boolean = code == 0 || code == 429 || code >= 500

    /**
     * 解析 429 的 `Retry-After` 头（秒或 HTTP-date），转毫秒；缺省返回 [defaultMillis]。
     * 上层重试时据此退避，尊重服务端限流窗口（个人版限流按账号算）。
     */
    fun retryAfterMillis(responseCode: Int, retryAfterHeader: String?, defaultMillis: Long = 30_000L): Long {
        if (responseCode != 429 || retryAfterHeader.isNullOrBlank()) return defaultMillis
        retryAfterHeader.trim().toLongOrNull()?.let { seconds ->
            return (seconds * 1000L).coerceIn(1_000L, 300_000L)
        }
        return defaultMillis
    }

    /**
     * 确保目录存在。
     * @param parentPath 父路径（相对驱动器根，如 "" 表示根，"YuMoBox" 表示其下）；传空串时用根 children。
     * @param name 目录名。
     * 201 = 新建成功；409 = 已存在（目录名固定，视为就绪）。
     */
    suspend fun ensureFolder(token: String, parentPath: String, name: String): GraphResult<Unit> =
        withContext(Dispatchers.IO) {
            val url = if (parentPath.isBlank()) {
                "$GRAPH_API_ENDPOINT/me/drive/root/children"
            } else {
                "$GRAPH_API_ENDPOINT/me/drive/root:/$parentPath:/children"
            }
            val body = createFolderAdapter.toJson(CreateFolderRequest(name = name)).toRequestBody(JSON_MEDIA)
            val request = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $token")
                .post(body)
                .build()
            try {
                fileHttpClient.newCall(request).execute().use { response ->
                    when {
                        response.isSuccessful -> GraphResult.Ok(Unit)
                        response.code == 409 -> GraphResult.Ok(Unit) // 已存在即就绪
                        else -> GraphResult.Err(
                            response.code,
                            "建目录失败 ${response.code}: ${response.message}",
                            isRetryable(response.code)
                        )
                    }
                }
            } catch (e: Exception) {
                GraphResult.Err(0, "建目录网络异常: ${e.message}", true)
            }
        }

    /**
     * 上传小文件（<4MB）到指定远端路径，走简单 PUT。
     * @param remotePath 相对驱动器根的完整路径，如 "YuMoBox/tags/tag_1.json"。
     * @param ifMatch 可选乐观锁：传上一轮的 eTag，若云端已变则返回 412（供上层判定冲突）。
     *                传 null 表示无条件覆盖（首次上传 / 已判定本地应赢）。
     */
    suspend fun uploadSmallFile(
        token: String,
        remotePath: String,
        bytes: ByteArray,
        ifMatch: String? = null,
        baseUrl: String = GRAPH_API_ENDPOINT
    ): GraphResult<DriveItemDto> = withContext(Dispatchers.IO) {
        val url = "$baseUrl/me/drive/root:/$remotePath:/content"
        val requestBuilder = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
        if (ifMatch != null) requestBuilder.addHeader("If-Match", ifMatch)
        val request = requestBuilder
            .put(bytes.toRequestBody(OCTET_MEDIA))
            .build()
        try {
            // 429 限流：尊重 Retry-After 退避重试（最多 2 次），避免密集上传打爆账号级限流。
            var attempt = 0
            while (true) {
                val response = fileHttpClient.newCall(request).execute()
                if (response.code == 429 && attempt < 2) {
                    val wait = retryAfterMillis(429, response.header("Retry-After"))
                    response.close()
                    Log.w(TAG, "上传被限流(429)，${wait}ms 后重试（第 ${attempt + 1} 次）")
                    kotlinx.coroutines.delay(wait)
                    attempt++
                    continue
                }
                response.use { resp ->
                    if (!resp.isSuccessful) {
                        return@withContext GraphResult.Err(
                            resp.code,
                            "上传失败 ${resp.code}: ${resp.message}",
                            isRetryable(resp.code)
                        )
                    }
                    val body = resp.body?.string()
                    val item = body?.let { driveItemAdapter.fromJson(it) }
                        ?: return@withContext GraphResult.Err(0, "上传响应无法解析", false)
                    return@withContext GraphResult.Ok(item)
                }
            }
            @Suppress("UNREACHABLE_CODE")
            GraphResult.Err(0, "上传重试耗尽", true)
        } catch (e: Exception) {
            GraphResult.Err(0, "上传网络异常: ${e.message}", true)
        }
    }

    /**
     * 列出目录下全部子项（自动跟随 @odata.nextLink 分页）。
     * @param folderPath 相对驱动器根的目录路径，如 "YuMoBox/tags"。
     */
    suspend fun listChildren(token: String, folderPath: String): GraphResult<List<DriveItemDto>> =
        listChildrenInternal(token, folderPath, DEFAULT_SELECT)

    /**
     * 列出目录子项，额外 `$expand=thumbnails` 拉缩略图与 `fileSystemInfo`（云媒体专用）。
     * 用一次请求拿一批"子项 + 缩略图"，避免逐张再查缩略图触发限流。
     */
    suspend fun listChildrenExpanded(
        token: String,
        folderPath: String
    ): GraphResult<List<DriveItemDto>> =
        listChildrenInternal(token, folderPath, EXPANDED_SELECT)

    /** 列目录分页核心：`selectQuery` 是已拼好的 `?$select=...` 查询串。 */
    private suspend fun listChildrenInternal(
        token: String,
        folderPath: String,
        selectQuery: String
    ): GraphResult<List<DriveItemDto>> = withContext(Dispatchers.IO) {
        val firstUrl = "$GRAPH_API_ENDPOINT/me/drive/root:/$folderPath:/children$selectQuery"
        val collected = mutableListOf<DriveItemDto>()
        var nextUrl: String? = firstUrl
        try {
            while (nextUrl != null) {
                val request = Request.Builder()
                    .url(nextUrl)
                    .addHeader("Authorization", "Bearer $token")
                    .get()
                    .build()
                val outcome = fileHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext GraphResult.Err(
                            response.code,
                            "列目录失败 ${response.code}: ${response.message}",
                            isRetryable(response.code)
                        )
                    }
                    val raw = response.body?.string()
                        ?: return@withContext GraphResult.Err(0, "列目录响应为空", false)
                    driveChildrenAdapter.fromJson(raw)
                        ?: return@withContext GraphResult.Err(0, "列目录响应无法解析", false)
                }
                outcome.value?.let { collected.addAll(it) }
                // nextLink 是绝对 URL，直接请求，不再拼前缀
                nextUrl = outcome.nextLink
            }
            GraphResult.Ok(collected)
        } catch (e: Exception) {
            GraphResult.Err(0, "列目录网络异常: ${e.message}", true)
        }
    }

    /**
     * delta 页结果：变更项 + 新的续链（null 表示本轮无更多）+ 作用域根 id。
     *
     * `scopeRootId` = 请求的 `.../album:/delta` 那个目录自身的 driveItem id。Graph 会把它作为
     * 首项返回（folder 项，name 就是末段名），它不是"已接入的相册"，调用方须排除，
     * 否则主页会多出一个 0 项的根目录相册。
     */
    data class DeltaPage(
        val items: List<DriveItemDto>,
        val deltaLink: String?,
        val scopeRootId: String? = null
    )

    /**
     * delta 拉取 `{ROOT}/album` 子树**变更**（新增/更新/删除）。
     *
     * 首轮（[deltaLink] 为空）：不带 deltaLink，返回**当前全量**并给出续链——用于建立基线。
     * 后续：带上上次的 deltaLink，只返回自那以后的变更。
     * 410（deltaLink 过期）由调用方清链回退首轮（这里原样抛 Err，code=410）。
     */
    suspend fun listAlbumDelta(
        token: String,
        rootName: String,
        deltaLink: String?
    ): GraphResult<DeltaPage> = withContext(Dispatchers.IO) {
        var nextUrl: String? = deltaLink
            ?: "$GRAPH_API_ENDPOINT/me/drive/root:/$rootName/album:/delta$DELTA_SELECT"
        val collected = mutableListOf<DriveItemDto>()
        var newDelta: String? = null
        try {
            while (nextUrl != null) {
                val request = Request.Builder()
                    .url(nextUrl)
                    .addHeader("Authorization", "Bearer $token")
                    .get()
                    .build()
                val outcome = fileHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext GraphResult.Err(
                            response.code,
                            "delta 失败 ${response.code}: ${response.message}",
                            isRetryable(response.code)
                        )
                    }
                    val raw = response.body?.string()
                        ?: return@withContext GraphResult.Err(0, "delta 响应为空", false)
                    driveChildrenAdapter.fromJson(raw)
                        ?: return@withContext GraphResult.Err(0, "delta 响应无法解析", false)
                }
                outcome.value?.let { collected.addAll(it) }
                // 有 nextLink 就继续翻页；没有则本轮结束，deltaLink 是下轮的起点
                if (outcome.nextLink != null) {
                    nextUrl = outcome.nextLink
                } else {
                    newDelta = outcome.deltaLink
                    nextUrl = null
                }
            }
            // 识别作用域根：本批 folder 项里，parentReference.id 不在本批 id 集合内的那个，
            // 就是请求的 album/ 目录自身（它的父在 album 之外）。仅首轮全量时有此特征；
            // 增量批次里若未出现则返回 null（缓存里已有正确集合，不需要它）。
            val ids = collected.mapNotNull { it.id }.toSet()
            val scopeRoot = collected.firstOrNull { it.folder != null && it.parentReference?.id !in ids }?.id
            GraphResult.Ok(DeltaPage(collected, newDelta, scopeRoot))
        } catch (e: Exception) {
            GraphResult.Err(0, "delta 网络异常: ${e.message}", true)
        }
    }

    /**
     * 列出 `{ROOT}/album/` 下的全部子目录（即"已接入的云相册"）。
     * 只保留 folder 项；文件（散落在 album/ 根的）忽略。
     */
    suspend fun listAlbumFolders(token: String, rootName: String): GraphResult<List<DriveItemDto>> =
        when (val r = listChildren(token, "$rootName/album")) {
            is GraphResult.Ok -> GraphResult.Ok(r.value.filter { it.folder != null })
            is GraphResult.Err -> r
        }

    /**
     * 下载缩略图到 [sink]（临时文件原子替换）。
     * @param size Graph 缩略图尺寸语法，如 `c300x300_crop`（自定义裁切）或 `small`。
     * 按 item id 请求：路径会因重命名失效，id 稳定。
     */
    suspend fun downloadThumbnail(
        token: String,
        id: String,
        size: String,
        sink: java.io.File
    ): GraphResult<Unit> = withContext(Dispatchers.IO) {
        val url = "$GRAPH_API_ENDPOINT/me/drive/items/$id/thumbnails/0/$size/content"
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()
        val tmp = java.io.File(sink.parentFile, sink.name + ".tmp")
        try {
            fileHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext GraphResult.Err(
                        response.code,
                        "缩略图下载失败 ${response.code}: ${response.message}",
                        isRetryable(response.code)
                    )
                }
                val body = response.body
                    ?: return@withContext GraphResult.Err(0, "缩略图响应为空", false)
                sink.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                if (sink.exists()) sink.delete()
                if (!tmp.renameTo(sink)) {
                    return@withContext GraphResult.Err(0, "缩略图重命名失败", false)
                }
                GraphResult.Ok(Unit)
            }
        } catch (e: Exception) {
            tmp.delete()
            GraphResult.Err(0, "缩略图网络异常: ${e.message}", true)
        }
    }

    /**
     * 大文件上传（upload session，照片/视频可超 4MB 简单 PUT 上限）。
     *
     * 分片必须为 **320 KiB 的整数倍**（取 5 MiB），单片 < 60 MiB，顺序上传且每片带
     * `Content-Range`。每片响应延长会话过期时间；失败由调用方整轮重试（残余分片由 OneDrive
     * 在会话过期后回收）。上传完成返回最终条目。
     *
     * @param remotePath 相对驱动器根的完整路径，如 "YuMoBox/album/旅行/a.jpg"。
     * @param file 本地源文件。
     */
    suspend fun uploadLargeFile(
        token: String,
        remotePath: String,
        file: java.io.File,
        baseUrl: String = GRAPH_API_ENDPOINT
    ): GraphResult<DriveItemDto> = withContext(Dispatchers.IO) {
        val total = file.length()
        if (total == 0L) return@withContext uploadSmallFile(token, remotePath, ByteArray(0), baseUrl = baseUrl)

        // 1) 建上传会话
        val sessionUrl = "$baseUrl/me/drive/root:/$remotePath:/createUploadSession"
        val createBody = """{"item":{"@microsoft.graph.conflictBehavior":"replace","name":"${file.name}"}}"""
        val sessionRequest = Request.Builder()
            .url(sessionUrl)
            .addHeader("Authorization", "Bearer $token")
            .post(createBody.toRequestBody(JSON_MEDIA))
            .build()
        val uploadUrl: String = try {
            fileHttpClient.newCall(sessionRequest).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext GraphResult.Err(
                        resp.code, "创建上传会话失败 ${resp.code}: ${resp.message}", isRetryable(resp.code)
                    )
                }
                val raw = resp.body?.string()
                    ?: return@withContext GraphResult.Err(0, "上传会话响应为空", false)
                val adapter = graphMoshi.adapter(UploadSessionDto::class.java)
                adapter.fromJson(raw)?.uploadUrl
                    ?: return@withContext GraphResult.Err(0, "上传会话响应无法解析", false)
            }
        } catch (e: Exception) {
            return@withContext GraphResult.Err(0, "创建上传会话网络异常: ${e.message}", true)
        }

        // 2) 分片上传（支持断点续传：失败时查会话 nextExpectedRanges 后从该偏移继续）
        var offset = 0L
        var resumeAttempts = 0
        val raf = java.io.RandomAccessFile(file, "r")
        try {
            while (offset < total) {
                raf.seek(offset)
                val remaining = (total - offset).coerceAtMost(CHUNK_SIZE.toLong()).toInt()
                val chunk = ByteArray(remaining)
                val read = raf.read(chunk)
                if (read <= 0) break
                val end = offset + read - 1
                val body = if (read == CHUNK_SIZE) chunk else chunk.copyOf(read)
                val req = Request.Builder()
                    .url(uploadUrl)
                    .put(body.toRequestBody(OCTET_MEDIA))
                    .addHeader("Content-Range", "bytes $offset-$end/$total")
                    .build()
                val resp = try {
                    fileHttpClient.newCall(req).execute()
                } catch (e: Exception) {
                    // 网络异常：查会话续传点，从那里继续
                    if (resumeAttempts++ < MAX_RESUME) {
                        offset = queryNextOffset(uploadUrl) ?: offset
                        continue
                    }
                    return@withContext GraphResult.Err(0, "分片上传网络异常: ${e.message}", true)
                }
                resp.use { r ->
                    when {
                        r.code == 200 || r.code == 201 -> {
                            val raw = r.body?.string()
                            val adapter = graphMoshi.adapter(DriveItemDto::class.java)
                            val item = raw?.let { adapter.fromJson(it) }
                                ?: return@withContext GraphResult.Err(0, "上传完成响应无法解析", false)
                            return@withContext GraphResult.Ok(item)
                        }
                        r.code == 202 -> { offset = end + 1 } // 已接受，继续下一片
                        isRetryable(r.code) && resumeAttempts++ < MAX_RESUME -> {
                            // 服务端可重试错误：查 nextExpectedRanges 续传
                            offset = queryNextOffset(uploadUrl) ?: (end + 1)
                        }
                        else -> return@withContext GraphResult.Err(
                            r.code, "分片上传失败 ${r.code}: ${r.message}", isRetryable(r.code)
                        )
                    }
                }
            }
            GraphResult.Err(0, "上传未返回最终条目", false)
        } catch (e: Exception) {
            GraphResult.Err(0, "分片上传异常: ${e.message}", true)
        } finally {
            runCatching { raf.close() }
        }
    }

    /**
     * 查上传会话的续传点：GET uploadUrl 返回 `nextExpectedRanges:["起始-结束", ...]`，
     * 取第一段起点（已传字节数）。失败返回 null（调用方回退到原偏移）。
     */
    private suspend fun queryNextOffset(uploadUrl: String): Long? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url(uploadUrl).get().build()
            fileHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val raw = resp.body?.string() ?: return@withContext null
                parseNextOffset(raw)
            }
        } catch (e: Exception) {
            Log.w(TAG, "查续传点失败: ${e.message}")
            null
        }
    }

    /**
     * 解析会话状态 JSON 的 `nextExpectedRanges`（如 `["5242880-"]`），取第一段起点字节。
     * 纯函数，便于单测锁定"断点续传从哪继续"。
     */
    fun parseNextOffset(sessionStatusJson: String): Long? {
        val ranges = try {
            val adapter = graphMoshi.adapter(UploadSessionStatusDto::class.java)
            adapter.fromJson(sessionStatusJson)?.nextExpectedRanges
        } catch (e: Exception) {
            null
        } ?: return null
        return ranges.firstOrNull()?.substringBefore('-')?.trim()?.toLongOrNull()
    }

    /**
     * 下载文件到本地 [sink]（先写临时文件再原子替换，避免中断留下半截文件）。
     * 按 **item id** 而非路径请求：路径可能因重命名/移动失效，id 稳定（同步算法按 id 跟踪）。
     * @param sink 目标文件；内部先写 `sink.tmp`，成功后 rename。
     */
    suspend fun downloadFile(
        token: String,
        id: String,
        sink: java.io.File
    ): GraphResult<Unit> = withContext(Dispatchers.IO) {
        val url = "$GRAPH_API_ENDPOINT/me/drive/items/$id/content"
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()
        val tmp = java.io.File(sink.parentFile, sink.name + ".tmp")
        try {
            fileHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext GraphResult.Err(
                        response.code,
                        "下载失败 ${response.code}: ${response.message}",
                        isRetryable(response.code)
                    )
                }
                val body = response.body
                    ?: return@withContext GraphResult.Err(0, "下载响应为空", false)
                sink.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                // 原子替换：Android/Linux 上 rename 是原子的
                if (sink.exists()) sink.delete()
                if (!tmp.renameTo(sink)) {
                    return@withContext GraphResult.Err(0, "下载后重命名失败", false)
                }
                GraphResult.Ok(Unit)
            }
        } catch (e: Exception) {
            tmp.delete()
            GraphResult.Err(0, "下载网络异常: ${e.message}", true)
        }
    }

    /**
     * 阻塞版下载（供在后台 Thread 里调用，如查看器放大触发拉原图）。内部复用 [downloadFile]。
     * @return 是否成功落盘
     */
    fun downloadFileBlocking(token: String, id: String, sink: java.io.File): Boolean =
        kotlinx.coroutines.runBlocking { downloadFile(token, id, sink) is GraphResult.Ok }

    /**
     * 取条目的 `@microsoft.graph.downloadUrl` 直链（临时鉴权、约 1 小时过期），供 ExoPlayer
     * 在线流播（Range 请求触发分段）。过期后需重新获取——调用方在播放错误时重取。
     * @return 直链；失败返回 null
     */
    suspend fun getDownloadUrl(token: String, id: String): String? = withContext(Dispatchers.IO) {
        // 不 select：直接取整个 item（downloadUrl 默认随响应返回；select 该注解字段语法易踩坑）。
        val url = "$GRAPH_API_ENDPOINT/me/drive/items/$id"
        val request = Request.Builder().url(url).addHeader("Authorization", "Bearer $token").get().build()
        try {
            fileHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "取直链失败 ${resp.code} ${resp.message}")
                    return@withContext null
                }
                val raw = resp.body?.string() ?: return@withContext null
                val adapter = graphMoshi.adapter(DownloadUrlDto::class.java)
                val u = adapter.fromJson(raw)?.downloadUrl
                if (u == null) Log.w(TAG, "直链字段缺失，响应片段: ${raw.take(200)}")
                u
            }
        } catch (e: Exception) {
            Log.w(TAG, "取直链异常: ${e.message}")
            null
        }
    }

    /**
     * 删除云端条目（按 id）。404 视为已删除（幂等）。
     */
    suspend fun deleteItem(token: String, id: String): GraphResult<Unit> = withContext(Dispatchers.IO) {
        val url = "$GRAPH_API_ENDPOINT/me/drive/items/$id"
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .delete()
            .build()
        try {
            fileHttpClient.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> GraphResult.Ok(Unit)
                    response.code == 404 -> GraphResult.Ok(Unit) // 已不存在即达成目标
                    else -> GraphResult.Err(
                        response.code,
                        "删除失败 ${response.code}: ${response.message}",
                        isRetryable(response.code)
                    )
                }
            }
        } catch (e: Exception) {
            GraphResult.Err(0, "删除网络异常: ${e.message}", true)
        }
    }

    /**
     * 回写云端的修改时间（mtime 对表补丁）。
     *
     * 为什么要它：OneDrive 上传后会把 lastModifiedDateTime 改成"上传那一刻"，导致云端时间永远比本地新。
     * 纯时间戳冲突策略若不回写，会**永远让云端覆盖本地**。上传成功后调用本方法把本地真实 mtime 写回云端，
     * 使两端时间可比。
     *
     * @param mtimeMillis 本地文件真实修改时间（毫秒），转成 ISO8601 UTC。
     * @return 更新后的条目（含新 eTag），供上层写入基线——回写会改变 eTag，不重取会让下轮误判云端变更。
     */
    suspend fun patchItemMtime(
        token: String,
        id: String,
        mtimeMillis: Long
    ): GraphResult<DriveItemDto> =
        patchItemFileSystem(token, id, lastModifiedDateTime = mtimeMillisToIso(mtimeMillis))

    /**
     * 泛化的 fileSystemInfo 回写：可分别写 `createdDateTime`（承载照片拍摄时间，保序）与
     * `lastModifiedDateTime`（配置同步的 mtime 对表）。传 null 的字段不写。
     *
     * `createdDateTime` 已在真机实测可写可读（CloudSyncProbeActivity），是"下载后排序保真"
     * 的地基（见 ADR 0031）。
     *
     * @param createdDateTime ISO8601 UTC（秒精度）；null 表示不动。
     * @param lastModifiedDateTime ISO8601 UTC（秒精度）；null 表示不动。
     * @return 更新后的条目（含新 eTag）——回写改变 eTag，上层须重取以免下轮误判云端变更。
     */
    suspend fun patchItemFileSystem(
        token: String,
        id: String,
        createdDateTime: String? = null,
        lastModifiedDateTime: String? = null
    ): GraphResult<DriveItemDto> = withContext(Dispatchers.IO) {
        require(createdDateTime != null || lastModifiedDateTime != null) {
            "patchItemFileSystem 至少要写一个字段"
        }
        val url = "$GRAPH_API_ENDPOINT/me/drive/items/$id"
        val body = patchItemAdapter
            .toJson(
                PatchItemRequest(
                    FileSystemInfo(
                        createdDateTime = createdDateTime,
                        lastModifiedDateTime = lastModifiedDateTime
                    )
                )
            )
            .toRequestBody(JSON_MEDIA)
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .patch(body)
            .build()
        try {
            fileHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext GraphResult.Err(
                        response.code,
                        "回写文件时间失败 ${response.code}: ${response.message}",
                        isRetryable(response.code)
                    )
                }
                val raw = response.body?.string()
                val item = raw?.let { driveItemAdapter.fromJson(it) }
                    ?: return@withContext GraphResult.Err(0, "回写响应无法解析", false)
                GraphResult.Ok(item)
            }
        } catch (e: Exception) {
            GraphResult.Err(0, "回写文件时间网络异常: ${e.message}", true)
        }
    }

    /**
     * 改名云端条目（driveItem 的 PATCH name 接口，**不是**删+建——id 不变、内容不变）。
     * 用于"已接入相册改名"（ADR 0031）。
     */
    suspend fun renameItem(token: String, id: String, newName: String): GraphResult<DriveItemDto> =
        withContext(Dispatchers.IO) {
            val url = "$GRAPH_API_ENDPOINT/me/drive/items/$id"
            val adapter = graphMoshi.adapter(RenameItemRequest::class.java)
            val body = adapter.toJson(RenameItemRequest(newName)).toRequestBody(JSON_MEDIA)
            val request = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $token")
                .patch(body)
                .build()
            try {
                fileHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext GraphResult.Err(
                            response.code, "改名失败 ${response.code}: ${response.message}", isRetryable(response.code)
                        )
                    }
                    val raw = response.body?.string()
                    val item = raw?.let { driveItemAdapter.fromJson(it) }
                        ?: return@withContext GraphResult.Err(0, "改名响应无法解析", false)
                    GraphResult.Ok(item)
                }
            } catch (e: Exception) {
                GraphResult.Err(0, "改名网络异常: ${e.message}", true)
            }
        }

    /**
     * 本地毫秒时间戳 → Graph 需要的 ISO8601 UTC 字符串（秒精度）。
     *
     * 抽成纯函数便于单测：Graph 的 lastModifiedDateTime 是 UTC ISO8601（如 `2026-11-09T07:00:00Z`），
     * 传本地时区字符串会错；截到秒是因为 Graph 只到秒精度、多余小数会被拒。
     */
    fun mtimeMillisToIso(mtimeMillis: Long): String =
        java.time.Instant.ofEpochMilli(mtimeMillis)
            .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
            .toString()

    /**
     * 获取 OneDrive 存储容量信息
     */
    suspend fun getDriveQuota(accessToken: String): DriveQuotaInfo? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(DRIVE_QUOTA_ENDPOINT)
                .addHeader("Authorization", "Bearer $accessToken")
                .addHeader("Accept", "application/json")
                .build()

            fileHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.e(TAG, "获取驱动器配额失败: ${response.code} - ${response.message}")
                    return@use null
                }

                val responseBody = response.body?.string()
                if (responseBody == null) {
                    Log.e(TAG, "驱动器配额响应为空")
                    return@use null
                }
                Log.d(TAG, "驱动器配额响应: $responseBody")

                // 使用正则表达式解析 JSON
                val totalRegex = Regex(""""total"\s*:\s*(\d+)""")
                val usedRegex = Regex(""""used"\s*:\s*(\d+)""")
                val totalMatch = totalRegex.find(responseBody)
                val usedMatch = usedRegex.find(responseBody)

                if (totalMatch == null || usedMatch == null) {
                    Log.e(TAG, "无法解析驱动器配额响应")
                    return@use null
                }

                val totalBytes = totalMatch.groupValues[1].toLong()
                val usedBytes = usedMatch.groupValues[1].toLong()
                Log.d(TAG, "总容量: $totalBytes 字节, 已用: $usedBytes 字节")
                DriveQuotaInfo(totalBytes = totalBytes, usedBytes = usedBytes)
            }
        } catch (e: Exception) {
            Log.e(TAG, "获取驱动器配额失败: ${e.message}")
            null
        }
    }
    
    /**
     * 获取用户信息（包括头像URL）
     */
    suspend fun getUserInfo(accessToken: String): UserInfo? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(USER_ENDPOINT)
                .addHeader("Authorization", "Bearer $accessToken")
                .addHeader("Accept", "application/json")
                .build()

            fileHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.e(TAG, "获取用户信息失败: ${response.code} - ${response.message}")
                    return@use null
                }

                val responseBody = response.body?.string() ?: return@use null
                Log.d(TAG, "用户信息响应: $responseBody")

                val displayNameRegex = Regex(""""displayName"\s*:\s*"([^"]+)"""")

                val displayName = displayNameRegex.find(responseBody)?.groupValues?.get(1) ?: ""
                Log.d(TAG, "用户名: $displayName")

                UserInfo(displayName = displayName)
            }
        } catch (e: Exception) {
            Log.e(TAG, "获取用户信息失败: ${e.message}")
            null
        }
    }
    
    /**
     * 获取用户头像
     */
    suspend fun getUserPhoto(accessToken: String): ByteArray? = withContext(Dispatchers.IO) {
        try {
            // 注意必须是 /photo/$value（含 $）。写成 /photo/value 会被当作一张名为 "value"
            // 的照片，个人账户直接 404 —— 此前头像一直失败就是这个原因。
            val request = Request.Builder()
                .url("$USER_PHOTO_ENDPOINT/\$value")
                .addHeader("Authorization", "Bearer $accessToken")
                .addHeader("Accept", "image/*")
                .build()

            fileHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.e(TAG, "获取用户头像失败: ${response.code} - ${response.message}")
                    return@use null
                }

                val responseBody = response.body?.bytes() ?: return@use null
                Log.d(TAG, "获取用户头像成功，大小: ${responseBody.size} 字节")
                responseBody
            }
        } catch (e: Exception) {
            Log.e(TAG, "获取用户头像失败: ${e.message}")
            null
        }
    }
    
    /**
     * 格式化字节大小为可读格式
     */
    fun formatBytes(bytes: Long): String {
        if (bytes == 0L) return "0 B"
        
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val digitGroups = (log10(bytes.toDouble()) / log10(1024.0)).toInt()
        
        return String.format(
            "%.1f %s",
            bytes / 1024.0.pow(digitGroups.toDouble()),
            units[digitGroups]
        )
    }
}

/**
 * OneDrive 存储容量信息
 */
data class DriveQuotaInfo(
    val totalBytes: Long,
    val usedBytes: Long
) {
    val remainingBytes: Long get() = totalBytes - usedBytes
    val usagePercentage: Float get() = if (totalBytes > 0) usedBytes.toFloat() / totalBytes else 0f
}

/**
 * 用户信息（只保留真实姓名；头像二进制走 [GraphClientManager.getUserPhoto]）
 */
data class UserInfo(
    val displayName: String
)
