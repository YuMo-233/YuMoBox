package com.example.yumoflatimagemanager.graph

import android.util.Log
import com.example.yumoflatimagemanager.net.AtomicReplace
import com.example.yumoflatimagemanager.net.HttpRetry
import com.example.yumoflatimagemanager.net.StreamDownloader
import com.example.yumoflatimagemanager.sync.mapConcurrent
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    private fun uploadPath(baseUrl: String, parentId: String?, path: String): String =
        if (parentId == null) "$baseUrl/me/drive/root:/$path:"
        else "$baseUrl/me/drive/items/${android.net.Uri.encode(parentId)}:/${android.net.Uri.encode(path)}:"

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
            // 并发下载/上传后，默认 maxRequestsPerHost=5 会把并发压回 5（请求排队 = 伪并发）。
            // 提到 8：配置同步并发 6 + 余量给列目录/取 token。**不加 callTimeout**——大图/大分片
            // 在任何固定整调用上限下都可能被误杀（readTimeout 是"两次读到数据之间"的空闲超时，已足够）。
            .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 8 })
            .build()
    }

    private val graphMoshi: Moshi by lazy { Moshi.Builder().build() }
    private val driveItemAdapter by lazy { graphMoshi.adapter(DriveItemDto::class.java) }
    private val driveChildrenAdapter by lazy { graphMoshi.adapter(DriveChildrenDto::class.java) }
    private val createFolderAdapter by lazy { graphMoshi.adapter(CreateFolderRequest::class.java) }
    private val patchItemAdapter by lazy { graphMoshi.adapter(PatchItemRequest::class.java) }
    private val moveItemAdapter by lazy { graphMoshi.adapter(MoveItemRequest::class.java) }

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val OCTET_MEDIA = "application/octet-stream".toMediaType()

    /** 跨账号迁移必须核对返回项所属的实际父目录，避免同名目录替换后继续复制。 */
    private const val DEFAULT_SELECT =
        "?\$select=name,size,eTag,lastModifiedDateTime,id,folder,file,parentReference,deleted&\$top=200"

    /**
     * 云媒体列目录查询：只取同步需要的字段 + 客户端文件系统时间（保序用）。
     *
     * **不再带 `$expand=thumbnails`**：该字段全代码无消费方（缩略图走 `downloadThumbnail` 按 id 现拉），
     * 白拉会让每页响应显著变大、拉长列目录耗时（真机实测因此触发 readTimeout）。删掉即提速。
     */
    private const val EXPANDED_SELECT =
        "?\$select=name,size,eTag,cTag,lastModifiedDateTime,id,file,folder,fileSystemInfo&\$top=200"

    /**
     * 增量和按目录编号查询都需要时间、父目录和删除状态。
     * 不带 `$top`——delta 由服务端控制页大小；用 `$select` 限制字段即可。
     */
    private const val DELTA_SELECT =
        "?\$select=name,size,eTag,cTag,lastModifiedDateTime,id,file,folder,fileSystemInfo,parentReference,deleted"

    /**
     * upload session 分片大小：320 KiB 的整数倍（取 10 MiB），单片 < 60 MiB。
     *
     * 官方 best practices：稳定高速连接下 10 MiB 最优，推荐区间 5–10 MiB。单文件分片**必须顺序**
     * 上传（协议禁止乱序），故放大分片 = 减少往返次数（每片一次 202），是单文件提速的主要手段。
     */
    internal const val CHUNK_SIZE = 10 * 1024 * 1024

    /** upload session 断点续传的最大重试次数。 */
    private const val MAX_RESUME = 3

    /** 普通请求（下载/列目录/缩略图/回写）的总尝试次数上限（含首次）。 */
    private const val MAX_ATTEMPTS = 3

    /** 小于此大小的文件不做 Range 分片（并行开销大于收益）。 */
    private const val RANGE_MIN_BYTES = 10L * 1024 * 1024

    /** HTTP 状态码是否值得重试：429 限流、5xx 服务端、网络异常（code=0）。全应用共用 [HttpRetry]。 */
    private fun isRetryable(code: Int): Boolean = HttpRetry.isRetryable(code)

    /**
     * 出错时读响应体里的**真实报错**（Graph 的错误码与 message，如 `{"error":{"code":"invalidRequest",
     * "message":"Name from path does not match name from body"}}`）。
     *
     * **为什么必须读它**：OkHttp 在 HTTP/2 下 `response.message` 恒为空（协议取消了 reason phrase），
     * 只记 `response.message` 的报错会变成"失败 400: "——冒号后空，真因全丢。全仓 18 处曾如此。
     * 返回截断到 300 字的文本；读不到返回空串（不抛）。@param response 必须在 `use{}` 内（body 只读一次）。
     */
    internal fun errorBodyText(response: okhttp3.Response): String =
        runCatching { response.body?.string() }.getOrNull().orEmpty().take(300)

    /**
     * 解析 429 的 `Retry-After` 头（秒或 HTTP-date），转毫秒；缺省返回 [defaultMillis]。
     * 上层重试时据此退避，尊重服务端限流窗口（个人版限流按账号算）。
     */
    fun retryAfterMillis(responseCode: Int, retryAfterHeader: String?, defaultMillis: Long = 30_000L): Long =
        HttpRetry.retryAfterMillis(responseCode, retryAfterHeader, defaultMillis)

    /**
     * 5xx/网络异常的指数退避：`base * 2^attempt`，上限 [capMillis]。
     * 纯函数、无随机——便于单测按确定序列锁定（抖动放到 [retrying] 里加，避免污染可测逻辑）。
     */
    fun backoffDelay(attempt: Int, baseMillis: Long = 500L, capMillis: Long = 8_000L): Long =
        HttpRetry.backoffDelay(attempt, baseMillis, capMillis)

    /**
     * 通用重试包装：`body` 返回可重试的 [GraphResult.Err] 时退避后重试，最多 [maxAttempts] 次（含首次）。
     *
     * - 429：优先用 [retryAfterOf]（body 就地解析的 Retry-After），无则退化为指数退避——尊重服务端限流窗口。
     * - 5xx / 网络异常(code=0)：指数退避 [backoffDelay] + 抖动（避免并发请求同步重试形成尖峰）。
     * - 非可重试错误（4xx 业务错）/ 次数耗尽：原样返回。
     *
     * **注意**：调用方把「一次尝试」整个包进 body 时，须保证重试是幂等的（GET/PUT/PATCH/DELETE 皆幂等）；
     * 内部若已有原子替换（写 `.tmp` → rename）或续传语义，重试只会重建临时件，不破坏正确性。
     */
    private suspend fun <T> retrying(
        op: String,
        maxAttempts: Int = MAX_ATTEMPTS,
        retryAfterOf: () -> Long? = { null },
        body: suspend () -> GraphResult<T>
    ): GraphResult<T> = HttpRetry.retrying(
        op = op,
        maxAttempts = maxAttempts,
        retryAfterOf = retryAfterOf,
        // 业务结果适配器：只有 GraphResult.Err 才算失败，可重试性由 Err 自带
        failureOf = { result -> (result as? GraphResult.Err)?.let { HttpRetry.Failure(it.code, it.retryable) } },
        body = body
    )

    /** 抖动：返回 base 的 50%..100%（并发重试错开，避免同步尖峰）。 */
    private fun jitter(baseMillis: Long): Long = HttpRetry.jitter(baseMillis)

    /**
     * 确保目录存在。
     * @param parentPath 父路径（相对驱动器根，如 "" 表示根，"YuMoBox" 表示其下）；传空串时用根 children。
     * @param name 目录名。
     * 201 = 新建成功；409 = 已存在（目录名固定，视为就绪）。
     */
    suspend fun ensureFolder(token: String, parentPath: String, name: String): GraphResult<Unit> =
        when (val created = createFolder(token, parentPath, name)) {
            is GraphResult.Ok -> GraphResult.Ok(Unit)
            is GraphResult.Err -> if (created.code == 409) GraphResult.Ok(Unit) else created
        }

    /** 需要认领新相册时必须取得本次创建返回的目录 ID。冲突不得当作创建成功。 */
    suspend fun createFolder(token: String, parentPath: String, name: String): GraphResult<DriveItemDto> =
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
                        response.isSuccessful -> {
                            val item = response.body?.string()?.let { driveItemAdapter.fromJson(it) }
                            if (item != null) GraphResult.Ok(item)
                            else GraphResult.Err(0, "新目录缺少响应", false)
                        }
                        else -> GraphResult.Err(
                            response.code,
                            "建目录失败 ${response.code}: ${errorBodyText(response)}",
                            isRetryable(response.code)
                        )
                    }
                }
            } catch (e: Exception) {
                GraphResult.Err(0, "建目录网络异常: ${e.message}", true)
            }
        }

    /**
     * 移动云端条目到另一个目录（PATCH driveItem 的 `parentReference.id`，**保留 id 与内容**）。
     *
     * 用于"纯云相册/已接入相册之间真移动照片"：源相册不再有该文件、目标相册有了——
     * 与"下载副本+删源"相比不消耗流量、不重算哈希、eTag 可续用。
     *
     * 409 常见于目标目录已有同名文件；此时可带 [newName] 重试改名落位（上层按需处理）。
     *
     * @param targetFolderId 目标目录的 driveItem id（用 [ensureChildFolderId] 按名解析/创建）。
     * @param newName 目标目录重名时用的新文件名；null = 保持原名（重名由服务端返回 409）。
     */
    suspend fun moveItem(
        token: String,
        id: String,
        targetFolderId: String,
        newName: String? = null
    ): GraphResult<DriveItemDto> = withContext(Dispatchers.IO) {
        val url = "$GRAPH_API_ENDPOINT/me/drive/items/$id"
        val body = moveItemAdapter
            .toJson(MoveItemRequest(parentReference = MoveParentReference(id = targetFolderId), name = newName))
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
                        "移动云端文件失败 ${response.code}: ${errorBodyText(response)}",
                        isRetryable(response.code)
                    )
                }
                val raw = response.body?.string()
                val item = raw?.let { driveItemAdapter.fromJson(it) }
                    ?: return@withContext GraphResult.Err(0, "移动响应无法解析", false)
                GraphResult.Ok(item)
            }
        } catch (e: Exception) {
            GraphResult.Err(0, "移动云端文件网络异常: ${e.message}", true)
        }
    }

    /**
     * 取（必要时创建）`{ROOT}/album/{albumName}` 目录的 driveItem id。
     *
     * 用于"移动照片到已接入/纯云相册"前解析目标云端目录。先列 `{ROOT}/album` 找同名目录；
     * 找不到则建一个（`conflictBehavior=fail`，竞态下已存在按 409 处理=视作就绪）再解析一次。
     *
     * @return 目录 id；网络/建目录失败返回 null。
     */
    suspend fun ensureAlbumFolderId(token: String, albumName: String): String? {
        val root = com.example.yumoflatimagemanager.utils.SyncRoot.ROOT_NAME
        // 1) 已存在 → 直接返回
        findChildFolderId(token, "$root/album", albumName)?.let { return it }
        // 2) 不存在 → 建（archive 父目录先确保存在）
        ensureFolder(token, root, "album")
        val created = ensureFolder(token, "$root/album", albumName)
        if (created is GraphResult.Err) {
            // 409 已由 ensureFolder 归一成 Ok；其余失败仍尝试再解析一次（可能被别处并发建好）
            Log.w(TAG, "建云端相册目录失败 ${created.code}: ${created.message}（尝试再解析）")
        }
        return findChildFolderId(token, "$root/album", albumName)
    }

    /** 列 [parentPath] 找名为 [name] 的子目录（folder != null），返回其 id。 */
    private suspend fun findChildFolderId(token: String, parentPath: String, name: String): String? =
        when (val r = listChildren(token, parentPath)) {
            is GraphResult.Ok -> r.value.firstOrNull { it.name == name && it.folder != null }?.id
            is GraphResult.Err -> null
        }

    /**
     * 按相册名**只查**云端目录 id（不创建）。`{ROOT}/album/<名>/` 不存在/网络失败返回 null。
     * 供"删除云端/改名/删源云端文件"等**只作用于已存在目录**的场景（要建用 [ensureAlbumFolderId]）。
     */
    suspend fun findAlbumFolderId(token: String, albumName: String): String? {
        val root = com.example.yumoflatimagemanager.utils.SyncRoot.ROOT_NAME
        return findChildFolderId(token, "$root/album", albumName)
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
        baseUrl: String = GRAPH_API_ENDPOINT,
        parentId: String? = null
    ): GraphResult<DriveItemDto> = withContext(Dispatchers.IO) {
        val createOnly = ifMatch == "create-only"
        val url = "${uploadPath(baseUrl, parentId, remotePath)}/content" +
            if (createOnly) "?@microsoft.graph.conflictBehavior=fail" else ""
        val requestBuilder = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
        if (createOnly) requestBuilder.addHeader("If-None-Match", "*")
        else if (ifMatch != null) requestBuilder.addHeader("If-Match", ifMatch)
        val request = requestBuilder
            .put(bytes.toRequestBody(OCTET_MEDIA))
            .build()
        // 429 尊重 Retry-After、5xx/网络异常指数退避——统一走 retrying，避免密集上传打爆账号级限流。
        var retryAfter: Long? = null
        retrying("上传小文件", retryAfterOf = { retryAfter }) {
            retryAfter = null
            try {
                fileHttpClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        if (resp.code == 429) {
                            retryAfter = retryAfterMillis(429, resp.header("Retry-After"))
                        }
                        GraphResult.Err(
                            resp.code,
                            "上传失败 ${resp.code}: ${errorBodyText(resp)}",
                            isRetryable(resp.code)
                        )
                    } else {
                        val body = resp.body?.string()
                        val item = body?.let { driveItemAdapter.fromJson(it) }
                        if (item == null) GraphResult.Err(0, "上传响应无法解析", false)
                        else GraphResult.Ok(item)
                    }
                }
            } catch (e: Exception) {
                GraphResult.Err(0, "上传网络异常: ${e.message}", true)
            }
        }
    }

    /**
     * 列出目录下全部子项（自动跟随 @odata.nextLink 分页）。
     * @param folderPath 相对驱动器根的目录路径，如 "YuMoBox/tags"。
     */
    suspend fun listChildren(token: String, folderPath: String): GraphResult<List<DriveItemDto>> =
        listChildrenInternal(token, folderPath, DEFAULT_SELECT)

    /**
     * 按相对驱动器根的路径取单个条目元数据（`GET /me/drive/root:/{path}`）。
     * 404 返回 `Ok(null)`（条目不存在，与网络/其他失败区分）；其他失败返回 `Err`。
     */
    suspend fun getItemByPath(token: String, remotePath: String): GraphResult<DriveItemDto?> =
        getItem(token, "$GRAPH_API_ENDPOINT/me/drive/root:/$remotePath")

    suspend fun getItemById(token: String, id: String): GraphResult<DriveItemDto?> =
        getItem(token, "$GRAPH_API_ENDPOINT/me/drive/items/${android.net.Uri.encode(id)}")

    private suspend fun getItem(token: String, url: String): GraphResult<DriveItemDto?> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $token")
                .get()
                .build()
            try {
                fileHttpClient.newCall(request).execute().use { response ->
                    when {
                        response.code == 404 -> GraphResult.Ok<DriveItemDto?>(null)
                        !response.isSuccessful -> GraphResult.Err(
                            response.code,
                            "读取条目失败 ${response.code}: ${errorBodyText(response)}",
                            isRetryable(response.code)
                        )
                        else -> {
                            val raw = response.body?.string()
                            val item = raw?.let { driveItemAdapter.fromJson(it) }
                            if (item == null) GraphResult.Err(0, "读取条目响应无法解析", false)
                            else GraphResult.Ok(item)
                        }
                    }
                }
            } catch (e: Exception) {
                GraphResult.Err(0, "读取条目网络异常: ${e.message}", true)
            }
        }

    /**
     * 列出目录子项，额外 `$expand=thumbnails` 拉缩略图与 `fileSystemInfo`（云媒体专用）。
     * 用一次请求拿一批"子项 + 缩略图"，避免逐张再查缩略图触发限流。
     */
    suspend fun listChildrenExpanded(
        token: String,
        folderPath: String
    ): GraphResult<List<DriveItemDto>> =
        listChildrenInternal(token, folderPath, EXPANDED_SELECT)

    /** 成员级操作只按目录 ID 读取，保留 parentReference 供归属复核。 */
    suspend fun listChildrenById(token: String, folderId: String): GraphResult<List<DriveItemDto>> =
        listChildrenInternal(token, folderId, DELTA_SELECT, byId = true)

    /** 列目录分页核心：`selectQuery` 是已拼好的 `?$select=...` 查询串。 */
    private suspend fun listChildrenInternal(
        token: String,
        folderPath: String,
        selectQuery: String,
        byId: Boolean = false
    ): GraphResult<List<DriveItemDto>> = withContext(Dispatchers.IO) {
        val parent = if (byId) "items/${android.net.Uri.encode(folderPath)}" else "root:/$folderPath:"
        val firstUrl = "$GRAPH_API_ENDPOINT/me/drive/$parent/children$selectQuery"
        val collected = mutableListOf<DriveItemDto>()
        var nextUrl: String? = firstUrl
        try {
            while (nextUrl != null) {
                // 当前页请求包一层重试：从**同一 nextUrl** 重试（不从头翻页，幂等）。
                val pageUrl = nextUrl!!
                var retryAfter: Long? = null
                val outcome = retrying("列目录", retryAfterOf = { retryAfter }) {
                    retryAfter = null
                    val request = Request.Builder()
                        .url(pageUrl)
                        .addHeader("Authorization", "Bearer $token")
                        .get()
                        .build()
                    try {
                        fileHttpClient.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) {
                                if (response.code == 429) {
                                    retryAfter = retryAfterMillis(429, response.header("Retry-After"))
                                }
                                GraphResult.Err(
                                    response.code,
                                    "列目录失败 ${response.code}: ${errorBodyText(response)}",
                                    isRetryable(response.code)
                                )
                            } else {
                                val raw = response.body?.string()
                                if (raw == null) GraphResult.Err(0, "列目录响应为空", false)
                                else {
                                    val page = driveChildrenAdapter.fromJson(raw)
                                    if (page == null) GraphResult.Err(0, "列目录响应无法解析", false)
                                    else GraphResult.Ok(page)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        GraphResult.Err(0, "列目录网络异常: ${e.message}", true)
                    }
                }
                if (outcome is GraphResult.Err) return@withContext outcome
                val page = (outcome as GraphResult.Ok).value
                page.value?.let { collected.addAll(it) }
                // nextLink 是绝对 URL，直接请求，不再拼前缀
                nextUrl = page.nextLink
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
        val pages = HashSet<String>()
        var newDelta: String? = null
        try {
            while (nextUrl != null) {
                // 逐页重试同一 pageUrl（不改 deltaLink 语义：重试的是"取这一页"，不是"重新开始 delta"）。
                val pageUrl = nextUrl!!
                if (!pages.add(pageUrl)) return@withContext GraphResult.Err(0, "delta 分页重复", false)
                var retryAfter: Long? = null
                val outcome = retrying("delta", retryAfterOf = { retryAfter }) {
                    retryAfter = null
                    val request = Request.Builder()
                        .url(pageUrl)
                        .addHeader("Authorization", "Bearer $token")
                        .get()
                        .build()
                    try {
                        fileHttpClient.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) {
                                if (response.code == 429) {
                                    retryAfter = retryAfterMillis(429, response.header("Retry-After"))
                                }
                                GraphResult.Err(
                                    response.code,
                                    "delta 失败 ${response.code}: ${errorBodyText(response)}",
                                    isRetryable(response.code)
                                )
                            } else {
                                val raw = response.body?.string()
                                if (raw == null) GraphResult.Err(0, "delta 响应为空", false)
                                else {
                                    val page = driveChildrenAdapter.fromJson(raw)
                                    if (page == null) GraphResult.Err(0, "delta 响应无法解析", false)
                                    else GraphResult.Ok(page)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        GraphResult.Err(0, "delta 网络异常: ${e.message}", true)
                    }
                }
                if (outcome is GraphResult.Err) return@withContext outcome
                val page = (outcome as GraphResult.Ok).value
                val entries = page.value ?: return@withContext GraphResult.Err(0, "delta 分页缺少 value", false)
                collected.addAll(entries)
                // 有 nextLink 就继续翻页；没有则本轮结束，deltaLink 是下轮的起点
                if (page.nextLink != null) {
                    nextUrl = page.nextLink
                } else {
                    newDelta = page.deltaLink
                    nextUrl = null
                }
            }
            // 识别作用域根：本批 folder 项里，parentReference.id 不在本批 id 集合内的那个，
            // 就是请求的 album/ 目录自身（它的父在 album 之外）。仅首轮全量时有此特征；
            // 增量批次里若未出现则返回 null（缓存里已有正确集合，不需要它）。
            val ids = collected.mapNotNull { it.id }.toSet()
            val scopeRoot = if (deltaLink == null) {
                collected.firstOrNull { it.folder != null && it.parentReference?.id !in ids }?.id
            } else null
            GraphResult.Ok(DeltaPage(collected, newDelta, scopeRoot))
        } catch (e: Exception) {
            GraphResult.Err(0, "delta 网络异常: ${e.message}", true)
        }
    }

    /**
     * 对配置同步的**单个子目录**做 delta（ADR 0044）。
     *
     * 与 [listAlbumDelta] 的差别：作用域是 `{ROOT}/<dirName>`（`tags` / `tag_groups` /
     * `tags_recycle` / `watermarks` / `config` 之一），不是 `album/` 整棵媒体树。
     * **刻意不做根级 delta**：`{ROOT}:/delta` 会把 album/ 下一万张照片一起拉下来。
     * 固定 5 个目录各一次 delta，请求数不随数据量增长。
     *
     * 用途：拿到**云端确实被删除**的项（`deleted != null`），而不是靠"全量列举里没有"去猜。
     *
     * 首轮 [deltaLink] 为空 → 返回当前全量并给出续链；之后只返回变更。
     * 410/404（链过期）原样返回 Err，由调用方清链回退全量（回退那轮没有删除事件，安全）。
     */
    suspend fun listDirDelta(
        token: String,
        dirPath: String,
        deltaLink: String?
    ): GraphResult<DeltaPage> = withContext(Dispatchers.IO) {
        var nextUrl: String? = deltaLink
            ?: "$GRAPH_API_ENDPOINT/me/drive/root:/$dirPath:/delta$DELTA_SELECT"
        val collected = mutableListOf<DriveItemDto>()
        var newDelta: String? = null
        try {
            while (nextUrl != null) {
                val pageUrl = nextUrl!!
                var retryAfter: Long? = null
                val outcome = retrying("config delta", retryAfterOf = { retryAfter }) {
                    retryAfter = null
                    val request = Request.Builder()
                        .url(pageUrl)
                        .addHeader("Authorization", "Bearer $token")
                        .get()
                        .build()
                    try {
                        fileHttpClient.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) {
                                if (response.code == 429) {
                                    retryAfter = retryAfterMillis(429, response.header("Retry-After"))
                                }
                                GraphResult.Err(
                                    response.code,
                                    "config delta 失败 ${response.code}: ${errorBodyText(response)}",
                                    isRetryable(response.code)
                                )
                            } else {
                                val raw = response.body?.string()
                                if (raw == null) GraphResult.Err(0, "config delta 响应为空", false)
                                else {
                                    val page = driveChildrenAdapter.fromJson(raw)
                                    if (page == null) GraphResult.Err(0, "config delta 响应无法解析", false)
                                    else GraphResult.Ok(page)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        GraphResult.Err(0, "config delta 网络异常: ${e.message}", true)
                    }
                }
                if (outcome is GraphResult.Err) return@withContext outcome
                val page = (outcome as GraphResult.Ok).value
                page.value?.let { collected.addAll(it) }
                if (page.nextLink != null) {
                    nextUrl = page.nextLink
                } else {
                    newDelta = page.deltaLink
                    nextUrl = null
                }
            }
            // 作用域根：本批 folder 项里 parentReference.id 不在本批 id 集合内的那个。
            // 对配置同步没有意义（它只关心文件），但保持与 listAlbumDelta 同形便于复用解析。
            val ids = collected.mapNotNull { it.id }.toSet()
            val scopeRoot = collected.firstOrNull { it.folder != null && it.parentReference?.id !in ids }?.id
            GraphResult.Ok(DeltaPage(collected, newDelta, scopeRoot))
        } catch (e: Exception) {
            GraphResult.Err(0, "config delta 网络异常: ${e.message}", true)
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
        val tmp = java.io.File(sink.parentFile, sink.name + ".tmp")
        var retryAfter: Long? = null
        // 重试只重建 .tmp 再 rename（幂等）；rename 失败是不可重试错误，不会进重试。
        retrying("下载缩略图", retryAfterOf = { retryAfter }) {
            retryAfter = null
            try {
                val request = Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer $token")
                    .get()
                    .build()
                fileHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        if (response.code == 429) {
                            retryAfter = retryAfterMillis(429, response.header("Retry-After"))
                        }
                        GraphResult.Err(
                            response.code,
                            "缩略图下载失败 ${response.code}: ${errorBodyText(response)}",
                            isRetryable(response.code)
                        )
                    } else {
                        val body = response.body
                        if (body == null) {
                            GraphResult.Err(0, "缩略图响应为空", false)
                        } else {
                            sink.parentFile?.mkdirs()
                            body.byteStream().use { input ->
                                tmp.outputStream().use { output -> input.copyTo(output) }
                            }
                            val err = replaceWithBackup(tmp, sink)
                            if (err != null) GraphResult.Err(0, "缩略图$err", false)
                            else GraphResult.Ok(Unit)
                        }
                    }
                }
            } catch (e: Exception) {
                tmp.delete()
                GraphResult.Err(0, "缩略图网络异常: ${e.message}", true)
            }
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
     * @param ifMatch 可选乐观锁：传云端当前 eTag，云端已变则 412（并发冲突，上层以云端为准）。
     */
    suspend fun uploadLargeFile(
        token: String,
        remotePath: String,
        file: java.io.File,
        ifMatch: String? = null,
        baseUrl: String = GRAPH_API_ENDPOINT,
        parentId: String? = null
    ): GraphResult<DriveItemDto> = withContext(Dispatchers.IO) {
        val total = file.length()
        if (total == 0L) return@withContext uploadSmallFile(token, remotePath, ByteArray(0), ifMatch, baseUrl = baseUrl, parentId = parentId)

        // 1) 建上传会话
        val sessionUrl = "${uploadPath(baseUrl, parentId, remotePath)}/createUploadSession"
        // **name 必须取自路径末段**，不能取 `file.name`：Graph 校验"路径里的 name 必须等于 body 里的 name"，
        // 否则 400 invalidRequest「Name from path does not match name from body」。真机大文件走 content:// 时
        // 先落成临时文件（upload_core_<id>.tmp），`file.name` 是 .tmp → 与路径末段（真实图名）不符 → 必 400。
        // 小文件（直传）body 不带 name，故小图从不触发（真机只有 >4MB 那张失败）。
        val remoteName = fileNameOfRemotePath(remotePath)
        val conflict = if (ifMatch == "create-only") "fail" else "replace"
        val createBody = """{"item":{"@microsoft.graph.conflictBehavior":"$conflict","name":"${jsonEscape(remoteName)}"}}"""
        val sessionRequest = Request.Builder()
            .url(sessionUrl)
            .addHeader("Authorization", "Bearer $token")
            .apply {
                if (ifMatch == "create-only") addHeader("If-None-Match", "*")
                else if (ifMatch != null) addHeader("If-Match", ifMatch)
            }
            .post(createBody.toRequestBody(JSON_MEDIA))
            .build()
        val uploadUrl: String = try {
            fileHttpClient.newCall(sessionRequest).execute().use { resp ->
                if (!resp.isSuccessful) {
                    // Graph 的报错原因（如 400 的 invalidRequest 明细）在 body 里，必须读（见 errorBodyText）。
                    return@withContext GraphResult.Err(
                        resp.code,
                        "创建上传会话失败 ${resp.code}: ${errorBodyText(resp)}",
                        isRetryable(resp.code)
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
                            // 429 必须先等 Retry-After 再续传：延迟重试会连撞限流（旧实现无 delay）。
                            if (r.code == 429) {
                                val wait = retryAfterMillis(429, r.header("Retry-After"))
                                Log.w(TAG, "分片被限流(429)，${wait}ms 后从续传点继续")
                                delay(wait)
                            }
                            // 服务端可重试错误：查 nextExpectedRanges 续传
                            offset = queryNextOffset(uploadUrl) ?: (end + 1)
                        }
                        else -> {
                            // 同 createUploadSession：Graph 的失败原因在 body 里（见 errorBodyText）。
                            return@withContext GraphResult.Err(
                                r.code,
                                "分片上传失败 ${r.code}（offset=$offset/$total）: ${errorBodyText(r)}",
                                isRetryable(r.code)
                            )
                        }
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
     * 取远端路径的**最后一段**（文件名）。用于 createUploadSession 的 body.name——
     * Graph 要求它等于路径末段，否则 400（见 [uploadLargeFile] 内注释）。纯函数，便于单测/变异。
     */
    internal fun fileNameOfRemotePath(remotePath: String): String =
        remotePath.substringAfterLast('/').ifBlank { remotePath }

    /**
     * JSON 字符串值的最小转义（反斜杠与双引号）。文件名可能含这些字符，直接拼进手写 JSON 会破坏结构。
     * 纯函数，便于单测/变异。
     */
    internal fun jsonEscape(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")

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
        // 普通下载走 /content（Graph 会 302 到 CDN，OkHttp 自动跟随）。**不预取 downloadUrl**：
        // 那要多一次元数据 GET，对配置同步的成百上千个小 JSON 是纯亏（一个 302 换个 GET 无收益）。
        // 大文件的直链 + Range 并行另见 [downloadFileRanged]。
        //
        // 实现委派 [StreamDownloader]（全应用唯一流式下载器）：重试/429 退避/长度校验/原子替换
        // 与「应用内更新」APK 下载共用同一条代码路径；此处不传 control/onProgress，云图行为不变。
        val url = "$GRAPH_API_ENDPOINT/me/drive/items/$id/content"
        when (
            val result = StreamDownloader.download(
                client = fileHttpClient,
                requestBuilder = {
                    Request.Builder()
                        .url(url)
                        .addHeader("Authorization", "Bearer $token")
                        .get()
                        .build()
                },
                sink = sink,
                op = "下载文件",
                maxAttempts = MAX_ATTEMPTS,
                errorBody = { response -> errorBodyText(response) }
            )
        ) {
            is StreamDownloader.Result.Ok -> GraphResult.Ok(Unit)
            is StreamDownloader.Result.Failed -> GraphResult.Err(result.code, result.message, result.retryable)
        }
    }

    /**
     * 大文件下载（直链 + Range 分片并行），仅用于查看器拉**原图**这类「单个大文件、值得多路」的场景。
     *
     * 与 [downloadFile] 的差别：
     * - 先用 [getDownloadUrl] 取预认证直链（CDN host，带 Range 能力）；取不到则回退 [downloadFile]。
     * - 直链可 `Range` 分片，用 [concurrency] 路并行拉各段、按偏移写入同一临时文件后再原子 rename。
     *
     * 仍写 `.tmp` → rename，保序红线的"文件完整后才能写 EXIF"前提不变。
     * @param concurrency 分片并行度（1 = 退化为顺序单流）
     */
    suspend fun downloadFileRanged(
        token: String,
        id: String,
        sink: java.io.File,
        concurrency: Int = 3
    ): GraphResult<Unit> = withContext(Dispatchers.IO) {
        val directUrl = getDownloadUrl(token, id) ?: return@withContext downloadFile(token, id, sink)
        val tmp = java.io.File(sink.parentFile, sink.name + ".tmp")
        try {
            // 1) 探测总长度与 Range 支持：先发一次 GET 拿 Content-Length（Accept-Ranges 不总返回，
            //    以实际 Range 请求成不成作为后手——失败即整文件重来走 downloadFile）。
            val head = fileHttpClient.newCall(
                Request.Builder().url(directUrl).build()
            ).execute()
            head.use { r ->
                if (!r.isSuccessful) return@withContext downloadFile(token, id, sink)
                val len = r.body?.contentLength() ?: -1L
                if (len <= 0L) return@withContext downloadFile(token, id, sink)
                sink.parentFile?.mkdirs()
                if (concurrency <= 1 || len < RANGE_MIN_BYTES) {
                    // 小文件或禁用并行：单流写盘（复用上面的连接体）
                    r.body?.byteStream()?.use { input ->
                        tmp.outputStream().use { output -> input.copyTo(output) }
                    }
                } else {
                    if (!downloadRanges(directUrl, tmp, len, concurrency)) {
                        return@withContext downloadFile(token, id, sink)
                    }
                }
            }
            // 原子替换（.bak 中转）：失败时旧文件仍在，绝不"两端皆失"
            val err = replaceWithBackup(tmp, sink)
            if (err != null) GraphResult.Err(0, err, false)
            else GraphResult.Ok(Unit)
        } catch (e: Exception) {
            tmp.delete()
            GraphResult.Err(0, "下载网络异常: ${e.message}", true)
        }
    }

    /**
     * 按 [concurrency] 路并行拉 Range 段，各段用 [java.io.RandomAccessFile] 按偏移写入 [dest]。
     * @return 全部段成功返回 true；任一段失败返回 false（调用方回退整文件下载）
     */
    private suspend fun downloadRanges(
        directUrl: String,
        dest: java.io.File,
        total: Long,
        concurrency: Int
    ): Boolean = withContext(Dispatchers.IO) {
        val chunk = (total + concurrency - 1) / concurrency
        val raf = java.io.RandomAccessFile(dest, "rw")
        try {
            raf.setLength(total)
            (0 until concurrency).map { i ->
                val start = i * chunk
                val end = ((i + 1) * chunk - 1).coerceAtMost(total - 1)
                start to end
            }.filter { it.first <= it.second }
                .mapConcurrent(concurrency) { (start, end) ->
                    try {
                        val req = Request.Builder()
                            .url(directUrl)
                            .addHeader("Range", "bytes=$start-$end")
                            .build()
                        fileHttpClient.newCall(req).execute().use { resp ->
                            if (resp.code != 206 && resp.code != 200) return@mapConcurrent false
                            val bytes = resp.body?.bytes() ?: return@mapConcurrent false
                            if (bytes.size.toLong() != (end - start + 1)) return@mapConcurrent false
                            synchronized(raf) {
                                raf.seek(start)
                                raf.write(bytes)
                            }
                            true
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Range 段下载失败 ${start}-${end}: ${e.message}")
                        false
                    }
                }
                .all { it }
        } finally {
            runCatching { raf.close() }
        }
    }

    /**
     * 阻塞版下载（供在后台 Thread 里调用，如查看器放大触发拉原图）。内部复用 [downloadFile]。
     * @return 是否成功落盘
     */
    fun downloadFileBlocking(token: String, id: String, sink: java.io.File): Boolean =
        kotlinx.coroutines.runBlocking { downloadFile(token, id, sink) is GraphResult.Ok }

    /**
     * 阻塞版"大原图"下载（直链 + 按大小自动 Range 并行），供查看器放大拉原图。
     * 小于 [RANGE_MIN_BYTES] 自动单流，不额外开销。
     */
    fun downloadFileRangedBlocking(token: String, id: String, sink: java.io.File): Boolean =
        kotlinx.coroutines.runBlocking { downloadFileRanged(token, id, sink) is GraphResult.Ok }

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
                    Log.w(TAG, "取直链失败 ${resp.code} ${errorBodyText(resp)}")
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

    /** 无条件删除保留旧幂等语义。条件删除不能把 404 当作成功的版本证明。 */
    suspend fun deleteItem(token: String, id: String, ifMatch: String? = null): GraphResult<Unit> = withContext(Dispatchers.IO) {
        val url = "$GRAPH_API_ENDPOINT/me/drive/items/${android.net.Uri.encode(id)}"
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .apply { if (ifMatch != null) addHeader("If-Match", ifMatch) }
            .delete()
            .build()
        try {
            fileHttpClient.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> GraphResult.Ok(Unit)
                    response.code == 404 && ifMatch == null -> GraphResult.Ok(Unit)
                    else -> GraphResult.Err(
                        response.code,
                        "删除失败 ${response.code}: ${errorBodyText(response)}",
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
        lastModifiedDateTime: String? = null,
        ifMatch: String? = null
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
            .apply { if (ifMatch != null) addHeader("If-Match", ifMatch) }
            .patch(body)
            .build()
        var retryAfter: Long? = null
        // 保序红线：这条 PATCH 承载拍摄时间，必须尽量成功——加了 429/5xx 退避重试。
        retrying("回写文件时间", retryAfterOf = { retryAfter }) {
            retryAfter = null
            try {
                fileHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        if (response.code == 429) {
                            retryAfter = retryAfterMillis(429, response.header("Retry-After"))
                        }
                        GraphResult.Err(
                            response.code,
                            "回写文件时间失败 ${response.code}: ${errorBodyText(response)}",
                            isRetryable(response.code)
                        )
                    } else {
                        val raw = response.body?.string()
                        val item = raw?.let { driveItemAdapter.fromJson(it) }
                        if (item == null) GraphResult.Err(0, "回写响应无法解析", false)
                        else GraphResult.Ok(item)
                    }
                }
            } catch (e: Exception) {
                GraphResult.Err(0, "回写文件时间网络异常: ${e.message}", true)
            }
        }
    }

    /**
     * 一次 PATCH 要写的 fileSystemInfo 两个时间字段（ISO8601，秒精度）。null = 不写该字段。
     * @param createdIso 承载"拍摄时间"（保序）
     * @param modifiedIso 承载"修改时间"（上传后回写本地真实 mtime，使两端一致）
     */
    data class FsTimes(val createdIso: String? = null, val modifiedIso: String? = null) {
        fun isEmpty(): Boolean = createdIso.isNullOrBlank() && modifiedIso.isNullOrBlank()
    }

    /**
     * 批量回写 fileSystemInfo（`createdDateTime` 保序 + `lastModifiedDateTime` 修改时间对表）。
     * 把 N 个 PATCH 打包成 `$batch`（每批 ≤20），请求数从 N 降到 ⌈N/20⌉。
     *
     * 子请求各自算限流配额：整批 **2xx 不代表每条都成功**，必须按 id 核对 `status`。
     * 对失败的 id 用单条 [patchItemFileSystem]（带重试）补一次——批里的失败不牵连成功的。
     *
     * @param items id → [FsTimes]；两个字段都为空的条目跳过
     * @return id → 最终是否成功
     */
    suspend fun patchFileSystemTimesBatch(
        token: String,
        items: Map<String, FsTimes>
    ): Map<String, Boolean> = withContext(Dispatchers.IO) {
        val entries = items.entries.filter { !it.value.isEmpty() }
        if (entries.isEmpty()) return@withContext emptyMap()
        val result = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        for (group in GraphBatch.chunk(entries)) {
            // body 用嵌套 Map 直接构造（不用 Moshi 二次序列化字符串，避免被当字符串值塞进去）：
            // PATCH 的 JSON 体是 { "fileSystemInfo": { "createdDateTime": "...", "lastModifiedDateTime": "..." } }。
            val built = group.mapIndexed { i, e ->
                val fs = HashMap<String, String>(2)
                e.value.createdIso?.takeIf { it.isNotBlank() }?.let { fs["createdDateTime"] = it }
                e.value.modifiedIso?.takeIf { it.isNotBlank() }?.let { fs["lastModifiedDateTime"] = it }
                BatchRequestDto(
                    id = "p$i",
                    method = "PATCH",
                    url = "/me/drive/items/${e.key}",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = mapOf("fileSystemInfo" to fs)
                )
            }
            val sub = batchRequests(token, built)
            if (sub == null) {
                // 整批请求失败：这批全部回退单条重试
                for (e in group) {
                    result[e.key] = patchItemFileSystem(
                        token, e.key, createdDateTime = e.value.createdIso, lastModifiedDateTime = e.value.modifiedIso
                    ) is GraphResult.Ok
                }
                continue
            }
            group.forEachIndexed { i, e ->
                val r = sub["p$i"]
                val okCode = r?.status != null && r.status in 200..299
                result[e.key] = if (okCode) true
                else patchItemFileSystem(
                    token, e.key, createdDateTime = e.value.createdIso, lastModifiedDateTime = e.value.modifiedIso
                ) is GraphResult.Ok
            }
        }
        result
    }

    /**
     * 批量回写 `createdDateTime`（保序用）。[patchFileSystemTimesBatch] 的薄包装。
     * @param items id → createdDateTime（ISO8601）；为 null 的跳过
     */
    suspend fun patchCreatedDateTimeBatch(
        token: String,
        items: Map<String, String>
    ): Map<String, Boolean> =
        patchFileSystemTimesBatch(token, items.mapValues { FsTimes(createdIso = it.value) })

    /**
     * 发一个 JSON `$batch`（≤20 个子请求）。返回 id → 子响应；整批请求本身失败返回 null。
     * **不做整批自动重试**：调用方按子状态决定是否单条重试（整批重试会连撞限流）。
     */
    suspend fun batchRequests(
        token: String,
        requests: List<BatchRequestDto>
    ): Map<String, BatchSubResponseDto>? = withContext(Dispatchers.IO) {
        if (requests.isEmpty()) return@withContext emptyMap()
        if (requests.size > GraphBatch.MAX_SUB_REQUESTS) {
            // 防御：调用方应先用 GraphBatch.chunk 切开
            Log.w(TAG, "batchRequests 收到 ${requests.size} 个子请求（>${GraphBatch.MAX_SUB_REQUESTS}），只发前 20 个")
        }
        val payload = GraphBatch.MAX_SUB_REQUESTS.let { requests.take(it) }
        val envelopeAdapter = graphMoshi.adapter(BatchRequestEnvelope::class.java)
        val responseAdapter = graphMoshi.adapter(BatchResponseEnvelope::class.java)
        val body = envelopeAdapter.toJson(BatchRequestEnvelope(payload)).toRequestBody(JSON_MEDIA)
        val request = Request.Builder()
            .url("$GRAPH_API_ENDPOINT/\$batch")
            .addHeader("Authorization", "Bearer $token")
            .post(body)
            .build()
        try {
            fileHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "\$batch 失败 ${resp.code}: ${errorBodyText(resp)}")
                    return@withContext null
                }
                val raw = resp.body?.string() ?: return@withContext null
                val parsed = responseAdapter.fromJson(raw) ?: return@withContext null
                GraphBatch.correlate(parsed.responses ?: emptyList())
            }
        } catch (e: Exception) {
            Log.w(TAG, "\$batch 网络异常: ${e.message}")
            null
        }
    }

    /**
     * 改名云端条目（driveItem 的 PATCH name 接口，**不是**删+建——id 不变、内容不变）。
     * 用于"已接入相册改名"（ADR 0031）。
     */
    suspend fun renameItem(token: String, id: String, newName: String, ifMatch: String? = null): GraphResult<DriveItemDto> =
        withContext(Dispatchers.IO) {
            val url = "$GRAPH_API_ENDPOINT/me/drive/items/$id"
            val adapter = graphMoshi.adapter(RenameItemRequest::class.java)
            val body = adapter.toJson(RenameItemRequest(newName)).toRequestBody(JSON_MEDIA)
            val request = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $token")
                .apply { if (ifMatch != null) addHeader("If-Match", ifMatch) }
                .patch(body)
                .build()
            try {
                fileHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext GraphResult.Err(
                            response.code, "改名失败 ${response.code}: ${errorBodyText(response)}", isRetryable(response.code)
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
                    Log.e(TAG, "获取驱动器配额失败: ${response.code} - ${errorBodyText(response)}")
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
                    Log.e(TAG, "获取用户信息失败: ${response.code} - ${errorBodyText(response)}")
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
                    Log.e(TAG, "获取用户头像失败: ${response.code} - ${errorBodyText(response)}")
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
     * 把已写好的 [tmp] 原子替换到 [sink]（下载收尾用）。
     *
     * **为什么不直接 `sink.delete()` 再 rename**：那不是原子替换。rename 一旦失败
     * （跨挂载点、权限、目标被占用），旧文件已删、新文件没到位 → 两端皆失，用户的图就没了。
     *
     * 正确顺序：旧文件先改名为 `.bak` → tmp rename 到位 → 删 `.bak`。
     * 中途任何一步失败都能靠 `.bak` 回滚，最坏保留旧内容。
     *
     * @return null = 成功；否则是需要返回给调用方的错误描述
     */
    internal fun replaceWithBackup(tmp: java.io.File, sink: java.io.File): String? =
        AtomicReplace.replaceWithBackup(tmp, sink)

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
