package com.example.yumoflatimagemanager.startup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import ando.file.core.FileOperator
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.ConfigMigration
import com.example.yumoflatimagemanager.data.cache.ImageHashCache
import com.example.yumoflatimagemanager.data.model.TagDataMigration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 后台初始化服务
 * 将非关键初始化移到后台执行，不阻塞主线程和前台体验
 */
class BackgroundInitService : Service() {
    
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    
    companion object {
        private const val CHANNEL_ID = "background_init_channel"
        private const val NOTIFICATION_ID = 1001
        
        fun start(context: Context) {
            val intent = Intent(context, BackgroundInitService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // Android 12+ 从后台（如 WorkManager 冷启进程）启动前台服务会被系统拒绝。
                // 这是 OS 边界：初始化服务起不来不影响 App，Worker 自行初始化 MSAL。
                android.util.Log.w("BackgroundInitService", "启动初始化服务被系统拒绝: ${e.message}")
            }
        }
    }
    
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        showNotification()
    }
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        serviceScope.launch {
            initializeAll()
            stopSelf()
        }
        return START_NOT_STICKY
    }
    
    override fun onBind(intent: Intent?): IBinder? = null
    
    private suspend fun initializeAll() {
        try {
            // 0. FileOperator库初始化
            runCatching {
                FileOperator.init(application, true)
                android.util.Log.d("BackgroundInitService", "FileOperator初始化完成")
            }
            
            // 1. 配置迁移
            runCatching {
                ConfigMigration.migrateConfig(this@BackgroundInitService)
                android.util.Log.d("BackgroundInitService", "配置迁移完成")
            }
            
            // 2. 标签数据迁移
            runCatching {
                if (!TagDataMigration.isTagMigrationCompleted()) {
                    TagDataMigration.migrateFromDatabase(this@BackgroundInitService)
                    android.util.Log.d("BackgroundInitService", "标签迁移完成")
                }
            }
            
            // 3. 图片哈希缓存
            runCatching {
                ImageHashCache.initialize(this@BackgroundInitService)
                android.util.Log.d("BackgroundInitService", "图片哈希缓存初始化完成")
            }

            // 3.5 标签地址回填（一次性）：为已有身份补"文件大小 / 文件路径槽"。
            // 只读文件属性、不解码图片，成本极低；标志位保证只跑一次。见 ADR 0006。
            runCatching {
                val tagRepo = com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl(
                    com.example.yumoflatimagemanager.data.local.AppDatabase.get(this@BackgroundInitService).tagDao(),
                    this@BackgroundInitService
                )
                com.example.yumoflatimagemanager.feature.tag.manager.TagAddressBackfill
                    .runIfNeeded(this@BackgroundInitService, tagRepo)
            }

            // 4. HanLP 拼音引擎预热（多音字搜索主引擎，词典惰性加载较重，提前后台加载；
            //    失败自动走 pinyin4j 兜底，搜索功能不中断）
            runCatching {
                com.example.yumoflatimagemanager.utils.PinyinUtils.initHanLpEngine()
                android.util.Log.d("BackgroundInitService", "HanLP拼音引擎初始化完成")
            }
            
            // 5. MSAL认证
            runCatching {
                MsalAuthManager.initialize(this@BackgroundInitService)
                android.util.Log.d("BackgroundInitService", "MSAL初始化完成")
            }
            
            android.util.Log.d("BackgroundInitService", "所有后台初始化完成")
        } catch (e: Exception) {
            android.util.Log.e("BackgroundInitService", "后台初始化异常: ${e.message}", e)
        }
    }
    
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "后台初始化",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "应用初始化任务，完成后自动消失"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }
    
    private fun showNotification() {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("正在初始化...")
            .setSmallIcon(android.R.drawable.ic_menu_sort_by_size)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
    }
}
