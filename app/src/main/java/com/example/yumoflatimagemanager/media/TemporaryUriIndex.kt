package com.example.yumoflatimagemanager.media

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import com.example.yumoflatimagemanager.utils.SyncRoot

/**
 * "临时展示图片" content:// URI 的进程级索引。
 *
 * 背景：网格 cell 需要判断图片是否属于 YuMoBox/temporary/（用于画虚线临时边框）。
 * 旧实现每个 cell 首次入场都在 UI 线程同步 query 一次 MediaStore 解析 _DATA 路径，
 * 超快速滚动时每帧进入大量 cell → 每帧几十次主线程 DB 查询，是"即使不加载仍卡"的主因之一。
 *
 * 方案：媒体加载完成后由 [MediaContentManager] 批量查询一次（IO 线程），
 * 把临时目录下的 content URI 收集成 Set；cell 侧只需 O(1) 集合查询，零 DB 调用。
 *
 * 线程模型：refresh 在 IO 线程整体替换集合（@Volatile 引用），
 * UI 线程读集合期间不会读到半更新状态。
 */
object TemporaryUriIndex {

    private const val TAG = "TemporaryUriIndex"

    @Volatile
    private var tempContentUris: Set<String> = emptySet()

    /** file:// 直接看路径；content:// 走预查询索引；其余一律 false */
    fun isTemporaryUri(uri: Uri): Boolean = when (uri.scheme) {
        "file" -> uri.path?.contains("/${SyncRoot.ROOT_NAME}/temporary/") == true
        "content" -> uri.toString() in tempContentUris
        else -> false
    }

    /**
     * 全量刷新索引。在每次媒体全量加载完成后调用（应位于 IO 线程）。
     * 单次查询失败时保留旧索引并记日志，不影响渲染。
     */
    fun refresh(context: Context) {
        val startMs = System.currentTimeMillis()
        val resolved = queryAllTemporary(context)
        tempContentUris = resolved
        Log.d(TAG, "[DBG-temp] refresh count=${resolved.size} 耗时=${System.currentTimeMillis() - startMs}ms")
    }

    /** 分别查询图片与视频集合中 _DATA 位于 YuMoBox/temporary/ 的记录，返回完整 content URI 字符串 */
    private fun queryAllTemporary(context: Context): Set<String> {
        val result = LinkedHashSet<String>()
        collectTemporary(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, result)
        collectTemporary(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, result)
        return result
    }

    private fun collectTemporary(context: Context, collection: Uri, into: MutableSet<String>) {
        try {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DATA} LIKE ?",
                arrayOf("%/${SyncRoot.ROOT_NAME}/temporary/%"),
                null
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    into.add(ContentUris.withAppendedId(collection, id).toString())
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "[DBG-temp] 查询临时媒体失败(collection=${collection.lastPathSegment}): ${e.message}")
        }
    }
}
