package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.CloudAlbumBindings

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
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
 *
 * 写入路由（Item 377 阶段 4c）：一律经 [CloudDriveClients.forAccount] 按归属账号取
 * [CloudDriveClient]，不直连 GraphClientManager；能力缺口由客户端显式返回错误。
 */
object CloudMediaUploadCore {

    private const val TAG = "CloudMediaUploadCore"
    private const val SMALL_FILE_LIMIT = 4L * 1024 * 1024

    /**
     * 把一张本地图的内容**按大小选直传/分片**上传到 [remotePath]（不含时间回写）。
     * file:// 直读；content:// 小文件直读字节、大文件先落临时文件再分片（避免 OOM）。
     * 返回 CloudDriveResult；读不到内容返回 null。
     *
     * @param accountId 相册归属账号（cloud_accounts.id）；null 走默认 OneDrive/旧单账号兼容路径。
     * @param clientFactory 单测可注入假客户端；默认按账号 provider 分发。
     */
    suspend fun putImageBytes(
        context: Context,
        accountId: String?,
        remotePath: String,
        img: ImageItem,
        ifMatch: String? = null,
        clientFactory: (String?, Context) -> CloudDriveClient = { acct, ctx ->
            CloudDriveClients.forAccount(acct, ctx)
        }
    ): CloudDriveResult<CloudDriveItem>? {
        val name = img.name?.takeIf(::isSafeCloudComponent) ?: return null
        val client = clientFactory(accountId, context)
        return CloudMediaDownloadCore.withTemporaryFile(context.cacheDir, name) { tmp ->
            val input = if (img.uri.scheme == "file") {
                img.uri.path?.let(::File)?.takeIf { it.isFile }?.inputStream()
            } else context.contentResolver.openInputStream(img.uri)
            if (input == null) return@withTemporaryFile null
            input.use { source -> tmp.outputStream().use { source.copyTo(it) } }
            if (tmp.length() <= SMALL_FILE_LIMIT) {
                client.uploadFile(remotePath, tmp.readBytes(), ifMatch = ifMatch)
            } else {
                client.uploadLargeFile(remotePath, tmp, ifMatch)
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
        accountId: String?,
        root: String,
        albumName: String,
        img: ImageItem,
        ifMatch: String? = null,
        clientFactory: (String?, Context) -> CloudDriveClient = { acct, ctx ->
            CloudDriveClients.forAccount(acct, ctx)
        }
    ): String? {
        // 已接入的相册按稳定目录 ID 创建。路径接口只保留给未绑定的旧调用方。
        if (ifMatch == "create-only" || img.albumId.startsWith("local_")) {
            val binding = CloudAlbumBindings.find(img.albumId) ?: return null
            if (accountId != binding.accountId) return null
            return BoundCloudUpload.send(
                context, clientFactory(accountId, context), binding, img, CloudTransferGuard.snapshot()
            )?.id
        }
        val name = img.name?.takeIf(::isSafeCloudComponent) ?: return null
        val remotePath = "$root/album/$albumName/$name"
        val up = putImageBytes(context, accountId, remotePath, img, ifMatch, clientFactory) ?: return null
        return when (up) {
            is CloudDriveResult.Ok -> {
                val id = up.value.id
                if (id.isBlank()) return null
                // 拍摄时间 → createdDateTime（保序）；修改时间 → lastModifiedDateTime（两端一致）。
                val created = img.captureTime.takeIf { c -> c > 0 }
                val modified = img.modifyTime.takeIf { m -> m > 0 }
                if (created != null || modified != null) {
                    val patched = clientFactory(accountId, context).patchFileTime(id, created, modified)
                    // 保序红线：PATCH 失败不能静默（否则该图云端无拍摄时间，下载回本地排序错位）。
                    if (patched is CloudDriveResult.Err) {
                        Log.w(TAG, "时间回写失败（保序/时间保真风险）$remotePath: ${patched.error.describe()}")
                    }
                }
                // **不在此登记 cloudId 槽**：文件在本地靠 path 命中；登记只在"释放空间"删文件前做
                id
            }
            is CloudDriveResult.Err -> {
                if (up.error.httpCode() == 412) {
                    // If-Match 冲突：云端已被别处改动 → 不覆盖，以云端为准。
                    Log.i(TAG, "上传冲突(412)，以云端为准，跳过覆盖 $remotePath")
                } else {
                    Log.w(TAG, "上传失败 $remotePath: ${up.error.describe()}")
                }
                null
            }
        }
    }
}
