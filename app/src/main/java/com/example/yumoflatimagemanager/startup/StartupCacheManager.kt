package com.example.yumoflatimagemanager.startup

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.data.SortDirection
import kotlinx.coroutines.*
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream

/**
 * 启动缓存管理器
 * 负责在应用启动时快速加载缓存数据，实现即点即用的体验
 */
object StartupCacheManager {
    private const val TAG = "StartupCacheManager"
    private const val CACHE_DIR = "startup_cache"
    private const val ALBUMS_CACHE_FILE = "albums_cache.dat"
    // 2：ImageItem/Album 新增云同步字段（cloudState/remoteId/cloudDriveId），旧缓存反序列化会
    //    缺这些字段 → 升版让旧缓存作废重建，避免云图被当成地图片。
    private const val CACHE_VERSION = 2
    /**
     * 缓存有效期。
     *
     * 原来是 5 分钟——这个值让缓存几乎永远用不上：用户关掉 App 超过五分钟再打开就是冷启动，
     * 而冷启动恰恰是唯一需要它的场景。过期后 `loadAlbumsCache` 返回 null，首页只能等全库
     * MediaStore 扫描（模拟器上约 10 秒）走完才出相册。
     *
     * 放宽到 7 天不引入正确性问题：这份缓存只用于"先把上次看到的相册列表画出来"，
     * 随后 `loadAlbumData` 会用最新数据整体覆盖，新增/删除还有 ContentObserver 兜底。
     * 过期判据保留，只防"把几个月前的列表当现状"。
     */
    private const val CACHE_EXPIRE_TIME = 7 * 24 * 60 * 60 * 1000L
    
    private var cacheDir: File? = null
    private var isInitialized = false
    
    /**
     * 初始化缓存管理器
     */
    fun initialize(context: Context) {
        if (isInitialized) return
        
        cacheDir = File(context.cacheDir, CACHE_DIR)
        if (!cacheDir!!.exists()) {
            cacheDir!!.mkdirs()
        }
        isInitialized = true
        Log.d(TAG, "启动缓存管理器初始化完成")
    }
    
    /**
     * 保存相册数据到缓存
     */
    suspend fun saveAlbumsCache(albums: List<Album>) {
        if (!isInitialized) return
        
        try {
            val cacheFile = File(cacheDir, ALBUMS_CACHE_FILE)
            val cacheableAlbums = albums.map { it.toCacheable() }
            ObjectOutputStream(cacheFile.outputStream()).use { oos ->
                oos.writeInt(CACHE_VERSION)
                oos.writeLong(System.currentTimeMillis())
                oos.writeObject(cacheableAlbums)
            }
            Log.d(TAG, "相册数据缓存保存成功，共${albums.size}个相册")
        } catch (e: Exception) {
            Log.e(TAG, "保存相册缓存失败: ${e.message}")
            // 清理损坏的缓存文件
            try {
                val cacheFile = File(cacheDir, ALBUMS_CACHE_FILE)
                if (cacheFile.exists()) {
                    cacheFile.delete()
                }
            } catch (cleanupException: Exception) {
                Log.e(TAG, "清理损坏的缓存文件失败: ${cleanupException.message}")
            }
        }
    }
    
    /**
     * 从缓存加载相册数据
     */
    suspend fun loadAlbumsCache(): List<Album>? {
        if (!isInitialized) return null
        
        try {
            val cacheFile = File(cacheDir, ALBUMS_CACHE_FILE)
            if (!cacheFile.exists()) return null
            
            ObjectInputStream(cacheFile.inputStream()).use { ois ->
                val version = ois.readInt()
                val cacheTime = ois.readLong()
                
                // 检查缓存版本和过期时间
                if (version != CACHE_VERSION || 
                    (System.currentTimeMillis() - cacheTime) > CACHE_EXPIRE_TIME) {
                    return null
                }
                
                @Suppress("UNCHECKED_CAST")
                val cacheableAlbums = ois.readObject() as List<com.example.yumoflatimagemanager.data.AlbumCacheable>
                val albums = cacheableAlbums.map { com.example.yumoflatimagemanager.data.Album.fromCacheable(it) }
                Log.d(TAG, "从缓存加载相册数据成功，共${albums.size}个相册")
                return albums
            }
        } catch (e: Exception) {
            Log.e(TAG, "加载相册缓存失败: ${e.message}")
            return null
        }
    }
    
    /**
     * 清理过期缓存
     */
    fun clearExpiredCache() {
        if (!isInitialized) return
        
        try {
            val currentTime = System.currentTimeMillis()
            cacheDir?.listFiles()?.forEach { file ->
                if (file.isFile && (currentTime - file.lastModified()) > CACHE_EXPIRE_TIME) {
                    file.delete()
                    Log.d(TAG, "清理过期缓存文件: ${file.name}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "清理过期缓存失败: ${e.message}")
        }
    }
    
    /**
     * 清理所有缓存
     */
    fun clearAllCache() {
        if (!isInitialized) return
        
        try {
            cacheDir?.listFiles()?.forEach { file ->
                file.delete()
            }
            Log.d(TAG, "清理所有启动缓存")
        } catch (e: Exception) {
            Log.e(TAG, "清理所有缓存失败: ${e.message}")
        }
    }
}
