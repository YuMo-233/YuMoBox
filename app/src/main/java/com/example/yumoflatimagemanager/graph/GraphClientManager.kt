package com.example.yumoflatimagemanager.graph

import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.microsoft.graph.models.StoragePlanInformation
import com.microsoft.graph.models.User
import com.microsoft.graph.requests.GraphServiceClient
import com.microsoft.graph.requests.UserRequestBuilder
import com.microsoft.identity.client.IAuthenticationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import kotlin.math.log10
import kotlin.math.pow

/**
 * Graph Client Manager - 管理 Microsoft Graph API 客户端和请求
 */
object GraphClientManager {
    private const val TAG = "GraphClientManager"
    
    // Microsoft Graph API 端点
    private const val GRAPH_API_ENDPOINT = "https://graph.microsoft.com/v1.0"
    private const val DRIVE_QUOTA_ENDPOINT = "$GRAPH_API_ENDPOINT/me/drive/quota"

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
        } catch (e: IOException) {
            Log.e(TAG, "网络请求失败: ${e.message}")
            return@withContext null
        } catch (e: Exception) {
            Log.e(TAG, "获取驱动器配额失败: ${e.message}")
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
