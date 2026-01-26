package com.example.yumoflatimagemanager.secure

import android.content.Context
import android.os.Environment
import android.util.Log
import ando.file.core.FileLogger
import ando.file.core.FileUtils
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.media.AlbumPathManager
import com.example.yumoflatimagemanager.permissions.PermissionsManager
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 安全模式管理器，处理私密相册的相关操作
 */
object SecureModeManager {
    private const val TAG = "SecureModeManager"
    private const val NOMEDIA_FILENAME = ".nomedia"
    private const val PREF_SECURE_MODE_ENABLED = "secure_mode_enabled"
    private const val PREF_PRIVATE_ALBUMS = "private_albums"

    /**
     * 检查文件夹是否包含子文件夹（仅检查包含媒体文件的子文件夹）
     * @param folderPath 要检查的文件夹路径
     * @return 是否包含子文件夹
     */
    fun containsSubFolders(folderPath: String): Boolean {
        val folder = File(folderPath)
        if (!folder.exists() || !folder.isDirectory) {
            return false
        }

        // 列出目录中的所有文件和子目录
        val files = folder.listFiles() ?: return false
        
        // 检查是否存在包含媒体文件的子目录
        return files.any { file -> 
            file.isDirectory && containsMediaFiles(file.absolutePath) 
        }
    }
    
    /**
     * 获取文件夹的所有子文件夹列表（仅返回包含媒体文件的子文件夹）
     * @param folderPath 要检查的文件夹路径
     * @return 子文件夹名称列表
     */
    fun getSubFolders(folderPath: String): List<String> {
        val folder = File(folderPath)
        if (!folder.exists() || !folder.isDirectory) {
            return emptyList()
        }

        // 列出目录中的所有文件和子目录
        val files = folder.listFiles() ?: return emptyList()
        
        // 获取包含媒体文件的子目录名称
        return files
            .filter { file -> file.isDirectory && containsMediaFiles(file.absolutePath) }
            .map { it.name }
    }
    
    /**
     * 检查安全模式是否已启用
     */
    fun isSecureModeEnabled(context: Context): Boolean {
        return ConfigManager.readSecurityConfig().isSecureModeEnabled
    }
    
    /**
     * 切换安全模式状态
     */
    private val processing = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 获取当前安全模式切换操作的处理状态
     * @return 是否正在处理中
     */
    fun isProcessing(): Boolean {
        return processing.get()
    }

    /**
     * 非阻塞的异步切换安全模式。调用方应在UI层禁用开关直到回调返回。
     * onComplete 在主线程调用，参数表示操作是否成功。
     */
    fun toggleSecureModeAsync(context: Context, isEnabled: Boolean, onComplete: (Boolean) -> Unit) {
        // 如果已有切换任务在执行，立即回调失败
        if (!processing.compareAndSet(false, true)) {
            onComplete(false)
            return
        }

        // 立即检查必要权限并警告，但不阻塞UI
        if (!PermissionsManager.hasRequiredPermissions(context)) {
            FileLogger.e("Storage permission not granted")
            processing.set(false)
            onComplete(false)
            return
        }

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            val hasFullAccess = Environment.isExternalStorageLegacy()
            if (!hasFullAccess) {
                FileLogger.w("Android 9+ detected without legacy storage access. Some operations may be limited.")
            }
        }

        // 获取私密相册ID
        val privateAlbumIds = getPrivateAlbumIds(context)
        if (privateAlbumIds.isEmpty()) {
            FileLogger.i("No private albums to process")
            processing.set(false)
            onComplete(true)
            return
        }

        // 在后台执行切换操作，添加详细日志以便诊断成功/失败原因
        CoroutineScope(Dispatchers.IO).launch {
            var overallSuccess = true
            FileLogger.i("toggleSecureModeAsync START: target=$isEnabled, albums=${privateAlbumIds.joinToString()}")
            try {
                val concurrency = (Runtime.getRuntime().availableProcessors().coerceAtLeast(2))
                val semaphore = kotlinx.coroutines.sync.Semaphore(concurrency)

                val deferred = privateAlbumIds.map { albumId ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            processAlbum(context, albumId, isEnabled)
                        }
                    }
                }

                val results = deferred.awaitAll()
                FileLogger.i("Album processing results: ${results.joinToString()}")
                if (results.any { !it }) {
                    overallSuccess = false
                    FileLogger.w("Some album operations failed: ${privateAlbumIds.filterIndexed { idx, _ -> !results[idx] }}")
                }

                // 持久化安全模式配置（在所有工作完成后反映真实状态）
                val beforeConfig = ConfigManager.readSecurityConfig()
                FileLogger.i("SecurityConfig before write: isSecureModeEnabled=${beforeConfig.isSecureModeEnabled}, privateAlbumIds=${beforeConfig.privateAlbumIds}")
                var writeResult = false
                try {
                    val securityConfig = beforeConfig
                    securityConfig.isSecureModeEnabled = isEnabled && overallSuccess
                    writeResult = ConfigManager.writeSecurityConfig(securityConfig)
                    FileLogger.i("SecurityConfig write attempted: desired=${securityConfig.isSecureModeEnabled}, writeResult=$writeResult")
                } catch (e: Exception) {
                    FileLogger.e("Exception writing security config: ${e.message}")
                    writeResult = false
                }
            } catch (e: Exception) {
                FileLogger.e("Exception while toggling secure mode: ${e.message}")
                overallSuccess = false
            } finally {
                FileLogger.i("toggleSecureModeAsync END: overallSuccess=$overallSuccess")
                processing.set(false)
                withContext(Dispatchers.Main) {
                    onComplete(overallSuccess)
                }
            }
        }
    }

    /**
     * 兼容旧API的非阻塞请求版：仅提交任务并立即返回是否接受请求（不表示完成结果）。
     */
    fun toggleSecureMode(context: Context, isEnabled: Boolean): Boolean {
        // 如果已有任务在执行，则拒绝请求
        if (processing.get()) return false
        toggleSecureModeAsync(context, isEnabled) { /* no-op */ }
        return true
    }

    
    
    /**
     * 处理单个相册的隐私设置
     */
    private suspend fun processAlbum(
        context: Context,
        albumId: String,
        isEnabled: Boolean
    ): Boolean {
        // 获取所有匹配的相册路径
        val allPaths = mutableListOf<String>()
        
        // 首先尝试使用原始ID查找所有路径
        allPaths.addAll(AlbumPathManager.getAllAlbumRealPaths(context, albumId))
        
        // 尝试在ID前添加点号查找（可能是私密模式下的文件夹名）
        if (!albumId.startsWith(".")) {
            allPaths.addAll(AlbumPathManager.getAllAlbumRealPaths(context, ".$albumId"))
        }
        
        // 过滤掉不包含媒体文件的普通文件夹，只保留真正的相册文件夹
        val filteredPaths = allPaths.filter { path ->
            containsMediaFiles(path)
        }
        
        if (filteredPaths.isNotEmpty()) {
            // 对路径进行排序，确保处理顺序正确
            // 退出安全模式时（isEnabled=false）：先处理子文件夹，再处理父文件夹（路径长度降序）
            // 进入安全模式时（isEnabled=true）：先处理父文件夹，再处理子文件夹（路径长度升序）
            val sortedPaths = filteredPaths.sortedWith(compareBy {
                it.length
            }).run {
                if (!isEnabled) {
                    // 退出安全模式：子文件夹优先（路径更长的先处理）
                    reversed()
                } else {
                    // 进入安全模式：父文件夹优先（路径更短的先处理）
                    this
                }
            }

            // 对每个找到的路径执行安全模式切换操作
            for (albumPath in sortedPaths) {
                val result = if (isEnabled) {
                    // 启用安全模式：将文件夹名前添加点号并创建.nomedia文件
                    makeAlbumPrivate(context, albumPath)
                } else {
                    // 禁用安全模式：移除文件夹名前的点号并删除.nomedia文件
                    makeAlbumPublic(context, albumPath)
                }

                if (!result) {
                    FileLogger.e("Failed to ${if (isEnabled) "privatize" else "publicize"} album: $albumId at path: $albumPath")
                    return false
                }
            }
        } else {
            FileLogger.e("Cannot find album path for $albumId")
            return false
        }

        return true
    }
    
    /**
     * 将相册设为私密
     * @param albumPath 相册的完整路径
     */
    suspend fun makeAlbumPrivate(context: Context, albumPath: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val originalFile = File(albumPath)
                if (!originalFile.exists() || !originalFile.isDirectory) {
                    FileLogger.e("Album directory does not exist: $albumPath")
                    return@withContext false
                }

                val parentDir = originalFile.parentFile ?: return@withContext false
                val originalName = originalFile.name

                // 如果文件夹名称已经以点号开头，不需要重命名，但确保.nomedia存在
                if (originalName.startsWith(".")) {
                    return@withContext createNomediaFile(albumPath)
                }

                val newName = ".${originalName}"
                val newFile = File(parentDir, newName)

                if (newFile.exists()) {
                    FileLogger.i("Private album with the same name already exists, merging: $newName")
                    val mergeResult = mergeDirectories(originalFile, newFile)
                    deleteDirectory(originalFile)
                    val nomediaCreated = createNomediaFile(newFile.absolutePath)
                    if (!nomediaCreated) FileLogger.e("Failed to create .nomedia file for private album after merge")
                    FileLogger.i("Album merged and made private: $albumPath -> ${newFile.absolutePath}")
                    return@withContext true
                } else {
                    var renamed = false
                    val maxRetries = 3
                    var retryCount = 0

                    while (!renamed && retryCount < maxRetries) {
                        try {
                            renamed = originalFile.renameTo(newFile)
                            if (renamed) break
                            Thread.sleep(100)
                            retryCount++
                        } catch (e: SecurityException) {
                            FileLogger.e("SecurityException when renaming album directory: ${e.message}")
                            renamed = copyDirectoryContents(originalFile, newFile)
                            if (renamed) {
                                deleteDirectory(originalFile)
                                break
                            }
                            retryCount = maxRetries
                        } catch (e: Exception) {
                            FileLogger.e("Exception when renaming album directory: ${e.message}")
                            retryCount++
                        }
                    }

                    if (renamed) {
                        FileLogger.i("Album made private: $albumPath -> ${newFile.absolutePath}")
                        val nomediaCreated = createNomediaFile(newFile.absolutePath)
                        if (!nomediaCreated) FileLogger.e("Failed to create .nomedia file for private album")
                        return@withContext true
                    } else {
                        FileLogger.e("Failed to rename album directory after $maxRetries attempts: $albumPath")
                        return@withContext false
                    }
                }
            } catch (e: Exception) {
                FileLogger.e("Error making album private: ${e.message}")
                e.printStackTrace()
                return@withContext false
            }
        }
    }

    /**
     * 将私密相册设为公开
     * @param albumPath 相册的完整路径（带有点号前缀）
     */
    suspend fun makeAlbumPublic(context: Context, albumPath: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val privateFile = File(albumPath)
                if (!privateFile.exists() || !privateFile.isDirectory) {
                    ando.file.core.FileLogger.e("Private album directory does not exist: $albumPath")
                    return@withContext false
                }
                
                val parentDir = privateFile.parentFile ?: return@withContext false
                val privateName = privateFile.name
                
                // 如果文件夹名称不以点号开头，不需要重命名
                if (!privateName.startsWith(".")) {
                    // 但需要确保.nomedia文件不存在
                    return@withContext deleteNomediaFile(albumPath)
                }
                
                // 创建新的文件夹名（移除点号前缀）
                val newName = privateName.substring(1)
                val newFile = File(parentDir, newName)
                
                // 先删除.nomedia文件
                deleteNomediaFile(albumPath)
                
                // 检查新名称是否已存在
                if (newFile.exists()) {
                    // 目标文件夹已存在，执行合并操作
                    ando.file.core.FileLogger.i("Public album with the same name already exists, merging: $newName")
                    
                    // 合并源目录到目标目录
                    val mergeResult = mergeDirectories(privateFile, newFile)
                    
                    // 删除原私密文件夹
                    deleteDirectory(privateFile)
                    
                    ando.file.core.FileLogger.i("Album merged and made public: $albumPath -> ${newFile.absolutePath}")
                    return@withContext true
                } else {
                    // 执行重命名操作
                    // 增强重命名逻辑，添加重试机制
                    var renamed = false
                    val maxRetries = 3
                    var retryCount = 0
                    
                    while (!renamed && retryCount < maxRetries) {
                        try {
                            renamed = privateFile.renameTo(newFile)
                            if (renamed) break
                            
                            // 重试前短暂休眠
                            Thread.sleep(100)
                            retryCount++
                        } catch (e: SecurityException) {
                            // 捕获安全异常，常见于Android 9上的文件操作权限问题
                            ando.file.core.FileLogger.e("SecurityException when renaming private album directory: ${e.message}")
                            
                            // 尝试使用另一种方法重命名（复制再删除）
                            renamed = copyDirectoryContents(privateFile, newFile)
                            if (renamed) {
                                // 复制成功后删除原文件夹
                                deleteDirectory(privateFile)
                                break
                            }
                            
                            retryCount = maxRetries // 不再重试
                        } catch (e: Exception) {
                            // 捕获其他可能的异常
                            ando.file.core.FileLogger.e("Exception when renaming private album directory: ${e.message}")
                            retryCount++
                        }
                    }
                    
                    if (renamed) {
                        ando.file.core.FileLogger.i("Album made public: $albumPath -> ${newFile.absolutePath}")
                    } else {
                        ando.file.core.FileLogger.e("Failed to rename private album directory after $maxRetries attempts: $albumPath")
                    }
                    
                    return@withContext renamed
                }
            } catch (e: Exception) {
                ando.file.core.FileLogger.e("Error making album public: ${e.message}")
                e.printStackTrace()
                return@withContext false
            }
        }
    }
    
    /**
     * 创建.nomedia文件
     * 增强了文件创建逻辑，添加重试机制和备选方法
     */
    private fun createNomediaFile(directoryPath: String): Boolean {
        return try {
            val directory = File(directoryPath)
            if (!directory.exists() || !directory.isDirectory) {
                ando.file.core.FileLogger.e("Directory does not exist for .nomedia file: $directoryPath")
                return false
            }
            
            val nomediaFile = File(directoryPath, NOMEDIA_FILENAME)
            
            // 如果文件已存在，直接返回成功
                if (nomediaFile.exists()) {
                    ando.file.core.FileLogger.i(".nomedia file already exists: ${nomediaFile.absolutePath}")
                    return true
                }
            
            // 增强创建文件逻辑，添加重试机制
            var created = false
            val maxRetries = 3
            var retryCount = 0
            
            while (!created && retryCount < maxRetries) {
                try {
                    created = nomediaFile.createNewFile()
                    if (created) break
                    
                    // 重试前短暂休眠
                    Thread.sleep(100)
                    retryCount++
                } catch (e: SecurityException) {
                    // 捕获安全异常，常见于Android 9上的文件操作权限问题
                            ando.file.core.FileLogger.e("SecurityException when creating .nomedia file: ${e.message}")
                            retryCount = maxRetries // 不再重试
                        }
            }
            
            if (created) {
                    ando.file.core.FileLogger.i("Created .nomedia file: ${nomediaFile.absolutePath}")
                } else {
                    ando.file.core.FileLogger.e("Failed to create .nomedia file after $maxRetries attempts: ${nomediaFile.absolutePath}")
                
                // 尝试备选方法：使用FileUtils创建文件（如果可用）
                try {
                    // 使用FileOutputStream创建文件
                    val outputStream = java.io.FileOutputStream(nomediaFile)
                    outputStream.close()
                    created = nomediaFile.exists()
                    if (created) {
                            ando.file.core.FileLogger.i("Successfully created .nomedia file using alternative method")
                        }
                } catch (e: Exception) {
                    ando.file.core.FileLogger.e("Failed to create .nomedia file using alternative method: ${e.message}")
                }
            }
            
            return created
        } catch (e: Exception) {
                ando.file.core.FileLogger.e("Error creating .nomedia file: ${e.message}")
                e.printStackTrace()
                false
            }
    }
    
    /**
     * 删除.nomedia文件
     * 增强了文件删除逻辑，添加重试机制和备选方法
     */
    private fun deleteNomediaFile(directoryPath: String): Boolean {
        return try {
            val directory = File(directoryPath)
            if (!directory.exists() || !directory.isDirectory) {
                ando.file.core.FileLogger.e("Directory does not exist for .nomedia file: $directoryPath")
                return true // 如果目录不存在，也视为成功
            }
            
            val nomediaFile = File(directoryPath, NOMEDIA_FILENAME)
            
            // 如果文件不存在，直接返回成功
                if (!nomediaFile.exists()) {
                    ando.file.core.FileLogger.i(".nomedia file does not exist: ${nomediaFile.absolutePath}")
                    return true
                }
            
            // 增强删除文件逻辑，添加重试机制
            var deleted = false
            val maxRetries = 3
            var retryCount = 0
            
            while (!deleted && retryCount < maxRetries) {
                try {
                    deleted = nomediaFile.delete()
                    if (deleted) break
                    
                    // 重试前短暂休眠
                    Thread.sleep(100)
                    retryCount++
                } catch (e: SecurityException) {
                    // 捕获安全异常，常见于Android 9上的文件操作权限问题
                            ando.file.core.FileLogger.e("SecurityException when deleting .nomedia file: ${e.message}")
                            retryCount = maxRetries // 不再重试
                        }
            }
            
            if (deleted) {
                    ando.file.core.FileLogger.i("Deleted .nomedia file: ${nomediaFile.absolutePath}")
                } else {
                    ando.file.core.FileLogger.e("Failed to delete .nomedia file after $maxRetries attempts: ${nomediaFile.absolutePath}")
                
                // 尝试备选方法：使用FileUtils删除文件（如果可用）
                try {
                    // FileUtils.deleteFile返回0表示成功
                    val result = ando.file.core.FileUtils.deleteFile(nomediaFile)
                    deleted = (result == 0)
                    if (deleted) {
                            ando.file.core.FileLogger.i("Successfully deleted .nomedia file using alternative method")
                        }
                } catch (e: Exception) {
                    ando.file.core.FileLogger.e("Failed to delete .nomedia file using alternative method: ${e.message}")
                }
            }
            
            return deleted
        } catch (e: Exception) {
                ando.file.core.FileLogger.e("Error deleting .nomedia file: ${e.message}")
                e.printStackTrace()
                false
            }
    }
    
    /**
     * 复制目录内容（作为renameTo的备选方案）
     * 在renameTo失败时使用
     */
    private fun copyDirectoryContents(sourceDir: File, destDir: File): Boolean {
        try {
            // 增强的目录创建逻辑，特别是针对Android 9
            if (!destDir.exists()) {
                // 使用mkdirsWithMode确保目录有正确的权限
                val created = mkdirsWithMode(destDir)
                if (!created) {
                    ando.file.core.FileLogger.e("Failed to create destination directory: ${destDir.absolutePath}")
                    return false
                }
            }
            
            val files = sourceDir.listFiles() ?: return false
            
            for (file in files) {
                val destFile = File(destDir, file.name)
                
                if (file.isDirectory) {
                    if (!copyDirectoryContents(file, destFile)) {
                        return false
                    }
                } else {
                    // 尝试多种文件复制方法以适应不同Android版本
                    val copied = copyFileWithMultipleMethods(file, destFile)
                    if (!copied) {
                        ando.file.core.FileLogger.e("Failed to copy file: ${file.absolutePath}")
                        return false
                    }
                }
            }
            
            return true
        } catch (e: Exception) {
            ando.file.core.FileLogger.e("Error copying directory contents: ${e.message}")
            e.printStackTrace()
            return false
        }
    }
    
    /**
     * 创建目录并设置适当的权限，增强Android 9兼容性
     */
    private fun mkdirsWithMode(directory: File): Boolean {
        try {
            if (directory.mkdirs()) {
                // 设置目录权限为可读可写
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    // Android 9及以上版本需要特殊处理
                    directory.setReadable(true, false)
                    directory.setWritable(true, false)
                    directory.setExecutable(true, false)
                }
                return true
            }
            return false
        } catch (e: Exception) {
            ando.file.core.FileLogger.e("Error creating directory with mode: ${e.message}")
            return false
        }
    }
    
    /**
     * 使用多种方法尝试复制文件，以提高在不同Android版本上的兼容性
     */
    private fun copyFileWithMultipleMethods(source: File, destination: File): Boolean {
        // 方法1：使用Java NIO
        try {
            java.nio.file.Files.copy(
                source.toPath(),
                destination.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING
            )
            return true
        } catch (e: Exception) {
            ando.file.core.FileLogger.e("Failed to copy file using Java NIO: ${e.message}")
        }
        
        // 方法2：使用标准Java IO流
        try {
            java.io.FileInputStream(source).use { inputStream ->
                java.io.FileOutputStream(destination).use { outputStream ->
                    val buffer = ByteArray(4096)
                    var bytesRead: Int
                    while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                        outputStream.write(buffer, 0, bytesRead)
                    }
                }
            }
            return true
        } catch (e: Exception) {
            ando.file.core.FileLogger.e("Failed to copy file using Java IO streams: ${e.message}")
        }
        
        // 已经尝试了两种主要的文件复制方法，如果都失败则返回false
        // 移除FileUtils方法调用，因为无法确定其正确的参数签名
        
        
        return false
    }
    
    /**
     * 生成唯一文件名，处理文件重名冲突
     * @param targetFile 目标文件
     * @return 唯一的文件对象
     */
    private fun generateUniqueFileName(targetFile: File): File {
        if (!targetFile.exists()) {
            return targetFile
        }
        
        val parentDir = targetFile.parentFile ?: return targetFile
        val fileName = targetFile.nameWithoutExtension
        val fileExtension = targetFile.extension
        val timestamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.getDefault()).format(java.util.Date())
        
        var counter = 0
        var newFile: File
        
        do {
            val suffix = if (counter == 0) "_$timestamp" else "_$timestamp($counter)"
            val newFileName = if (fileExtension.isNotEmpty()) {
                "$fileName$suffix.$fileExtension"
            } else {
                "$fileName$suffix"
            }
            newFile = File(parentDir, newFileName)
            counter++
        } while (newFile.exists())
        
        return newFile
    }
    
    /**
     * 合并两个目录，确保原子性
     * @param sourceDir 源目录
     * @param targetDir 目标目录
     * @return 合并结果，包含合并的文件数量、目录数量和冲突数量
     */
    private fun mergeDirectories(sourceDir: File, targetDir: File): MergeResult {
        val result = MergeResult()
        
        try {
            // 记录合并开始时间
            val mergeStartTime = System.currentTimeMillis()
            
            // 创建临时目录，用于存储合并结果
            val tempDir = File(targetDir.parentFile, "${targetDir.name}_merge_temp_${System.currentTimeMillis()}")
            if (!tempDir.exists()) {
                val created = mkdirsWithMode(tempDir)
                if (!created) {
                    ando.file.core.FileLogger.e("Failed to create temporary directory for merge: ${tempDir.absolutePath}")
                    return result
                }
            }
            
            // 首先复制目标目录的所有内容到临时目录
            if (targetDir.exists()) {
                val copyResult = copyDirectoryContents(targetDir, tempDir)
                if (!copyResult) {
                    ando.file.core.FileLogger.e("Failed to copy target directory contents to temporary directory")
                    // 清理临时目录
                    deleteDirectory(tempDir)
                    return result
                }
            }
            
            // 然后将源目录的内容合并到临时目录
            val files = sourceDir.listFiles() ?: return result
            var mergeSuccessful = true
            
            // 遍历源目录中的所有文件和子目录
            for (file in files) {
                val tempFile = File(tempDir, file.name)
                
                if (file.isDirectory) {
                    // 递归合并子目录
                    val subResult = mergeDirectories(file, tempFile)
                    result.directoriesMerged += subResult.directoriesMerged + 1
                    result.filesMerged += subResult.filesMerged
                    result.conflictsResolved += subResult.conflictsResolved
                } else {
                    // 处理文件
                    var finalTempFile = tempFile
                    
                    // 检查临时文件是否已存在，处理重名冲突
                    if (tempFile.exists()) {
                        finalTempFile = generateUniqueFileName(tempFile)
                        result.conflictsResolved++
                    }
                    
                    // 复制文件
                    val copied = copyFileWithMultipleMethods(file, finalTempFile)
                    if (copied) {
                        result.filesMerged++
                    } else {
                        ando.file.core.FileLogger.e("Failed to copy file during merge: ${file.absolutePath}")
                        mergeSuccessful = false
                        break
                    }
                }
            }
            
            if (mergeSuccessful) {
                // 合并成功，将临时目录内容替换到目标目录
                
                // 1. 创建临时目标目录
                val tempTargetDir = File(targetDir.parentFile, "${targetDir.name}_merge_target_${System.currentTimeMillis()}")
                
                // 2. 将临时目录重命名为临时目标目录
                val renamedToTempTarget = tempDir.renameTo(tempTargetDir)
                if (!renamedToTempTarget) {
                    ando.file.core.FileLogger.e("Failed to rename temporary directory to temporary target directory")
                    // 清理临时目录
                    deleteDirectory(tempDir)
                    return result
                }
                
                // 3. 删除原目标目录
                if (targetDir.exists()) {
                    val deletedOriginal = deleteDirectory(targetDir)
                    if (!deletedOriginal) {
                        ando.file.core.FileLogger.e("Failed to delete original target directory")
                        // 清理临时目标目录
                        deleteDirectory(tempTargetDir)
                        return result
                    }
                }
                
                // 4. 将临时目标目录重命名为最终目标目录
                val renamedToFinal = tempTargetDir.renameTo(targetDir)
                if (!renamedToFinal) {
                    ando.file.core.FileLogger.e("Failed to rename temporary target directory to final target directory")
                    // 恢复原目标目录
                    if (tempTargetDir.exists()) {
                        // 尝试将临时目标目录内容复制回原位置
                        copyDirectoryContents(tempTargetDir, targetDir)
                        deleteDirectory(tempTargetDir)
                    }
                    return result
                }
                
                // 记录合并完成时间
                val mergeEndTime = System.currentTimeMillis()
                
                // 记录合并操作日志
                ando.file.core.FileLogger.i("Directory merge completed:")
                ando.file.core.FileLogger.i("  Start Time: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(mergeStartTime))}")
                ando.file.core.FileLogger.i("  End Time: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(mergeEndTime))}")
                ando.file.core.FileLogger.i("  Source Directory: ${sourceDir.absolutePath}")
                ando.file.core.FileLogger.i("  Target Directory: ${targetDir.absolutePath}")
                ando.file.core.FileLogger.i("  Files Merged: ${result.filesMerged}")
                ando.file.core.FileLogger.i("  Directories Merged: ${result.directoriesMerged}")
                ando.file.core.FileLogger.i("  Conflicts Resolved: ${result.conflictsResolved}")
                ando.file.core.FileLogger.i("  Merge Duration: ${mergeEndTime - mergeStartTime} ms")
            } else {
                // 合并失败，清理临时目录
                deleteDirectory(tempDir)
                ando.file.core.FileLogger.e("Directory merge failed, temporary directory cleaned up")
            }
            
        } catch (e: Exception) {
            ando.file.core.FileLogger.e("Error during directory merge: ${e.message}")
            e.printStackTrace()
        }
        
        return result
    }
    
    /**
     * 合并结果数据类
     */
    private data class MergeResult(
        var filesMerged: Int = 0,
        var directoriesMerged: Int = 0,
        var conflictsResolved: Int = 0
    )
    
    /**
     * 删除目录（递归）
     */
    private fun deleteDirectory(dir: File): Boolean {
        if (!dir.exists() || !dir.isDirectory) {
            return true
        }
        
        val files = dir.listFiles() ?: return false
        
        for (file in files) {
            if (file.isDirectory) {
                if (!deleteDirectory(file)) {
                    return false
                }
            } else {
                if (!file.delete()) {
                    // 尝试使用FileUtils删除
                        // FileUtils.deleteFile返回0表示成功
                        val result = ando.file.core.FileUtils.deleteFile(file)
                        if (result != 0) {
                            ando.file.core.FileLogger.e("Failed to delete file: ${file.absolutePath}")
                            return false
                        }
                }
            }
        }
        
        return dir.delete()
    }
    
    /**
     * 获取私密相册的ID列表
     */
    fun getPrivateAlbumIds(context: Context): List<String> {
        return ConfigManager.readSecurityConfig().privateAlbumIds
    }
    
    /**
     * 保存私密相册的ID列表
     */
    fun savePrivateAlbumIds(context: Context, albumIds: List<String>) {
        val securityConfig = ConfigManager.readSecurityConfig()
        securityConfig.privateAlbumIds = albumIds
        ConfigManager.writeSecurityConfig(securityConfig)
    }
    
    /**
     * 添加相册到私密列表
     */
    fun addPrivateAlbum(context: Context, albumId: String) {
        val currentIds = getPrivateAlbumIds(context).toMutableList()
        if (!currentIds.contains(albumId)) {
            currentIds.add(albumId)
            savePrivateAlbumIds(context, currentIds)
        }
    }
    
    /**
     * 从私密列表中移除相册
     */
    fun removePrivateAlbum(context: Context, albumId: String) {
        val currentIds = getPrivateAlbumIds(context).toMutableList()
        if (currentIds.contains(albumId)) {
            currentIds.remove(albumId)
            savePrivateAlbumIds(context, currentIds)
        }
    }
    
    /**
     * 检查相册是否为私密相册
     */
    fun isAlbumPrivate(context: Context, albumId: String): Boolean {
        return getPrivateAlbumIds(context).contains(albumId)
    }
    
    /**
     * 检查文件夹是否包含媒体文件
     * @param folderPath 要检查的文件夹路径
     * @return 是否包含媒体文件
     */
    fun containsMediaFiles(folderPath: String): Boolean {
        val folder = File(folderPath)
        if (!folder.exists() || !folder.isDirectory) {
            return false
        }
        
        // 定义常见的媒体文件扩展名
        val mediaExtensions = setOf(
            // 图片格式
            ".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".heic",
            // 视频格式
            ".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".webm",
            // 其他媒体格式
            ".mp3", ".wav", ".ogg"
        )
        
        // 仅检查文件夹中的直接子文件，不递归检查子文件夹
        val files = folder.listFiles() ?: return false
        
        for (file in files) {
            if (!file.isDirectory) {
                // 检查文件扩展名
                val extension = file.extension.lowercase()
                if (".".plus(extension) in mediaExtensions) {
                    return true
                }
            }
        }
        
        return false
    }
}