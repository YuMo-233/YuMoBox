package com.example.yumoflatimagemanager.data.cache

import android.content.Context
import android.net.Uri
import android.util.Log
import android.util.LruCache
import com.example.yumoflatimagemanager.data.PreferencesManager
import com.example.yumoflatimagemanager.utils.ImageHashCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * 图片哈希缓存管理器
 * 
 * 功能：
 * - 内存缓存（LRU Cache）：快速访问最近计算的哈希值
 * - 持久化缓存：应用重启后保留哈希值
 * - 缓存过期和清理策略
 * - 文件变更检测
 * 
 * 缓存策略：
 * 1. 优先从内存缓存查找
 * 2. 内存未命中则从持久化缓存查找
 * 3. 都不存在则计算并缓存
 */
object ImageHashCache {
    
    private const val TAG = "ImageHashCache"
    
    // 内存缓存配置
    private const val MAX_MEMORY_CACHE_SIZE = 1000 // 最多缓存 1000 个哈希值
    private const val CACHE_EXPIRY_TIME_MS = 7 * 24 * 60 * 60 * 1000L // 缓存有效期 7 天
    
    // 命中/未命中计数器
    private var hitCount = AtomicLong(0)
    private var missCount = AtomicLong(0)
    
    // LRU 内存缓存
    private lateinit var memoryCache: LruCache<String, String>
    
    // 持久化缓存管理器
    private lateinit var preferencesManager: PreferencesManager
    
    // 缓存键前缀
    private const val PREF_HASH_PREFIX = "image_hash_"
    private const val PREF_TIMESTAMP_PREFIX = "image_timestamp_"
    private const val PREF_FILESIZE_PREFIX = "image_filesize_"
    
    /**
     * 初始化缓存管理器
     */
    fun initialize(context: Context) {
        // 初始化 LRU 缓存
        val maxMemory = Runtime.getRuntime().maxMemory() / 1024 // KB
        val cacheSize = (maxMemory / 8).toInt() // 使用可用内存的 1/8
        
        memoryCache = object : LruCache<String, String>(MAX_MEMORY_CACHE_SIZE) {
            override fun sizeOf(key: String, value: String): Int {
                // 每个条目计数为 1
                return 1
            }
        }
        
        preferencesManager = PreferencesManager.getInstance(context)
        
        Log.d(TAG, "ImageHashCache 初始化完成，内存缓存容量：$MAX_MEMORY_CACHE_SIZE")
    }
    
    /**
     * 获取图片哈希值（带缓存）
     * 
     * @param context Android 上下文
     * @param uri 图片 URI
     * @return 哈希字符串，失败返回 null
     */
    suspend fun getOrComputeHash(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        val path = uri.toString()
        
        // 1. 尝试从内存缓存获取
        memoryCache[path]?.let { hash ->
            Log.d(TAG, "内存缓存命中：$path")
            hitCount.incrementAndGet()
            return@withContext hash
        }
        
        // 2. 尝试从持久化缓存获取
        val cachedResult = getCachedHash(path)
        if (cachedResult != null) {
            val (hash, timestamp, fileSize) = cachedResult
            
            // 检查文件是否被修改
            val currentFileSize = getFileSize(uri, context)
            if (currentFileSize == fileSize && isCacheValid(timestamp)) {
                Log.d(TAG, "持久化缓存命中：$path")
                hitCount.incrementAndGet()
                // 添加到内存缓存
                memoryCache.put(path, hash)
                return@withContext hash
            } else {
                // 文件已修改或缓存过期，删除旧缓存
                Log.d(TAG, "缓存失效（文件修改或过期），重新计算：$path")
                removeCache(path)
            }
        }
        
        missCount.incrementAndGet()
        
        // 3. 计算新哈希
        Log.d(TAG, "计算新哈希：$path")
        val hash = ImageHashCalculator.calculateImageHash(context, uri)
        
        if (hash != null) {
            // 缓存结果
            cacheHash(path, hash, System.currentTimeMillis(), getFileSize(uri, context))
        }
        
        hash
    }
    
    /**
     * 获取图片哈希值（从文件路径）
     */
    suspend fun getOrComputeHash(filePath: String): String? = withContext(Dispatchers.IO) {
        // 1. 尝试从内存缓存获取
        memoryCache[filePath]?.let { hash ->
            Log.d(TAG, "内存缓存命中：$filePath")
            return@withContext hash
        }
        
        // 2. 尝试从持久化缓存获取
        val cachedResult = getCachedHash(filePath)
        if (cachedResult != null) {
            val (hash, timestamp, fileSize) = cachedResult
            
            // 检查文件是否被修改
            val file = File(filePath)
            val currentFileSize = if (file.exists()) file.length() else -1
            
            if (currentFileSize == fileSize && isCacheValid(timestamp)) {
                Log.d(TAG, "持久化缓存命中：$filePath")
                memoryCache.put(filePath, hash)
                return@withContext hash
            } else {
                Log.d(TAG, "缓存失效，重新计算：$filePath")
                removeCache(filePath)
            }
        }
        
        // 3. 计算新哈希
        val hash = ImageHashCalculator.calculateImageHash(filePath)
        
        if (hash != null) {
            val file = File(filePath)
            cacheHash(filePath, hash, System.currentTimeMillis(), if (file.exists()) file.length() else -1)
        }
        
        hash
    }
    
    /**
     * 只查询不计算：从缓存中查找图片哈希，未缓存时返回 null（不做代价高昂的现场计算）
     *
     * 为什么需要"只查不算"：标签回收站做存活判定时，需要把档案里的哈希与当前存活图片
     * 逐一比对——若此处触发全量哈希计算，惰性检查会把整库图片都重算一遍。缓存命中率
     * 足够高（打标签/删除时都算过哈希），未命中的图片保守跳过，不做"判死"。
     */
    fun peekHash(uriOrPath: String): String? {
        memoryCache[uriOrPath]?.let { return it }
        return getCachedHash(uriOrPath)?.hash
    }

    /**
     * 缓存哈希值
     */
    fun cacheHash(path: String, hash: String, timestamp: Long = System.currentTimeMillis(), fileSize: Long) {
        // 内存缓存
        memoryCache.put(path, hash)
        
        // 持久化缓存（使用字符串存储 Long 值）
        preferencesManager.putString(PREF_HASH_PREFIX + path, hash)
        preferencesManager.putString(PREF_TIMESTAMP_PREFIX + path, timestamp.toString())
        preferencesManager.putString(PREF_FILESIZE_PREFIX + path, fileSize.toString())
        
        Log.d(TAG, "缓存哈希：path=$path, hash=$hash")
    }
    
    /**
     * 从持久化缓存获取哈希值
     */
    private fun getCachedHash(path: String): CachedHashResult? {
        val hash = preferencesManager.getString(PREF_HASH_PREFIX + path, "")
        val timestampStr = preferencesManager.getString(PREF_TIMESTAMP_PREFIX + path, "")
        val fileSizeStr = preferencesManager.getString(PREF_FILESIZE_PREFIX + path, "")
        
        if (hash.isEmpty() || timestampStr.isEmpty() || fileSizeStr.isEmpty()) {
            return null
        }
        
        val timestamp = timestampStr.toLongOrNull() ?: 0L
        val fileSize = fileSizeStr.toLongOrNull() ?: -1L
        
        return if (timestamp > 0) {
            CachedHashResult(hash, timestamp, fileSize)
        } else {
            null
        }
    }
    
    /**
     * 移除缓存
     */
    fun removeCache(path: String) {
        memoryCache.remove(path)
        // PreferencesManager 没有 remove 方法，使用空字符串代替
        preferencesManager.putString(PREF_HASH_PREFIX + path, "")
        preferencesManager.putString(PREF_TIMESTAMP_PREFIX + path, "0")
        preferencesManager.putString(PREF_FILESIZE_PREFIX + path, "-1")
    }
    
    /**
     * 清除所有缓存
     */
    fun clearAllCache() {
        memoryCache.evictAll()
        // 清除持久化缓存（需要遍历所有键，这里简化处理）
        Log.d(TAG, "清除所有缓存")
    }
    
    /**
     * 检查缓存是否有效
     */
    private fun isCacheValid(timestamp: Long): Boolean {
        val currentTime = System.currentTimeMillis()
        return (currentTime - timestamp) < CACHE_EXPIRY_TIME_MS
    }
    
    /**
     * 获取文件大小
     */
    private fun getFileSize(uri: Uri, context: Context): Long {
        return try {
            val inputStream = context.contentResolver.openInputStream(uri)
            inputStream?.use {
                val file = File(uri.path ?: return 0)
                if (file.exists()) file.length() else -1
            } ?: -1
        } catch (e: Exception) {
            -1
        }
    }
    
    /**
     * 获取缓存统计信息
     */
    fun getCacheStats(): CacheStats {
        return CacheStats(
            memoryCacheSize = memoryCache.size(),
            memoryCacheMaxSize = memoryCache.maxSize(),
            hitRate = calculateHitRate()
        )
    }
    
    /**
     * 计算命中率
     */
    private fun calculateHitRate(): Double {
        val total = hitCount.get() + missCount.get()
        if (total == 0L) return 0.0
        return hitCount.get().toDouble() / total
    }
    
    /**
     * 缓存结果数据类
     */
    data class CachedHashResult(
        val hash: String,
        val timestamp: Long,
        val fileSize: Long
    )
    
    /**
     * 缓存统计信息
     */
    data class CacheStats(
        val memoryCacheSize: Int,
        val memoryCacheMaxSize: Int,
        val hitRate: Double
    )
}
