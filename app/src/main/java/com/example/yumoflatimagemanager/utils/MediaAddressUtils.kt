package com.example.yumoflatimagemanager.utils

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import java.io.File

/**
 * 媒体地址工具：取文件大小、解析文件路径。
 *
 * 只服务于"地址是缓存"的判定链路——地址可随时丢失、按内容身份与大小重建，
 * 因此这里的失败一律以"拿不到"（-1 / null）表达，不抛异常、不阻塞调用方。
 */
object MediaAddressUtils {

    private const val TAG = "MediaAddressUtils"

    /**
     * 取地址对应文件的大小（字节）；拿不到返回 -1。
     * 支持 content://、file:// 与裸文件路径三种形态。
     */
    fun fileSizeOf(context: Context, uri: Uri): Long {
        // 裸文件路径（updateMediaPath 写入的形态）
        if (uri.scheme == null) {
            val path = uri.path ?: return -1L
            return try {
                val file = File(path)
                if (file.exists()) file.length() else -1L
            } catch (e: Exception) {
                -1L
            }
        }
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        } catch (e: Exception) {
            Log.d(TAG, "取文件大小失败：$uri (${e.message})")
            -1L
        }
    }

    /**
     * 解析媒体地址对应的文件路径（双地址写入用）：content:// 查 DATA 列，file:// 与裸路径直接取 path。
     * 拿不到返回 null —— 地址只是缓存，缺一个形态不影响正确性。
     */
    @Suppress("DEPRECATION", "kotlin:S1874")
    fun resolveFilePath(context: Context, uri: Uri): String? {
        if (uri.scheme == "file" || uri.scheme == null) return uri.path
        if (uri.scheme != "content") return null
        return try {
            context.contentResolver.query(
                uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                    if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "解析文件路径失败：$uri (${e.message})")
            null
        }
    }
}
