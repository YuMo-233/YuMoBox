package com.example.yumoflatimagemanager.data.model

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.local.AppDatabase
import com.example.yumoflatimagemanager.data.model.TagData.ReferencedTag
import com.example.yumoflatimagemanager.data.model.TagData.ParentReference
import com.example.yumoflatimagemanager.data.cache.ImageHashCache

/**
 * 标签数据迁移类，负责从数据库迁移到文件系统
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
    
    /**
     * 执行数据迁移
     * @param context 上下文
     * @return 是否迁移成功
     */
    suspend fun migrateFromDatabase(context: Context): Boolean {
        try {
            Log.d(TAG, "开始标签数据迁移")
            
            // 1. 创建标签目录
            if (!TagFileManager.createTagsDirectory()) {
                Log.e(TAG, "创建标签目录失败")
                return false
            }
            
            // 2. 获取数据库实例
            val database = AppDatabase.get(context)
            val tagDao = database.tagDao()
            
            // 3. 获取所有标签
            val allTags = tagDao.getAllTagsList()
            Log.d(TAG, "从数据库获取到 ${allTags.size} 个标签")
            
            if (allTags.isEmpty()) {
                Log.d(TAG, "没有标签需要迁移")
                return true
            }
            
            // 4. 迁移每个标签
            for (tagEntity in allTags) {
                // 4.1 获取标签与媒体的关联关系
                val mediaTagCrossRefs = tagDao.getMediaPathsByTagId(tagEntity.id)
                val mediaPaths = mediaTagCrossRefs.map { it.mediaPath }.toMutableList()
                
                // 4.2 获取标签引用关系（该标签引用的其他标签）
                val tagReferences = tagDao.getTagReferencesByParentId(tagEntity.id)
                val referencedTags = tagReferences.map { 
                    ReferencedTag(
                        childTagId = it.childTagId,
                        sortOrder = it.sortOrder
                    )
                }.toMutableList()
                
                // 4.3 获取父引用关系（引用该标签的其他标签）
                val parentReferences = tagDao.getTagReferencesByChildId(tagEntity.id)
                val parentRefs = parentReferences.map { 
                    ParentReference(
                        parentTagId = it.parentTagId,
                        sortOrder = it.sortOrder
                    )
                }.toMutableList()
                
                // 4.4 获取标签统计信息
                val tagStatistics = tagDao.getTagStatistics(tagEntity.id)
                val directImageCount = tagStatistics?.directImageCount ?: 0
                val referencedCount = tagStatistics?.referencedCount ?: 0
                
                // 4.5 计算总图片数量（包含引用标签的图片）
                // 这里简化处理，直接使用数据库中的 imageCount
                val totalImageCount = tagEntity.imageCount
                
                // 4.6 创建 TagData 对象
                val tagData = TagData(
                    id = tagEntity.id,
                    parentId = tagEntity.parentId,
                    name = tagEntity.name,
                    sortOrder = tagEntity.sortOrder,
                    referencedGroupSortOrder = tagEntity.referencedGroupSortOrder,
                    normalGroupSortOrder = tagEntity.normalGroupSortOrder,
                    isExpanded = tagEntity.isExpanded,
                    imageCount = tagEntity.imageCount,
                    directImageCount = directImageCount,
                    totalImageCount = totalImageCount,
                    referencedCount = referencedCount,
                    mediaPaths = mediaPaths,
                    referencedTags = referencedTags,
                    parentReferences = parentRefs,
                    // 关键：标记需要迁移（因为 mediaPaths 是从数据库读取的旧数据）
                    needsMigration = mediaPaths.isNotEmpty()
                )
                
                // 4.7 写入到文件
                if (!TagFileManager.writeTag(tagData)) {
                    Log.e(TAG, "写入标签数据失败: ${tagEntity.name}")
                    return false
                }
                
                Log.d(TAG, "成功迁移标签: ${tagEntity.name} (ID: ${tagEntity.id})")
            }
            
            // 5. 标记迁移完成
            if (!markTagMigrationCompleted()) {
                Log.e(TAG, "标记迁移完成失败")
                return false
            }
            
            Log.d(TAG, "标签数据迁移成功")
            return true
            
        } catch (e: Exception) {
            Log.e(TAG, "标签数据迁移失败: ${e.message}", e)
            return false
        }
    }
    
    /**
     * 验证迁移结果
     * @return 是否验证成功
     */
    suspend fun verifyMigration(): Boolean {
        try {
            Log.d(TAG, "开始验证标签数据迁移结果")
            
            // 1. 获取所有迁移后的标签
            val allTagData = TagFileManager.getAllTags()
            Log.d(TAG, "从文件系统获取到 ${allTagData.size} 个标签")
            
            if (allTagData.isEmpty()) {
                Log.d(TAG, "没有标签需要验证")
                return true
            }
            
            // 2. 验证每个标签的数据完整性
            for (tagData in allTagData) {
                // 验证必填字段
                if (tagData.id <= 0) {
                    Log.e(TAG, "标签ID无效: ${tagData.name}")
                    return false
                }
                
                if (tagData.name.isBlank()) {
                    Log.e(TAG, "标签名称为空: ${tagData.id}")
                    return false
                }
                
                // 验证引用关系
                for (referencedTag in tagData.referencedTags) {
                    if (referencedTag.childTagId <= 0) {
                        Log.e(TAG, "引用标签ID无效: ${tagData.name} -> ${referencedTag.childTagId}")
                        return false
                    }
                }
                
                for (parentRef in tagData.parentReferences) {
                    if (parentRef.parentTagId <= 0) {
                        Log.e(TAG, "父引用标签ID无效: ${tagData.name} <- ${parentRef.parentTagId}")
                        return false
                    }
                }
            }
            
            Log.d(TAG, "标签数据迁移结果验证成功")
            return true
            
        } catch (e: Exception) {
            Log.e(TAG, "标签数据迁移验证失败: ${e.message}", e)
            return false
        }
    }
    
    /**
     * 清理数据库数据（可选）
     * @param context 上下文
     * @return 是否清理成功
     */
    suspend fun cleanupDatabase(context: Context): Boolean {
        try {
            Log.d(TAG, "开始清理数据库标签数据")
            
            val database = AppDatabase.get(context)
            val tagDao = database.tagDao()
            
            // 1. 先删除关联表数据
            // 这里不直接删除，而是保留数据库数据作为备份
            // 如果需要完全迁移，可以取消注释下面的代码
            
            // // 删除媒体标签关联
            // tagDao.deleteAllMediaTagCrossRef()
            // // 删除标签引用关系
            // tagDao.deleteAllTagReferences()
            // // 删除所有标签
            // tagDao.deleteAllTags()
            
            Log.d(TAG, "数据库标签数据清理完成")
            return true
            
        } catch (e: Exception) {
            Log.e(TAG, "清理数据库标签数据失败: ${e.message}", e)
            return false
        }
    }
    
    /**
     * 检查标签迁移是否已完成
     * @return 是否已完成
     */
    fun isTagMigrationCompleted(): Boolean {
        val migrationConfig = ConfigManager.readMigrationConfig()
        return migrationConfig.isTagMigrationCompleted
    }
    
    /**
     * 标记标签迁移完成
     * @return 是否标记成功
     */
    private fun markTagMigrationCompleted(): Boolean {
        val migrationConfig = ConfigManager.readMigrationConfig()
        migrationConfig.isTagMigrationCompleted = true
        return ConfigManager.writeMigrationConfig(migrationConfig)
    }
    
    /**
     * 重置迁移状态
     * @return 是否重置成功
     */
    fun resetMigrationStatus(): Boolean {
        val migrationConfig = ConfigManager.readMigrationConfig()
        migrationConfig.isTagMigrationCompleted = false
        return ConfigManager.writeMigrationConfig(migrationConfig)
    }
    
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
            val unmigratablePaths = mutableListOf<String>()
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
                            Log.w(TAG, "文件不存在（按终态处理，仅保留地址）：$path")
                            unmigratablePaths.add(path)
                            continue
                        }
                        android.net.Uri.fromFile(file)
                    }

                    // 按媒体类型分派身份算法：图片 SHA-256 / 视频封面帧 dHash（ADR 0006）。
                    // 旧实现无差别调 calculateImageHash，把视频当图片解码 → 必然失败 → needsMigration 永远为 true
                    val isVideo = isVideoAddress(path)
                    val fileSize = com.example.yumoflatimagemanager.utils.MediaAddressUtils.fileSizeOf(context, uri)
                    val hash = com.example.yumoflatimagemanager.utils.VideoIdentityUtils
                        .identityOf(context, uri, isVideo, fileSize)

                    if (hash != null) {
                        // 添加到标签的哈希集合（尺寸一起落盘：大小预筛门依赖它完整）
                        tagData.addImageHash(hash, path, if (fileSize > 0) fileSize else null)
                        ImageHashCache.cacheHash(path, hash, System.currentTimeMillis(), fileSize)

                        successCount++
                        Log.d(TAG, "成功计算身份：path=$path, isVideo=$isVideo, hash=${hash.take(16)}...")
                    } else {
                        // 算不出身份＝**终态**（视频取不到帧、文件损坏/云占位等），不是失败：
                        // 当成失败保留的话 needsMigration 永远为 true，每次点击都白跑一遍注定失败的迁移。
                        // 退化为"只靠地址"与虚拟相册那条路一致，图不会掉出标签（地址行在 Room 里不会被动）。
                        Log.w(TAG, "无法计算内容身份（按终态处理，仅保留地址）：$path")
                        unmigratablePaths.add(path)
                    }

                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (e is OutOfMemoryError) {
                        Log.w(TAG, "迁移中内存不足，按终态处理（仅保留地址）：$path (${e.message})")
                        unmigratablePaths.add(path)
                    } else if (e is Exception) {
                        Log.e(TAG, "迁移路径失败：path=$path", e)
                        failedPaths.add(path)
                    } else throw e
                }
            }
            
            Log.d(TAG, "路径遍历完成：成功=$successCount, 失败=${failedPaths.size}, 终态=${unmigratablePaths.size}")

            // 5. 更新迁移状态：终态项不算失败，迁移到此收敛
            if (failedPaths.isEmpty()) {
                tagData.migrationStatus = MigrationStatus.COMPLETED
                tagData.needsMigration = false

                // 迁移完成后，清空 mediaPaths（已全部转换为 imageHashes，或按终态处理只保留地址）
                @Suppress("DEPRECATION")
                tagData.mediaPaths.clear()

                Log.w(TAG, "标签 ID=$tagId 迁移完成：成功=$successCount，终态（无法算身份、保留地址）=${unmigratablePaths.size}")
            } else {
                tagData.migrationStatus = MigrationStatus.PARTIAL_SUCCESS

                // 部分成功时，移除已迁移的路径与终态项（只留下真失败的，下次重试）
                @Suppress("DEPRECATION")
                tagData.mediaPaths.removeAll { path ->
                    !failedPaths.contains(path)
                }

                // 如果还有未迁移的路径，保持 needsMigration 为 true
                @Suppress("DEPRECATION")
                tagData.needsMigration = tagData.mediaPaths.isNotEmpty()

                Log.w(TAG, "标签 ID=$tagId 部分迁移成功，成功：$successCount, 失败：${failedPaths.size}, 终态：${unmigratablePaths.size}")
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

    /**
     * 该地址是否指向视频（用于按媒体类型分派身份算法）。
     * MediaStore 的视频 URI 形如 `content://media/external/video/media/<id>`；
     * file:// 形态则靠扩展名兜底（隐藏目录里的视频没有媒体 ID）。
     */
    private fun isVideoAddress(path: String): Boolean {
        if (path.contains("/video/media/")) return true
        val name = path.substringAfterLast('/', "").substringBefore('?').lowercase()
        return name.endsWith(".mp4") || name.endsWith(".mov") || name.endsWith(".webm") ||
            name.endsWith(".mkv") || name.endsWith(".3gp") || name.endsWith(".avi") || name.endsWith(".m4v")
    }
}
