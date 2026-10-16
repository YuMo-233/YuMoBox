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
     *
     * 三级兜底（见 ADR 0010）：statSize → MediaStore `_SIZE` 列 → 直接读文件长度。
     * 为什么要这么多级：尺寸是大小预筛门的承重数据，而门的正确性依赖它完整；早期只走 statSize，
     * 部分 provider 返回 UNKNOWN_LENGTH(-1) 就静默记成"缺尺寸"，真机上积累了 171 条残缺身份。
     * 拿不到时用 `Log.w` 明确记录——不静默兜底。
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

        // 一级：statSize（O(1)，不解码、不读文件内容）
        try {
            val size = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            if (size > 0) return size
        } catch (e: Exception) {
            Log.w(TAG, "取文件大小失败（statSize）：$uri (${e.message})")
        }

        // 二级：MediaStore 的 _SIZE 列
        try {
            context.contentResolver.query(
                uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    if (idx >= 0) {
                        val value = cursor.getLong(idx)
                        if (value > 0) return value
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "取文件大小失败（_SIZE 列）：$uri (${e.message})")
        }

        // 三级：file:// 与裸路径形态的直接读取
        uri.path?.let { path ->
            try {
                val file = File(path)
                if (file.exists() && file.length() > 0) return file.length()
            } catch (_: Exception) {
            }
        }

        // 明确记录缺口：这条身份将退化为"只靠地址"
        Log.w(TAG, "取文件大小最终失败，该身份将缺尺寸（退化为只靠地址）：$uri")
        return -1L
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
            Log.w(TAG, "解析文件路径失败（该身份将只有媒体ID槽）：$uri (${e.message})")
            null
        }
    }

    /**
     * 按文件路径反查媒体ID（`_data` 精确匹配，图片库 → 视频库依次查）；
     * 查不到返回 null。隐藏目录（dot 目录）不被 MediaStore 索引，天然查不到。
     * 与 [resolveFilePath] 互为补充：媒体ID ⇒ 文件路径单向必达，文件路径 ⇒ 媒体ID仅索引文件可达。
     */
    fun resolveMediaId(context: Context, path: String): String? {
        val clean = path.removePrefix("file://")
        val collections = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        )
        for (collection in collections) {
            try {
                context.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.DATA}=?",
                    arrayOf(clean),
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        return android.content.ContentUris.withAppendedId(collection, id).toString()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "按路径反查媒体ID失败：$clean (${e.message})")
            }
        }
        return null
    }
}
