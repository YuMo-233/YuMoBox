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
    private const val USER_PHOTO_VALUE_ENDPOINT = "$GRAPH_API_BETA_ENDPOINT/me/photo/%40microsoft.graph.downloadUrl"
    private const val USER_ENDPOINT = "$GRAPH_API_ENDPOINT/me"

    // 文件操作共享客户端：连接池复用，避免每次请求 new 一个（既有只读方法暂不改）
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

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val OCTET_MEDIA = "application/octet-stream".toMediaType()

    /** HTTP 状态码是否值得重试：429 限流、5xx 服务端、网络异常（code=0）。 */
    private fun isRetryable(code: Int): Boolean = code == 0 || code == 429 || code >= 500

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
     */
    suspend fun uploadSmallFile(
        token: String,
        remotePath: String,
        bytes: ByteArray
    ): GraphResult<DriveItemDto> = withContext(Dispatchers.IO) {
        val url = "$GRAPH_API_ENDPOINT/me/drive/root:/$remotePath:/content"
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .put(bytes.toRequestBody(OCTET_MEDIA))
            .build()
        try {
            fileHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext GraphResult.Err(
                        response.code,
                        "上传失败 ${response.code}: ${response.message}",
                        isRetryable(response.code)
                    )
                }
                val body = response.body?.string()
                val item = body?.let { driveItemAdapter.fromJson(it) }
                    ?: return@withContext GraphResult.Err(0, "上传响应无法解析", false)
                GraphResult.Ok(item)
            }
        } catch (e: Exception) {
            GraphResult.Err(0, "上传网络异常: ${e.message}", true)
        }
    }

    /**
     * 列出目录下全部子项（自动跟随 @odata.nextLink 分页）。
     * @param folderPath 相对驱动器根的目录路径，如 "YuMoBox/tags"。
     */
    suspend fun listChildren(token: String, folderPath: String): GraphResult<List<DriveItemDto>> =
        withContext(Dispatchers.IO) {
            val firstUrl = "$GRAPH_API_ENDPOINT/me/drive/root:/$folderPath:/children" +
                "?\$select=name,size,eTag,lastModifiedDateTime,id&\$top=200"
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
     * 获取 OneDrive 存储容量信息
     */
    suspend fun getDriveQuota(accessToken: String): DriveQuotaInfo? = withContext(Dispatchers.IO) {
        try {
            // 创建 OkHttpClient
            val client = OkHttpClient()
            
            // 创建请求
            val request = Request.Builder()
                .url(DRIVE_QUOTA_ENDPOINT)
                .addHeader("Authorization", "Bearer $accessToken")
                .addHeader("Accept", "application/json")
                .build()
            
            // 执行请求
            val response = client.newCall(request).execute()
            
            if (!response.isSuccessful) {
                Log.e(TAG, "获取驱动器配额失败: ${response.code} - ${response.message}")
                return@withContext null
            }
            
            // 解析响应
            val responseBody = response.body?.string() ?: return@withContext null
            Log.d(TAG, "驱动器配额响应: $responseBody")
            
            // 使用正则表达式解析 JSON
            val totalRegex = Regex(""""total"\s*:\s*(\d+)""")
            val usedRegex = Regex(""""used"\s*:\s*(\d+)""")
            
            val totalMatch = totalRegex.find(responseBody)
            val usedMatch = usedRegex.find(responseBody)
            
            if (totalMatch == null || usedMatch == null) {
                Log.e(TAG, "无法解析驱动器配额响应")
                return@withContext null
            }
            
            val totalBytes = totalMatch.groupValues[1].toLong()
            val usedBytes = usedMatch.groupValues[1].toLong()
            
            Log.d(TAG, "总容量: $totalBytes 字节, 已用: $usedBytes 字节")
            
            return@withContext DriveQuotaInfo(
                totalBytes = totalBytes,
                usedBytes = usedBytes
            )
        } catch (e: Exception) {
            Log.e(TAG, "获取驱动器配额失败: ${e.message}")
            return@withContext null
        }
    }
    
    /**
     * 获取用户信息（包括头像URL）
     */
    suspend fun getUserInfo(accessToken: String): UserInfo? = withContext(Dispatchers.IO) {
        try {
            // 创建 OkHttpClient
            val client = OkHttpClient()
            
            // 创建请求
            val request = Request.Builder()
                .url(USER_ENDPOINT)
                .addHeader("Authorization", "Bearer $accessToken")
                .addHeader("Accept", "application/json")
                .build()
            
            // 执行请求
            val response = client.newCall(request).execute()
            
            if (!response.isSuccessful) {
                Log.e(TAG, "获取用户信息失败: ${response.code} - ${response.message}")
                return@withContext null
            }
            
            // 解析响应
            val responseBody = response.body?.string() ?: return@withContext null
            Log.d(TAG, "用户信息响应: $responseBody")
            
            // 使用正则表达式解析 JSON
            val displayNameRegex = Regex(""""displayName"\s*:\s*"([^"]+)"""")
            val photoUrlRegex = Regex(""""photo"\s*:\s*\{[^}]*"@odata.mediaContentType"\s*:\s*"([^"]+)"[^}]*"@odata.mediaEtag"\s*:\s*"([^"]+)"[^}]*"height"\s*:\s*(\d+)[^}]*"width"\s*:\s*(\d+)[^}]*"url"\s*:\s*"([^"]+)"[^}]*\}""")
            
            val displayNameMatch = displayNameRegex.find(responseBody)
            val photoUrlMatch = photoUrlRegex.find(responseBody)
            
            val displayName = displayNameMatch?.groupValues?.get(1) ?: ""
            val photoUrl = photoUrlMatch?.groupValues?.get(6) ?: ""
            
            Log.d(TAG, "用户名: $displayName, 头像URL: $photoUrl")
            
            return@withContext UserInfo(
                displayName = displayName,
                photoUrl = photoUrl
            )
        } catch (e: Exception) {
            Log.e(TAG, "获取用户信息失败: ${e.message}")
            return@withContext null
        }
    }
    
    /**
     * 获取用户头像
     */
    suspend fun getUserPhoto(accessToken: String): ByteArray? = withContext(Dispatchers.IO) {
        try {
            // 创建 OkHttpClient
            val client = OkHttpClient()
            
            // 创建请求 - 使用 /$value 端点获取头像二进制数据
            val request = Request.Builder()
                .url("$USER_PHOTO_ENDPOINT/value")
                .addHeader("Authorization", "Bearer $accessToken")
                .addHeader("Accept", "image/*")
                .build()
            
            // 执行请求
            val response = client.newCall(request).execute()
            
            if (!response.isSuccessful) {
                Log.e(TAG, "获取用户头像失败: ${response.code} - ${response.message}")
                return@withContext null
            }
            
            // 读取响应体为字节数组
            val responseBody = response.body?.bytes() ?: return@withContext null
            Log.d(TAG, "获取用户头像成功，大小: ${responseBody.size} 字节")
            
            return@withContext responseBody
        } catch (e: Exception) {
            Log.e(TAG, "获取用户头像失败: ${e.message}")
            return@withContext null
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
 * 用户信息
 */
data class UserInfo(
    val displayName: String,
    val photoUrl: String
)
