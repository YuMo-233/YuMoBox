package com.example.yumoflatimagemanager.data.model

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.model.TagData.ReferencedTag
import com.example.yumoflatimagemanager.data.model.TagData.ParentReference
import com.example.yumoflatimagemanager.utils.ImageHashCalculator
import com.example.yumoflatimagemanager.data.cache.ImageHashCache

/**
 * 标签数据迁移类，负责从路径匹配迁移到哈希匹配
 */
object TagDataMigration {
    
    // 日志标签
    private const val TAG = "TagDataMigration"
    
    /**
     * 迁移结果数据类
     */
    data class MigrationResult(
        val success: Boolean,
        val migratedCount: Int = 0,
        val failedCount: Int = 0,
        val failedPaths: List<String> = emptyList(),
        val message: String = ""
    )
    
    // ==================== SHA-256 哈希迁移相关方法 ====================
    
    /**
     * 迁移单个标签从路径匹配到哈希匹配
     * 
     * @param context Android 上下文
     * @param tagId 标签 ID
     * @return 迁移结果
     */
    suspend fun migrateTagFromPathsToHashes(context: Context, tagId: Long): MigrationResult {
        return try {
            Log.d(TAG, "开始迁移标签 ID=$tagId 从路径到哈希")
            
            // 1. 读取标签数据
            val tagData = TagFileManager.readTag(tagId)
                ?: return MigrationResult(
                    success = false,
                    message = "标签不存在：ID=$tagId"
                )
            
            // 详细日志：输出标签当前状态
            @Suppress("DEPRECATION")
            Log.d(TAG, "标签 ID=$tagId 当前状态：mediaPaths 大小=${tagData.mediaPaths.size}, imageHashes 大小=${tagData.imageHashes.size}, needsMigration=${tagData.needsMigration}")
            
            // 2. 检查是否需要迁移
            if (!tagData.checkNeedsMigration()) {
                Log.d(TAG, "标签 ID=$tagId 不需要迁移（mediaPaths 为空或 imageHashes 已存在）")
                return MigrationResult(
                    success = true,
                    message = "标签已迁移或无需迁移"
                )
            }
            
            Log.d(TAG, "标签 ID=$tagId 需要迁移，开始执行...")
            
            // 3. 更新迁移状态为进行中
            tagData.migrationStatus = MigrationStatus.IN_PROGRESS
            TagFileManager.writeTag(tagData)
            
            // 4. 遍历路径计算哈希
            val failedPaths = mutableListOf<String>()
            var successCount = 0
            
            // 初始化哈希缓存
            ImageHashCache.initialize(context)
            
            @Suppress("DEPRECATION", "kotlin:S1874")
            Log.d(TAG, "开始遍历 ${tagData.mediaPaths.size} 个路径")
            for ((index, path) in tagData.mediaPaths.withIndex()) {
                try {
                    Log.d(TAG, "处理路径 [$index/${tagData.mediaPaths.size}]: $path")
                    
                    // 检查是否是 content:// URI
                    val uri = if (path.startsWith("content://")) {
                        android.net.Uri.parse(path)
                    } else {
                        // 如果是普通文件路径，转换为 file:// URI
                        val file = java.io.File(path)
                        if (!file.exists()) {
                            Log.w(TAG, "文件不存在，跳过：$path")
                            failedPaths.add(path)
                            continue
                        }
                        android.net.Uri.fromFile(file)
                    }
                    
                    // 计算哈希值
                    Log.d(TAG, "URI 存在，开始计算哈希：$path")
                    val hash = ImageHashCalculator.calculateImageHash(context, uri)
                    
                    if (hash != null) {
                        // 添加到标签的哈希集合
                        tagData.addImageHash(hash, path)
                        
                        // 更新缓存
                        val fileSize = try {
                            context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                                val fileInputStream = java.io.FileInputStream(fd.fileDescriptor)
                                val available = fileInputStream.available()
                                fileInputStream.close()
                                available.toLong()
                            } ?: 0L
                        } catch (e: Exception) {
                            Log.w(TAG, "获取文件大小失败：$path", e)
                            0L
                        }
                        ImageHashCache.cacheHash(path, hash, System.currentTimeMillis(), fileSize)
                        
                        successCount++
                        Log.d(TAG, "成功计算哈希：path=$path, hash=${hash.take(16)}...")
                    } else {
                        Log.e(TAG, "计算哈希失败：$path")
                        failedPaths.add(path)
                    }
                    
                } catch (e: Exception) {
                    Log.e(TAG, "迁移路径失败：path=$path", e)
                    failedPaths.add(path)
                }
            }
            
            Log.d(TAG, "路径遍历完成：成功=$successCount, 失败=${failedPaths.size}")
            
            // 5. 更新迁移状态
            if (failedPaths.isEmpty()) {
                tagData.migrationStatus = MigrationStatus.COMPLETED
                tagData.needsMigration = false
                
                // 迁移完成后，清空 mediaPaths（因为已经全部转换为 imageHashes）
                @Suppress("DEPRECATION")
                tagData.mediaPaths.clear()
                
                Log.d(TAG, "标签 ID=$tagId 迁移完成，成功：$successCount")
            } else {
                tagData.migrationStatus = MigrationStatus.PARTIAL_SUCCESS
                
                // 部分成功时，移除已迁移的路径
                @Suppress("DEPRECATION")
                tagData.mediaPaths.removeAll { path -> 
                    !failedPaths.contains(path) 
                }
                
                // 如果还有未迁移的路径，保持 needsMigration 为 true
                @Suppress("DEPRECATION")
                tagData.needsMigration = tagData.mediaPaths.isNotEmpty()
                
                Log.w(TAG, "标签 ID=$tagId 部分迁移成功，成功：$successCount, 失败：${failedPaths.size}")
            }
            
            // 6. 保存标签数据
            TagFileManager.writeTag(tagData)
            
            // 7. 返回结果
            MigrationResult(
                success = failedPaths.isEmpty(),
                migratedCount = successCount,
                failedCount = failedPaths.size,
                failedPaths = failedPaths,
                message = if (failedPaths.isEmpty()) {
                    "迁移成功，共处理 $successCount 张图片"
                } else {
                    "部分成功，成功：$successCount, 失败：${failedPaths.size}"
                }
            )
            
        } catch (e: Exception) {
            Log.e(TAG, "迁移标签失败：tagId=$tagId", e)
            
            // 更新迁移状态为失败
            val tagData = TagFileManager.readTag(tagId)
            if (tagData != null) {
                tagData.migrationStatus = MigrationStatus.FAILED
                TagFileManager.writeTag(tagData)
            }
            
            return MigrationResult(
                success = false,
                message = "迁移失败：${e.message}"
            )
        }
    }
    
    /**
     * 批量迁移所有需要迁移的标签
     * 
     * @param context Android 上下文
     * @param onProgress 进度回调（当前标签 ID，总标签数）
     * @return 迁移结果汇总
     */
    suspend fun migrateAllTags(
        context: Context,
        onProgress: ((Long, Int) -> Unit)? = null
    ): MigrationSummary {
        Log.d(TAG, "开始批量迁移所有标签")
        
        val allTags = TagFileManager.getAllTags()
        val tagsNeedingMigration = allTags.filter { it.checkNeedsMigration() }
        
        Log.d(TAG, "共 ${allTags.size} 个标签，需要迁移：${tagsNeedingMigration.size} 个")
        
        if (tagsNeedingMigration.isEmpty()) {
            return MigrationSummary(
                totalTags = allTags.size,
                migratedTags = 0,
                failedTags = 0
            )
        }
        
        var totalSuccess = 0
        var totalFailed = 0
        val failedTagIds = mutableListOf<Long>()
        
        tagsNeedingMigration.forEachIndexed { index, tagData ->
            try {
                val result = migrateTagFromPathsToHashes(context, tagData.id)
                
                if (result.success) {
                    totalSuccess++
                } else {
                    totalFailed++
                    failedTagIds.add(tagData.id)
                }
                
                // 进度回调
                onProgress?.invoke(tagData.id, tagsNeedingMigration.size)
                
            } catch (e: Exception) {
                Log.e(TAG, "批量迁移失败：tagId=${tagData.id}", e)
                totalFailed++
                failedTagIds.add(tagData.id)
            }
        }
        
        Log.d(TAG, "批量迁移完成，成功：$totalSuccess, 失败：$totalFailed")
        
        return MigrationSummary(
            totalTags = allTags.size,
            migratedTags = totalSuccess,
            failedTags = totalFailed,
            failedTagIds = failedTagIds
        )
    }
    
    /**
     * 迁移结果汇总
     */
    data class MigrationSummary(
        val totalTags: Int,
        val migratedTags: Int,
        val failedTags: Int,
        val failedTagIds: List<Long> = emptyList()
    )
}
