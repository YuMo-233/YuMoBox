package com.example.yumoflatimagemanager.data

import android.content.Context
import android.content.SharedPreferences

/**
 * 临时相册路径持久化存储
 * 管理用户创建但尚未添加图片的相册文件夹路径
 */
class PendingAlbumStorage private constructor(context: Context) {

    private val preferences: SharedPreferences = context.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    /**
     * 获取所有待转正的相册路径集合
     */
    fun getPendingPaths(): Set<String> {
        return preferences.getStringSet(KEY_PENDING_PATHS, emptySet()) ?: emptySet()
    }

    /**
     * 添加一个待转正的相册路径
     */
    fun addPendingPath(path: String) {
        val current = getPendingPaths().toMutableSet()
        current.add(path)
        preferences.edit().putStringSet(KEY_PENDING_PATHS, current).apply()
    }

    /**
     * 移除一个待转正的相册路径（相册转正）
     */
    fun removePendingPath(path: String) {
        val current = getPendingPaths().toMutableSet()
        current.remove(path)
        preferences.edit().putStringSet(KEY_PENDING_PATHS, current).apply()
    }

    /**
     * 检查一个路径是否为待转正的临时相册
     */
    fun isPendingPath(path: String): Boolean {
        return getPendingPaths().contains(path)
    }

    /**
     * 清除所有待转正路径
     */
    fun clearAll() {
        preferences.edit().putStringSet(KEY_PENDING_PATHS, emptySet()).apply()
    }

    companion object {
        private const val PREFERENCES_NAME = "YuMoFlatImageManagerPreferences"
        private const val KEY_PENDING_PATHS = "pending_album_paths"

        @Volatile
        private var INSTANCE: PendingAlbumStorage? = null

        fun getInstance(context: Context): PendingAlbumStorage {
            val tempInstance = INSTANCE
            if (tempInstance != null) {
                return tempInstance
            }

            synchronized(this) {
                val instance = PendingAlbumStorage(context.applicationContext)
                INSTANCE = instance
                return instance
            }
        }
    }
}
