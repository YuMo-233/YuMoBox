package com.example.yumoflatimagemanager.data.local

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/**
 * MediaStore 查询的**接缝**：集中 projection 常量、selection 构造与 cursor→id 解析，
 * 消除各调用点自拼 SQL 与各自处理 Build 分支的重复（ADR 0039 之后的形状验证）。
 *
 * 本文件只收「纯 selection 构造 + 一次 id 查询」，不含模型映射；调用点仍自己决定 collection。
 * Q+ 上 `_DATA` 已弃用，一律用 `RELATIVE_PATH`；旧版本退回 `_DATA`。
 */
object MediaStoreQueries {

    val ID_PROJECTION: Array<String> = arrayOf(MediaStore.MediaColumns._ID)

    private val isAtLeastQ: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /**
     * 文件绝对路径 → MediaStore 的 `RELATIVE_PATH` 形态。
     * 去掉 `/storage/emulated/0` 前缀、去首斜杠、补尾斜杠；根目录返回空串。
     */
    fun relativePathOf(path: String): String {
        val relative = path.substringBeforeLast('/', "")
            .substringAfter("storage/emulated/0", "")
            .trimStart('/')
        return if (relative.isEmpty()) "" else "$relative/"
    }

    /**
     * 按文件路径查媒体记录的 selection。
     * Q+ 用 `RELATIVE_PATH = ? AND DISPLAY_NAME = ?`；旧版本用 `DATA = ?`。
     * @return (selection, selectionArgs)
     */
    fun selectionFor(sdkInt: Int, path: String, displayName: String): Pair<String, Array<String>> =
        if (sdkInt >= Build.VERSION_CODES.Q) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?" to
                arrayOf(relativePathOf(path), displayName)
        } else {
            "${MediaStore.MediaColumns.DATA} = ?" to arrayOf(path)
        }

    /**
     * 临时目录（`{root}/temporary/`）下记录的 selection。
     * Q+ 用 `RELATIVE_PATH LIKE ?`（不再读已弃用的 `_DATA`）；旧版本用 `DATA LIKE ?`。
     * @return (selection, selectionArgs)
     */
    fun temporarySelection(sdkInt: Int, rootName: String): Pair<String, Array<String>> =
        if (sdkInt >= Build.VERSION_CODES.Q) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" to arrayOf("%$rootName/temporary/%")
        } else {
            "${MediaStore.MediaColumns.DATA} LIKE ?" to arrayOf("%/$rootName/temporary/%")
        }

    /** 便捷：按文件路径查主集合媒体 id（内部走 [selectionFor]，Q+ 分支自动选对）。 */
    fun queryMediaIdByPath(context: Context, collection: Uri, path: String): Long? {
        val displayName = path.substringAfterLast('/')
        val (selection, args) = selectionFor(Build.VERSION.SDK_INT, path, displayName)
        return queryIds(context, collection, selection, args).firstOrNull()
    }

    /** 执行一次 id 查询，返回全部命中的 `_id`（无命中返回空数组）。异常吞掉并返回空数组。 */
    fun queryIds(
        context: Context,
        collection: Uri,
        selection: String,
        selectionArgs: Array<String>,
    ): LongArray {
        return try {
            context.contentResolver.query(collection, ID_PROJECTION, selection, selectionArgs, null)
                ?.use { cursor ->
                    val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val ids = LongArray(cursor.count)
                    var i = 0
                    while (cursor.moveToNext()) {
                        ids[i++] = cursor.getLong(idColumn)
                    }
                    ids
                } ?: LongArray(0)
        } catch (e: Exception) {
            android.util.Log.w("MediaStoreQueries", "查询 MediaStore 失败: ${e.message}")
            LongArray(0)
        }
    }
}
