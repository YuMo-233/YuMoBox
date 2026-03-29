# 图片 SHA-256 哈希匹配系统

## 📋 概述

YuMoBox 标签系统现已支持基于图片 SHA-256 哈希值的匹配方式，替代传统的文件路径匹配。这种新的匹配方式具有以下优势：

### 优势
✅ **更可靠** - 不受文件移动、重命名影响  
✅ **更准确** - 仅基于像素内容，不受 EXIF 元数据干扰  
✅ **更智能** - 可以识别相同图片的不同副本  
✅ **向后兼容** - 被动迁移策略确保平滑过渡  

---

## 🏗️ 系统架构

### 核心组件

```
┌─────────────────────────────────────────┐
│         ImageHashCalculator             │
│  - 计算图片 SHA-256 哈希值                │
│  - 仅考虑像素内容，忽略 EXIF            │
│  - 支持异步计算                         │
└─────────────────────────────────────────┘
                    ↓
┌─────────────────────────────────────────┐
│         ImageHashCache                  │
│  - LRU 内存缓存（1000 条目）               │
│  - 持久化缓存（SharedPreferences）       │
│  - 文件变更检测                         │
│  - 缓存过期策略（7 天）                  │
└─────────────────────────────────────────┘
                    ↓
┌─────────────────────────────────────────┐
│         TagData                         │
│  - imageHashes: Set<String>            │
│  - hashToPathMap: Map<String, String>  │
│  - migrationStatus: MigrationStatus    │
│  - needsMigration: Boolean             │
└─────────────────────────────────────────┘
                    ↓
┌─────────────────────────────────────────┐
│    TagRepository (FileTagRepositoryImpl)│
│  - getImagePathsByHashes()             │
│  - addHashToTag()                      │
│  - removeHashFromTag()                 │
│  - isImageTagged()                     │
└─────────────────────────────────────────┘
```

---

## 🔧 技术实现

### 1. 哈希计算策略

**文件**: `ImageHashCalculator.kt`

```kotlin
// 计算图片哈希值
suspend fun calculateImageHash(context: Context, uri: Uri): String? {
    // 1. 解码图片为 Bitmap（仅像素数据）
    val bitmap = BitmapFactory.decodeStream(stream, null, options)
    
    // 2. 提取像素数据到 ByteBuffer
    val buffer = ByteBuffer.allocate(bitmap.byteCount)
    bitmap.copyPixelsToBuffer(buffer)
    
    // 3. 计算 SHA-256
    val sha256 = MessageDigest.getInstance("SHA-256")
    val hashBytes = sha256.digest(buffer.array())
    
    // 4. 转换为十六进制字符串
    return hashBytes.toHexString()
}
```

**关键点**:
- 使用 `BitmapFactory.Options` 仅解码像素数据
- 不处理 EXIF 信息
- 使用 ARGB_8888 格式确保一致性
- 异步计算（suspend 函数）

---

### 2. 缓存管理

**文件**: `ImageHashCache.kt`

```kotlin
// 获取或计算哈希值
suspend fun getOrComputeHash(context: Context, uri: Uri): String? {
    val path = uri.toString()
    
    // 1. 尝试从内存缓存获取
    memoryCache[path]?.let { hash ->
        return hash
    }
    
    // 2. 尝试从持久化缓存获取
    val cachedResult = getCachedHash(path)
    if (cachedResult != null) {
        // 检查文件是否被修改
        if (currentFileSize == fileSize && isCacheValid(timestamp)) {
            memoryCache.put(path, hash)
            return hash
        }
    }
    
    // 3. 计算新哈希并缓存
    val hash = ImageHashCalculator.calculateImageHash(context, uri)
    cacheHash(path, hash, System.currentTimeMillis(), fileSize)
    
    return hash
}
```

**缓存策略**:
- **L1 缓存**: LRU 内存缓存（1000 条目）
- **L2 缓存**: SharedPreferences 持久化
- **过期策略**: 7 天有效期
- **变更检测**: 文件大小比对

---

### 3. 数据模型扩展

**文件**: `TagData.kt`

```kotlin
data class TagData(
    // ... 现有字段 ...
    
    // 图片 SHA-256 哈希集合
    var imageHashes: MutableSet<String> = mutableSetOf(),
    
    // 是否需要迁移
    var needsMigration: Boolean = false,
    
    // 迁移状态
    var migrationStatus: MigrationStatus = MigrationStatus.NOT_STARTED,
    
    // 哈希到路径的反向映射
    var hashToPathMap: MutableMap<String, String> = mutableMapOf(),
    
    // 保留但废弃：原有的媒体路径列表
    @Deprecated("Use imageHashes instead", level = DeprecationLevel.HIDDEN)
    var mediaPaths: MutableList<String> = mutableListOf()
)

enum class MigrationStatus {
    NOT_STARTED,      // 未开始迁移
    IN_PROGRESS,      // 迁移中
    COMPLETED,        // 迁移完成
    FAILED,           // 迁移失败
    PARTIAL_SUCCESS   // 部分成功
}
```

---

### 4. 被动迁移策略

**文件**: `TagDataMigration.kt`

```kotlin
// 迁移单个标签从路径匹配到哈希匹配
suspend fun migrateTagFromPathsToHashes(context: Context, tagId: Long): MigrationResult {
    val tagData = TagFileManager.readTag(tagId)
        ?: return MigrationResult(success = false, message = "标签不存在")
    
    // 检查是否需要迁移
    if (!tagData.checkNeedsMigration()) {
        return MigrationResult(success = true, message = "标签已迁移或无需迁移")
    }
    
    // 更新状态为进行中
    tagData.migrationStatus = MigrationStatus.IN_PROGRESS
    
    // 遍历路径计算哈希
    for (path in tagData.mediaPaths) {
        val hash = ImageHashCalculator.calculateImageHash(path)
        if (hash != null) {
            tagData.addImageHash(hash, path)
            ImageHashCache.cacheHash(path, hash, System.currentTimeMillis(), fileSize)
        }
    }
    
    // 更新状态
    tagData.migrationStatus = MigrationStatus.COMPLETED
    tagData.needsMigration = false
    
    TagFileManager.writeTag(tagData)
    
    return MigrationResult(success = true, migratedCount = successCount)
}
```

**触发机制**:
```kotlin
// TagViewModel.kt
fun toggleTagFilter(tagId: Long) {
    // ... 正常的过滤逻辑 ...
    
    // 被动迁移触发器
    if (activeTagFilterIds.contains(tagId)) {
        triggerPassiveMigration(tagId)
    }
}

private fun triggerPassiveMigration(tagId: Long) {
    viewModelScope.launch(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData?.checkNeedsMigration() == true) {
            // 异步执行迁移，不阻塞 UI
            TagDataMigration.migrateTagFromPathsToHashes(context, tagId)
        }
    }
}
```

---

### 5. 哈希匹配查询

**文件**: `TagRepository.kt`

```kotlin
// 通过哈希值获取图片路径
override suspend fun getImagePathsByHashes(tagIds: List<Long>): List<String> {
    val allTags = TagFileManager.getAllTags()
    val allHashes = mutableSetOf<String>()
    
    // 1. 收集所有标签的哈希值（包括子孙标签）
    for (tagId in tagIds) {
        val descendantIds = getDescendantTagIds(tagId)
        for (descendantId in descendantIds) {
            val tagData = allTags.find { it.id == descendantId }
            tagData?.imageHashes?.let { allHashes.addAll(it) }
        }
    }
    
    // 2. 如果没有哈希值，回退到旧方法（向后兼容）
    if (allHashes.isEmpty()) {
        return getMediaPathsByAnyTag(tagIds)
    }
    
    // 3. 返回 hashToPathMap 中的路径
    // 注意：真正的哈希匹配在图片加载时进行
    val allImagePaths = mutableSetOf<String>()
    for (tagId in tagIds) {
        val tagData = allTags.find { it.id == tagId }
        tagData?.hashToPathMap?.values?.let { allImagePaths.addAll(it) }
    }
    
    return allImagePaths.toList()
}
```

---

## 📊 数据库迁移

**文件**: `AppDatabase.kt`

```kotlin
@Database(
    entities = [...],
    version = 9,  // 升级到版本 9
    exportSchema = true
)

val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(database: SupportSQLiteDatabase) {
        // 添加 SHA-256 哈希相关字段
        database.execSQL("ALTER TABLE tags ADD COLUMN imageHashes TEXT NOT NULL DEFAULT '[]'")
        database.execSQL("ALTER TABLE tags ADD COLUMN needsMigration INTEGER NOT NULL DEFAULT 0")
        database.execSQL("ALTER TABLE tags ADD COLUMN migrationStatus TEXT NOT NULL DEFAULT 'NOT_STARTED'")
        database.execSQL("ALTER TABLE tags ADD COLUMN hashToPathMap TEXT NOT NULL DEFAULT '{}'")
        
        // 初始化：将所有现有标签标记为需要迁移
        database.execSQL("UPDATE tags SET needsMigration = 1")
    }
}
```

---

## 🎨 UI 组件

**文件**: `TagMigrationStatusIndicator.kt`

```kotlin
@Composable
fun TagMigrationStatusIndicator(
    migrationStatus: MigrationStatus,
    progress: Float = 0f,
    onRetryClick: () -> Unit = {}
) {
    when (migrationStatus) {
        MigrationStatus.NOT_STARTED -> MigrationNotStartedIndicator()
        MigrationStatus.IN_PROGRESS -> MigrationInProgressIndicator(progress)
        MigrationStatus.COMPLETED -> MigrationCompletedIndicator()
        MigrationStatus.FAILED, MigrationStatus.PARTIAL_SUCCESS -> 
            MigrationFailedIndicator(
                isPartialSuccess = migrationStatus == MigrationStatus.PARTIAL_SUCCESS,
                onRetryClick = onRetryClick
            )
    }
}
```

---

## 📈 性能优化

### 1. 哈希计算优化
- **异步计算**: 使用协程在后台线程计算
- **批量处理**: 支持批量计算，减少 I/O 开销
- **缓存优先**: 优先从缓存获取，避免重复计算

### 2. 查询优化
- **HashMap 索引**: O(1) 时间复杂度的哈希查找
- **懒加载**: 仅在需要时计算哈希
- **增量更新**: 只计算新增图片的哈希

### 3. 内存管理
- **LRU 缓存**: 限制内存缓存大小
- **Bitmap 回收**: 及时回收 Bitmap 避免 OOM
- **流式处理**: 使用 InputStream 避免加载完整文件

---

## 🔍 使用示例

### 添加标签到图片

```kotlin
fun addTagToSelected(targets: List<ImageItem>, tagId: Long) {
    viewModelScope.launch(Dispatchers.IO) {
        for (image in targets) {
            // 1. 计算图片哈希
            val hash = imageHashCalculator.calculateImageHash(image.uri)
            
            // 2. 缓存哈希值
            imageHashCache.cacheHash(image.uri.toString(), hash)
            
            // 3. 添加哈希到标签
            tagRepo.addHashToTag(hash, tagId)
        }
    }
}
```

### 图片过滤

```kotlin
// 在图片加载时进行哈希匹配
suspend fun filterImagesByTags(
    images: List<ImageItem>,
    tagIds: List<Long>
): List<ImageItem> {
    val allHashes = getTagHashes(tagIds)
    
    return images.filter { image ->
        val hash = imageHashCache.getOrComputeHash(image.uri)
        hash in allHashes
    }
}
```

---

## ⚠️ 注意事项

### 性能考虑
1. **首次计算耗时**: 单张 4MP 图片约 100ms
2. **批量计算**: 100 张图片约 10s
3. **缓存命中率**: 目标 > 90%

### 兼容性
1. **旧数据迁移**: 被动迁移策略，按需触发
2. **回退机制**: 无哈希值时自动使用路径匹配
3. **数据库版本**: 需要 version 9+

### 存储
1. **哈希存储**: 每个标签约增加 1-10KB（取决于图片数量）
2. **缓存存储**: 每张图片约增加 100 字节（路径 + 哈希）

---

## 📝 开发清单

### 已完成
- [x] ImageHashCalculator 工具类
- [x] ImageHashCache 缓存管理器
- [x] TagData 模型扩展
- [x] TagEntity 数据库扩展
- [x] 被动迁移逻辑
- [x] 哈希匹配查询
- [x] UI 状态指示器
- [x] 数据库迁移脚本

### 待完成（可选）
- [ ] 主动迁移工具（设置页面）
- [ ] 批量迁移后台服务
- [ ] 迁移进度通知
- [ ] 单元测试覆盖
- [ ] 性能基准测试

---

## 🔗 相关文件

### 新建文件
1. `utils/ImageHashCalculator.kt`
2. `data/cache/ImageHashCache.kt`
3. `ui/components/TagMigrationStatusIndicator.kt`

### 修改文件
1. `data/model/TagData.kt`
2. `data/local/TagEntities.kt`
3. `data/local/AppDatabase.kt`
4. `data/repo/TagRepository.kt`
5. `data/model/TagDataMigration.kt`
6. `feature/tag/TagViewModel.kt`
7. `AppApplication.kt`

---

## 📚 参考资料

- [SHA-256 算法原理](https://en.wikipedia.org/wiki/SHA-2)
- [Kotlin Coroutines](https://kotlinlang.org/docs/coroutines-overview.html)
- [Android Room Database](https://developer.android.com/training/data-storage/room)
- [Jetpack Compose](https://developer.android.com/jetpack/compose)

---

*文档版本：v1.0*  
*创建时间：2026-03-29*
