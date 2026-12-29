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
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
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

    override suspend fun doWork(): Result {
        val result = runSyncPass()
        // Item 404 阶段 2h：周期同步之后顺手对账云端哈希映射表并清过期墓碑（失败不影响 worker 结果）。
        runCatching {
            com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapReconcile
                .refreshAll(applicationContext)
        }.onFailure { Log.w(TAG, "哈希映射表对账失败: ${it.message}", it) }
        return result
    }

    private suspend fun runSyncPass(): Result = withContext(Dispatchers.IO) {
        MsalAuthManager.initialize(applicationContext)

        // 多账号（Item 377 阶段 2b）：媒体同步按 ACTIVE 账号逐条跑；
        // 配置同步（ADR 0060 D2）只对唯一主账号跑一次。
        val accounts = CloudAccountRouting.activeOneDriveAccountIds(applicationContext)
        val primaryId = CloudAccountRouting.primaryOneDriveAccountId(applicationContext)
        if (accounts.isEmpty()) {
            // 旧档兜底：库里还没有账号行时媒体同步保持旧的默认账号口径。
            // 未登录时静默跳过：不调 runOnce，避免把 Failed("请先登录") 写进全局状态污染设置页。
            if (MsalAuthManager.acquireTokenSilentSuspend() == null) {
                Log.d(TAG, "自动同步跳过：未登录或无法静默获取令牌")
                return@withContext Result.success()
            }
            runMediaSync(null)
            // 没有账号行就没有主账号：配置同步跳过，不把失败写进全局状态。
            Log.d(TAG, "自动同步跳过配置同步：无主账号")
            return@withContext Result.success()
        }

        var ran = false
        for (accountId in accounts) {
            if (CloudTokenSource.accessTokenOrNull(accountId) == null) {
                Log.d(TAG, "自动同步跳过账号 $accountId：无可用令牌")
                continue
            }
            ran = true
            runMediaSync(accountId)
        }
        if (!ran) {
            Log.d(TAG, "自动同步跳过：无可用账号令牌")
            return@withContext Result.success()
        }
        // ADR 0060 D2：配置同步只对主账号跑一次（旧的逐账号 finishRun 移除）。
        if (primaryId == null || CloudTokenSource.accessTokenOrNull(primaryId) == null) {
            Log.d(TAG, "自动同步跳过配置同步：无主账号或主账号无可用令牌")
            return@withContext Result.success()
        }
        return@withContext if (finishRun(primaryId)) Result.retry() else Result.success()
    }

    /** 媒体同步（阶段二 P2c/P3a）：先刷新云端相册清单，再对已接入相册跑一次双向 reconcile（按账号）。 */
    private suspend fun runMediaSync(accountId: String?) {
        try {
            com.example.yumoflatimagemanager.sync.media.MediaCloudInventory
                .refresh(applicationContext, accountId)
            val images = com.example.yumoflatimagemanager.media.MediaManager
                .loadImagesFromDevice(applicationContext)
            com.example.yumoflatimagemanager.sync.media.MediaSyncReconciler(applicationContext, null)
                .runOnce(images, accountId = accountId)
        } catch (e: Exception) {
            Log.w(TAG, "媒体同步失败(account=$accountId): ${e.message}")
        }
    }

    /** 配置同步（按账号）；返回是否需要重试。 */
    private suspend fun finishRun(accountId: String?): Boolean {
        return when (val terminal = com.example.yumoflatimagemanager.sync.engine.SyncEngine.runOnce(accountId = accountId)) {
            null -> false // 撞上手动同步，本次已被覆盖
            is com.example.yumoflatimagemanager.sync.engine.SyncState.Finished -> false
            is com.example.yumoflatimagemanager.sync.engine.SyncState.Failed -> {
                Log.w(TAG, "自动同步失败(account=$accountId): ${terminal.message}")
                terminal.retryable && runAttemptCount < MAX_ATTEMPTS
            }
            else -> false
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
