package com.example.yumoflatimagemanager.sync

import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.CloudSyncConfig
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.UploadedFileRecord
import com.example.yumoflatimagemanager.graph.DriveItemDto
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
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
 * 设置云端镜像上传器（ADR 0027，前身是只管标签的 TagCloudUploader）。
 *
 * 把本地 `YuMoBox/` 下的标签、标签组、回收站、水印、核心配置手动、单向地上传到
 * OneDrive 的 `YuMoBox/` 同名目录，传完列回自检。本地始终是权威，云端只是镜像：
 * 本类不下载、不删除云端文件。
 *
 * 这里只做"上传"。未来做下载/冲突处理时会由 CloudSyncManager 统一编排（名字已在 ADR 0027 占位）。
 *
 * 健壮性：
 * - 分批 + 断点续传：每批结束持久化进度，重跑时大小与修改时间都没变的文件直接跳过。
 * - 单文件重试（429/5xx/网络），401 重取一次 token；连续网络失败熔断。
 * - 单目标建目录失败不拖垮整体，记入 targetErrors 后继续下一目标。
 */
object CloudUploader {

    private const val TAG = "CloudUploader"

    /** 每批文件数、批间间隔、单文件重试次数与退避基数、连续失败熔断阈值。 */
    private const val BATCH_SIZE = 20
    private const val BATCH_DELAY_MS = 200L
    private const val MAX_RETRIES = 3
    private const val RETRY_BASE_MS = 500L
    private const val MAX_CONSECUTIVE_FAILURES = 5

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runMutex = Mutex()

    private val _state = MutableStateFlow<UploadState>(UploadState.Idle)
    val state: StateFlow<UploadState> = _state.asStateFlow()

    /** 上传状态机。 */
    sealed class UploadState {
        object Idle : UploadState()
        /** 已点下按钮、正在取 token / 建目录、还没拿到文件清单（给 UI 一个"立刻有反应"的信号）。 */
        object Preparing : UploadState()
        data class Running(
            val done: Int,
            val total: Int,
            val currentFile: String?,
            val skipped: Int,
            val failed: Int
        ) : UploadState()
        data class Finished(
            val result: SelfCheckResult,
            val skipped: Int,
            val failed: Int,
            val oversize: List<String> = emptyList(),
            val targetErrors: List<String> = emptyList(),
            /** 是否做了列回自检。自动同步为省网络会跳过，此时 result 全为 0，UI 不能当真实结果展示。 */
            val selfCheckRan: Boolean = true
        ) : UploadState()
        data class Failed(val message: String) : UploadState()
    }

    /** 列回自检结果。 */
    data class SelfCheckResult(
        val localCount: Int,
        val remoteCount: Int,
        val missingOnRemote: List<String>,
        val extraOnRemote: List<String>,
        val sizeMismatch: List<String>
    )

    /**
     * UI 按钮/前台补跑用：发起后立即返回，进度走 [state]，等待期间显示"准备中"。
     *
     * 竞争判定**只由 [runMutex] 一处决定**（在协程里 tryLock）。调用方切到 IO 线程需要
     * 一个可观察的起点，故这里预置 [UploadState.Preparing]；抢锁失败的一方会把状态回滚，
     * 不会让按钮卡死。
     *
     * @param selfCheck 是否列回自检。手动按钮 = true；自动同步 = false（省 5 次网络请求）。
     */
    fun start(force: Boolean = false, selfCheck: Boolean = true) {
        // 同步置 Preparing：点下按钮立刻给 UI 反馈，不等协程调度。
        // 取 token + 建 5 个目录要多次网络往返，这段时间状态若停在 Idle 会像"没反应"。
        val captured = _state.value
        _state.value = UploadState.Preparing
        scope.launch { runOnce(force, selfCheck, previousState = captured) }
    }

    /**
     * 跑一次并挂起到结束，返回终态；已有任务在跑时返回 null（不排队、不等待）。
     *
     * Worker 与 [start] 共用此函数，唯一竞争判定是 [runMutex]：抢不到锁者不改动状态、
     * 只把 [start] 预置的 Preparing 回滚到 [previousState]。
     *
     * @param previousState [start] 预置 Preparing 之前的状态；Worker 直调传 null（无需回滚）。
     * 约定：[runUpload] 的每条返回路径都必须设置终态（Finished/Failed），本函数末尾据此取值。
     */
    suspend fun runOnce(
        force: Boolean = false,
        selfCheck: Boolean = true,
        previousState: UploadState? = null
    ): UploadState? {
        if (!runMutex.tryLock()) {
            Log.d(TAG, "已有上传任务在跑（互斥锁），跳过本次")
            // 仅当状态仍是自己预置的 Preparing 时才回滚（CAS 原子判断+写，不会覆盖在跑者已写的 Running）；
            // Worker 直调（previousState 为 null）不改动状态。
            if (previousState != null) {
                _state.compareAndSet(UploadState.Preparing, previousState)
            }
            return null
        }
        return try {
            _state.value = UploadState.Preparing
            runUpload(force, selfCheck)
            _state.value
        } catch (e: Exception) {
            Log.e(TAG, "上传异常: ${e.message}", e)
            UploadState.Failed("上传异常: ${e.message}").also { _state.value = it }
        } finally {
            runMutex.unlock()
        }
    }

    private suspend fun runUpload(force: Boolean, selfCheck: Boolean) {
        println("CloudUploader 开始上传 force=$force")
        var token = MsalAuthManager.acquireTokenSilentSuspend()
        if (token == null) {
            println("CloudUploader 取 token 失败，判定未登录")
            _state.value = UploadState.Failed("请先登录 Microsoft 账户")
            return
        }

        // 建云端根目录
        when (val r = GraphClientManager.ensureFolder(token, "", UploadTargets.REMOTE_ROOT)) {
            is GraphResult.Err -> {
                println("CloudUploader 建 YuMoBox 失败: ${r.message}")
                _state.value = UploadState.Failed(r.message)
                return
            }
            is GraphResult.Ok -> Unit
        }

        // 逐目标建子目录并收集文件；建目录失败的目标记入 targetErrors，继续下一目标
        val targetErrors = mutableListOf<String>()
        val plan = mutableListOf<Pair<UploadTarget, File>>()
        for (target in UploadTargets.all) {
            when (val r = GraphClientManager.ensureFolder(token, UploadTargets.REMOTE_ROOT, target.dirName)) {
                is GraphResult.Err -> {
                    targetErrors.add("${target.dirName}: ${r.message}")
                    Log.w(TAG, "建目录失败 ${target.dirName}: ${r.message}")
                    continue
                }
                is GraphResult.Ok -> Unit
            }
            for (file in UploadTargets.collectFiles(target)) plan.add(target to file)
        }

        println("CloudUploader 待上传文件数=${plan.size}，目标错误=${targetErrors.size}")
        if (plan.isEmpty()) {
            _state.value = UploadState.Finished(
                SelfCheckResult(0, 0, emptyList(), emptyList(), emptyList()),
                0, 0, emptyList(), targetErrors, selfCheckRan = selfCheck
            )
            return
        }

        val syncConfig = ConfigManager.readCloudSyncConfig()
        val total = plan.size
        var done = 0
        var skipped = 0
        var failed = 0
        var consecutiveFailures = 0
        val oversize = mutableListOf<String>()
        var currentToken: String = token

        _state.value = UploadState.Running(done, total, null, skipped, failed)

        plan.chunked(BATCH_SIZE).forEachIndexed { batchIndex, batch ->
            if (batchIndex > 0) delay(BATCH_DELAY_MS)
            // 每批开始刷新一次 token（应对长任务中过期）
            MsalAuthManager.acquireTokenSilentSuspend()?.let { currentToken = it }

            for ((target, file) in batch) {
                val key = UploadTargets.recordKey(target.dirName, file.name)
                _state.value = UploadState.Running(done, total, key, skipped, failed)

                // 超过简单上传上限：跳过并报告（分片上传留 TODO）
                if (UploadTargets.isOversize(file.length())) {
                    oversize.add(key)
                    failed++
                    done++
                    continue
                }

                val record = lookupRecord(syncConfig, target, file)
                if (!force && shouldSkip(record, file.length(), file.lastModified())) {
                    // 命中的若是旧格式（纯文件名）历史记录，顺手迁移到新 key：
                    // 让进度文件一次运行后自愈到统一格式，避免将来删回退逻辑时全量重传
                    migrateLegacyRecord(syncConfig, target, file)
                    skipped++
                    done++
                    continue
                }

                val outcome = uploadOne(currentToken, key, file) { newToken -> currentToken = newToken }
                when (outcome) {
                    is UploadResult.Success -> {
                        syncConfig.uploadedFiles[key] = UploadedFileRecord(
                            size = file.length(),
                            lastModified = file.lastModified(),
                            uploadedAt = System.currentTimeMillis()
                        )
                        // 老格式（纯文件名）记录已迁移到新 key，清掉避免重复堆积
                        if (target.dirName == "tags") syncConfig.uploadedFiles.remove(file.name)
                        consecutiveFailures = 0
                    }
                    is UploadResult.Failure -> {
                        failed++
                        consecutiveFailures++
                        Log.w(TAG, "上传失败 $key: ${outcome.message}（连续 $consecutiveFailures 次）")
                    }
                }
                done++
                _state.value = UploadState.Running(done, total, key, skipped, failed)

                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    ConfigManager.writeCloudSyncConfig(syncConfig)
                    _state.value = UploadState.Failed(
                        "连续 $consecutiveFailures 次网络失败，已中止。已完成 $done/$total，恢复网络后可重跑续传。"
                    )
                    return
                }
            }
            // 每批结束写一次进度（不是每个文件写）
            ConfigManager.writeCloudSyncConfig(syncConfig)
        }

        syncConfig.lastCompletedAt = System.currentTimeMillis()
        ConfigManager.writeCloudSyncConfig(syncConfig)

        // 自动同步跳过列回自检：结果已确认上传成功，自检只用于手动操作后给人看，
        // 每 15 分钟多打 5 次列目录请求没有收益。
        if (!selfCheck) {
            println("CloudUploader 完成（自动同步，跳过自检）：跳过 $skipped，失败 $failed，超限 ${oversize.size}")
            _state.value = UploadState.Finished(
                result = SelfCheckResult(0, 0, emptyList(), emptyList(), emptyList()),
                skipped = skipped,
                failed = failed,
                oversize = oversize,
                targetErrors = targetErrors,
                selfCheckRan = false
            )
            return
        }

        val result = verifyAll(currentToken, plan, targetErrors)
        if (result != null) {
            println("CloudUploader 完成：本地 ${result.localCount} / 云端 ${result.remoteCount}，缺失 ${result.missingOnRemote.size}，大小不符 ${result.sizeMismatch.size}，跳过 $skipped，失败 $failed，超限 ${oversize.size}")
        } else {
            println("CloudUploader 列回自检失败")
        }
        _state.value = if (result != null) {
            UploadState.Finished(result, skipped, failed, oversize, targetErrors)
        } else {
            UploadState.Failed("上传完成但列回自检失败（请检查网络后重试自检）")
        }
    }

    /**
     * 查进度记录：先按新 key（相对路径），未命中再回退旧 key（纯文件名，仅 tags 目标的历史数据）。
     * internal 以便同包单测锁死向后兼容语义。
     */
    internal fun lookupRecord(config: CloudSyncConfig, target: UploadTarget, file: File): UploadedFileRecord? {
        config.uploadedFiles[UploadTargets.recordKey(target.dirName, file.name)]?.let { return it }
        if (target.dirName == "tags") return config.uploadedFiles[file.name]
        return null
    }

    /**
     * 旧格式记录迁移：若命中靠的是旧 key（纯文件名），把记录搬到新 key（相对路径）并删旧。
     * 仅在文件未变化、走跳过分支时调用，让进度文件逐步自愈到统一 key 格式。
     * internal 以便同包单测。
     */
    internal fun migrateLegacyRecord(config: CloudSyncConfig, target: UploadTarget, file: File) {
        // 旧 key（纯文件名）只存在于 tags 目标的历史数据里
        if (target.dirName != "tags") return
        val newKey = UploadTargets.recordKey(target.dirName, file.name)
        if (config.uploadedFiles.containsKey(newKey)) return
        val legacy = config.uploadedFiles.remove(file.name) ?: return
        config.uploadedFiles[newKey] = legacy
    }

    private sealed class UploadResult {
        object Success : UploadResult()
        data class Failure(val message: String) : UploadResult()
    }

    /** 单文件上传：可重试错误退避重试；401 重取一次 token 后重试。 */
    private suspend fun uploadOne(
        token: String,
        remotePath: String,
        file: File,
        updateToken: (String) -> Unit
    ): UploadResult {
        var attempt = 0
        var currentToken = token
        var reauthed = false
        val fullRemotePath = "${UploadTargets.REMOTE_ROOT}/$remotePath"
        while (true) {
            val bytes = try {
                file.readBytes()
            } catch (e: Exception) {
                return UploadResult.Failure("读取失败: ${e.message}")
            }
            when (val r = GraphClientManager.uploadSmallFile(currentToken, fullRemotePath, bytes)) {
                is GraphResult.Ok -> return UploadResult.Success
                is GraphResult.Err -> {
                    if (r.code == 401 && !reauthed) {
                        reauthed = true
                        val fresh = MsalAuthManager.acquireTokenSilentSuspend()
                        if (fresh != null) {
                            currentToken = fresh
                            updateToken(fresh)
                            continue
                        }
                        return UploadResult.Failure(r.message)
                    }
                    if (r.retryable && attempt < MAX_RETRIES) {
                        delay(RETRY_BASE_MS * (1L shl attempt))
                        attempt++
                        continue
                    }
                    return UploadResult.Failure(r.message)
                }
            }
        }
    }

    /** 按目标逐目录列回自检，合并成一个结果。 */
    private suspend fun verifyAll(
        token: String,
        plan: List<Pair<UploadTarget, File>>,
        targetErrors: MutableList<String>
    ): SelfCheckResult? {
        // 目标 → 本地 文件名→大小
        val byTarget = LinkedHashMap<String, MutableMap<String, Long>>()
        for ((target, file) in plan) {
            byTarget.getOrPut(target.dirName) { mutableMapOf() }[file.name] = file.length()
        }

        val results = mutableListOf<Pair<String, SelfCheckResult>>()
        for ((dirName, local) in byTarget) {
            val remotePath = "${UploadTargets.REMOTE_ROOT}/$dirName"
            when (val r = GraphClientManager.listChildren(token, remotePath)) {
                is GraphResult.Ok -> results.add(dirName to diffRemote(local, r.value))
                is GraphResult.Err -> {
                    Log.w(TAG, "列回自检失败 $dirName: ${r.message}")
                    targetErrors.add("$dirName 自检: ${r.message}")
                }
            }
        }
        if (results.isEmpty()) return null
        return mergeSelfCheck(results)
    }

    // ==================== 纯函数（可单测） ====================

    /**
     * 断点续传的跳过判定：非强制、且大小与修改时间都与上次记录一致时跳过。
     * @param record 上次上传记录；null 表示从未传过。
     */
    fun shouldSkip(record: UploadedFileRecord?, size: Long, lastModified: Long): Boolean {
        if (record == null) return false
        return record.size == size && record.lastModified == lastModified
    }

    /**
     * 本地与云端清单比对。只报告，不删除。签名与语义对单个目录不变。
     * @param local 本地文件名 → 字节大小
     * @param remote 云端条目（只取 file 类；name/size 可能为 null 的条目忽略）
     */
    fun diffRemote(local: Map<String, Long>, remote: List<DriveItemDto>): SelfCheckResult {
        val remoteByName = remote
            .mapNotNull { item -> item.name?.let { it to (item.size ?: 0L) } }
            .toMap()

        val missing = local.keys.filter { it !in remoteByName }.sorted()
        val extra = remoteByName.keys.filter { it !in local }.sorted()
        val mismatch = local.entries
            .filter { (name, size) -> remoteByName[name]?.let { it != size } == true }
            .map { it.key }
            .sorted()

        return SelfCheckResult(
            localCount = local.size,
            remoteCount = remoteByName.size,
            missingOnRemote = missing,
            extraOnRemote = extra,
            sizeMismatch = mismatch
        )
    }

    /**
     * 合并多目录的自检结果：各项名字加上 `dirName/` 前缀，计数求和。
     */
    fun mergeSelfCheck(results: List<Pair<String, SelfCheckResult>>): SelfCheckResult {
        var localCount = 0
        var remoteCount = 0
        val missing = mutableListOf<String>()
        val extra = mutableListOf<String>()
        val mismatch = mutableListOf<String>()
        for ((dirName, r) in results) {
            localCount += r.localCount
            remoteCount += r.remoteCount
            r.missingOnRemote.forEach { missing.add(UploadTargets.recordKey(dirName, it)) }
            r.extraOnRemote.forEach { extra.add(UploadTargets.recordKey(dirName, it)) }
            r.sizeMismatch.forEach { mismatch.add(UploadTargets.recordKey(dirName, it)) }
        }
        return SelfCheckResult(
            localCount = localCount,
            remoteCount = remoteCount,
            missingOnRemote = missing.sorted(),
            extraOnRemote = extra.sorted(),
            sizeMismatch = mismatch.sorted()
        )
    }
}
