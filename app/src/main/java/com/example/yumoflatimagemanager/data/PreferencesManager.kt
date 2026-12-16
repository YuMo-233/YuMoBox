package com.example.yumoflatimagemanager.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * 首选项管理器，负责处理应用程序的持久化配置存储
 */
class PreferencesManager private constructor(context: Context) {
    
    // SharedPreferences实例
    private val preferences: SharedPreferences = context.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    /**
     * 安全模式相关的辅助方法
     */
    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean {
        return preferences.getBoolean(key, defaultValue)
    }

    fun putBoolean(key: String, value: Boolean) {
        preferences.edit {
            putBoolean(key, value)
        }
    }

    fun getString(key: String, defaultValue: String = ""): String {
        return preferences.getString(key, defaultValue) ?: defaultValue
    }

    fun putString(key: String, value: String) {
        preferences.edit {
            putString(key, value)
        }
    }

    /** 同步落盘，用于关键小数据（如菜单顺序），防止进程被杀丢序。 */
    fun putStringSync(key: String, value: String) {
        preferences.edit().putString(key, value).commit()
    }

    fun getLong(key: String, defaultValue: Long = 0L): Long {
        return preferences.getLong(key, defaultValue)
    }

    fun putLong(key: String, value: Long) {
        preferences.edit {
            putLong(key, value)
        }
    }
    
    /**
     * 保存相册的排序配置
     * @param albumId 相册ID
     * @param sortConfig 排序配置
     */
    fun saveAlbumSortConfig(albumId: String, sortConfig: SortConfig) {
        preferences.edit {
            putString("${PREF_SORT_TYPE_PREFIX}$albumId", sortConfig.type.name)
            putString("${PREF_SORT_DIRECTION_PREFIX}$albumId", sortConfig.direction.name)
        }
    }
    
    /**
     * 加载相册的排序配置
     * @param albumId 相册ID
     * @return 排序配置，如果没有保存过则返回默认配置
     */
    fun loadAlbumSortConfig(albumId: String): SortConfig {
        val sortTypeString = preferences.getString("${PREF_SORT_TYPE_PREFIX}$albumId", null)
        val sortDirectionString = preferences.getString("${PREF_SORT_DIRECTION_PREFIX}$albumId", null)
        
        val sortType = if (sortTypeString != null) {
            try {
                SortType.valueOf(sortTypeString)
            } catch (e: IllegalArgumentException) {
                SortType.CAPTURE_TIME
            }
        } else {
            SortType.CAPTURE_TIME
        }
        
        val sortDirection = if (sortDirectionString != null) {
            try {
                SortDirection.valueOf(sortDirectionString)
            } catch (e: IllegalArgumentException) {
                SortDirection.DESCENDING
            }
        } else {
            SortDirection.DESCENDING
        }
        
        return SortConfig(sortType, sortDirection)
    }
    
    /**
     * 保存相册列表的排序配置
     * @param sortConfig 排序配置
     */
    fun saveAlbumsSortConfig(sortConfig: SortConfig) {
        preferences.edit {
            putString(PREF_ALBUMS_SORT_TYPE, sortConfig.type.name)
            putString(PREF_ALBUMS_SORT_DIRECTION, sortConfig.direction.name)
        }
    }
    
    /**
     * 加载相册列表的排序配置
     * @return 排序配置，如果没有保存过则返回默认配置
     */
    fun loadAlbumsSortConfig(): SortConfig {
        val sortTypeString = preferences.getString(PREF_ALBUMS_SORT_TYPE, null)
        val sortDirectionString = preferences.getString(PREF_ALBUMS_SORT_DIRECTION, null)
        
        val sortType = if (sortTypeString != null) {
            try {
                SortType.valueOf(sortTypeString)
            } catch (e: IllegalArgumentException) {
                SortType.MODIFY_TIME
            }
        } else {
            SortType.MODIFY_TIME
        }
        
        val sortDirection = if (sortDirectionString != null) {
            try {
                SortDirection.valueOf(sortDirectionString)
            } catch (e: IllegalArgumentException) {
                SortDirection.DESCENDING
            }
        } else {
            SortDirection.DESCENDING
        }
        
        return SortConfig(sortType, sortDirection)
    }

    /**
     * 清除所有保存的排序配置
     */
    fun clearAllSortConfigs() {
        preferences.edit {
            // 获取所有以排序配置前缀开头的键并移除
            val allKeys = preferences.all.keys
            for (key in allKeys) {
                if (key.startsWith(PREF_SORT_TYPE_PREFIX) || key.startsWith(PREF_SORT_DIRECTION_PREFIX)) {
                    remove(key)
                }
            }
        }
    }

    /**
     * 保存相册的网格列数配置
     * @param albumId 相册ID
     * @param columns 网格列数
     */
    fun saveAlbumGridColumns(albumId: String, columns: Int) {
        preferences.edit {
            putInt("${PREF_GRID_COLUMNS_PREFIX}$albumId", columns)
        }
    }

    /**
     * 加载相册的网格列数配置
     * @param albumId 相册ID
     * @return 网格列数，如果没有保存过则返回默认值3
     */
    fun loadAlbumGridColumns(albumId: String): Int {
        return preferences.getInt("${PREF_GRID_COLUMNS_PREFIX}$albumId", 3)
    }
    
    // ==================== 云端设置镜像：自动同步开关 + 账户信息缓存（ADR 0028） ====================

    /** 自动同步开关，默认开启。 */
    fun isAutoSyncEnabled(): Boolean = getBoolean(KEY_AUTO_SYNC_ENABLED, true)

    fun putAutoSyncEnabled(enabled: Boolean) = putBoolean(KEY_AUTO_SYNC_ENABLED, enabled)

    /** 编辑标签页自动聚焦搜索栏并弹键盘，默认关；老用户无感，想要的人自己在设置里打开。 */
    fun isTagSelectionAutoFocusEnabled(): Boolean = getBoolean(KEY_TAG_SELECTION_AUTO_FOCUS, false)

    fun putTagSelectionAutoFocusEnabled(enabled: Boolean) =
        putBoolean(KEY_TAG_SELECTION_AUTO_FOCUS, enabled)

    /** 上次自动同步（周期或前台补跑）的时间戳，用于前台补跑的节流。 */
    fun getLastAutoRunAt(): Long = getLong(KEY_LAST_AUTO_RUN_AT, 0L)

    fun putLastAutoRunAt(timeMs: Long) = putLong(KEY_LAST_AUTO_RUN_AT, timeMs)

    /** 配额缓存：total 为 0 视为无缓存（OneDrive 总量不会是 0）。 */
    fun getCachedQuotaTotal(): Long = getLong(KEY_QUOTA_TOTAL, 0L)

    fun getCachedQuotaUsed(): Long = getLong(KEY_QUOTA_USED, 0L)

    /** 一次编辑写两个键，避免读到"总量已更新、已用还是旧值"的中间态。 */
    fun putCachedQuota(totalBytes: Long, usedBytes: Long) {
        preferences.edit {
            putLong(KEY_QUOTA_TOTAL, totalBytes)
            putLong(KEY_QUOTA_USED, usedBytes)
        }
    }

    fun getCachedDisplayName(): String = getString(KEY_DISPLAY_NAME, "")

    fun putCachedDisplayName(name: String) = putString(KEY_DISPLAY_NAME, name)

    fun getCachedAvatarBase64(): String = getString(KEY_AVATAR_BASE64, "")

    fun putCachedAvatarBase64(base64: String) = putString(KEY_AVATAR_BASE64, base64)

    /** 登出时清掉账户相关缓存，避免下次登录前看到上一个账户的数字与头像。 */
    fun clearCloudAccountCache() {
        preferences.edit {
            remove(KEY_QUOTA_TOTAL)
            remove(KEY_QUOTA_USED)
            remove(KEY_DISPLAY_NAME)
            remove(KEY_AVATAR_BASE64)
        }
    }

    companion object {
        // 常量定义
        private const val PREFERENCES_NAME = "YuMoFlatImageManagerPreferences"
        private const val PREF_SORT_TYPE_PREFIX = "sort_type_"
        private const val PREF_SORT_DIRECTION_PREFIX = "sort_direction_"
        private const val PREF_GRID_COLUMNS_PREFIX = "grid_columns_"
        private const val PREF_ALBUMS_SORT_TYPE = "albums_sort_type"
        private const val PREF_ALBUMS_SORT_DIRECTION = "albums_sort_direction"

        // 云端设置镜像（ADR 0028）
        private const val KEY_AUTO_SYNC_ENABLED = "cloud_auto_sync_enabled"
        private const val KEY_LAST_AUTO_RUN_AT = "cloud_last_auto_run_at"
        private const val KEY_TAG_SELECTION_AUTO_FOCUS = "tag_selection_auto_focus"
        private const val KEY_QUOTA_TOTAL = "cloud_quota_total"
        private const val KEY_QUOTA_USED = "cloud_quota_used"
        private const val KEY_DISPLAY_NAME = "cloud_display_name"
        private const val KEY_AVATAR_BASE64 = "cloud_avatar_base64"
        
        // 单例实例
        @Volatile
        private var INSTANCE: PreferencesManager? = null
        
        /**
         * 获取PreferencesManager的单例实例
         * @param context 上下文
         * @return PreferencesManager实例
         */
        fun getInstance(context: Context): PreferencesManager {
            val tempInstance = INSTANCE
            if (tempInstance != null) {
                return tempInstance
            }

            synchronized(this) {
                val instance = PreferencesManager(context.applicationContext)
                INSTANCE = instance
                return instance
            }
        }

        /**
         * 测试专用：丢弃单例，让下一个测试拿到指向干净 SharedPreferences 的新实例。
         * 生产代码永不调用。
         */
        @androidx.annotation.VisibleForTesting
        internal fun resetForTest() {
            INSTANCE = null
        }
    }
}