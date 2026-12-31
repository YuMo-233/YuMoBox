package com.example.yumoflatimagemanager.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.CloudAlbumBinding
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.sync.media.CloudMediaDownloadCore
import com.example.yumoflatimagemanager.sync.media.CloudRemovalLedger
import com.example.yumoflatimagemanager.sync.media.CloudReplicaVersions
import com.example.yumoflatimagemanager.sync.media.CloudTransferGuard
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*

/**
 * 文件操作管理器
 * 负责处理图片的移动和复制操作
 */
object FileOperationManager {
    private const val TAG = "FileOperationManager"

    /** FUSE 可能已把同一个 URI 指向新文件，Q+ 改名成功后绝不删除该 URI。 */
    private suspend fun scanPublishedFile(
        context: Context, image: ImageItem, source: File, move: Boolean,
        published: LocalAlbumTransfer.Result, target: AlbumFileAccess
    ) {
        try {
            if (move && !source.exists()) {
                if (!published.renamed || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    removeMissingRecord(context, image.uri, source)
                } else if (published.hidden) {
                    // 只通知旧的单个路径已消失，不能删跟随改名的媒体行。
                    android.media.MediaScannerConnection.scanFile(context, arrayOf(source.path), null, null)
                }
            }
            if (published.hidden) {
                SecureModeManager.withAlbumLock(target.id) {
                    if (LocalFileVersion.read(published.file) == published.version) {
                        val modified = published.version.modifiedMillis
                        SecureModeManager.upsertAlbumTimestampCache(
                            published.file.parentFile!!.path, published.file.name,
                            image.captureTime.takeIf { it > 0 } ?: modified,
                            image.modifyTime.takeIf { it > 0 } ?: modified,
                            if (move) image.createTime.takeIf { it > 0 } ?: modified else System.currentTimeMillis()
                        )
                    }
                }
                return
            }
            if (SecureModeManager.shouldHide(context, target.id)) return
            if (LocalFileVersion.read(published.file) != published.version) return
            val uri = MediaStoreTimeWriter.scanAndGetUri(context, published.file, null) ?: return
            SecureModeManager.withAlbumLock(target.id) {
                if (!SecureModeManager.shouldHide(context, target.id) &&
                    LocalFileVersion.read(published.file) == published.version &&
                    getFilePathFromUri(context, uri) == published.file.path
                ) {
                    val dateAdded = if (move) image.createTime.takeIf { it > 0 } else System.currentTimeMillis()
                    MediaStoreTimeWriter.updateColumns(
                        context, uri, image.isVideo, dateAdded?.div(1000), image.captureTime.takeIf { it > 0 }
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "相册已变化，跳过过期的媒体库更新", e)
        }
    }

    private fun removeMissingRecord(context: Context, uri: Uri, file: File) {
        if (uri.scheme != "content" || file.exists()) return
        // 只匹配仍指向消失路径的原记录，不能按名字、大小或前缀批量删除。
        context.contentResolver.delete(uri, "${MediaStore.MediaColumns.DATA} = ?", arrayOf(file.path))
    }

    /**
     * 从URI获取实际的文件路径
     */
    private fun getFilePathFromUri(context: Context, uri: Uri): String? {
        return try {
            when (uri.scheme) {
                "file" -> uri.path
                "content" -> {
                    // 对于content URI，尝试从MediaStore获取路径
                    val projection = arrayOf("_data")
                    val cursor = context.contentResolver.query(uri, projection, null, null, null)
                    cursor?.use {
                        if (it.moveToFirst()) {
                            val columnIndex = it.getColumnIndexOrThrow("_data")
                            it.getString(columnIndex)
                        } else null
                    }
                }
                else -> null
            }
        } catch (e: Exception) {
            Log.e(TAG, "获取文件路径失败: ${e.message}")
            null
        }
    }

    class DeleteSnapshot internal constructor(
        internal val album: AlbumFileAccess,
        internal val file: File,
        internal val version: LocalFileVersion,
        internal val image: ImageItem
    )

    private fun selectedFile(context: Context, image: ImageItem): DeleteSnapshot {
        val file = getFilePathFromUri(context, image.uri)?.let(::File) ?: throw IOException("无法确认文件位置")
        val album = AlbumFileAccess.source(context, image.albumId, file, image.remoteId != null)
        val version = LocalFileVersion.read(file)
        if ((image.name != null && image.name != file.name) ||
            (image.size > 0 && image.size != version.size) ||
            (image.uri.scheme == "content" && image.modifyTime > 0 &&
                image.modifyTime / 1000 != version.modifiedMillis / 1000)
        ) throw IOException("选中的文件已变更")
        return DeleteSnapshot(album, file, version, image)
    }

    /** 扫描出的本机条目通常没有 remoteId，只接受当前账号和文件版本已登记的关联。 */
    internal fun resolveMoveSources(context: Context, images: List<ImageItem>): List<ImageItem> {
        val bindings = images.asSequence().filter { !it.isCloudOnly && it.remoteId == null }
            .map { it.albumId }.distinct().associateWith(CloudAlbumBindings::find)
        return images.map { image ->
            if (image.isCloudOnly || image.remoteId != null) return@map image
            val binding = bindings[image.albumId] ?: return@map image
            val path = getFilePathFromUri(context, image.uri) ?: return@map image
            val rid = CloudReplicaVersions.remoteIdFor(binding.accountId, binding.driveId, File(path))
            if (rid == null) image else image.copy(remoteId = rid)
        }
    }

    fun snapshotForDeletion(context: Context, image: ImageItem): DeleteSnapshot? =
        runCatching { selectedFile(context, image) }.getOrNull()

    private fun deleteSelected(context: Context, image: ImageItem, snapshot: DeleteSnapshot): Boolean {
        if (snapshot.image != image) return false
        val album = snapshot.album
        return SecureModeManager.withAlbumLock(album.id) {
            val file = snapshot.file
            album.verifyBinding()
            if (!album.owns(context, file) || getFilePathFromUri(context, image.uri) != file.path ||
                LocalFileVersion.read(file) != snapshot.version
            ) return@withAlbumLock false
            val uri = image.uri
            if (uri.scheme == "content") {
                val removed = runCatching {
                    context.contentResolver.delete(uri, "${MediaStore.MediaColumns.DATA} = ?", arrayOf(file.path))
                }.getOrDefault(0)
                if (removed > 0) {
                    sendMediaStoreBroadcast(context, uri)
                    return@withAlbumLock true
                }
            }
            // 私密 file:// 没有图库行。只移动本层已确认的普通文件，不触碰目录。
            if (LocalFileVersion.read(file) != snapshot.version || !moveToTrashDirectory(context, file)) {
                return@withAlbumLock false
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) runCatching { removeMissingRecord(context, uri, file) }
            sendMediaStoreBroadcast(context, uri)
            true
        }
    }

    /**
     * 删除文件到系统回收站
     */
    suspend fun deleteFiles(
        context: Context,
        images: List<ImageItem>,
        callback: OperationProgressCallback,
        snapshots: Map<String, DeleteSnapshot>? = null
    ): OperationResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "开始删除 ${images.size} 个文件到回收站")

        var successCount = 0
        val failedFiles = mutableListOf<String>()

        try {
            // 异步并行删除文件
            val deleteJobs = images.map { image ->
                async {
                    try {
                        val selected = if (snapshots == null) snapshotForDeletion(context, image) else snapshots[image.id]
                        val deleteSuccess = selected != null && deleteSelected(context, image, selected)
                        if (deleteSuccess) {
                            Log.d(TAG, "成功删除文件到回收站: ${image.name}")
                            Pair(true, null)
                        } else {
                            Log.e(TAG, "删除文件到回收站失败: ${image.name}")
                            Pair(false, "${image.name ?: "未知文件"}: 删除失败")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "删除文件异常: ${image.name}, 错误: ${e.message}")
                        Pair(false, "${image.name ?: "未知文件"}: ${e.message}")
                    }
                }
            }

            // 等待所有删除操作完成
            deleteJobs.forEachIndexed { index, job ->
                val (success, errorMessage) = job.await()
                callback.onProgress(index + 1, images.size, images[index].name ?: "未知文件")

                if (success) {
                    successCount++
                } else {
                    errorMessage?.let { failedFiles.add(it) }
                }
            }

            val result = OperationResult(
                success = successCount > 0,
                message = if (successCount == images.size) {
                    "成功删除 $successCount 个文件到回收站"
                } else {
                    "删除完成: 成功 $successCount 个，失败 ${failedFiles.size} 个"
                },
                successCount = successCount,
                totalCount = images.size,
                failedFiles = failedFiles
            )

            callback.onCompleted(result)
            result

        } catch (e: Exception) {
            Log.e(TAG, "删除操作异常: ${e.message}")
            val result = OperationResult(
                success = false,
                message = "删除操作失败: ${e.message}"
            )
            callback.onCompleted(result)
            result
        }
    }

    /** 发送 MediaStore 广播。 */
    private fun sendMediaStoreBroadcast(context: Context, uri: Uri) {
        try {
            // 发送媒体扫描广播
            val intent = Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE)
            intent.data = uri
            context.sendBroadcast(intent)

            // 发送媒体变更广播（旧系统兼容，新系统用MediaScanner）
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) {
                val mediaIntent = Intent(Intent.ACTION_MEDIA_MOUNTED)
                mediaIntent.data = Uri.parse("file://${com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(context)}")
                context.sendBroadcast(mediaIntent)
            }

            Log.d(TAG, "已发送MediaStore刷新广播")
        } catch (e: Exception) {
            Log.e(TAG, "发送MediaStore广播失败: ${e.message}")
        }
    }

    /**
     * 将文件移动到回收站目录（Android 9及以下）
     */
    private fun moveToTrashDirectory(context: Context, file: File): Boolean {
        return try {
            // 创建回收站目录
            val root = context.getExternalFilesDir(null) ?: return false
            val trashDir = File(root, ".trash")
            if (!trashDir.isDirectory && !trashDir.mkdir()) return false
            val trashFile = File(trashDir, "${java.util.UUID.randomUUID()}.${file.extension}")

            // 移动文件到回收站
            val moveResult = file.renameTo(trashFile)
            if (moveResult) {
                Log.d(TAG, "文件移动到回收站: ${file.name} -> ${trashFile.name}")
                true
            } else {
                Log.e(TAG, "移动文件到回收站失败: ${file.name}")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "移动文件到回收站异常: ${e.message}")
            false
        }
    }

    /** 云端删源前用它确认本机落位的仍是同一份文件，切换后不能沿用旧路径。 */
    class MoveReceipt internal constructor(
        internal val albumId: String,
        internal val name: String,
        private val version: LocalFileVersion,
        internal val sourceRemoteId: String?,
        internal val sourceAlbum: CloudAlbumBinding?
    ) {
        internal fun currentFile(context: Context): File? = SecureModeManager.withAlbumLock(albumId) {
            val dir = LocalAlbumKey.directory(albumId) ?: return@withAlbumLock null
            val hidden = SecureModeManager.resolvePrivateAlbumDir(context, albumId)
            val file = listOf(File(dir, name), File(hidden, name)).distinct().singleOrNull { it.exists() }
                ?: return@withAlbumLock null
            file.takeIf { runCatching { LocalFileVersion.read(it) == version }.getOrDefault(false) }
        }
    }

    data class OperationResult(
        val success: Boolean,
        val message: String,
        val successCount: Int = 0,
        val totalCount: Int = 0,
        val failedFiles: List<String> = emptyList(),
        /** 移动后的实际文件名：key = 原 image.id，value = 最终文件名（重名时会是 name(1) 形式）。 */
        val finalNames: Map<String, String> = emptyMap(),
        val receipts: Map<String, MoveReceipt> = emptyMap()
    )

    /**
     * 操作进度回调接口
     */
    interface OperationProgressCallback {
        fun onProgress(current: Int, total: Int, fileName: String)
        fun onCompleted(result: OperationResult)
    }

    /** 保留旧探针的路径查询。实际写入必须传目标相册，每张落位前重新判断。 */
    @Suppress("UNUSED_PARAMETER")
    fun getAlbumPhysicalPath(context: Context, albumName: String, isPrivate: Boolean = false): String {
        val lookupId = if (albumName.startsWith("cloud_")) {
            CloudAlbumBindings.find(albumName)?.localAlbumId ?: throw IOException("云相册没有明确的本机绑定")
        } else albumName
        val known = SecureModeManager.publicAlbumDir(context, lookupId)
        val dir = known ?: when (albumName) {
            "相机", "视频" -> File(StoragePathCompat.getPublicDirectory(context, Environment.DIRECTORY_DCIM), "Camera")
            "截图" -> File(StoragePathCompat.getPublicDirectory(context, Environment.DIRECTORY_PICTURES), "Screenshots")
            else -> {
                if (!isAlbumLeaf(albumName) || albumName.startsWith("cloud_") || albumName.startsWith("local_")) {
                    throw IOException("无法确认目录")
                }
                val paths = AlbumPathManager.getAllAlbumRealPaths(context, albumName).distinct()
                if (paths.size > 1) throw IOException("有多个同名相册，无法确认目录")
                paths.singleOrNull()?.let(::File)
                    ?: File(StoragePathCompat.getPublicDirectory(context, Environment.DIRECTORY_PICTURES), albumName)
            }
        }
        val id = LocalAlbumKey.idFor(dir)
        return if (SecureModeManager.shouldHide(context, id)) {
            SecureModeManager.resolvePrivateAlbumDir(context, id).absolutePath
        } else dir.absolutePath
    }

    suspend fun moveFilesToAlbum(
        context: Context, images: List<ImageItem>, targetAlbum: Album, callback: OperationProgressCallback
    ): OperationResult = transferFiles(context, images, targetAlbum, callback, move = true)

    suspend fun copyFilesToAlbum(
        context: Context, images: List<ImageItem>, targetAlbum: Album, callback: OperationProgressCallback
    ): OperationResult = transferFiles(context, images, targetAlbum, callback, move = false)

    private suspend fun transferOne(
        context: Context, image: ImageItem, target: AlbumFileAccess, move: Boolean
    ): MoveReceipt {
        val selected = selectedFile(context, image)
        val source = selected.album
        val binding = source.binding
        val remoteId = image.remoteId
        if (move && binding != null && remoteId != null &&
            !CloudReplicaVersions.sameFile(binding.accountId, binding.driveId, remoteId, selected.file)
        ) throw IOException("无法核对原件版本，保留源文件")
        val job = currentCoroutineContext()
        val published = LocalAlbumTransfer.transfer(
            source = selected.file, version = selected.version, name = selected.file.name,
            move = move, stagingParent = { CloudMediaDownloadCore.cacheFor(context, target.publicDir) },
            checkActive = { job.ensureActive() },
            commit = { publish ->
                source.withLocks(target) {
                    source.verifyBinding()
                    if (!source.owns(context, selected.file)) throw IOException("源文件位置已变化")
                    val location = target.writeLocation(context)
                    if (move && remoteId != null && binding != null) {
                        if (CloudRemovalLedger.isDeleting(binding.accountId, binding.driveId, remoteId) ||
                            !CloudReplicaVersions.sameFile(binding.accountId, binding.driveId, remoteId, selected.file)
                        ) throw IOException("源文件已变化")
                        CloudTransferGuard.invalidate(binding.accountId, listOf(remoteId))
                    }
                    publish(location)?.also {
                        if (move && remoteId != null && binding != null &&
                            !CloudRemovalLedger.release(binding.accountId, binding.driveId, remoteId)
                        ) throw IOException("已移动，原相册下载状态待核对")
                    }
                }
            },
            beforePublish = { location ->
                job.ensureActive()
                if (SecureModeManager.shouldHide(context, target.id) != location.hidden) {
                    throw IOException("保护状态已变化，请重试")
                }
            }
        )
        scanPublishedFile(context, image, selected.file, move, published, target)
        return MoveReceipt(target.id, published.file.name, published.version, remoteId, binding)
    }

    private suspend fun transferFiles(
        context: Context, images: List<ImageItem>, targetAlbum: Album, callback: OperationProgressCallback, move: Boolean
    ): OperationResult = withContext(Dispatchers.IO) {
        val action = if (move) "移动" else "复制"
        val failed = mutableListOf<String>()
        val receipts = mutableMapOf<String, MoveReceipt>()
        // 标识冲突时不得按 image.id 将未移动的一项一并交给云端删源。
        val occurrences = images.groupingBy { it.id }.eachCount()
        val target = runCatching { AlbumFileAccess.target(context, targetAlbum) }
        var finished = 0
        for (batch in images.chunked(8)) {
            val jobs = batch.map { image ->
                async {
                    try {
                        if (occurrences[image.id] != 1) throw IOException("所选文件标识冲突")
                        Result.success(transferOne(context, image, target.getOrThrow(), move))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            }
            jobs.forEachIndexed { index, job ->
                val image = batch[index]
                val name = image.name ?: "未知文件"
                job.await().onSuccess { receipts[image.id] = it }.onFailure { failed.add("$name：${it.message}") }
                callback.onProgress(++finished, images.size, name)
            }
        }
        val names = receipts.mapValues { it.value.name }
        val result = OperationResult(
            success = names.isNotEmpty(),
            message = when {
                names.isEmpty() -> failed.firstOrNull() ?: "没有可${action}的文件"
                failed.isEmpty() -> "成功${action} ${names.size} 个文件"
                else -> "${action}完成，成功 ${names.size} 个，失败 ${failed.size} 个"
            },
            successCount = names.size, totalCount = images.size, failedFiles = failed, finalNames = names,
            receipts = receipts
        )
        callback.onCompleted(result)
        result
    }
}
