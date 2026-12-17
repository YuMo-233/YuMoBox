package com.example.yumoflatimagemanager.update

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.BuildConfig
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.util.concurrent.Executors

/**
 * 应用内更新检查的中枢（Item 357）。
 *
 * 分工：
 * - 后台闲时检查只拉「有没有新版本 + 版本号」（per_page=1，短超时、低优先级线程、失败静默），
 *   拿到结果先暂存，等下一次进入界面才弹一条克制提示（见 presentPending）；
 * - 用户主动打开更新页/点「检查更新」才拉详情（loadReleaseDetails / manualCheck），
 *   详情写进 UpdateCache（内存 LRU + 磁盘 AtomicFile）；
 * - 提示去重靠 UpdateNoticePolicy + UpdateState.dismissedVersion：同版本弹过一次就不再弹。
 */
object UpdateManager {

    private const val TAG = "UpdateManager"

    /** 提示条操作链 token（同一 token 的提示互相抑制，不与其他操作链抢屏幕）。 */
    const val OP_TOKEN = "update-check"

    /** 后台检查最小间隔（6 小时）：匿名 GitHub API 有速率限制，绝不频繁打扰。 */
    const val CHECK_INTERVAL_MILLIS = 6L * 60L * 60L * 1000L

    private const val BACKGROUND_PAGE_SIZE = 1
    private const val DETAIL_PAGE_SIZE = 20

    /** 低优先级后台线程：单线程 + MIN_PRIORITY，UI/图片加载繁忙时自动让路。 */
    private val lowPriority: CoroutineDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "yumo-update-check").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()

    /** 测试可替换点。 */
    internal var api: ReleasesApi = GithubReleasesApi()
    internal var clock: () -> Long = { System.currentTimeMillis() }
    internal var currentVersion: () -> String = { BuildConfig.VERSION_NAME }

    /** 后台检查到的新版本（弹提示前暂存）。 */
    @Volatile
    internal var pending: ReleaseInfo? = null

    private val checkMutex = Mutex()
    private var cacheInstance: UpdateCache? = null

    /** 手动检查 / 更新页拉详情的对外结果。 */
    sealed class ManualResult {
        data class NewVersion(val release: ReleaseInfo) : ManualResult()
        data class Latest(val current: String) : ManualResult()
        data class Error(val message: String) : ManualResult()
        object Skipped : ManualResult()
    }

    @Synchronized
    fun cache(context: Context): UpdateCache {
        cacheInstance?.let { return it }
        val dir = File(context.applicationContext.filesDir, "updates")
        return UpdateCache(dir).also {
            it.load()
            cacheInstance = it
        }
    }

    /** 供单测清理单例内存态（不删磁盘）。 */
    @Synchronized
    internal fun resetForTest() {
        pending = null
        cacheInstance = null
        api = GithubReleasesApi()
        clock = { System.currentTimeMillis() }
        currentVersion = { BuildConfig.VERSION_NAME }
    }

    /** App 进入前台时调用（MainActivity.onStart）：后台低优先级检查一次；间隔不到就跳过。 */
    fun checkInBackground(context: Context, scope: CoroutineScope) {
        val app = context.applicationContext
        scope.launch(lowPriority) {
            try {
                runCheck(app, force = false, forUi = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "后台检查更新静默失败: " + e.message)
            }
        }
    }

    /** 进入界面时调用：有暂存新版本且该版本没提示过 → 弹一条同「撤回」形态的提示。返回是否真弹了。 */
    fun presentPending(context: Context, onOpen: () -> Unit): Boolean {
        val release = pending ?: return false
        pending = null
        val state = UpdateState.of(context)
        if (!UpdateNoticePolicy.shouldNotify(release.version, currentVersion(), state.dismissedVersion)) return false
        // 提示一旦展示即记为已读：用户无视（自动消失）与主动关掉都算，同版本不再弹。
        state.dismissedVersion = release.version
        AppMessageBus.showAction(
            text = "有新版本 " + release.version,
            actionLabel = "查看",
            opToken = OP_TOKEN
        ) { onOpen() }
        return true
    }

    /** 设置页「检查更新」：立即检查并给明确反馈（「检查中」由调用方展示）。 */
    suspend fun manualCheck(context: Context): ManualResult = try {
        runCheck(context.applicationContext, force = true, forUi = false)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "手动检查更新失败: " + e.message)
        ManualResult.Error("检查更新失败，请稍后再试")
    }

    /** 更新页拉详情：成功后写缓存；失败回落到缓存（离线也能看历史更新日志）。 */
    suspend fun loadReleaseDetails(context: Context): List<ReleaseInfo> = try {
        when (val result = api.fetch(DETAIL_PAGE_SIZE)) {
            is ReleasesResult.Ok -> {
                val list = result.releases.filterNot { it.prerelease }
                if (list.isNotEmpty()) {
                    cache(context).apply {
                        putAll(list)
                        flush()
                    }
                }
                list
            }
            is ReleasesResult.Err -> {
                Log.w(TAG, "拉取更新日志失败(" + result.code + "): " + result.message)
                cache(context).entries()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "拉取更新日志异常: " + e.message)
        cache(context).entries()
    }

    private suspend fun runCheck(context: Context, force: Boolean, forUi: Boolean): ManualResult {
        val state = UpdateState.of(context)
        val now = clock()
        if (!force && now - state.lastCheckAt < CHECK_INTERVAL_MILLIS) return ManualResult.Skipped
        if (!checkMutex.tryLock()) return ManualResult.Skipped
        try {
            val limit = if (forUi) DETAIL_PAGE_SIZE else BACKGROUND_PAGE_SIZE
            return when (val result = api.fetch(limit)) {
                is ReleasesResult.Ok -> {
                    state.lastCheckAt = now
                    val releases = result.releases.filterNot { it.prerelease }
                    if (forUi && releases.isNotEmpty()) {
                        cache(context).apply {
                            putAll(releases)
                            flush()
                        }
                    }
                    val latest = releases.firstOrNull()
                        ?: return ManualResult.Error("没有可用的发行版")
                    state.lastKnownVersion = latest.version
                    val current = currentVersion()
                    val newer = Version.isNewer(latest.version, current)
                    if (!forUi && newer && UpdateNoticePolicy.shouldNotify(latest.version, current, state.dismissedVersion)) {
                        pending = latest
                    }
                    if (newer) ManualResult.NewVersion(latest) else ManualResult.Latest(current)
                }
                is ReleasesResult.Err -> {
                    Log.w(TAG, "检查更新失败(" + result.code + "): " + result.message)
                    ManualResult.Error("检查更新失败，请稍后再试")
                }
            }
        } finally {
            checkMutex.unlock()
        }
    }
}
