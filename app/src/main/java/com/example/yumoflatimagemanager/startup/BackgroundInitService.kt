package com.example.yumoflatimagemanager.startup

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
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
                // ContextCompat 内部按 Build.VERSION.SDK_INT 判定走 startForegroundService（O+），
                // 替掉原先手写的版本分支，行为等价。
                ContextCompat.startForegroundService(context, intent)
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

            // 6. 多云盘地基迁移（ADR 0057，一次性幂等）：旧分片 key / 云盘账号 / 相册落点 / 意图键
            runCatching {
                com.example.yumoflatimagemanager.data.cloud.CloudFoundationMigrator
                    .runIfNeeded(this@BackgroundInitService)
                android.util.Log.d("BackgroundInitService", "多云盘地基迁移完成")
            }

            // 7. 云端哈希映射表对账 + 过期墓碑清理（Item 404 阶段 2h）：用已缓存的云图清单对账，
            //    失败只记日志，不阻塞/影响其它后台初始化。
            runCatching {
                com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapReconcile
                    .refreshAll(this@BackgroundInitService)
                android.util.Log.d("BackgroundInitService", "云端哈希映射表对账完成")
            }.onFailure {
                android.util.Log.w("BackgroundInitService", "云端哈希映射表对账失败", it)
            }
            
            android.util.Log.d("BackgroundInitService", "所有后台初始化完成")
        } catch (e: Exception) {
            android.util.Log.e("BackgroundInitService", "后台初始化异常: ${e.message}", e)
        }
    }
    
    private fun createNotificationChannel() {
        // NotificationChannelCompat 内部按版本建渠道，替掉原先手写的 SDK_INT >= O 分支。
        // minSdk=26 恒走渠道路径；渠道建后重要级不可改，改需换新 id。
        val channel = NotificationChannelCompat
            .Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName("后台初始化")
            .setDescription("应用初始化任务，完成后自动消失")
            .build()
        NotificationManagerCompat.from(this).createNotificationChannel(channel)
    }

    private fun showNotification() {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("正在初始化...")
            .setSmallIcon(android.R.drawable.ic_menu_sort_by_size)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            // 前台服务通知立即显示，避免部分版本延迟弹出（compat 内部对 31 以下自动忽略）
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

        // Android 13+ 未授予 POST_NOTIFICATIONS 时前台服务通知不可见（服务本身仍存活）。
        // 本批只在清单声明该权限，运行时全仓不申请（也不弹窗）：Android 13+ 新装用户
        // 需自行到系统设置里打开通知开关。这里只记录状态。
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            android.util.Log.w(
                "BackgroundInitService",
                "通知权限未授予，前台服务通知将不在通知抽屉显示（服务仍正常运行）"
            )
        }

        // Android 14+ 要求 startForeground 与清单 foregroundServiceType 一致，
        // 类型取 dataSync（对应 FOREGROUND_SERVICE_DATA_SYNC 权限，清单已声明）。
        // 29 以下无类型概念，传 0；ServiceCompat 内部再按 34/29 分流。
        val foregroundServiceType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, foregroundServiceType)
    }

    /**
     * Android 15+ 对 dataSync 类型前台服务有 24 小时内累计 6 小时配额；
     * 超时后系统回调此方法（fgsType 携带触发超时的类型），若不在数秒内 stopSelf 会抛 RemoteServiceException。
     * 初始化任务本身很短，超时即视为异常情形，直接停服。
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        android.util.Log.w("BackgroundInitService", "前台服务超时，停止初始化服务 (fgsType=$fgsType)")
        stopSelf()
    }
}
