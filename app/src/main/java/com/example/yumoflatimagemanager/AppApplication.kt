package com.example.yumoflatimagemanager

import android.app.Application
import android.os.Handler
import android.os.Looper
import ando.file.core.FileOperator
import com.example.yumoflatimagemanager.data.ConfigMigration
import com.example.yumoflatimagemanager.data.cache.ImageHashCache
import com.example.yumoflatimagemanager.data.model.TagDataMigration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AppApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        FileOperator.init(this, true)
        
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val migrated = ConfigMigration.migrateConfig(this@AppApplication)
                if (migrated) {
                    android.util.Log.d("AppApplication", "配置迁移完成")
                }
            } catch (e: Exception) {
                android.util.Log.e("AppApplication", "配置迁移异常: ${e.message}", e)
            }
        }
        
        migrateTagData()
        
        initializeImageHashCache()
    }
    
    /**
     * 执行标签数据迁移
     */
    private fun migrateTagData() {
        // 使用协程异步执行迁移
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // 检查是否已经完成标签数据迁移
                if (!TagDataMigration.isTagMigrationCompleted()) {
                    // 执行迁移
                    val success = TagDataMigration.migrateFromDatabase(this@AppApplication)
                    if (success) {
                        // 验证迁移结果
                        val verifySuccess = TagDataMigration.verifyMigration()
                        if (verifySuccess) {
                            // 迁移成功
                            android.util.Log.d("AppApplication", "标签数据迁移成功")
                        } else {
                            // 验证失败
                            android.util.Log.e("AppApplication", "标签数据迁移验证失败")
                        }
                    } else {
                        // 迁移失败
                        android.util.Log.e("AppApplication", "标签数据迁移失败")
                    }
                } else {
                    // 已经完成迁移
                    android.util.Log.d("AppApplication", "标签数据迁移已经完成")
                }
            } catch (e: Exception) {
                android.util.Log.e("AppApplication", "标签数据迁移异常：${e.message}", e)
            }
        }
    }
    
    /**
     * 初始化图片哈希缓存
     */
    private fun initializeImageHashCache() {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ImageHashCache.initialize(this@AppApplication)
                android.util.Log.d("AppApplication", "图片哈希缓存初始化完成")
            } catch (e: Exception) {
                android.util.Log.e("AppApplication", "图片哈希缓存初始化失败：${e.message}", e)
            }
        }
    }
}