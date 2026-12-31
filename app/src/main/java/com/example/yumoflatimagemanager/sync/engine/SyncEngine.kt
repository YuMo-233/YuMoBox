package com.example.yumoflatimagemanager.sync.engine

import android.util.Log
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.BaselineEntry
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.DeleteJournal
import com.example.yumoflatimagemanager.data.RemoteFile
import com.example.yumoflatimagemanager.data.SyncAction
import com.example.yumoflatimagemanager.data.SyncPlanItem
import com.example.yumoflatimagemanager.data.SyncStateFile
import com.example.yumoflatimagemanager.data.Tomb
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.sync.media.CloudDriveClients
import com.example.yumoflatimagemanager.sync.media.CloudDriveResult
import com.example.yumoflatimagemanager.sync.media.describe
import com.example.yumoflatimagemanager.sync.media.httpCode
import com.example.yumoflatimagemanager.sync.media.retryable
import com.example.yumoflatimagemanager.sync.SyncConcurrency
import com.example.yumoflatimagemanager.sync.UploadTargets
import com.example.yumoflatimagemanager.sync.mapConcurrent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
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
    fun start(force: Boolean = false, accountId: String? = null) {
        _state.value = SyncState.Preparing
        scope.launch { runOnce(force, accountId) }
    }

    /**
     * 跑一次同步并挂起到结束，返回终态；已有任务在跑时返回 null（不排队）。
     * Worker 与 [start] 共用此函数，唯一竞争判定是 [runMutex]。
     */
    suspend fun runOnce(force: Boolean = false, accountId: String? = null): SyncState? {
        if (!runMutex.tryLock()) {
            Log.d(TAG, "已有同步任务在跑，跳过本次")
            return null
        }
        return try {
            _state.value = SyncState.Preparing
            runSync(accountId)
            _state.value
        } catch (e: Exception) {
            Log.e(TAG, "同步异常: ${e.message}", e)
            SyncState.Failed("同步异常: ${e.message}", retryable = true).also { _state.value = it }
        } finally {
            runMutex.unlock()
        }
    }

    private suspend fun runSync(requestedAccountId: String?) {
        val startedAt = System.currentTimeMillis()
        // 幂等确保 MSAL 已初始化：进程冷启且 BackgroundInitService 尚未跑过时，
        // 直接取 token 会因"客户端未初始化"误报"请先登录"（账户其实还在）。
        MsalAuthManager.initialize(com.example.yumoflatimagemanager.AppApplication.appContext)
        // ADR 0060 D2：配置同步只绑唯一主账号（微软账号）。后台任务链路显式带账号；
        // 不带账号的全局入口（设置页手动同步）解析主账号，不再回落"最后登录账号"旧口径。
        val accountId = requestedAccountId?.takeIf { it.isNotBlank() }
            ?: com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting.primaryOneDriveAccountId(
                com.example.yumoflatimagemanager.AppApplication.appContext
            )
        if (accountId == null) {
            val hasAnyAccount = com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
                .activeOneDriveAccountIds(com.example.yumoflatimagemanager.AppApplication.appContext)
                .isNotEmpty()
            _state.value = SyncState.Failed(
                if (hasAnyAccount) "请先在云盘中心设置主账号（配置同步只绑主账号）" else "请先登录 Microsoft 账户",
                retryable = false,
            )
            return
        }
        val initialToken = CloudTokenSource.accessTokenOrNull(accountId)
        var token: String = initialToken ?: run {
            _state.value = SyncState.Failed("请先登录 Microsoft 账户", retryable = false)
            return
        }

        // 0) 清掉过期删除证据（防账本无限增长）。这一步失败不影响同步。
        runCatching { DeleteJournal.purgeExpired() }

        // 1) 建云端目录结构（幂等）
        if (!ensureRemoteDirs(token, accountId)) {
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

        // 3a) 先跑 delta，把**云端确切的删除事件**记进删除账本。
        //     这是"新建标签立刻同步被删"的根治点：旧逻辑靠"云端清单里没有"推断删除，
        //     而刚上传的文件可能还没被索引到；delta 只在云端真的删除时才返回 deleted 项。
        //     delta 失败/链过期 → 回退全量，本轮拿不到删除事件（不影响正确性，只是删除传播延后）。
        syncRemoteDelta(token, stateFile)

        val plan = SyncPlanner.plan(
            local = local,
            remote = remote,
            baseline = stateFile.baseline,
            // 私密标记有逐册版本。两边有变化时先下载合并，文件删除不等同于逐册确认公开。
            conflictPreferLocal = { path, l, r ->
                path != UploadTargets.SHARED_PRIVACY_PATH && SyncPlanner.preferLocalOnConflict(l.mtime, r.mtime)
            },
            localTombs = DeleteJournal.localTombs() - UploadTargets.SHARED_PRIVACY_PATH,
            remoteTombs = DeleteJournal.remoteTombs() - UploadTargets.SHARED_PRIVACY_PATH
        )

        if (plan.isEmpty()) {
            _state.value = SyncState.Finished(0, 0, 0, emptyList(), System.currentTimeMillis() - startedAt)
            return
        }

        // 4) 执行计划（**受控并发**）
        //
        // 旧实现严格串行：几百个 tag_*.json = 几百次顺序往返 + 每项一次 MSAL 取 token。
        // 现改为固定并发工作池，配合 MsalAuthManager 的 token 内存缓存（整轮不再逐项取 token）。
        //
        // 并发安全要点：
        // - `stateFile.baseline` 是共享可变 Map，**不能在 worker 里直接改**——各 worker 把
        //   (relPath -> BaselineEntry?) 写进 `baselineUpdates`（null=删除），全部结束后单线程 merge。
        // - 计数用 AtomicInteger；`abort` 标志在连续失败达阈值时置位，其它 worker 处理完手头的项就停
        //   （语义从"严格连续"变为"近似连续"，见类注释/提交说明）。
        // - token 用 AtomicReference：整轮取一次，401 时由 executeItem 的 updateToken 回调刷新。
        val total = plan.size
        val uploaded = java.util.concurrent.atomic.AtomicInteger(0)
        val downloaded = java.util.concurrent.atomic.AtomicInteger(0)
        val deleted = java.util.concurrent.atomic.AtomicInteger(0)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        val failures = java.util.Collections.synchronizedList(mutableListOf<String>())
        val consecutiveFailures = java.util.concurrent.atomic.AtomicInteger(0)
        val abort = java.util.concurrent.atomic.AtomicBoolean(false)
        val baselineUpdates = java.util.concurrent.ConcurrentHashMap<String, BaselineEntry?>()
        val tokenRef = java.util.concurrent.atomic.AtomicReference(token)

        _state.value = SyncState.Running(0, total, null, 0, 0, 0, 0, 0)

        val channel = Channel<SyncPlanItem>(capacity = plan.size.coerceAtLeast(1))
        plan.forEach { channel.trySend(it) }
        channel.close()

        val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, SyncConcurrency.CONFIG_SYNC)
        coroutineScope {
            repeat(workers) {
                launch(Dispatchers.IO) {
                    for (item in channel) {
                        if (abort.get()) break
                        _state.value = SyncState.Running(
                            done.get(), total, item.relPath,
                            uploaded.get(), downloaded.get(), deleted.get(), 0, failures.size
                        )
                        val outcome = executeItem(
                            tokenRef.get(), item, stateFile,
                            updateToken = { fresh -> tokenRef.set(fresh) },
                            baselineUpdates = baselineUpdates,
                            accountId = accountId
                        )
                        when (outcome) {
                            ItemOutcome.OK -> {
                                consecutiveFailures.set(0)
                                when (item.action) {
                                    SyncAction.UPLOAD -> uploaded.incrementAndGet()
                                    SyncAction.DOWNLOAD -> downloaded.incrementAndGet()
                                    SyncAction.DELETE_LOCAL, SyncAction.DELETE_REMOTE -> deleted.incrementAndGet()
                                }
                            }
                            // 正在写入等良性跳过：不计成功也不计失败，基线不动，下轮重试
                            ItemOutcome.SKIPPED -> Unit
                            ItemOutcome.FAILED -> {
                                failures.add(item.relPath)
                                if (consecutiveFailures.incrementAndGet() >= MAX_CONSECUTIVE_FAILURES) {
                                    abort.set(true)
                                }
                            }
                        }
                        done.incrementAndGet()
                    }
                }
            }
        }

        // 单线程 merge 并发收集的基线变更（null = 该键被删除）。
        for ((relPath, entry) in baselineUpdates) {
            if (entry == null) stateFile.baseline.remove(relPath) else stateFile.baseline[relPath] = entry
        }

        stateFile.lastRunAt = System.currentTimeMillis()
        // 基线写失败绝不能静默：基线落后会让下一轮重复判定，历史上正是"写失败被忽略"
        // 叠加上"云端缺失即删"造成误删。现在删除需要证据，写失败不再危险，但仍要可见。
        if (!ConfigManager.writeSyncState(stateFile)) {
            Log.e(TAG, "同步基线写入失败：本轮结果未持久化，下轮会重新判定")
        }

        // 有下载=本地配置文件被整体替换（典型场景：新设备/清空配置后从云端拉回）。必须让进程级
        // 缓存失效，否则 UI 仍读旧内存副本、要重启才「看到配置」——真机反馈的直接观感问题。
        if (downloaded.get() > 0) invalidateConfigCachesAfterDownload()

        if (abort.get()) {
            _state.value = SyncState.Failed(
                "连续失败达 $MAX_CONSECUTIVE_FAILURES 次，已中止（完成 ${done.get()}/$total，恢复后可重跑）",
                retryable = true
            )
            return
        }

        _state.value = SyncState.Finished(
            uploaded.get(), downloaded.get(), deleted.get(),
            failures.toList(), System.currentTimeMillis() - startedAt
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

    /**
     * 对 5 个同步目录各跑一次 delta，把**云端明确删除**的文件记进 [DeleteJournal]（ADR 0044）。
     *
     * 为什么需要：旧逻辑用「基线里有该路径 + 本轮云端清单里没有」推断"云端删了"，然后删本地。
     * 这是猜——云端可能只是还没索引到刚上传的文件（用户"建完标签立刻同步"），
     * 或该路径被复用（标签 id 复用）。delta 是云端**主动告知**"这一项被删了"，是确凿证据。
     *
     * 关键取舍：
     * - delta 拿不到删除事件（首轮/链过期/网络失败）时**什么都不记**，回退到"没有删除证据"
     *   → 规划器不会删任何本地文件。删除传播延后一轮，但绝不误删。
     * - delta 返回的 deleted 项只有 id，用基线（relPath → remoteId）反查得出 relPath。
     *   反查不到的删除项忽略（那是本轮之前就已完成同步的历史删除）。
     */
    private suspend fun syncRemoteDelta(token: String, stateFile: SyncStateFile) {
        // 反查表：remoteId → relPath
        val idToPath = stateFile.baseline.entries
            .filter { it.value.remoteId.isNotBlank() }
            .associate { it.value.remoteId to it.key }

        for (target in UploadTargets.all) {
            val dirName = target.dirName
            val dirPath = "${UploadTargets.REMOTE_ROOT}/$dirName"
            val link = stateFile.deltaLinks[dirName]
            when (val r = GraphClientManager.listDirDelta(token, dirPath, link)) {
                is GraphResult.Ok -> {
                    val page = r.value
                    // 抽取逻辑抽成纯函数，便于单测（这条链路的"确凿证据"就在这一步）
                    for (tomb in remoteDeletionTombs(page.items, idToPath)) {
                        DeleteJournal.record(tomb.relPath, remoteId = tomb.remoteId, origin = Tomb.ORIGIN_REMOTE)
                    }
                    // 续链落盘供下轮使用（空链不覆盖，避免把有效链误清）
                    page.deltaLink?.takeIf { it.isNotBlank() }?.let { stateFile.deltaLinks[dirName] = it }
                }
                is GraphResult.Err -> {
                    // 410/404 = 链过期：清掉该目录的链，下轮走全量重建（安全的降级）
                    if (r.code == 410 || r.code == 404) {
                        Log.w(TAG, "delta 链过期，回退全量：$dirName")
                        stateFile.deltaLinks.remove(dirName)
                    } else {
                        Log.w(TAG, "delta 失败（本轮不做删除传播）：$dirName ${r.message}")
                    }
                    // 本轮拿不到删除事件 → 不产生任何 REMOTE 墓碑 → 规划器不会删任何本地文件。
                    // 这是有意的安全降级：删除传播延后，绝不误删。
                }
            }
        }
    }

    /**
     * 从 delta 返回项里提取"云端确实删除了哪些文件"（纯函数，ADR 0044 的证据来源）。
     *
     * 三条过滤，缺一不可：
     * 1. `deleted != null` —— delta 也会返回新增/更新的项，那些由全量列举处理，不是删除；
     * 2. 有 `id` —— 反查靠它；
     * 3. `idToPath` 命中 —— 基线里没有的删除项说明本轮之前就已完成同步，忽略即可。
     *
     * @param idToPath 基线反查表：remoteId → relPath（基线的 remoteId 为空的条目不参与）
     */
    internal fun remoteDeletionTombs(
        items: List<com.example.yumoflatimagemanager.graph.DriveItemDto>,
        idToPath: Map<String, String>
    ): List<Tomb> {
        val result = ArrayList<Tomb>()
        for (item in items) {
            if (item.deleted == null) continue
            val id = item.id ?: continue
            val relPath = idToPath[id] ?: continue
            result.add(Tomb(relPath, id, Tomb.ORIGIN_REMOTE, System.currentTimeMillis()))
        }
        return result
    }

    /** 单个计划项的执行结果。 */
    private enum class ItemOutcome { OK, SKIPPED, FAILED }

    /**
     * 执行单个计划项。OK 时把基线变更写入 [baselineUpdates]（并发安全），**不直接改** [stateFile]，
     * 由调用方在全部 worker 结束后单线程 merge——避免多 worker 并发改同一 Map 丢更新/CME。
     */
    private suspend fun executeItem(
        token: String,
        item: SyncPlanItem,
        stateFile: SyncStateFile,
        updateToken: (String) -> Unit,
        baselineUpdates: MutableMap<String, BaselineEntry?>,
        accountId: String? = null
    ): ItemOutcome {
        val localFile = UploadTargets.localFileFor(item.relPath)
        return when (item.action) {
            SyncAction.UPLOAD -> doUpload(token, item, localFile, baselineUpdates, updateToken, accountId)
            SyncAction.DOWNLOAD -> if (localFile != null && (item.relPath == UploadTargets.SHARED_PRIVACY_PATH ||
                    item.relPath == UploadTargets.ALBUM_SETTINGS_PATH)) {
                // 网络等待期间本机仍可更改标记，不能把下载流直接覆盖到正在发布的文件。
                localFile.parentFile?.mkdirs()
                val temp = File.createTempFile(".config-", ".tmp", localFile.parentFile)
                try {
                    doDownload(token, item, temp, baselineUpdates, updateToken, accountId)
                } finally {
                    temp.delete()
                }
            } else doDownload(token, item, localFile, baselineUpdates, updateToken, accountId)
            SyncAction.DELETE_REMOTE -> doDeleteRemote(token, item, baselineUpdates, updateToken, accountId)
            SyncAction.DELETE_LOCAL -> {
                // 规划→执行之间文件可能已被改写（用户刚新建同名文件、标签 id 复用）。
                // 与规划时的 size/mtime 快照比对，不一致就放弃删除——这是 ADR 0044 的最后一道闸。
                if (localFile != null && item.localSize >= 0 &&
                    (localFile.length() != item.localSize || localFile.lastModified() != item.localMtime)
                ) {
                    Log.w(TAG, "文件在规划后被改写，放弃删除：${item.relPath}")
                    return ItemOutcome.SKIPPED
                }
                val deleted = localFile?.delete() ?: true // 文件本就不在，视作已达成
                if (!deleted) {
                    Log.w(TAG, "删除本地失败：${item.relPath}")
                    return ItemOutcome.FAILED
                }
                // 删除落实：清掉这条云端删除证据，并清基线
                DeleteJournal.clear(item.relPath, Tomb.ORIGIN_REMOTE)
                baselineUpdates[item.relPath] = null
                ItemOutcome.OK
            }
        }
    }

    /** 上传本地文件到云端，成功后回写云端 mtime 并把最终状态写入基线。 */
    private suspend fun doUpload(
        token: String,
        item: SyncPlanItem,
        localFile: File?,
        baselineUpdates: MutableMap<String, BaselineEntry?>,
        updateToken: (String) -> Unit,
        accountId: String? = null
    ): ItemOutcome {
        if (localFile == null || !localFile.isFile) return ItemOutcome.FAILED
        // 正在写的文件跳过本轮，避免上传半截内容。用区间判断：mtime 在未来（时钟偏移/测试）
        // 时 age 为负，不落区间 → 照常处理，不会误判为"正在写"。
        val modified = localFile.lastModified()
        val originalSize = localFile.length()
        val age = System.currentTimeMillis() - modified
        val privacy = item.relPath == UploadTargets.SHARED_PRIVACY_PATH
        if (!privacy && age in 0 until RECENT_WRITE_GUARD_MS) {
            Log.d(TAG, "跳过正在写入的文件: ${item.relPath}")
            return ItemOutcome.SKIPPED
        }
        val bytes = try {
            when (item.relPath) {
                UploadTargets.SHARED_PRIVACY_PATH -> ConfigManager.privacyExportBytes() ?: return ItemOutcome.FAILED
                UploadTargets.ALBUM_SETTINGS_PATH -> ConfigManager.albumExportBytes() ?: return ItemOutcome.FAILED
                else -> localFile.readBytes()
            }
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
            val client = CloudDriveClients.forAccountWithToken(accountId, currentToken)
            when (val r = client.uploadFile(remotePath, bytes, ifMatch = item.remoteEtag)) {
                is CloudDriveResult.Ok -> {
                    // 回写 mtime：让云端时间 = 本地真实时间，冲突策略才可比
                    val id = r.value.id
                    if (id.isBlank()) return ItemOutcome.FAILED
                    val finalItem = when (val patched = client.patchFileTime(id, modifiedMillis = modified)) {
                        is CloudDriveResult.Ok -> patched.value
                        is CloudDriveResult.Err -> {
                            Log.w(TAG, "上传后回写时间失败 ${item.relPath}: ${patched.error.describe()}")
                            r.value
                        }
                    }
                    baselineUpdates[item.relPath] = BaselineEntry(
                        // 只确认上传的快照。传输期间发生的写入留给下一轮。
                        localSize = if (privacy && !bytes.contentEquals(ConfigManager.privacyExportBytes())) {
                            -1L
                        } else originalSize,
                        localMtime = modified,
                        remoteEtag = finalItem.eTag ?: "",
                        remoteId = id
                    )
                    return ItemOutcome.OK
                }
                is CloudDriveResult.Err -> {
                    if (r.error.httpCode() == 401 && !reauthed) {
                        reauthed = true
                        val fresh = if (accountId.isNullOrBlank()) {
                            MsalAuthManager.acquireTokenSilentSuspend()
                        } else {
                            CloudTokenSource.accessTokenOrNull(accountId)
                        }
                        if (fresh != null) { currentToken = fresh; updateToken(fresh); continue }
                        return ItemOutcome.FAILED
                    }
                    if (r.error.retryable && attempt < MAX_RETRIES) {
                        delay(RETRY_BASE_MS * (1L shl attempt)); attempt++; continue
                    }
                    Log.w(TAG, "上传失败 ${item.relPath}: ${r.error.describe()}")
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
        baselineUpdates: MutableMap<String, BaselineEntry?>,
        updateToken: (String) -> Unit,
        accountId: String? = null
    ): ItemOutcome {
        val id = item.remoteId ?: return ItemOutcome.FAILED
        val sink = localFile ?: return ItemOutcome.FAILED
        var attempt = 0
        var currentToken = token
        var reauthed = false
        while (true) {
            when (val r = GraphClientManager.downloadFile(currentToken, id, sink)) {
                is GraphResult.Ok -> {
                    if (item.relPath == UploadTargets.SHARED_PRIVACY_PATH ||
                        item.relPath == UploadTargets.ALBUM_SETTINGS_PATH) {
                        val merged = when (item.relPath) {
                            UploadTargets.ALBUM_SETTINGS_PATH -> ConfigManager.importAlbumSettings(sink, item.remoteMtime)
                            else -> ConfigManager.mergeSharedPrivacy(sink)
                        } ?: return ItemOutcome.FAILED
                        if (item.relPath == UploadTargets.SHARED_PRIVACY_PATH) {
                            com.example.yumoflatimagemanager.secure.SecureModeManager.onSharedPrivacyChanged(
                                com.example.yumoflatimagemanager.AppApplication.appContext
                            )
                        }
                        if (merged.size < 0) {
                            return doUpload(token = currentToken, item = item,
                                localFile = ConfigManager.getConfigFile(ConfigManager.FILE_NAME_SHARED_PRIVACY),
                                baselineUpdates = baselineUpdates, updateToken = updateToken, accountId = accountId)
                        }
                        baselineUpdates[item.relPath] = BaselineEntry(
                            merged.size, merged.mtime, item.remoteEtag.orEmpty(), id
                        )
                        return ItemOutcome.OK
                    }
                    // 把本地 mtime 设为云端时间，保证两端可比
                    if (item.remoteMtime > 0) sink.setLastModified(item.remoteMtime)
                    baselineUpdates[item.relPath] = BaselineEntry(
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
                        val fresh = if (accountId.isNullOrBlank()) {
                            MsalAuthManager.acquireTokenSilentSuspend()
                        } else {
                            CloudTokenSource.accessTokenOrNull(accountId)
                        }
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
        baselineUpdates: MutableMap<String, BaselineEntry?>,
        updateToken: (String) -> Unit,
        accountId: String? = null
    ): ItemOutcome {
        val id = item.remoteId ?: run {
            baselineUpdates[item.relPath] = null; return ItemOutcome.OK
        }
        var attempt = 0
        var currentToken = token
        var reauthed = false
        while (true) {
            val client = CloudDriveClients.forAccountWithToken(accountId, currentToken)
            when (val r = client.delete(id)) {
                is CloudDriveResult.Ok -> {
                    // 云端删除落实：清掉这条本地删除证据（否则会一直挂着，下轮重新判一次）
                    DeleteJournal.clear(item.relPath, Tomb.ORIGIN_LOCAL)
                    baselineUpdates[item.relPath] = null
                    return ItemOutcome.OK
                }
                is CloudDriveResult.Err -> {
                    if (r.error.httpCode() == 401 && !reauthed) {
                        reauthed = true
                        val fresh = if (accountId.isNullOrBlank()) {
                            MsalAuthManager.acquireTokenSilentSuspend()
                        } else {
                            CloudTokenSource.accessTokenOrNull(accountId)
                        }
                        if (fresh != null) { currentToken = fresh; updateToken(fresh); continue }
                        return ItemOutcome.FAILED
                    }
                    if (r.error.retryable && attempt < MAX_RETRIES) {
                        delay(RETRY_BASE_MS * (1L shl attempt)); attempt++; continue
                    }
                    Log.w(TAG, "删除云端失败 ${item.relPath}: ${r.error.describe()}")
                    return ItemOutcome.FAILED
                }
            }
        }
    }

    /**
     * 列全云端 5 个目标目录，返回 相对路径 → RemoteFile。任一目录失败返回 null。
     *
     * 5 个目录互不依赖，并行列举（原先串行 5 次 GET）；合并时按 key 写入，与列举顺序无关。
     */
    private suspend fun listRemoteAll(token: String): Map<String, RemoteFile>? {
        val perDir = UploadTargets.all.mapConcurrent(SyncConcurrency.LIST_PREFETCH) { target ->
            val remoteDir = "${UploadTargets.REMOTE_ROOT}/${target.dirName}"
            when (val r = GraphClientManager.listChildren(token, remoteDir)) {
                is GraphResult.Ok -> target to r.value
                is GraphResult.Err -> {
                    Log.w(TAG, "列举云端目录失败 $remoteDir: ${r.message}")
                    null
                }
            }
        }
        if (perDir.any { it == null }) return null
        val result = LinkedHashMap<String, RemoteFile>()
        for (pair in perDir) {
            val (target, items) = pair ?: continue
            for (item in items) {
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
        return result
    }

    private suspend fun ensureRemoteDirs(token: String, accountId: String?): Boolean {
        val client = CloudDriveClients.forAccountWithToken(accountId, token)
        if (client.ensureFolder("", UploadTargets.REMOTE_ROOT) is CloudDriveResult.Err) {
            return false
        }
        // 5 个子目录互不依赖，并行创建（幂等；409=已存在视为就绪）。
        val results = UploadTargets.all.mapConcurrent(SyncConcurrency.LIST_PREFETCH) { target ->
            target.dirName to client.ensureFolder(UploadTargets.REMOTE_ROOT, target.dirName)
        }
        for ((dirName, r) in results) {
            if (r is CloudDriveResult.Err) {
                Log.w(TAG, "建云端子目录失败 $dirName")
                return false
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
