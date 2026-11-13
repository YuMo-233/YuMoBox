package com.example.yumoflatimagemanager.sync.engine

import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.BaselineEntry
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.RemoteFile
import com.example.yumoflatimagemanager.data.SyncAction
import com.example.yumoflatimagemanager.data.SyncPlanItem
import com.example.yumoflatimagemanager.data.SyncStateFile
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.sync.UploadTargets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.io.File

/**
 * 配置文件双向同步引擎（阶段 1，ADR 0030）。
 *
 * 与 [com.example.yumoflatimagemanager.sync.CloudUploader]（单向镜像上传）并存：
 * 本引擎把 [UploadTargets] 的 5 个目录升级为**双向**——首次全量拉取、本地增改删上传、
 * 云端变更下拉、按 mtime 覆盖冲突。
 *
 * 竞争判定只由 [runMutex] 一处决定（沿用 CloudUploader 的 CAS 状态机范式）：
 * [start] 预置 Preparing 给 UI 一个可观察起点，抢锁失败者回滚自己那次预置。
 *
 * 冲突策略（阶段 1，用户选定"纯时间戳覆盖"）：两端相对基线都变时，mtime 新者赢。
 * 为让两端时间可比，上传成功后回写云端 mtime（见 [applyResult] 旁的 patch 调用）。
 */
object SyncEngine {

    private const val TAG = "SyncEngine"

    /** 单文件重试与退避、连续失败熔断阈值。 */
    private const val MAX_RETRIES = 3
    private const val RETRY_BASE_MS = 500L
    private const val MAX_CONSECUTIVE_FAILURES = 6
    /** mtime 距今小于此值视为"正在写"，本轮跳过（避免同步到半写文件）。 */
    private const val RECENT_WRITE_GUARD_MS = 2_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runMutex = Mutex()

    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = _state.asStateFlow()

    /** 是否正在跑（Running/Preparing）。UI 用它禁用按钮。 */
    val isBusy: Boolean get() = _state.value is SyncState.Running || _state.value is SyncState.Preparing

    /**
     * UI 按钮 / 触发链调用：发起后立即返回，进度走 [state]。
     * @param previousStateOnSkip 抢锁失败时回滚到的状态；默认回到 Idle。
     */
    fun start(force: Boolean = false) {
        _state.value = SyncState.Preparing
        scope.launch { runOnce(force) }
    }

    /**
     * 跑一次同步并挂起到结束，返回终态；已有任务在跑时返回 null（不排队）。
     * Worker 与 [start] 共用此函数，唯一竞争判定是 [runMutex]。
     */
    suspend fun runOnce(force: Boolean = false): SyncState? {
        if (!runMutex.tryLock()) {
            Log.d(TAG, "已有同步任务在跑，跳过本次")
            return null
        }
        return try {
            _state.value = SyncState.Preparing
            runSync()
            _state.value
        } catch (e: Exception) {
            Log.e(TAG, "同步异常: ${e.message}", e)
            SyncState.Failed("同步异常: ${e.message}", retryable = true).also { _state.value = it }
        } finally {
            runMutex.unlock()
        }
    }

    private suspend fun runSync() {
        val startedAt = System.currentTimeMillis()
        // 幂等确保 MSAL 已初始化：进程冷启且 BackgroundInitService 尚未跑过时，
        // 直接取 token 会因"客户端未初始化"误报"请先登录"（账户其实还在）。
        MsalAuthManager.initialize(com.example.yumoflatimagemanager.AppApplication.appContext)
        var token: String = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            _state.value = SyncState.Failed("请先登录 Microsoft 账户", retryable = false)
            return
        }

        // 1) 建云端目录结构（幂等）
        if (!ensureRemoteDirs(token)) {
            _state.value = SyncState.Failed("创建云端目录失败，请检查网络后重试", retryable = true)
            return
        }

        // 2) 全量枚举：本地扫描 + 云端列全
        val local = LocalScanner.scan()
        val remote = listRemoteAll(token)
            ?: run {
                _state.value = SyncState.Failed("列举云端文件失败，请检查网络后重试", retryable = true)
                return
            }

        // 3) 三方比对
        val stateFile = ConfigManager.readSyncState()
        val plan = SyncPlanner.plan(
            local = local,
            remote = remote,
            baseline = stateFile.baseline
        ) { _, l, r -> SyncPlanner.preferLocalOnConflict(l.mtime, r.mtime) }

        if (plan.isEmpty()) {
            _state.value = SyncState.Finished(0, 0, 0, emptyList(), System.currentTimeMillis() - startedAt)
            return
        }

        // 4) 执行计划
        var uploaded = 0
        var downloaded = 0
        var deleted = 0
        var done = 0
        val failures = mutableListOf<String>()
        var consecutiveFailures = 0
        val total = plan.size

        _state.value = SyncState.Running(done, total, null, uploaded, downloaded, deleted, 0, 0)

        for (item in plan) {
            if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                ConfigManager.writeSyncState(stateFile)
                _state.value = SyncState.Failed(
                    "连续 $consecutiveFailures 次失败，已中止（完成 $done/$total，恢复后可重跑）",
                    retryable = true
                )
                return
            }

            _state.value = SyncState.Running(done, total, item.relPath, uploaded, downloaded, deleted, 0, failures.size)

            // 每项开始前刷新 token（长任务中可能过期）
            MsalAuthManager.acquireTokenSilentSuspend()?.let { token = it }

            when (executeItem(token, item, stateFile) { fresh -> token = fresh }) {
                ItemOutcome.OK -> {
                    consecutiveFailures = 0
                    when (item.action) {
                        SyncAction.UPLOAD -> uploaded++
                        SyncAction.DOWNLOAD -> downloaded++
                        SyncAction.DELETE_LOCAL, SyncAction.DELETE_REMOTE -> deleted++
                    }
                }
                // 正在写入等良性跳过：不计成功也不计失败，基线不动，下轮重试
                ItemOutcome.SKIPPED -> Unit
                ItemOutcome.FAILED -> {
                    consecutiveFailures++
                    failures.add(item.relPath)
                }
            }
            done++
        }

        stateFile.lastRunAt = System.currentTimeMillis()
        ConfigManager.writeSyncState(stateFile)

        // 有下载=本地配置文件被整体替换（典型场景：新设备/清空配置后从云端拉回）。必须让进程级
        // 缓存失效，否则 UI 仍读旧内存副本、要重启才「看到配置」——真机反馈的直接观感问题。
        if (downloaded > 0) invalidateConfigCachesAfterDownload()

        _state.value = SyncState.Finished(
            uploaded, downloaded, deleted, failures, System.currentTimeMillis() - startedAt
        )
    }

    /**
     * 下载后让配置/标签内存缓存失效，使拉回的配置**免重启**生效。
     *
     * 依赖方向只朝 data 层（本类不碰 UI，符合 ADR 0023）：ConfigUnit 是无 TTL 的进程级缓存；
     * Tag/Group 有 30s TTL + 全量快照，直接写盘不会失效。三者 clearCache 之后，标签侧会经各自
     * 的 changes 事件让 UI 重新加载；相册/安全配置在下一次读取时自然走磁盘。
     *
     * `internal` 非 private：完整同步循环要真实 Graph（本类是 object、直连单例，无注入点），
     * 无法单测；把「缓存失效」这一可测环节开出来，用单测锁死语义。
     */
    internal fun invalidateConfigCachesAfterDownload() {
        runCatching { ConfigManager.clearCache() }
        runCatching {
            com.example.yumoflatimagemanager.data.model.TagFileManager.clearCache()
        }
        runCatching {
            com.example.yumoflatimagemanager.data.model.TagGroupFileManager.clearCache()
        }
    }

    /** 单个计划项的执行结果。 */
    private enum class ItemOutcome { OK, SKIPPED, FAILED }

    /** 执行单个计划项。OK 时已同步更新 [stateFile].baseline。 */
    private suspend fun executeItem(
        token: String,
        item: SyncPlanItem,
        stateFile: SyncStateFile,
        updateToken: (String) -> Unit
    ): ItemOutcome {
        val localFile = UploadTargets.localFileFor(item.relPath)
        return when (item.action) {
            SyncAction.UPLOAD -> doUpload(token, item, localFile, stateFile, updateToken)
            SyncAction.DOWNLOAD -> doDownload(token, item, localFile, stateFile, updateToken)
            SyncAction.DELETE_REMOTE -> doDeleteRemote(token, item, stateFile, updateToken)
            SyncAction.DELETE_LOCAL -> {
                localFile?.delete()
                stateFile.baseline.remove(item.relPath)
                ItemOutcome.OK
            }
        }
    }

    /** 上传本地文件到云端，成功后回写云端 mtime 并把最终状态写入基线。 */
    private suspend fun doUpload(
        token: String,
        item: SyncPlanItem,
        localFile: File?,
        stateFile: SyncStateFile,
        updateToken: (String) -> Unit
    ): ItemOutcome {
        if (localFile == null || !localFile.isFile) return ItemOutcome.FAILED
        // 正在写的文件跳过本轮，避免上传半截内容。用区间判断：mtime 在未来（时钟偏移/测试）
        // 时 age 为负，不落区间 → 照常处理，不会误判为"正在写"。
        val age = System.currentTimeMillis() - localFile.lastModified()
        if (age in 0 until RECENT_WRITE_GUARD_MS) {
            Log.d(TAG, "跳过正在写入的文件: ${item.relPath}")
            return ItemOutcome.SKIPPED
        }
        val bytes = try {
            localFile.readBytes()
        } catch (e: Exception) {
            Log.w(TAG, "读取失败 ${item.relPath}: ${e.message}")
            return ItemOutcome.FAILED
        }
        if (UploadTargets.isOversize(bytes.size.toLong())) {
            Log.w(TAG, "超过 4MB 简单上传上限，跳过: ${item.relPath}")
            return ItemOutcome.FAILED
        }

        val remotePath = "${UploadTargets.REMOTE_ROOT}/${item.relPath}"
        var attempt = 0
        var currentToken = token
        var reauthed = false
        while (true) {
            when (val r = GraphClientManager.uploadSmallFile(currentToken, remotePath, bytes, ifMatch = item.remoteEtag)) {
                is GraphResult.Ok -> {
                    // 回写 mtime：让云端时间 = 本地真实时间，冲突策略才可比
                    val patched = GraphClientManager.patchItemMtime(
                        currentToken, r.value.id ?: return ItemOutcome.FAILED, localFile.lastModified()
                    )
                    val finalItem = (patched as? GraphResult.Ok)?.value ?: r.value
                    finalItem.id?.let { id ->
                        stateFile.baseline[item.relPath] = BaselineEntry(
                            localSize = localFile.length(),
                            localMtime = localFile.lastModified(),
                            remoteEtag = finalItem.eTag ?: "",
                            remoteId = id
                        )
                    }
                    return ItemOutcome.OK
                }
                is GraphResult.Err -> {
                    if (r.code == 401 && !reauthed) {
                        reauthed = true
                        val fresh = MsalAuthManager.acquireTokenSilentSuspend()
                        if (fresh != null) { currentToken = fresh; updateToken(fresh); continue }
                        return ItemOutcome.FAILED
                    }
                    if (r.retryable && attempt < MAX_RETRIES) {
                        delay(RETRY_BASE_MS * (1L shl attempt)); attempt++; continue
                    }
                    Log.w(TAG, "上传失败 ${item.relPath}: ${r.message}")
                    return ItemOutcome.FAILED
                }
            }
        }
    }

    /** 下载云端文件到本地，成功后把本地 mtime 设为云端值并写入基线。 */
    private suspend fun doDownload(
        token: String,
        item: SyncPlanItem,
        localFile: File?,
        stateFile: SyncStateFile,
        updateToken: (String) -> Unit
    ): ItemOutcome {
        val id = item.remoteId ?: return ItemOutcome.FAILED
        val sink = localFile ?: return ItemOutcome.FAILED
        var attempt = 0
        var currentToken = token
        var reauthed = false
        while (true) {
            when (val r = GraphClientManager.downloadFile(currentToken, id, sink)) {
                is GraphResult.Ok -> {
                    // 把本地 mtime 设为云端时间，保证两端可比
                    if (item.remoteMtime > 0) sink.setLastModified(item.remoteMtime)
                    stateFile.baseline[item.relPath] = BaselineEntry(
                        localSize = sink.length(),
                        localMtime = sink.lastModified(),
                        remoteEtag = item.remoteEtag ?: "",
                        remoteId = id
                    )
                    return ItemOutcome.OK
                }
                is GraphResult.Err -> {
                    if (r.code == 401 && !reauthed) {
                        reauthed = true
                        val fresh = MsalAuthManager.acquireTokenSilentSuspend()
                        if (fresh != null) { currentToken = fresh; updateToken(fresh); continue }
                        return ItemOutcome.FAILED
                    }
                    if (r.retryable && attempt < MAX_RETRIES) {
                        delay(RETRY_BASE_MS * (1L shl attempt)); attempt++; continue
                    }
                    Log.w(TAG, "下载失败 ${item.relPath}: ${r.message}")
                    return ItemOutcome.FAILED
                }
            }
        }
    }

    private suspend fun doDeleteRemote(
        token: String,
        item: SyncPlanItem,
        stateFile: SyncStateFile,
        updateToken: (String) -> Unit
    ): ItemOutcome {
        val id = item.remoteId ?: run {
            stateFile.baseline.remove(item.relPath); return ItemOutcome.OK
        }
        var attempt = 0
        var currentToken = token
        var reauthed = false
        while (true) {
            when (val r = GraphClientManager.deleteItem(currentToken, id)) {
                is GraphResult.Ok -> {
                    stateFile.baseline.remove(item.relPath)
                    return ItemOutcome.OK
                }
                is GraphResult.Err -> {
                    if (r.code == 401 && !reauthed) {
                        reauthed = true
                        val fresh = MsalAuthManager.acquireTokenSilentSuspend()
                        if (fresh != null) { currentToken = fresh; updateToken(fresh); continue }
                        return ItemOutcome.FAILED
                    }
                    if (r.retryable && attempt < MAX_RETRIES) {
                        delay(RETRY_BASE_MS * (1L shl attempt)); attempt++; continue
                    }
                    Log.w(TAG, "删除云端失败 ${item.relPath}: ${r.message}")
                    return ItemOutcome.FAILED
                }
            }
        }
    }

    /** 列全云端 5 个目标目录，返回 相对路径 → RemoteFile。任一目录失败返回 null。 */
    private suspend fun listRemoteAll(token: String): Map<String, RemoteFile>? {
        val result = LinkedHashMap<String, RemoteFile>()
        for (target in UploadTargets.all) {
            val remoteDir = "${UploadTargets.REMOTE_ROOT}/${target.dirName}"
            when (val r = GraphClientManager.listChildren(token, remoteDir)) {
                is GraphResult.Ok -> {
                    for (item in r.value) {
                        val name = item.name ?: continue
                        if (item.folder != null) continue // 只同步文件，不要目录
                        val id = item.id ?: continue
                        // 只同步本地会收的文件类型：用 target.filter 对"假定存在的本地文件"做名字判定，
                        // 避免把云端别处放进来的无关文件拉下来。
                        if (!target.filter(File(name))) continue
                        result[UploadTargets.recordKey(target.dirName, name)] = RemoteFile(
                            id = id,
                            etag = item.eTag ?: "",
                            size = item.size ?: 0L,
                            mtime = parseIsoToMillis(item.lastModifiedDateTime)
                        )
                    }
                }
                is GraphResult.Err -> {
                    Log.w(TAG, "列举云端目录失败 $remoteDir: ${r.message}")
                    return null
                }
            }
        }
        return result
    }

    private suspend fun ensureRemoteDirs(token: String): Boolean {
        if (GraphClientManager.ensureFolder(token, "", UploadTargets.REMOTE_ROOT) is GraphResult.Err) {
            return false
        }
        for (target in UploadTargets.all) {
            when (GraphClientManager.ensureFolder(token, UploadTargets.REMOTE_ROOT, target.dirName)) {
                is GraphResult.Err -> {
                    Log.w(TAG, "建云端子目录失败 ${target.dirName}")
                    return false
                }
                is GraphResult.Ok -> Unit
            }
        }
        return true
    }

    private fun parseIsoToMillis(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        return try {
            java.time.Instant.parse(iso).toEpochMilli()
        } catch (e: Exception) {
            0L
        }
    }
}
