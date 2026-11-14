package com.example.yumoflatimagemanager.media

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 写 MediaStore 时间的公用底层（从 [FileOperationManager.updateMediaStore] 抽出的成熟套路）。
 *
 * 套路：`scanFile`（带回调）→ `OnScanCompletedListener` 回传 content uri（[CompletableDeferred] +
 * 超时）→ Q+ 用 `ContentResolver.update` 直接改时间列。
 *
 * **为什么不直接 update 而不 scanFile**：新落盘的文件还没入库，拿不到 uri；且 `DATE_MODIFIED`
 * 由文件 mtime 在重扫时同步而来，直接改该列对非本应用创建的媒体无效（见 [TimeMetadataUpdater]
 * 类注释）。故此处**只写 `DATE_ADDED`/`DATE_TAKEN`**，`DATE_MODIFIED` 交给 mtime + 重扫推导。
 *
 * **视频分表**：`DATE_TAKEN` 图片在 `MediaStore.Images`、视频在 `MediaStore.Video`，写错表无效
 * （旧实现写死 Images 表，对 mp4 静默失效）。
 */
object MediaStoreTimeWriter {

    private const val TAG = "MediaStoreTimeWriter"

    /** scanFile 回调等待上限。超时按"已尽力"继续，绝不无限阻塞（移动/下载链路会整库重扫）。 */
    private const val SCAN_CALLBACK_TIMEOUT_MS = 2000L

    /**
     * 触发媒体扫描并等回调拿 content uri。
     * @param mimeType null = 让系统按扩展名判定
     * @return 扫描完成后的 uri；超时/失败返回 null
     */
    suspend fun scanAndGetUri(context: Context, file: File, mimeType: String?): Uri? {
        val scanned = CompletableDeferred<Uri?>()
        return try {
            android.media.MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                if (mimeType != null) arrayOf(mimeType) else null,
                android.media.MediaScannerConnection.OnScanCompletedListener { _, uri ->
                    scanned.complete(uri)
                }
            )
            withTimeoutOrNull(SCAN_CALLBACK_TIMEOUT_MS) { scanned.await() }
        } catch (e: Exception) {
            Log.w(TAG, "扫描失败: ${file.name} ${e.message}")
            null
        }
    }

    /**
     * Q+ 直接改时间列（≤P 跳过，靠重扫）。
     * @param dateAddedSec `DATE_ADDED`（秒）；null 不写
     * @param dateTakenMillis `DATE_TAKEN`（毫秒）；null 或不 >0 不写
     * @return 是否真的发了 update
     */
    fun updateColumns(
        context: Context,
        uri: Uri,
        isVideo: Boolean,
        dateAddedSec: Long? = null,
        dateTakenMillis: Long? = null
    ): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return false
        return try {
            val cv = ContentValues()
            var changed = false
            if (dateAddedSec != null) {
                cv.put(MediaStore.MediaColumns.DATE_ADDED, dateAddedSec)
                changed = true
            }
            if (dateTakenMillis != null && dateTakenMillis > 0) {
                cv.put(
                    if (isVideo) MediaStore.Video.Media.DATE_TAKEN
                    else MediaStore.Images.Media.DATE_TAKEN,
                    dateTakenMillis
                )
                changed = true
            }
            if (!changed) return false
            context.contentResolver.update(uri, cv, null, null) > 0
        } catch (e: Exception) {
            Log.w(TAG, "改时间列失败: $uri ${e.message}")
            false
        }
    }

    /**
     * 便捷入口：扫描 [file] 并写 `DATE_TAKEN`（视频选 Video 表）。图片下载后靠重扫从 EXIF 反填
     * `DATE_TAKEN`，一般无需调用；**视频写不了 EXIF，必须显式写**。
     */
    suspend fun writeDateTaken(context: Context, file: File, takenMillis: Long, isVideo: Boolean): Boolean {
        if (takenMillis <= 0) return false
        val uri = scanAndGetUri(context, file, null) ?: return false
        return updateColumns(context, uri, isVideo, dateTakenMillis = takenMillis)
    }
}
