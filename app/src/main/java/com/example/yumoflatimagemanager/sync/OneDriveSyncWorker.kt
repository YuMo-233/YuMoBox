package com.example.yumoflatimagemanager.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * 云端设置镜像的自动同步（ADR 0028）：周期跑一次 [CloudUploader.runOnce]，
 * 跳过列回自检（省网络），失败有限次重试。
 *
 * 注意：Worker 可能把进程从冷启动拉起，此时 [com.example.yumoflatimagemanager.startup.BackgroundInitService]
 * 未必跑过、MSAL 未就绪，所以这里自行 [MsalAuthManager.initialize]（内部幂等）。
 */
class OneDriveSyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        MsalAuthManager.initialize(applicationContext)

        // 未登录时静默跳过：不调 runOnce，避免把 Failed("请先登录") 写进全局状态污染设置页。
        if (MsalAuthManager.acquireTokenSilentSuspend() == null) {
            Log.d(TAG, "自动同步跳过：未登录或无法静默获取令牌")
            return@withContext Result.success()
        }

        // 媒体同步（阶段二 P2c/P3a）：先刷新云端相册清单，再对已接入相册跑一次双向 reconcile
        // （本地增→上传、云端增→下拉（固定/自动下载）、冲突时间新者赢）。
        try {
            com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.refresh(applicationContext)
            val images = com.example.yumoflatimagemanager.media.MediaManager
                .loadImagesFromDevice(applicationContext)
            com.example.yumoflatimagemanager.sync.media.MediaSyncReconciler(applicationContext, null)
                .runOnce(images)
        } catch (e: Exception) {
            Log.w(TAG, "媒体同步失败: ${e.message}")
        }

        when (val terminal = com.example.yumoflatimagemanager.sync.engine.SyncEngine.runOnce()) {
            null -> Result.success() // 撞上手动同步，本次已被覆盖
            is com.example.yumoflatimagemanager.sync.engine.SyncState.Finished -> Result.success()
            is com.example.yumoflatimagemanager.sync.engine.SyncState.Failed -> {
                Log.w(TAG, "自动同步失败: ${terminal.message}")
                if (terminal.retryable && runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
            }
            else -> Result.success()
        }
    }

    companion object {
        private const val TAG = "OneDriveSyncWorker"

        /**
         * 唯一工作名带构建类型后缀：debug/release 两个 APK 可共存于同一设备，而 WorkManager 的
         * 唯一名是全局的（不随 applicationIdSuffix 隔离）。不加后缀时两版会互相抢占/取消同一个
         * 周期任务，导致自动同步时有时无。
         */
        private val UNIQUE_WORK_NAME: String =
            "one_drive_sync" + if (com.example.yumoflatimagemanager.DebugEnv.isDebug) "_debug" else ""
        private const val INTERVAL_MINUTES = 15L // WorkManager 周期任务的最短间隔
        private const val MAX_ATTEMPTS = 2

        /** 按开关落地或取消周期任务。可反复调用，幂等。 */
        fun apply(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<OneDriveSyncWorker>(
                INTERVAL_MINUTES, TimeUnit.MINUTES
            ).setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            ).setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS
            ).build()
            // UPDATE：2.8+ 专为"改周期/约束但保留原排期"设计，不重置计时、不打断正在跑的实例。
            wm.enqueueUniquePeriodicWork(UNIQUE_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
