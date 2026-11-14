package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.graph.DriveItemDto
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import java.io.File

/**
 * 上传一张本地图到云端 `{ROOT}/album/<相册名>/<文件名>` 的**共享实现**。
 *
 * 从 `MediaSyncReconciler.uploadOne` 上提而来：reconcile（自动双向同步）与
 * [MediaCloudActions] 的"释放空间前先上传"两条路共用同一份上传语义（file:// 与 content:// 通吃、
 * 4MB 分片、上传成功回写拍摄/修改时间保序），避免两份实现漂移。
 *
 * **不选 [MediaCloudUploader]**：那套捆绑 cloudId 标签槽批量登记 + pendingAttach 进度状态，
 * 属"整册接入"专属；这里只要"传一张、拿回 remoteId"。
 */
object CloudMediaUploadCore {

    private const val TAG = "CloudMediaUploadCore"
    private const val SMALL_FILE_LIMIT = 4L * 1024 * 1024

    /**
     * 把一张本地图的内容**按大小选直传/分片**上传到 [remotePath]（不含时间回写）。
     * file:// 直读；content:// 小文件直读字节、大文件先落临时文件再分片（避免 OOM）。
     * 返回 GraphResult；读不到内容返回 null。
     *
     * 抽出来给 [uploadMediaItem]（单张 + 时间 PATCH）与 [MediaCloudUploader.attachAlbums]（整册 + 批量 PATCH）共用，
     * 消除"4MB 分片判定"在两处的重复。
     */
    suspend fun putImageBytes(
        context: Context,
        token: String,
        remotePath: String,
        img: ImageItem,
        ifMatch: String? = null
    ): GraphResult<DriveItemDto>? {
        return when {
            img.uri.scheme == "file" -> {
                val f = img.uri.path?.let { File(it) } ?: return null
                if (!f.exists()) return null
                if (f.length() <= SMALL_FILE_LIMIT) {
                    GraphClientManager.uploadSmallFile(token, remotePath, f.readBytes(), ifMatch)
                } else {
                    GraphClientManager.uploadLargeFile(token, remotePath, f, ifMatch)
                }
            }
            else -> {
                val bytes = runCatching {
                    context.contentResolver.openInputStream(img.uri)?.use { it.readBytes() }
                }.getOrNull() ?: return null
                if (bytes.size <= SMALL_FILE_LIMIT) {
                    GraphClientManager.uploadSmallFile(token, remotePath, bytes, ifMatch)
                } else {
                    val tmp = File(context.cacheDir, "upload_core_${img.id}.tmp")
                    tmp.writeBytes(bytes)
                    try {
                        GraphClientManager.uploadLargeFile(token, remotePath, tmp, ifMatch)
                    } finally {
                        tmp.delete()
                    }
                }
            }
        }
    }

    /**
     * 上传一张图；成功返回其云端 remoteId（供调用方登记落点/标签），失败返回 null。
     *
     * @param ifMatch 乐观锁 ETag：同名云端条目已有 eTag 时带上，云端若已被别处改则 412 不覆盖。
     *        reconcile 用于"以云端为准"；"释放前上传"传 null（以本地为准覆盖）。
     */
    suspend fun uploadMediaItem(
        context: Context,
        token: String,
        root: String,
        albumName: String,
        img: ImageItem,
        ifMatch: String? = null
    ): String? {
        val name = img.name ?: return null
        val remotePath = "$root/album/$albumName/$name"
        val up = putImageBytes(context, token, remotePath, img, ifMatch) ?: return null
        return when (up) {
            is GraphResult.Ok -> {
                val id = up.value.id
                id?.let {
                    // 拍摄时间 → createdDateTime（保序）；修改时间 → lastModifiedDateTime（两端一致）。
                    val createdIso = img.captureTime.takeIf { c -> c > 0 }
                        ?.let { c -> GraphClientManager.mtimeMillisToIso(c) }
                    val modifiedIso = img.modifyTime.takeIf { m -> m > 0 }
                        ?.let { m -> GraphClientManager.mtimeMillisToIso(m) }
                    if (createdIso != null || modifiedIso != null) {
                        val patched = GraphClientManager.patchItemFileSystem(
                            token, it, createdDateTime = createdIso, lastModifiedDateTime = modifiedIso
                        )
                        // 保序红线：PATCH 失败不能静默（否则该图云端无拍摄时间，下载回本地排序错位）。
                        if (patched is GraphResult.Err) {
                            Log.w(TAG, "时间回写失败（保序/时间保真风险）$remotePath: ${patched.code} ${patched.message}")
                        }
                    }
                    // **不在此登记 cloudId 槽**：文件在本地靠 path 命中；登记只在"释放空间"删文件前做
                }
                id
            }
            is GraphResult.Err -> {
                if (up.code == 412) {
                    // If-Match 冲突：云端已被别处改动 → 不覆盖，以云端为准。
                    Log.i(TAG, "上传冲突(412)，以云端为准，跳过覆盖 $remotePath")
                } else {
                    Log.w(TAG, "上传失败 $remotePath: ${up.code} ${up.message}")
                }
                null
            }
        }
    }
}
