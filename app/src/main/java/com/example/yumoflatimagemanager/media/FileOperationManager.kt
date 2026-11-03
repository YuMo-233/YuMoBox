package com.example.yumoflatimagemanager.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.provider.MediaStore
import android.content.ContentValues
import android.os.Environment
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import ando.file.core.FileUtils
import java.io.File
import java.io.InputStream
import java.io.FileOutputStream
import kotlinx.coroutines.*

/**
 * 文件操作管理器
 * 负责处理图片的移动和复制操作
 */
object FileOperationManager {
    private const val TAG = "FileOperationManager"
    
    /** 等待 MediaStore 扫描回调的上限。OEM 的扫描器偶尔不回回调，超时即放行。 */
    private const val SCAN_CALLBACK_TIMEOUT_MS = 2000L

    /**
     * 更新MediaStore，使文件在系统相册中可见，并尽力保留原始时间戳。
     * 1. 先设置 file.lastModified 确保 DATE_MODIFIED 正确（scanFile 依赖它）
     * 2. scanFile 将文件加入 MediaStore，**等待回调**
     * 3. Android Q+ 通过回调拿到 URI 后，再 update 修正 DATE_ADDED / DATE_TAKEN
     *
     * 为什么必须等：移动的调用方随后会整库重扫并替换列表，扫描没完成时新记录还不存在，
     * 列表会短暂缺图。等待上限 [SCAN_CALLBACK_TIMEOUT_MS]，超时按"已尽力"继续，绝不无限阻塞。
     *
     * 调用前提：源记录已不存在或已指向新位置。若是 rename 成功后的 Q+ 场景，源记录由 FUSE
     * 自动跟到新位置，此处 scanFile 命中同一行只刷新时间戳；复制回退（方法2/3）则源记录已被
     * [removeSourceMediaRecord] 删除。切勿在 rename 成功后删源记录——那会连新文件一起删。
     */
    private suspend fun updateMediaStore(
        context: Context, file: File, mimeType: String = "image/jpeg",
        originalDateAdded: Long? = null, originalDateModified: Long? = null, originalDateTaken: Long? = null
    ) {
        try {
            // 设置文件 lastModified，使 scanFile 至少能保留 DATE_MODIFIED
            if (originalDateModified != null) {
                file.setLastModified(originalDateModified * 1000L)
            }

            val scannedUri = CompletableDeferred<Uri?>()
            android.media.MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                arrayOf(mimeType),
                android.media.MediaScannerConnection.OnScanCompletedListener { _, uri ->
                    scannedUri.complete(uri)
                }
            )
            val uri = withTimeoutOrNull(SCAN_CALLBACK_TIMEOUT_MS) { scannedUri.await() }
            if (uri == null) {
                Log.w(TAG, "扫描回调超时或未返回 URI: ${file.name}")
                return
            }

            // 修正时间戳（Q+ 才有 DATE_ADDED / DATE_TAKEN）
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                try {
                    val cv = ContentValues()
                    var changed = false
                    if (originalDateAdded != null) {
                        cv.put(MediaStore.Images.Media.DATE_ADDED, originalDateAdded)
                        changed = true
                    }
                    if (originalDateTaken != null && originalDateTaken > 0) {
                        cv.put(MediaStore.Images.Media.DATE_TAKEN, originalDateTaken)
                        changed = true
                    }
                    if (changed) {
                        context.contentResolver.update(uri, cv, null, null)
                        Log.d(TAG, "修正时间戳: ${file.absolutePath} (added=$originalDateAdded, taken=$originalDateTaken)")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "修正时间戳失败: ${e.message}")
                }
            }
            Log.d(TAG, "已扫描文件到MediaStore: ${file.name}")
        } catch (e: Exception) {
            Log.e(TAG, "扫描MediaStore失败: ${e.message}")
        }
    }

    /**
     * 精确删除源文件的 MediaStore 记录。
     *
     * 为什么不能用"DISPLAY_NAME + SIZE"删：同名同大小的新记录刚被写入时会被一并删掉。
     * 这里优先用源 uri 精确删除；只有拿不到 content uri（私密文件的 file://）时才退化为
     * "按路径查 _ID 再删"，且查不到就跳过（私密文件本来就没有 MediaStore 记录）。
     *
     * ⚠ 只有在源文件确实已从旧位置消失、该记录不会指向任何现存文件时才安全。
     * Q+ 上 rename 之后，源记录已被 FUSE 跟到新位置，此时调它是**危险**的（会删新文件），
     * 故 rename 成功分支禁止调用；仅复制回退（方法2/3）与 ≤P 场景使用。
     */
    private suspend fun removeSourceMediaRecord(context: Context, sourceUri: Uri, sourcePath: String?) {
        withContext(Dispatchers.IO) {
            try {
                if (sourceUri.scheme == "content") {
                    val deleted = context.contentResolver.delete(sourceUri, null, null)
                    Log.d(TAG, "已按源 uri 删除 MediaStore 记录: $sourceUri (rows=$deleted)")
                    return@withContext
                }

                val path = sourcePath ?: sourceUri.path
                if (path.isNullOrBlank()) return@withContext

                val collections = listOf(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                )
                for (collection in collections) {
                    val id = queryMediaIdByPath(context, collection, path) ?: continue
                    val uri = android.content.ContentUris.withAppendedId(collection, id)
                    val deleted = context.contentResolver.delete(uri, null, null)
                    Log.d(TAG, "已按路径删除 MediaStore 记录: $path (rows=$deleted)")
                }
            } catch (e: Exception) {
                Log.e(TAG, "删除源 MediaStore 记录失败: ${e.message}")
            }
        }
    }

    /** 按文件路径查 MediaStore 记录 id；Q+ 用 RELATIVE_PATH + DISPLAY_NAME，低版本用 DATA。 */
    private fun queryMediaIdByPath(context: Context, collection: Uri, path: String): Long? {
        val file = File(path)
        val (selection, args) = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            val relative = path.substringBeforeLast('/', "")
                .substringAfter("storage/emulated/0", "")
                .trimStart('/')
                .let { if (it.isEmpty()) "" else "$it/" }
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?" to
                arrayOf(relative, file.name)
        } else {
            "${MediaStore.MediaColumns.DATA} = ?" to arrayOf(path)
        }
        return try {
            context.contentResolver.query(
                collection,
                arrayOf("_id"),
                selection,
                args,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "查询 MediaStore id 失败: ${e.message}")
            null
        }
    }
    
    /**
     * 移动文件（保留元数据）
     */
    private suspend fun moveFileWithMetadata(context: Context, sourceUri: Uri, targetFile: File, sourcePath: String? = null): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                // 获取原文件的时间信息（dateAdded, dateModified, dateTaken）
                val (originalDateAdded, originalDateModified, originalDateTaken) = getOriginalFileTimes(context, sourceUri)
                
                // 尝试获取源文件的实际路径（调用方已解析则复用，避免重复 content resolver 查询）
                val resolvedSourcePath = sourcePath ?: getFilePathFromUri(context, sourceUri)
                if (resolvedSourcePath != null) {
                    val sourceFile = File(resolvedSourcePath)
                    if (sourceFile.exists()) {
                        // 方法1: 尝试使用File.renameTo()（最简单且通常保留元数据）
                        if (sourceFile.renameTo(targetFile)) {
                            // Q+：rename 经 FUSE 会把该 MediaStore 行（同一 _ID）跟到新路径，这里的 sourceUri
                            // 已指向刚搬过去的新文件，删它会连新文件一起删（MediaProvider delete 会 file.delete()）——绝不删。
                            // 随后 scanFile 命中同一行、只刷新时间戳，不产生重复。
                            // ≤P：无 FUSE 跟随，旧记录仍指向旧路径，scanFile 会另插新行 → 不删就在「全部相册」留幽灵。
                            // 删的是指向已消失旧路径的悬空行，安全。
                            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
                                removeSourceMediaRecord(context, sourceUri, resolvedSourcePath)
                            }
                            updateMediaStore(context, targetFile, originalDateAdded = originalDateAdded, originalDateModified = originalDateModified, originalDateTaken = originalDateTaken)
                            Log.d(TAG, "成功移动文件（使用renameTo，保留元数据和时间）: ${targetFile.name}")
                            return@withContext true
                        }

                        // 方法2: 如果renameTo失败，尝试使用FileOperator库的copyFile方法
                        Log.w(TAG, "renameTo失败，尝试使用FileOperator复制: ${sourceFile.name}")
                        val copyResult = FileUtils.copyFile(sourceFile, targetFile.parent ?: "", targetFile.name)
                        if (copyResult != null) {
                            // 复制成功后删除原文件
                            val deleteResult = FileUtils.deleteFile(sourceFile)
                            if (deleteResult > 0) {
                                removeSourceMediaRecord(context, sourceUri, resolvedSourcePath)
                                updateMediaStore(context, targetFile, originalDateAdded = originalDateAdded, originalDateModified = originalDateModified, originalDateTaken = originalDateTaken)
                                Log.d(TAG, "成功移动文件（使用FileOperator，保留元数据和时间）: ${targetFile.name}")
                                return@withContext true
                            } else {
                                Log.w(TAG, "复制成功但无法删除原文件: ${sourceFile.name}")
                                return@withContext false
                            }
                        } else {
                            Log.e(TAG, "使用FileOperator复制文件失败: ${sourceFile.name}")
                        }
                    } else {
                        Log.e(TAG, "源文件不存在: $sourcePath")
                    }
                }
                
                // 方法3: 如果以上方法都失败，回退到字节流复制
                Log.w(TAG, "回退到字节流复制（可能丢失元数据）")
                val inputStream: InputStream? = context.contentResolver.openInputStream(sourceUri)
                if (inputStream == null) {
                    Log.e(TAG, "无法打开源文件流: $sourceUri")
                    return@withContext false
                }
                
                inputStream.use { input ->
                    val outputStream = FileOutputStream(targetFile)
                    outputStream.use { output ->
                        input.copyTo(output)
                    }
                }
                
                // 先删源记录（原文件读流前已写好目标文件），再扫描新文件
                removeSourceMediaRecord(context, sourceUri, resolvedSourcePath)
                updateMediaStore(context, targetFile, originalDateAdded = originalDateAdded, originalDateModified = originalDateModified, originalDateTaken = originalDateTaken)

                // 尝试删除原文件（如果可能的话）
                if (resolvedSourcePath != null) {
                    val sourceFile = File(resolvedSourcePath)
                    if (sourceFile.exists()) {
                        val deleteResult = FileUtils.deleteFile(sourceFile)
                        if (deleteResult > 0) {
                            Log.d(TAG, "成功移动文件（字节流复制，保留时间）: ${targetFile.name}")
                        } else {
                            Log.w(TAG, "复制成功但无法删除原文件: ${sourceFile.name}")
                        }
                    }
                }
                
                true
            } catch (e: Exception) {
                Log.e(TAG, "移动文件异常: ${e.message}")
                false
            }
        }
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
    
    /**
     * 从URI获取原文件的三个时间戳（秒级）：dateAdded, dateModified, dateTaken
     * Android Q+ 使用 MediaStore 的 DATE_TAKEN，低版本通过 FileOperator 库或 EXIF 取拍摄时间。
     */
    private fun getOriginalFileTimes(context: Context, uri: Uri): Triple<Long?, Long?, Long?> {
        return try {
            when (uri.scheme) {
                "file" -> {
                    val file = File(uri.path ?: "")
                    if (file.exists()) {
                        val lastMod = file.lastModified() / 1000
                        Triple(lastMod, lastMod, null)
                    } else {
                        Triple(null, null, null)
                    }
                }
                "content" -> {
                    val projection = arrayOf(
                        MediaStore.Images.Media.DATE_ADDED,
                        MediaStore.Images.Media.DATE_MODIFIED,
                        MediaStore.Images.Media.DATE_TAKEN
                    )
                    val cursor = context.contentResolver.query(uri, projection, null, null, null)
                    cursor?.use {
                        if (it.moveToFirst()) {
                            val dateAddedCol = it.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                            val dateModifiedCol = it.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
                            val dateTakenCol = it.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
                            val dateAdded = if (dateAddedCol >= 0) it.getLong(dateAddedCol) else null
                            val dateModified = if (dateModifiedCol >= 0) it.getLong(dateModifiedCol) else null
                            val dateTaken = if (dateTakenCol >= 0) it.getLong(dateTakenCol) else null
                            Triple(dateAdded, dateModified, dateTaken)
                        } else {
                            Triple(null, null, null)
                        }
                    } ?: Triple(null, null, null)
                }
                else -> Triple(null, null, null)
            }
        } catch (e: Exception) {
            Log.e(TAG, "获取原文件时间失败: ${e.message}")
            Triple(null, null, null)
        }
    }
    
    /**
     * 复制文件（不保留元数据，使用简单字节流复制）
     */
    private suspend fun copyFileWithoutMetadata(context: Context, sourceUri: Uri, targetFile: File): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val inputStream: InputStream? = context.contentResolver.openInputStream(sourceUri)
                if (inputStream == null) {
                    Log.e(TAG, "无法打开源文件流: $sourceUri")
                    return@withContext false
                }
                
                inputStream.use { input ->
                    val outputStream = FileOutputStream(targetFile)
                    outputStream.use { output ->
                        input.copyTo(output)
                    }
                }
                
                // 获取原始时间戳，复制用当前时间作为DATE_ADDED，保留DATE_MODIFIED和DATE_TAKEN
                val (_, originalDateModified, originalDateTaken) = getOriginalFileTimes(context, sourceUri)
                val currentTime = System.currentTimeMillis() / 1000
                
                // 更新MediaStore，使新文件在系统相册中可见
                updateMediaStore(context, targetFile, originalDateAdded = currentTime, originalDateModified = originalDateModified, originalDateTaken = originalDateTaken)
                
                Log.d(TAG, "成功复制文件: ${targetFile.name}")
                true
            } catch (e: Exception) {
                Log.e(TAG, "复制文件失败: ${e.message}")
                false
            }
        }
    }
    
    /**
     * 删除文件到系统回收站
     */
    suspend fun deleteFiles(
        context: Context,
        images: List<ImageItem>,
        callback: OperationProgressCallback
    ): OperationResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "开始删除 ${images.size} 个文件到回收站")
        
        var successCount = 0
        val failedFiles = mutableListOf<String>()
        
        try {
            // 异步并行删除文件
            val deleteJobs = images.mapIndexed { index, image ->
                async {
                    try {
                        val deleteSuccess = deleteFileToTrash(context, image.uri, image.name ?: "未知文件")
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
    
    /**
     * 删除单个文件到回收站（兼容多种机型）
     */
    private suspend fun deleteFileToTrash(context: Context, uri: Uri, fileName: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                // 方法1: 直接使用ContentResolver删除（最简单有效的方法）
                try {
                    val deleteResult = context.contentResolver.delete(uri, null, null)
                    if (deleteResult > 0) {
                        // 发送广播通知系统刷新
                        sendMediaStoreBroadcast(context, uri)
                        Log.d(TAG, "使用ContentResolver删除成功: $fileName")
                        return@withContext true
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "ContentResolver删除失败，尝试其他方法: ${e.message}")
                }
                
                // 方法2: 使用MediaStore的IS_PENDING机制 (Android 10+)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    try {
                        // 先标记为IS_PENDING=1
                        val contentValues = ContentValues().apply {
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                        val updateResult = context.contentResolver.update(uri, contentValues, null, null)
                        if (updateResult > 0) {
                            // 等待一下让系统处理
                            Thread.sleep(200)
                            
                            // 然后删除
                            val deleteResult = context.contentResolver.delete(uri, null, null)
                            if (deleteResult > 0) {
                                // 发送广播通知系统刷新
                                sendMediaStoreBroadcast(context, uri)
                                Log.d(TAG, "使用IS_PENDING删除成功: $fileName")
                                return@withContext true
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "IS_PENDING删除失败，尝试其他方法: ${e.message}")
                    }
                }
                
                // 方法3: 对于Android 9及以下，使用文件移动到回收站目录
                val filePath = getFilePathFromUri(context, uri)
                if (filePath != null) {
                    val sourceFile = File(filePath)
                    if (sourceFile.exists()) {
                        // 尝试移动到回收站目录
                        val trashResult = moveToTrashDirectory(context, sourceFile)
                        if (trashResult) {
                            // 从MediaStore删除记录并发送广播
                            removeSourceMediaRecord(context, uri, filePath)
                            sendMediaStoreBroadcast(context, uri)
                            Log.d(TAG, "移动文件到回收站成功: $fileName")
                            return@withContext true
                        }
                    }
                }
                
                Log.e(TAG, "所有删除方法都失败: $fileName")
                false
                
            } catch (e: Exception) {
                Log.e(TAG, "删除文件到回收站异常: $fileName, ${e.message}")
                false
            }
        }
    }
    
    /**
     * 发送MediaStore广播通知系统刷新
     */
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
            val trashDir = File(context.getExternalFilesDir(null), ".trash")
            if (!trashDir.exists()) {
                trashDir.mkdirs()
            }
            
            // 生成唯一的文件名避免冲突
            val timestamp = System.currentTimeMillis()
            val extension = file.extension
            val baseName = file.nameWithoutExtension
            val trashFile = File(trashDir, "${baseName}_${timestamp}.${extension}")
            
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
    
    /**
     * 操作结果数据类
     */
    data class OperationResult(
        val success: Boolean,
        val message: String,
        val successCount: Int = 0,
        val totalCount: Int = 0,
        val failedFiles: List<String> = emptyList(),
        /** 移动后的实际文件名：key = 原 image.id，value = 最终文件名（重名时会是 name(1) 形式）。 */
        val finalNames: Map<String, String> = emptyMap()
    )
    
    /**
     * 操作进度回调接口
     */
    interface OperationProgressCallback {
        fun onProgress(current: Int, total: Int, fileName: String)
        fun onCompleted(result: OperationResult)
    }
    
    /**
     * 获取相册的物理路径
     */
    fun getAlbumPhysicalPath(context: Context, albumName: String, isPrivate: Boolean = false): String {
        val baseDir = StoragePathCompat.getExternalStorageDirectory(context).absolutePath
        // 系统相册走固定路径
        val systemPath = when (albumName) {
            "相机" -> "${Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM).absolutePath}/Camera"
            "截图" -> "${Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES).absolutePath}/Screenshots"
            "视频" -> "${Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM).absolutePath}/Camera"
            else -> null
        }
        if (systemPath != null) return systemPath

        // 优先通过 AlbumPathManager 查找已有路径（支持多目录，含 . 前缀的私密文件夹）
        val existing = com.example.yumoflatimagemanager.media.AlbumPathManager.getAlbumRealPath(context, albumName)
        if (existing != null) return existing

        val existingPrivate = if (isPrivate) {
            com.example.yumoflatimagemanager.media.AlbumPathManager.getAlbumRealPath(context, ".$albumName")
        } else null
        if (existingPrivate != null) return existingPrivate

        // 找不到已有路径时，在 Pictures 下构造新路径
        val folderName = if (isPrivate) ".$albumName" else albumName
        return "$baseDir/Pictures/$folderName"
    }
    
    /**
     * 移动文件到指定相册
     */
    suspend fun moveFilesToAlbum(
        context: Context,
        images: List<ImageItem>,
        targetAlbumPath: String,
        callback: OperationProgressCallback
    ): OperationResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "开始移动 ${images.size} 个文件到 $targetAlbumPath")
        
        var successCount = 0
        val failedFiles = mutableListOf<String>()
        
        try {
            // 确保目标目录存在
            val targetDir = File(targetAlbumPath)
            if (!targetDir.exists()) {
                val created = targetDir.mkdirs()
                if (!created) {
                    return@withContext OperationResult(
                        success = false,
                        message = "无法创建目标目录: $targetAlbumPath"
                    )
                }
            }
            
            // 异步并行移动文件
            val moveJobs = images.mapIndexed { index, image ->
                async {
                    try {
                        // 获取文件名
                        val fileName = image.name ?: "unknown_${System.currentTimeMillis()}.jpg"
                        
                        // 获取源文件路径，检查是否为同文件/同目录移动
                        val sourcePath = getFilePathFromUri(context, image.uri)
                        if (sourcePath != null) {
                            val sourceFile = File(sourcePath)
                            val targetPath = File(targetDir, fileName).absolutePath
                            
                            // 检查是否为同文件移动（A到A），直接跳过
                            if (sourceFile.absolutePath == targetPath) {
                                callback.onProgress(index + 1, images.size, fileName)
                                return@async Triple(true, null, fileName)
                            }

                            // 检查文件是否已在目标目录，跳过移动
                            val sourceDir = sourceFile.parentFile
                            if (sourceDir != null && sourceDir.absolutePath == targetDir.absolutePath) {
                                callback.onProgress(index + 1, images.size, fileName)
                                return@async Triple(true, null, fileName)
                            }
                        }

                        val targetFile = File(targetDir, fileName)

                        // 如果目标文件已存在，生成新名称
                        val finalTargetFile = if (targetFile.exists()) {
                            generateUniqueFileName(targetDir, fileName)
                        } else {
                            targetFile
                        }

                        // 使用FileOperator库的移动方法（保留元数据）
                        val moveSuccess = moveFileWithMetadata(context, image.uri, finalTargetFile, sourcePath)

                        // 更新进度
                        callback.onProgress(index + 1, images.size, image.name ?: "未知文件")

                        if (moveSuccess) {
                            Triple(true, null, finalTargetFile.name)
                        } else {
                            Triple(false, "${image.name ?: "未知文件"}: 移动文件失败", null)
                        }

                    } catch (e: Exception) {
                        Log.e(TAG, "移动文件失败: ${image.name}, 错误: ${e.message}")
                        callback.onProgress(index + 1, images.size, image.name ?: "未知文件")
                        Triple(false, "${image.name}: ${e.message}", null)
                    }
                }
            }

            // 等待所有移动操作完成
            val finalNames = mutableMapOf<String, String>()
            images.forEachIndexed { index, image ->
                val (success, errorMessage, finalName) = moveJobs[index].await()
                if (success) {
                    successCount++
                    if (finalName != null) finalNames[image.id] = finalName
                } else {
                    errorMessage?.let { failedFiles.add(it) }
                }
            }

            val result = OperationResult(
                success = successCount > 0,
                message = if (successCount == images.size) {
                    "成功移动 $successCount 个文件"
                } else {
                    "移动完成: 成功 $successCount 个，失败 ${failedFiles.size} 个"
                },
                successCount = successCount,
                totalCount = images.size,
                failedFiles = failedFiles,
                finalNames = finalNames
            )
            
            callback.onCompleted(result)
            result
            
        } catch (e: Exception) {
            Log.e(TAG, "移动操作异常: ${e.message}")
            val result = OperationResult(
                success = false,
                message = "移动操作失败: ${e.message}"
            )
            callback.onCompleted(result)
            result
        }
    }
    
    /**
     * 复制文件到指定相册
     */
    suspend fun copyFilesToAlbum(
        context: Context,
        images: List<ImageItem>,
        targetAlbumPath: String,
        callback: OperationProgressCallback
    ): OperationResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "开始复制 ${images.size} 个文件到 $targetAlbumPath")
        
        var successCount = 0
        val failedFiles = mutableListOf<String>()
        
        try {
            // 确保目标目录存在
            val targetDir = File(targetAlbumPath)
            if (!targetDir.exists()) {
                val created = targetDir.mkdirs()
                if (!created) {
                    return@withContext OperationResult(
                        success = false,
                        message = "无法创建目标目录: $targetAlbumPath"
                    )
                }
            }
            
            // 异步并行复制文件
            val copyJobs = images.mapIndexed { index, image ->
                async {
                    try {
                        // 获取文件名
                        val fileName = image.name ?: "unknown_${System.currentTimeMillis()}.jpg"
                        val targetFile = File(targetDir, fileName)
                        
                        // 如果目标文件已存在，生成新名称
                        val finalTargetFile = if (targetFile.exists()) {
                            generateUniqueFileName(targetDir, fileName)
                        } else {
                            targetFile
                        }
                        
                        // 使用简单字节流复制（不保留元数据）
                        val copySuccess = copyFileWithoutMetadata(context, image.uri, finalTargetFile)
                        
                        // 更新进度
                        callback.onProgress(index + 1, images.size, image.name ?: "未知文件")
                        
                        if (copySuccess) {
                            Pair(true, null)
                        } else {
                            Pair(false, "${image.name ?: "未知文件"}: 复制文件失败")
                        }
                        
                    } catch (e: Exception) {
                        Log.e(TAG, "复制文件失败: ${image.name}, 错误: ${e.message}")
                        callback.onProgress(index + 1, images.size, image.name ?: "未知文件")
                        Pair(false, "${image.name}: ${e.message}")
                    }
                }
            }
            
            // 等待所有复制操作完成
            copyJobs.forEach { job ->
                val (success, errorMessage) = job.await()
                if (success) {
                    successCount++
                } else {
                    errorMessage?.let { failedFiles.add(it) }
                }
            }
            
            val result = OperationResult(
                success = successCount > 0,
                message = if (successCount == images.size) {
                    "成功复制 $successCount 个文件"
                } else {
                    "复制完成: 成功 $successCount 个，失败 ${failedFiles.size} 个"
                },
                successCount = successCount,
                totalCount = images.size,
                failedFiles = failedFiles
            )
            
            callback.onCompleted(result)
            result
            
        } catch (e: Exception) {
            Log.e(TAG, "复制操作异常: ${e.message}")
            val result = OperationResult(
                success = false,
                message = "复制操作失败: ${e.message}"
            )
            callback.onCompleted(result)
            result
        }
    }
    
    /**
     * 生成唯一的文件名
     * 智能处理已有 (N) 后缀: image(1).jpg -> image(2).jpg 而非 image(1)(2).jpg
     */
    private fun generateUniqueFileName(directory: File, originalName: String): File {
        val extension = originalName.substringAfterLast(".", "")
        val extWithDot = if (extension.isNotEmpty()) ".$extension" else ""
        var nameWithoutExt = originalName.substringBeforeLast(".")
        
        // 检测并提取已有的 (N) 后缀
        val suffixPattern = Regex("""\((\d+)\)$""")
        val match = suffixPattern.find(nameWithoutExt)
        val baseName: String
        var startCounter: Int
        
        if (match != null) {
            // 已有 (N) 后缀，提取基数和基础名
            startCounter = match.groupValues[1].toInt()
            baseName = nameWithoutExt.substring(0, match.range.first)
        } else {
            baseName = nameWithoutExt
            startCounter = 1
        }
        
        var counter = startCounter
        var newFile: File
        do {
            val newName = "${baseName}($counter)$extWithDot"
            newFile = File(directory, newName)
            counter++
        } while (newFile.exists())
        
        return newFile
    }
}
