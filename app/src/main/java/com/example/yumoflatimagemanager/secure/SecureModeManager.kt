package com.example.yumoflatimagemanager.secure

import android.content.Context
import android.net.Uri
import android.media.MediaScannerConnection
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import ando.file.core.FileLogger
import ando.file.core.FileUtils
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.media.AlbumPathManager
import com.example.yumoflatimagemanager.permissions.PermissionsManager
import com.example.yumoflatimagemanager.utils.SyncRoot
import org.json.JSONObject
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.example.yumoflatimagemanager.media.MediaReceiver

/**
 * 安全模式管理器，处理私密相册的相关操作
 */
object SecureModeManager {
    private const val TAG = "SecureModeManager"
    private const val NOMEDIA_FILENAME = ".nomedia"
    private const val PREF_SECURE_MODE_ENABLED = "secure_mode_enabled"
    private const val PREF_PRIVATE_ALBUMS = "private_albums"
    private const val ASSIMILATION_INTERVAL_MS = 10 * 60 * 1000L // 10分钟
    private const val ASSIMILATION_DEBOUNCE_MS = 30_000L // 防抖30秒

    // 同化监控
    private val assimilationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var assimilationJob: Job? = null
    private var assimilationLastRunMs = 0L

    // 媒体变更时触发同化
    private val assimilationMediaListener = object : MediaReceiver.Companion.MediaChangeListener {
        override fun onMediaChanged() {
            triggerAssimilation()
        }
    }

    // 缓存 Context（由 toggleSecureModeAsync 传入，供后台监控使用）
    @Volatile
    private var cachedContext: Context? = null

    /**
     * 同化：开启安全模式后，将每个私密文件夹同目录的同名非点号文件夹合并进来。
     * 非点号文件夹的所有内容移入点号文件夹，然后删除非点号文件夹。
     */
    private suspend fun assimilatePublicAlbums(context: Context, privateAlbumIds: List<String>) {
        for (albumId in privateAlbumIds) {
            try {
                val dotName = if (albumId.startsWith(".")) albumId else ".$albumId"
                val dotPaths = AlbumPathManager.getAllAlbumRealPaths(context, dotName)
                if (dotPaths.isEmpty()) continue

                for (dotPath in dotPaths) {
                    val dotDir = java.io.File(dotPath)
                    if (!dotDir.exists() || !dotDir.isDirectory) continue

                    val parentDir = dotDir.parentFile ?: continue
                    val plainName = dotName.removePrefix(".")
                    val plainDir = java.io.File(parentDir, plainName)
                    if (!plainDir.exists() || !plainDir.isDirectory) continue

                    ando.file.core.FileLogger.i("Assimilating: ${plainDir.absolutePath} → ${dotDir.absolutePath}")
                    // ★ 保存被同化文件的 MediaStore 时间戳
                    saveAlbumTimestampsCache(context, plainDir.absolutePath)
                    if (!moveFilesToDir(plainDir, dotDir)) {
                        ando.file.core.FileLogger.e("Assimilation failed for: ${plainDir.absolutePath}")
                    }
                }
            } catch (e: Exception) {
                ando.file.core.FileLogger.e("Assimilation error for albumId=$albumId: ${e.message}")
            }
        }
    }

    /**
     * 将源目录的所有媒体文件移动到目标目录（强制方向），然后删除源目录。
     * 与 mergeIntoFewerToMore 不同，不比较文件数，始终从 source 移到 target。
     * 同名文件冲突时追加时间戳。
     */
    private fun moveFilesToDir(sourceDir: java.io.File, targetDir: java.io.File): Boolean {
        ando.file.core.FileLogger.i("moveFilesToDir: ${sourceDir.absolutePath} → ${targetDir.absolutePath}")

        if (!targetDir.exists() && !targetDir.mkdirs()) {
            ando.file.core.FileLogger.e("moveFilesToDir: failed to create target dir")
            return false
        }

        val files = sourceDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: emptyList()
        val existingNames = targetDir.listFiles()?.filter { it.isFile }?.map { it.name }?.toSet() ?: emptySet()

        for (file in files) {
            val targetName = if (file.name in existingNames) {
                val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.getDefault()).format(java.util.Date())
                "${file.nameWithoutExtension}_$ts.${file.extension}"
            } else file.name
            val target = java.io.File(targetDir, targetName)
            if (!file.renameTo(target)) {
                if (!copyFileWithMultipleMethods(file, target) || !file.delete()) {
                    ando.file.core.FileLogger.e("moveFilesToDir: failed to move ${file.name}")
                    return false
                }
            }
        }

        // ★ 合并时间戳缓存
        mergeTimestampsIntoCache(sourceDir, targetDir)

        return deleteDirectory(sourceDir)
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

        // 列出目录中的所有文件
        val files = folder.listFiles() ?: return false
        
        // 检查是否存在媒体文件（图片或视频）
        val mediaExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "mp4", "3gp", "webm", "mkv")
        return files.any { 
            it.isFile && it.extension.lowercase() in mediaExtensions 
        }
    }
    
    /**
     * 检查是否正在处理安全模式切换
     * @return 是否正在处理（暂时返回 false）
     */
    fun isProcessing(): Boolean {
        return processing.get()
    }
    
    /**
     * 检查文件夹是否包含子文件夹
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
        
        // 检查是否存在子目录
        return files.any { it.isDirectory }
    }
    
    /**
     * 获取文件夹的所有子文件夹列表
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
        
        // 获取所有子目录名称
        return files
            .filter { it.isDirectory }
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
     * 媒体库同步"代数号"：每次切换递增。后台分批扫描发现代数过期即提前收工，
     * 快速反复拨开关时旧一轮未完成的扫描自动作废（防蠢机制的一部分）。
     */
    @Volatile
    private var mediaSyncGeneration = 0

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

        // 新一轮切换开始：递增媒体库同步代数（旧一轮未完成的扫描将自动作废）
        mediaSyncGeneration++

        // 立即检查必要权限并警告，但不阻塞UI
        if (!PermissionsManager.hasRequiredPermissions(context)) {
            FileLogger.e("Storage permission not granted")
            processing.set(false)
            onComplete(false)
            return
        }

        // isExternalStorageLegacy 自 API 29(Q) 起才有；曾在 28 上被判为 P 而调用导致 NoSuchMethodError
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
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

                // 管理同化监控（开启时启动定时检查+媒体变更触发，关闭时停止）
                if (isEnabled && overallSuccess) {
                    cachedContext = context
                    startAssimilationWatcher(context, privateAlbumIds)
                } else if (!isEnabled) {
                    stopAssimilationWatcher()
                    cachedContext = null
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

    // ==================== 同化监控 ====================

    /**
     * 启动同化监控：定时扫描 + 注册媒体变更监听。
     * 安全模式开启时自动调用。
     */
    private fun startAssimilationWatcher(context: Context, privateAlbumIds: List<String>) {
        stopAssimilationWatcher()
        MediaReceiver.registerListener(assimilationMediaListener)

        assimilationJob = assimilationScope.launch {
            // 首次立即扫描
            assimilatePublicAlbums(context, privateAlbumIds)

            // 定时扫描
            while (isActive) {
                delay(ASSIMILATION_INTERVAL_MS)
                val ids = getPrivateAlbumIds(context)
                if (ids.isNotEmpty()) {
                    assimilatePublicAlbums(context, ids)
                }
            }
        }
    }

    /**
     * 停止同化监控。安全模式关闭时自动调用。
     */
    private fun stopAssimilationWatcher() {
        assimilationJob?.cancel()
        assimilationJob = null
        MediaReceiver.unregisterListener(assimilationMediaListener)
    }

    /**
     * 公开方法：请求一次同化扫描（带防抖）。
     * 可由 Activity 生命周期、页面切换等外部事件触发。
     * 安全模式未开启或未到防抖间隔时自动跳过。
     */
    fun requestAssimilation(context: Context) {
        val now = System.currentTimeMillis()
        if (now - assimilationLastRunMs < ASSIMILATION_DEBOUNCE_MS) return
        if (!isSecureModeEnabled(context)) return
        val ids = getPrivateAlbumIds(context)
        if (ids.isEmpty()) return
        assimilationLastRunMs = now
        assimilationScope.launch {
            assimilatePublicAlbums(context, ids)
        }
    }

    /**
     * 内部单次触发（由媒体变更监听器调用）。
     * Context 使用缓存的引用，安全模式下有效。
     */
    private fun triggerAssimilation() {
        val ctx = cachedContext ?: return
        requestAssimilation(ctx)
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
        
        if (isEnabled) {
            // 启用安全模式：优先找非点号原始路径
            allPaths.addAll(AlbumPathManager.getAllAlbumRealPaths(context, albumId))
            if (allPaths.isEmpty() && !albumId.startsWith(".")) {
                allPaths.addAll(AlbumPathManager.getAllAlbumRealPaths(context, ".$albumId"))
            }
        } else {
            // 禁用安全模式：优先找点号路径（私密文件夹）
            if (!albumId.startsWith(".")) {
                val dotId = ".$albumId"
                // ① 尝试 MediaStore 查询（可能因 .nomedia 不返回结果）
                allPaths.addAll(AlbumPathManager.getAllAlbumRealPaths(context, dotId))
                // ② ★ 文件系统扫描所有存储卷，补全 MediaStore 漏掉的路径
                allPaths.addAll(scanPrivateFolderPaths(context, dotId))
            }
            // ③ 仍为空 → 尝试非点号路径
            if (allPaths.isEmpty()) {
                allPaths.addAll(AlbumPathManager.getAllAlbumRealPaths(context, albumId))
            }
        }
        
        if (allPaths.isNotEmpty()) {
            // 对每个找到的路径执行安全模式切换操作
            for (albumPath in allPaths) {
                val folderFile = java.io.File(albumPath)
                if (!folderFile.exists()) {
                    // 文件夹已被删除 → 跳过
                    FileLogger.w("Album folder no longer exists, skipping: $albumPath")
                    continue
                }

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
            // 路径完全找不到 → 跳过（可能是已删除的失效配置）
            FileLogger.w("Cannot find album path for $albumId, skipping")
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

                // ★ 保存当前 MediaStore 中的时间戳元数据
                saveAlbumTimestampsCache(context, albumPath)

                if (newFile.exists()) {
                    FileLogger.i("Private album with the same name already exists, merging: $newName")
                    val mergeOk = mergeIntoFewerToMore(originalFile, newFile, shouldRenameTo = newFile.name)
                    if (!mergeOk) {
                        FileLogger.e("Failed to merge directories when making private: $albumPath")
                        return@withContext false
                    }
                    val nomediaCreated = createNomediaFile(newFile.absolutePath)
                    if (!nomediaCreated) FileLogger.e("Failed to create .nomedia file for private album after merge")
                    FileLogger.i("Album merged and made private: $albumPath -> ${newFile.absolutePath}")
                    // 媒体库同步（私密化方向）：清理旧公开路径的系统记录
                    purgeMediaStoreRecords(context, albumPath)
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
                        // 媒体库同步（私密化方向）：清理旧公开路径的系统记录
                        purgeMediaStoreRecords(context, albumPath)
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
                    
                    // 合并：文件从少的一边移到多的一边，最终保留在 newFile 名下
                    val mergeOk = mergeIntoFewerToMore(privateFile, newFile, shouldRenameTo = newFile.name)
                    if (!mergeOk) {
                        ando.file.core.FileLogger.e("Failed to merge directories when making public: $albumPath")
                        return@withContext false
                    }
                    
                    // 清理时间戳缓存（公开后 MediaStore 会重新索引）
                    clearAlbumTimestampsCache(newFile.absolutePath)
                    ando.file.core.FileLogger.i("Album merged and made public: $albumPath -> ${newFile.absolutePath}")
                    // 媒体库同步（公开化方向）：把文件重新交给系统媒体库收录
                    scheduleMediaStoreScan(context, newFile.absolutePath)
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
                        // 清理时间戳缓存（公开后 MediaStore 会重新索引）
                        clearAlbumTimestampsCache(newFile.absolutePath)
                        // 媒体库同步（公开化方向）：把文件重新交给系统媒体库收录
                        scheduleMediaStoreScan(context, newFile.absolutePath)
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
     * 合并两个目录：将文件从少的一边移到多的一边，再对多的一边直接改名。
     * 不会复制两次、不依赖 renameTo 跨目录、通过 .merging 标记防中断。
     *
     * @param fromDir 源目录（合并后会被删除）
     * @param toDir 目标目录（合并后作为幸存者）
     * @param shouldRenameTo 合并后将幸存者改为此名称（null 表示不改）
     * @return 是否成功
     */
    private fun mergeIntoFewerToMore(fromDir: File, toDir: File, shouldRenameTo: String? = null): Boolean {
        val parent = fromDir.parentFile ?: return false
        val markerFile = File(parent, ".merging")

        try {
            // ★ 合并时间戳缓存（保留移入文件的时间信息）
            mergeTimestampsIntoCache(fromDir, toDir)

            // 写入标记
            try { markerFile.writeText("merging_from=${fromDir.name}\nto=${toDir.name}\n") } catch (_: Exception) {}

            // 确保目标目录存在
            if (!toDir.exists()) { if (!toDir.mkdirs()) return false }

            // 比较文件数，决定移动方向
            val fromFiles = fromDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: emptyList()
            val toFiles   = toDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: emptyList()

            val (smallerDir, largerDir) = if (fromFiles.size <= toFiles.size) fromDir to toDir else toDir to fromDir
            val needsSwap = (smallerDir == toDir)  // 如果少的那边是目标，移完后需要把大的改名为目标名

            val smallerFiles = smallerDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: emptyList()
            val largerFilesSet = largerDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.map { it.name }?.toSet() ?: emptySet()

            // 把文件从小的移到大的
            for (file in smallerFiles) {
                val targetName = if (file.name in largerFilesSet) {
                    // 冲突 → 加时间戳
                    val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.getDefault()).format(java.util.Date())
                    "${file.nameWithoutExtension}_$ts.${file.extension}"
                } else file.name
                val target = File(largerDir, targetName)
                if (!file.renameTo(target)) {
                    // renameTo 失败 → 回退 copy+delete
                    if (!copyFileWithMultipleMethods(file, target) || !file.delete()) {
                        ando.file.core.FileLogger.e("Merge: failed to move ${file.name} to ${target.name}")
                        return false
                    }
                }
            }

            // 删除小的目录
            deleteDirectory(smallerDir)

            // 如果需要交换名称（小的那边是目标 → 把大的那边改名成目标名称）
            if (needsSwap && shouldRenameTo != null) {
                val finalDir = File(parent, shouldRenameTo)
                if (finalDir.exists()) {
                    // 极端情况：最终名已存在 → 把大的里面文件再移过去
                    val remaining = largerDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: emptyList()
                    val finalFiles = finalDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.map { it.name }?.toSet() ?: emptySet()
                    for (file in remaining) {
                        val tn = if (file.name in finalFiles) {
                            val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.getDefault()).format(java.util.Date())
                            "${file.nameWithoutExtension}_$ts.${file.extension}"
                        } else file.name
                        val t = File(finalDir, tn)
                        if (!file.renameTo(t)) {
                            if (!copyFileWithMultipleMethods(file, t) || !file.delete()) return false
                        }
                    }
                    deleteDirectory(largerDir)
                } else {
                    if (!largerDir.renameTo(finalDir)) return false
                }
            }

            return true
        } catch (e: Exception) {
            ando.file.core.FileLogger.e("Merge failed: ${e.message}")
            return false
        } finally {
            // 清除标记
            try { markerFile.delete() } catch (_: Exception) {}
        }
    }
    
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
     * 解析私密相册的**落点目录**（云图下载、固定到本机时用）。
     *
     * 优先已有的私密目录（`.名` + `.nomedia`，用文件系统扫描绕过"MediaStore 不索引 .nomedia"
     * 的限制），找不到再兜底 `Pictures/.名`。
     *
     * **为什么必须专用**：私密相册若把云图下到 `Pictures/名`（无 `.nomedia`），会被系统图库索引
     * → 私密内容外泄到公开相册（云同步兼容性审查 P0-1）。
     */
    fun resolvePrivateAlbumDir(context: Context, albumName: String): File {
        val dotId = if (albumName.startsWith(".")) albumName else ".$albumName"
        // ① 文件系统扫描（.nomedia 目录 MediaStore 不索引，必须扫盘）
        scanPrivateFolderPaths(context, dotId).firstOrNull()?.let { return File(it) }
        // ② MediaStore / 直连路径兜底
        AlbumPathManager.getAllAlbumRealPaths(context, dotId).firstOrNull()?.let { return File(it) }
        // ③ 都找不到 → 兜底 Pictures/.名（与 getAlbumPhysicalPath(isPrivate=true) 口径一致）
        val baseDir = com.example.yumoflatimagemanager.utils.StoragePathCompat
            .getExternalStorageDirectory(context).absolutePath
        return File("$baseDir/Pictures/$dotId")
    }

    /**
     * 准备私密相册的**云图下载落点目录**：解析出 `.名` 目录、确保它存在，并**保证有 `.nomedia`**。
     *
     * 为什么不只 [resolvePrivateAlbumDir]：点号前缀本身不足以让图库忽略（部分机型/版本仍索引），
     * 真正的隐藏靠目录内的 `.nomedia`。下载落点若缺它，私密图会被系统图库扫到（P0-1 残留风险）。
     */
    fun ensurePrivateAlbumDir(context: Context, albumName: String): File {
        val dir = resolvePrivateAlbumDir(context, albumName)
        if (!dir.exists()) dir.mkdirs()
        if (dir.exists() && !File(dir, NOMEDIA_FILENAME).exists()) {
            createNomediaFile(dir.absolutePath)
        }
        return dir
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
    
    // ==================== 私密状态乐观覆盖（Item 356-A：点下去立刻看到效果） ====================
    // 「先把切换后的状态显示出来，文件操作放后台继续」——覆盖是**纯内存**的：
    // 进程一重启就没了，磁盘上的私密清单只由真正的文件操作结果决定，
    // 因此不会出现「配置说私密、文件夹却还叫原名」的持久错位。
    //
    // 每条覆盖带一个**批次 owner**：旧批次的收尾只能撤自己盖的那一层，
    // 不会把新一次点击（后点覆盖前点）刚盖上的状态抹掉。
    private class PrivacyOverride(val isPrivate: Boolean, val owner: Long)

    private val privacyOverrides = java.util.concurrent.ConcurrentHashMap<String, PrivacyOverride>()
    private val privacyOwnerSeq = java.util.concurrent.atomic.AtomicLong(0)

    /** 开一批乐观覆盖，返回批次 token；同一批次的 mark/clear 必须传同一个 token */
    fun beginPrivacyOverrideBatch(): Long = privacyOwnerSeq.incrementAndGet()

    /** 乐观预置若干相册的私密状态（**不动磁盘配置**） */
    fun markPrivacyPending(albumIds: Collection<String>, isPrivate: Boolean, owner: Long) {
        albumIds.forEach { privacyOverrides[it] = PrivacyOverride(isPrivate, owner) }
    }

    /** 撤销本批次的乐观状态：只撤 owner 匹配的，之后一律以磁盘配置为准 */
    fun clearPrivacyPending(albumIds: Collection<String>, owner: Long) {
        albumIds.forEach { id ->
            privacyOverrides.computeIfPresent(id) { _, v -> if (v.owner == owner) null else v }
        }
    }

    /**
     * 检查相册是否为私密相册（乐观覆盖优先，其次才是磁盘配置）
     */
    fun isAlbumPrivate(context: Context, albumId: String): Boolean {
        privacyOverrides[albumId]?.let { return it.isPrivate }
        return getPrivateAlbumIds(context).contains(albumId)
    }

    // ==================== 文件系统扫描（绕过 MediaStore） ====================

    /**
     * 直接扫描文件系统查找私密文件夹路径（绕过 MediaStore）。
     * 私密文件夹有 .nomedia + 点号前缀，MediaStore 不索引，必须扫文件系统。
     * @param context 上下文
     * @param privateAlbumId 带点号的相册 ID，如 ".test"
     * @return 所有匹配的文件系统目录路径
     */
    private fun scanPrivateFolderPaths(context: Context, privateAlbumId: String): List<String> {
        val results = mutableListOf<String>()
        if (!privateAlbumId.startsWith(".")) return results

        // 收集所有存储根目录
        val roots = mutableSetOf<java.io.File>()
        // 主存储
        try {
            val primary = Environment.getExternalStorageDirectory()
            if (primary.exists()) roots.add(primary)
        } catch (_: Exception) {}

        // 通过 getExternalFilesDirs 发现所有外部卷（含 SD 卡）
        try {
            val filesDirs = context.getExternalFilesDirs(null)
            filesDirs.forEach { dir ->
                if (dir != null && dir.exists()) {
                    // 从 /storage/XXXX/Android/data/... 回溯到 /storage/XXXX
                    var p = dir.parentFile
                    while (p != null && p.name != "Android") { p = p.parentFile }
                    p?.parentFile?.let { if (it.exists()) roots.add(it) }
                }
            }
        } catch (_: Exception) {}

        // 在每个根下搜索私密文件夹
        for (root in roots) {
            if (!root.exists() || !root.isDirectory) continue
            val dirsToCheck = listOf(
                java.io.File(root, privateAlbumId),
                java.io.File(root, "DCIM/$privateAlbumId"),
                java.io.File(root, "Pictures/$privateAlbumId"),
                java.io.File(root, "Download/$privateAlbumId"),
                java.io.File(root, "${SyncRoot.ROOT_NAME}/$privateAlbumId")
            )
            for (dir in dirsToCheck) {
                if (dir.exists() && dir.isDirectory && dir.absolutePath !in results) {
                    FileLogger.i("scanPrivateFolderPaths found: ${dir.absolutePath}")
                    results.add(dir.absolutePath)
                }
            }
        }
        return results
    }

    // ==================== 时间戳元数据缓存 ====================
    private const val TIMESTAMP_CACHE_FILENAME = ".metadata_cache"

    /**
     * 保存相册内文件的时间戳元数据（在重命名为私密目录前调用）
     * 查询 MediaStore 中该文件夹的原始拍摄/修改/创建时间并写入 .metadata_cache
     */
    /**
     * 媒体库同步（私密化方向）：清理系统媒体库里"旧公开路径"的记录。
     * 私密期间系统相册不再挂着指向空气的破记录；纯删除、毫秒级，不依赖扫描服务。
     * 失败不影响切换本身（记录只是缓存，下次重扫会重建）。
     */
    private fun purgeMediaStoreRecords(context: Context, publicFolderPath: String) {
        try {
            // 注意：albumPath 常带尾部斜杠（如 .../Pictures/45/），必须先规范化再拼模式，
            // 否则会拼出 ".../45//%" 这种匹配不到任何记录的双斜杠模式（2026-10-15 实测踩过此坑）。
            val normalized = publicFolderPath.trimEnd('/')
            val escaped = normalized
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_")
            val selection = "${MediaStore.MediaColumns.DATA} LIKE ? ESCAPE '\\'"
            val args = arrayOf("$escaped/%")
            val imagesDeleted = context.contentResolver.delete(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, selection, args
            )
            val videosDeleted = context.contentResolver.delete(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, selection, args
            )
            FileLogger.i("媒体库同步（私密化）：清理 $publicFolderPath 旧路径记录 images=$imagesDeleted videos=$videosDeleted")
        } catch (e: Exception) {
            FileLogger.w("媒体库同步（私密化）失败（忽略）：${e.message}")
        }
    }

    /**
     * 媒体库同步（公开化方向）：把文件夹里的文件重新交给系统媒体库收录。
     * 分批提交给后台扫描服务，不阻塞界面；每批前检查"代数号"，快速反复拨开关时旧扫描自动作废。
     */
    private fun scheduleMediaStoreScan(context: Context, publicFolderPath: String) {
        val generationAtStart = mediaSyncGeneration
        val files = File(publicFolderPath).listFiles()
            ?.filter { it.isFile }
            ?.map { it.absolutePath }
            ?: emptyList()
        if (files.isEmpty()) return

        CoroutineScope(Dispatchers.IO).launch {
            FileLogger.i("媒体库同步（公开化）：开始分批收录 ${files.size} 个文件, path=$publicFolderPath")
            var submitted = 0
            for (batch in files.chunked(200)) {
                if (mediaSyncGeneration != generationAtStart) {
                    FileLogger.i("媒体库同步（公开化）：检测到新一轮切换，旧扫描提前收工（已提交 $submitted/${files.size}）")
                    return@launch
                }
                try {
                    MediaScannerConnection.scanFile(context, batch.toTypedArray(), null, null)
                    submitted += batch.size
                } catch (e: Exception) {
                    FileLogger.w("媒体库同步（公开化）批次提交失败（忽略）：${e.message}")
                }
                delay(250)
            }
            FileLogger.i("媒体库同步（公开化）：提交完成 $submitted 个文件")
        }
    }

    /**
     * 私密目录 `.metadata_cache` 的**单文件 upsert**（键=文件名）。云图下载落盘后调用，
     * 避免目录里**旧的同名条目**盖掉刚写对的 mtime。
     *
     * 为什么不用 [saveAlbumTimestampsCache]：它按 BUCKET 从 MediaStore 全量重建，而私密目录
     * 有 `.nomedia` 不入 MediaStore 库 → 查不到、会写空。这里直接按文件名写一条。
     *
     * read-modify-write 加锁：与 [mergeTimestampsIntoCache] 并发时不丢更新。
     */
    @Synchronized
    fun upsertAlbumTimestampCache(folderPath: String, fileName: String, ct: Long, mt: Long, crt: Long) {
        val dir = File(folderPath)
        if (!dir.isDirectory) return
        try {
            val cacheFile = File(dir, TIMESTAMP_CACHE_FILENAME)
            val json = if (cacheFile.exists()) {
                runCatching { JSONObject(cacheFile.readText()) }.getOrDefault(JSONObject())
            } else JSONObject()
            json.put(fileName, JSONObject().apply {
                put("ct", ct); put("mt", mt); put("crt", crt)
            })
            cacheFile.writeText(json.toString(2))
        } catch (e: Exception) {
            FileLogger.e("upsertAlbumTimestampCache error: ${e.message}")
        }
    }

    fun saveAlbumTimestampsCache(context: Context, folderPath: String) {
        val folder = File(folderPath)
        if (!folder.exists() || !folder.isDirectory) return
        val folderName = folder.name
        val files = folder.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: return
        if (files.isEmpty()) return

        val json = JSONObject()
        // 分别查询图片和视频
        queryTimestamps(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, folderName, json)
        queryTimestamps(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, folderName, json)

        if (json.length() > 0) {
            try {
                File(folder, TIMESTAMP_CACHE_FILENAME).writeText(json.toString(2))
                FileLogger.i("Saved timestamp cache for: $folderName (${json.length()} files)")
            } catch (e: Exception) {
                FileLogger.e("Failed to save timestamp cache: ${e.message}")
            }
        }
    }

    private fun queryTimestamps(context: Context, uri: Uri, folderName: String, json: JSONObject) {
        val projection = arrayOf(
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATE_TAKEN
        )
        val selection = "${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME} = ?"
        val selectionArgs = arrayOf(folderName)

        try {
            context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val dateAddedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val dateModifiedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val dateTakenCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)

                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameCol) ?: continue
                    val dateAdded = cursor.getLong(dateAddedCol)
                    val dateModified = cursor.getLong(dateModifiedCol)
                    val dateTaken = cursor.getLong(dateTakenCol)

                    // 与 MediaManager 一致：captureTime = DATE_TAKEN(>0) ?: DATE_ADDED
                    val captureTime = if (dateTaken > 0) dateTaken * 1000L else dateAdded * 1000L
                    val modifyTime = dateModified * 1000L
                    val createTime = dateAdded * 1000L

                    val entry = JSONObject().apply {
                        put("ct", captureTime)
                        put("mt", modifyTime)
                        put("crt", createTime)
                    }
                    json.put(name, entry)
                }
            }
        } catch (e: Exception) {
            FileLogger.e("queryTimestamps error for $folderName: ${e.message}")
        }
    }

    /**
     * 加载私密文件夹的 .metadata_cache，返回 filename → 时间戳三元组
     */
    fun loadAlbumTimestampsCache(folderPath: String): Map<String, Triple<Long, Long, Long>> {
        val cacheFile = File(folderPath, TIMESTAMP_CACHE_FILENAME)
        if (!cacheFile.exists()) return emptyMap()

        return try {
            val json = JSONObject(cacheFile.readText())
            val result = mutableMapOf<String, Triple<Long, Long, Long>>()
            for (key in json.keys()) {
                val entry = json.getJSONObject(key)
                val ct = entry.optLong("ct", 0L)
                val mt = entry.optLong("mt", 0L)
                val crt = entry.optLong("crt", 0L)
                result[key] = Triple(ct, mt, crt)
            }
            result
        } catch (e: Exception) {
            FileLogger.e("Failed to load timestamp cache: ${e.message}")
            emptyMap()
        }
    }

    /**
     * 删除私密文件夹的 .metadata_cache（公开化时清理）
     */
    fun clearAlbumTimestampsCache(folderPath: String) {
        try {
            File(folderPath, TIMESTAMP_CACHE_FILENAME).delete()
        } catch (_: Exception) {}
    }

    /**
     * 将源目录的时间戳缓存合并到目标目录的缓存中（同化时保留移入文件的时间信息）
     */
    fun mergeTimestampsIntoCache(fromDir: java.io.File, toDir: java.io.File) {
        try {
            val fromCache = loadAlbumTimestampsCache(fromDir.absolutePath)
            if (fromCache.isEmpty()) return

            val toFile = java.io.File(toDir, TIMESTAMP_CACHE_FILENAME)
            val toJson = if (toFile.exists()) JSONObject(toFile.readText()) else JSONObject()

            for ((name, times) in fromCache) {
                val entry = JSONObject().apply {
                    put("ct", times.first)
                    put("mt", times.second)
                    put("crt", times.third)
                }
                toJson.put(name, entry)
            }

            toFile.writeText(toJson.toString(2))
            // 清理源缓存
            java.io.File(fromDir, TIMESTAMP_CACHE_FILENAME).delete()
        } catch (e: Exception) {
            FileLogger.e("mergeTimestampsIntoCache error: ${e.message}")
        }
    }
}