package com.example.yumoflatimagemanager.sync

import android.app.Application
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.PreferencesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 回前台自动补跑（ADR 0028）：WorkManager 周期任务最短 15 分钟、且受 Doze 推迟，
 * 用户打开 App 时立刻补一次，保证云端不会长期滞后。
 *
 * 只在"整个进程从后台回前台"时触发（从查看器返回主页不会触发）。
 * 5 分钟节流，避免锁屏/下拉通知栏反复触发。
 */
object CloudSyncForegroundTrigger {

    private const val TAG = "CloudSyncForeground"
    private const val THROTTLE_MS = 5 * 60 * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun register(app: Application) {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                // 整块判定+执行放后台线程：这里要读 SharedPreferences，首次访问会等整个 XML 反序列化
                // 完成（栈停在 SharedPreferencesImpl.awaitLoadedLocked），在主线程上就是切回前台时
                // 一段无谓的阻塞。判定与执行都不产生用户可见结果，晚几毫秒启动毫无影响。
                scope.launch {
                    val prefs = PreferencesManager.getInstance(app)
                    if (!prefs.isAutoSyncEnabled()) return@launch

                    val now = System.currentTimeMillis()
                    if (now - prefs.getLastAutoRunAt() < THROTTLE_MS) return@launch

                    // 多账号（Item 377 阶段 2b）：媒体同步按 ACTIVE 账号逐条刷；
                    // 配置同步（ADR 0060 D2）只对唯一主账号跑一次。
                    val accounts = CloudAccountRouting.activeOneDriveAccountIds(app)
                    val primaryId = CloudAccountRouting.primaryOneDriveAccountId(app)
                    if (accounts.isEmpty()) {
                        // 旧档兜底：库里还没有账号行时媒体同步保持旧的默认账号口径。
                        // 未登录静默跳过，不把 Failed 写进全局状态（否则设置页会弹红字）
                        if (MsalAuthManager.acquireTokenSilentSuspend() == null) {
                            Log.d(TAG, "前台补跑跳过：未登录")
                            return@launch
                        }
                        // 只在实际触发时才盖时间戳：未登录不占用节流窗口
                        prefs.putLastAutoRunAt(now)
                        // 媒体：先刷云端清单到缓存（无 UI），下次开相册即从缓存重建
                        runCatching {
                            com.example.yumoflatimagemanager.sync.media.MediaCloudInventory
                                .refresh(app)
                        }
                        // 没有账号行就没有主账号：配置同步跳过，不把 Failed 写进全局状态。
                        Log.d(TAG, "前台补跑跳过配置同步：无主账号")
                        return@launch
                    }
                    val usable = accounts.filter { CloudTokenSource.accessTokenOrNull(it) != null }
                    if (usable.isEmpty()) {
                        Log.d(TAG, "前台补跑跳过：无可用账号令牌")
                        return@launch
                    }
                    prefs.putLastAutoRunAt(now)
                    for (accountId in usable) {
                        // 媒体：先刷该账号的云端清单到缓存（无 UI），下次开相册即从缓存重建
                        runCatching {
                            com.example.yumoflatimagemanager.sync.media.MediaCloudInventory
                                .refresh(app, accountId)
                        }
                    }
                    // ADR 0060 D2：配置同步只对主账号跑一次（旧的逐账号 SyncEngine.start 移除）。
                    if (primaryId != null && usable.contains(primaryId)) {
                        com.example.yumoflatimagemanager.sync.engine.SyncEngine.start(accountId = primaryId)
                    } else {
                        Log.d(TAG, "前台补跑跳过配置同步：无主账号或主账号无可用令牌")
                    }
                }
            }
        })
    }
}
