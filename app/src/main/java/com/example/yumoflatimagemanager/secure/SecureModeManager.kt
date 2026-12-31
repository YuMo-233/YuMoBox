package com.example.yumoflatimagemanager.secure

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SecurityConfig
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import com.example.yumoflatimagemanager.media.MediaReceiver
import com.example.yumoflatimagemanager.permissions.PermissionsManager
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 开关意图与文件落位分开管理。只在相册本机发生变更时持有它自己的位置锁。 */
object SecureModeManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val processing = MutableStateFlow(false)
    internal val processingState = processing.asStateFlow()
    private val desired = MutableStateFlow<Boolean?>(null)
    internal val requestedState = desired.asStateFlow()
    private val revision = AtomicLong()
    private val worker = Mutex()
    private val submission = Any()
    private val locks = ConcurrentHashMap<String, Any>()
    private val moving = ConcurrentHashMap.newKeySet<String>()
    private val results = MutableStateFlow<List<Review>>(emptyList())
    internal val pendingReviews = results.asStateFlow()
    private val reviewing = MutableStateFlow(false)
    internal val reviewOpen = reviewing.asStateFlow()
    internal fun requestReview() { reviewing.value = true }
    internal fun dismissReview() { reviewing.value = false }
    private val hideDuringReview = ConcurrentHashMap.newKeySet<String>()
    internal data class Review(
        val id: String, val reason: String, val legacy: File? = null, val remote: Boolean = false,
        val choices: List<File> = emptyList()
    )
    @Volatile internal var lastRenamed = 0
        private set

    fun <T> withAlbumLock(albumId: String, block: () -> T): T =
        synchronized(locks.computeIfAbsent(albumId) { Any() }, block)
    fun isTransitioning(albumId: String) = albumId in moving
    fun isProcessing() = processing.value
    fun isSecureModeEnabled(context: Context) = desired.value ?: ConfigManager.readSecurityConfig().isSecureModeEnabled
    fun getPrivateAlbumIds(context: Context): List<String> = ConfigManager.readSecurityConfig().privateAlbumIds

    private fun editConfig(change: (SecurityConfig) -> SecurityConfig) = ConfigManager.updateSecurityConfig(change)

    fun needsLocationReview(albumId: String): Boolean {
        val dir = LocalAlbumKey.directory(albumId) ?: return false
        return dir.name in ConfigManager.readSecurityConfig().privateAlbumIds
    }

    fun savePrivateAlbumIds(context: Context, albumIds: List<String>) {
        requireSafe(editConfig { it.copy(privateAlbumIds = albumIds.distinct(),
            pendingPublicAlbumIds = it.pendingPublicAlbumIds.intersect(albumIds.toSet()).toList()) }, "私密名单保存失败")
    }

    fun addPrivateAlbum(context: Context, albumId: String) {
        requireSafe(editConfig { it.copy(privateAlbumIds = (it.privateAlbumIds + albumId).distinct()) }, "私密名单保存失败")
    }

    fun removePrivateAlbum(context: Context, albumId: String) {
        requireSafe(editConfig { it.copy(privateAlbumIds = it.privateAlbumIds - albumId,
            pendingPublicAlbumIds = it.pendingPublicAlbumIds - albumId) }, "私密名单保存失败")
        hideDuringReview.remove(albumId)
    }


    private class PrivacyOverride(val isPrivate: Boolean, val owner: Long)
    private val privacyOverrides = java.util.concurrent.ConcurrentHashMap<String, PrivacyOverride>()
    private val privacyOwnerSeq = java.util.concurrent.atomic.AtomicLong(0)

    /** 开一批乐观覆盖，返回批次 token；同一批次的 mark/clear 必须传同一个 token */
    fun beginPrivacyOverrideBatch(): Long = privacyOwnerSeq.incrementAndGet()

    /** 乐观预置若干相册的私密状态（**不动磁盘配置**） */
    fun markPrivacyPending(albumIds: Collection<String>, isPrivate: Boolean, owner: Long) {
        albumIds.forEach { privacyOverrides[it] = PrivacyOverride(isPrivate, owner) }
    }

    /** 撤销本批次的乐观状态：只撤 owner 匹配的，之后一律以磁盘配置为准 */
    fun clearPrivacyPending(albumIds: Collection<String>, owner: Long) {
        albumIds.forEach { id ->
            privacyOverrides.computeIfPresent(id) { _, v -> if (v.owner == owner) null else v }
        }
    }


    fun isAlbumPrivate(context: Context, albumId: String): Boolean =
        privacyOverrides[albumId]?.isPrivate ?: (albumId in getPrivateAlbumIds(context))

    fun shouldHide(context: Context, albumId: String): Boolean {
        requireSafe(ConfigManager.isSecurityConfigReadable(), "无法读取私密名单，已暂停写入")
        if (albumId in hideDuringReview) return true
        val config = ConfigManager.readSecurityConfig()
        val oldName = LocalAlbumKey.directory(albumId)?.name
        requireSafe(oldName == null || oldName !in config.privateAlbumIds, "旧版私密相册等待确认位置")
        if (albumId in config.pendingPublicAlbumIds) return true
        val enabled = desired.value ?: config.isSecureModeEnabled
        // 取消私密的乐观界面状态不能抢先授权公开下载。
        return enabled && (albumId in config.privateAlbumIds || privacyOverrides[albumId]?.isPrivate == true)
    }

    fun publicAlbumDir(context: Context, albumId: String): File? = SecureLocations(context).original(albumId)
    fun markManaged(context: Context, dir: File) = SecureLocations(context).markManaged(dir)

    /** 首次下载创建空目录。绝不按同名接管别的相册。 */
    fun preparePublicAlbumDir(context: Context, albumId: String, displayName: String): File = withAlbumLock(albumId) {
        val registry = SecureLocations(context)
        registry.original(albumId)?.let { return@withAlbumLock it }
        requireSafe(displayName.isNotBlank() && displayName == File(displayName).name &&
            !displayName.startsWith('.') && !displayName.contains('\\'), "相册名不可用")
        val parent = File(Environment.getExternalStorageDirectory(), "Pictures")
        requireSafe((parent.realDirectory() || parent.mkdir()) && parent.canonicalFile == parent, "无法打开图片目录")
        for (index in 0..1000) {
            val name = if (index == 0) displayName else "$displayName ($index)"
            val folder = File(parent, name)
            if (folder.occupied() || File(parent, ".$name").occupied()) continue
            requireSafe(folder.mkdir(), "无法创建相册目录")
            registry.remember(albumId, folder)
            registry.markManaged(folder)
            return@withAlbumLock folder
        }
        throw IOException("没有可用的相册名")
    }

    fun resolvePrivateAlbumDir(context: Context, albumName: String): File {
        val registry = SecureLocations(context)
        val dir = runCatching { registry.original(albumName) }.getOrNull()
        if (dir != null) {
            val location = registry.registered(dir)
            if (location != null && location.ready()) return location.hidden
            val dot = File(dir.parentFile, ".${dir.name}")
            if (!dot.occupied()) return dot
            // 旧版只有相册名，未确认归属时禁止读取同名隐藏目录。
        }
        // 只读探测不能创建目录或把无法解析的用户输入当路径。
        return File(context.filesDir, ".unbound-private-album")
    }

    fun ensurePrivateAlbumDir(context: Context, albumName: String): File = withAlbumLock(albumName) {
        val registry = SecureLocations(context)
        val dir = registry.original(albumName) ?: throw IOException("请先绑定本机相册位置")
        registry.ensureHidden(dir)
    }

    private fun legacyCandidate(id: String, dot: File): Boolean {
        val flag = File(dot, ".nomedia")
        return !id.startsWith("cloud_") && LocalAlbumKey.directory(id) == null && dot.realDirectory() &&
            flag.isFile && flag.length() == 0L && flag.canonicalFile == flag
    }

    fun containsMediaFiles(folderPath: String) = File(folderPath).listFiles()?.any(DirectMedia::eligible) == true
    fun containsSubFolders(folderPath: String) = File(folderPath).listFiles()?.any { it.realDirectory() } == true
    fun loadAlbumTimestampsCache(folderPath: String) = SecureMediaTimes.load(File(folderPath))
    fun upsertAlbumTimestampCache(folderPath: String, fileName: String, ct: Long, mt: Long, crt: Long) =
        SecureMediaTimes.upsert(File(folderPath), fileName, Triple(ct, mt, crt))

    private class NeedsReview(val review: Review) : IOException(review.reason)

    private fun applyAlbum(
        context: Context, albumId: String, hide: Boolean, generation: Long,
        incoming: Boolean = false, legacyEnabled: Boolean = false, confirmed: Boolean = false,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): Int {
        val registry = SecureLocations(context)
        val dir = try {
            registry.original(albumId)
        } catch (e: IOException) {
            val candidates = registry.candidates(albumId)
            if (candidates.size > 1) throw NeedsReview(Review(albumId,
                "旧版只保存了相册名，请指定要保护的原位置。其他位置保持原样。", choices = candidates))
            throw e
        } ?: if (albumId.startsWith("cloud_")) return 0
            else throw IOException("找不到唯一的原位置，未更改文件")
        val id = LocalAlbumKey.idFor(dir)
        return withAlbumLock(id) {
            if (generation != revision.get()) return@withAlbumLock 0
            moving.add(id)
            try {
                val dot = File(dir.parentFile, ".${dir.name}")
                var entry = registry.registered(dir)
                // 旧版可能在改目录名后、保存开关前退出。仅剩隐藏目录时仍要先确认归属。
                if (entry == null && (legacyEnabled || !dir.occupied()) && legacyCandidate(albumId, dot)) {
                    if (!confirmed) {
                        throw NeedsReview(Review(albumId, "旧版没有记录目录归属。请确认这个隐藏位置确属原相册。", dot))
                    }
                    entry = registry.reserve(dir, adoptLegacy = true)
                    entry.initialize()
                    // 确认归属只允许处理本层，不代表原目录能由应用独占。
                }
                if (albumId != id && !albumId.startsWith("cloud_")) {
                    registry.remember(albumId, dir)
                    requireSafe(editConfig { config -> config.copy(privateAlbumIds = config.privateAlbumIds.map {
                        if (it == albumId) id else it
                    }.distinct()) }, "无法保存独立相册位置")
                }
                if (entry == null && !hide) {
                    requireSafe(dir.realDirectory(), "找不到可安全恢复的原目录")
                    return@withAlbumLock 0
                }
                val needsRecovery = registry.prefs.contains("moving:${dir.path}")
                if (incoming && !dir.occupied() && !needsRecovery && entry?.ready() == true) return@withAlbumLock 0
                val transfer = DirectMediaTransfer(context, entry ?: registry.reserve(dir),
                    current = { generation == revision.get() }, progress = onProgress)
                transfer.run(hide, incoming)
                transfer.renamed
            } finally {
                moving.remove(id)
            }
        }
    }

    /** 旧请求也会完成回调，只有最后一个请求可以结束进行中状态。 */
    fun toggleSecureModeAsync(context: Context, isEnabled: Boolean, onComplete: (Boolean) -> Unit) {
        submit(context, isEnabled) { ok, latest -> onComplete(ok && latest) }
    }

    /** 旧任务的回调可能晚于最后一次完成，不能用它刷新开关或覆盖结果提示。 */
    internal fun toggleFromUi(context: Context, enabled: Boolean, onComplete: (Boolean) -> Unit) {
        submit(context, enabled) { ok, latest -> if (latest) onComplete(ok) }
    }

    private fun submit(context: Context, isEnabled: Boolean, onComplete: (Boolean, Boolean) -> Unit) {
        val app = context.applicationContext ?: context
        val ticket = synchronized(submission) {
            desired.value = isEnabled
            processing.value = true
            revision.incrementAndGet()
        }
        scope.launch {
            var success = false
            try {
                worker.withLock {
                    if (revision.get() != ticket) return@withLock
                    requireSafe(PermissionsManager.hasRequiredPermissions(app), "需要读取和管理媒体的权限")
                    val prefs = SecureLocations(app).prefs
                    val previous = ConfigManager.readSecurityConfig()
                    // 开关先持久化，未完成项由下次前台恢复。
                    requireSafe(prefs.edit().putBoolean("unfinished", true).putBoolean("target", isEnabled)
                        .putBoolean("legacyEnabled", previous.isSecureModeEnabled || prefs.getBoolean("legacyEnabled", false)).commit(),
                        "无法记录目标状态")
                    requireSafe(editConfig { it.copy(isSecureModeEnabled = isEnabled) }, "开关设置保存失败")
                    val ids = getPrivateAlbumIds(app).distinct()
                    val pending = mutableListOf<Review>()
                    var renamed = 0
                    for ((index, id) in ids.withIndex()) {
                        if (ticket != revision.get()) return@withLock
                        try {
                            val state = ConfigManager.readSecurityConfig()
                            if (id !in state.privateAlbumIds) continue
                            if (!isEnabled && id in state.pendingPublicAlbumIds) {
                                throw NeedsReview(Review(id, "其他设备已取消私密，本机仍保持隐藏", remote = true))
                            }
                            renamed += applyAlbum(app, id, isEnabled, ticket,
                                legacyEnabled = prefs.getBoolean("legacyEnabled", false)) { done, total ->
                                if (ticket == revision.get() && total > 0) {
                                    val action = if (isEnabled) "正在隐藏" else "正在恢复"
                                    AppMessageBus.showProgress("$action ${index + 1}/${ids.size} 本 · $done/$total 项",
                                        (index + done.toFloat() / total) / ids.size)
                                }
                            }
                            hideDuringReview.remove(id)
                        } catch (e: Exception) {
                            hideDuringReview.add(id)
                            pending.add((e as? NeedsReview)?.review ?: Review(id, e.message ?: "切换未完成"))
                        }
                    }
                    if (ticket != revision.get()) return@withLock
                    results.value = pending.sortedByDescending { it.remote || it.legacy != null || it.choices.isNotEmpty() }
                    reviewing.value = pending.isNotEmpty()
                    lastRenamed = renamed
                    if (pending.isEmpty()) {
                        requireSafe(prefs.edit().remove("unfinished").remove("legacyEnabled").commit(), "无法保存切换结果")
                        success = true
                    }
                    setWatcher(app, isEnabled)
                }
            } catch (e: Exception) {
                if (ticket == revision.get()) results.value = listOf(Review("安全模式", e.message ?: "切换失败"))
                if (ticket == revision.get()) requestReview()
            } finally {
                withContext(Dispatchers.Main) {
                    val latest = synchronized(submission) {
                        (ticket == revision.get()).also { if (it) {
                            desired.value = null
                            processing.value = false
                        } }
                    }
                    onComplete(success, latest)
                }
            }
        }
    }

    fun toggleSecureMode(context: Context, isEnabled: Boolean): Boolean {
        toggleSecureModeAsync(context, isEnabled) {}
        return true
    }

    internal suspend fun confirmReview(context: Context, review: Review, chosen: File? = null): Boolean = withContext(Dispatchers.IO) {
        worker.withLock {
            if (review !in results.value || isProcessing()) return@withLock false
            try {
                val latest = ConfigManager.readSecurityConfig()
                requireSafe(ConfigManager.isSecurityConfigReadable() && review.id in latest.privateAlbumIds, "名单已更改")
                if (review.remote && review.id !in latest.pendingPublicAlbumIds) return@withLock false
                if (review.choices.isNotEmpty()) {
                    val registry = SecureLocations(context)
                    if (chosen == null || chosen !in review.choices || chosen !in registry.candidates(review.id)) return@withLock false
                    registry.remember(review.id, chosen)
                    if (registry.original(review.id) != chosen) return@withLock false
                } else if (review.legacy != null) {
                    val original = publicAlbumDir(context, review.id) ?: return@withLock false
                    if (File(original.parentFile, ".${original.name}") != review.legacy ||
                        !legacyCandidate(review.id, review.legacy)) return@withLock false
                } else if (!review.remote) return@withLock false
                val ticket = revision.get()
                applyAlbum(context, review.id, !review.remote && isSecureModeEnabled(context), ticket,
                    legacyEnabled = true, confirmed = review.legacy != null)
                if (ticket != revision.get()) return@withLock false
                if (review.remote) removePrivateAlbum(context, review.id)
                hideDuringReview.remove(review.id)
                results.value = results.value - review
                if (results.value.isEmpty()) {
                    requireSafe(SecureLocations(context).prefs.edit().remove("unfinished").remove("legacyEnabled").commit(),
                        "无法保存处理结果")
                    dismissReview()
                }
                true
            } catch (e: NeedsReview) {
                results.value = listOf(e.review) + (results.value - review)
                false
            } catch (_: Exception) { false }
        }
    }

    /** 单册设置和全局切换串行确认意图，失败时不清空保护名单。 */
    suspend fun setAlbumPrivate(context: Context, albumId: String, hide: Boolean): Boolean = withContext(Dispatchers.IO) {
        worker.withLock {
            try {
                val ticket = revision.get()
                if (hide) addPrivateAlbum(context, albumId)
                val enabled = isSecureModeEnabled(context)
                if (!hide || enabled) {
                    applyAlbum(context, albumId, hide, ticket, legacyEnabled = enabled)
                }
                if (ticket != revision.get()) return@withLock false
                if (!hide) removePrivateAlbum(context, albumId)
                results.value = results.value.filterNot { it.id == albumId }
                setWatcher(context.applicationContext ?: context, enabled)
                true
            } catch (e: Exception) {
                results.value = results.value.filterNot { it.id == albumId } +
                    ((e as? NeedsReview)?.review ?: Review(albumId, e.message ?: "操作未完成"))
                requestReview()
                false
            }
        }
    }

    suspend fun makeAlbumPrivate(context: Context, albumPath: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { applyAlbum(context, LocalAlbumKey.idFor(File(albumPath)), true, revision.get()) }.isSuccess
    }

    suspend fun makeAlbumPublic(context: Context, albumPath: String): Boolean = withContext(Dispatchers.IO) {
        val path = File(albumPath)
        val original = if (path.name.startsWith('.')) File(path.parentFile, path.name.drop(1)) else path
        runCatching { applyAlbum(context, LocalAlbumKey.idFor(original), false, revision.get()) }.isSuccess
    }

    private var watcher: Job? = null
    private var queued: Job? = null
    @Volatile private var watchedContext: Context? = null
    private val mediaListener = object : MediaReceiver.Companion.MediaChangeListener {
        override fun onMediaChanged() { watchedContext?.let(::requestAssimilation) }
    }

    @Synchronized
    private fun setWatcher(context: Context, enabled: Boolean) {
        if (!enabled || watchedContext !== context) {
            watcher?.cancel()
            watcher = null
            queued?.cancel()
            watchedContext = null
            MediaReceiver.unregisterListener(mediaListener)
        }
        if (!enabled || watcher?.isActive == true) return
        watchedContext = context
        MediaReceiver.registerListener(mediaListener)
        watcher = scope.launch {
            while (isActive) {
                delay(10 * 60 * 1000L)
                requestAssimilation(context)
            }
        }
    }

    fun onMediaChanged(context: Context) {
        if (watchedContext != null && !isProcessing()) requestAssimilation(context)
    }

    /** 共享标记合并后及时处理新选择。其他设备的取消操作仅提出本机确认。 */
    internal fun onSharedPrivacyChanged(context: Context) {
        val app = context.applicationContext ?: context
        scope.launch {
            worker.withLock {
                val config = ConfigManager.readSecurityConfig()
                val pending = config.pendingPublicAlbumIds.toSet()
                val others = results.value.filterNot { it.remote || it.id in pending }
                results.value = pending.map { Review(it, "其他设备已取消私密，本机仍保持隐藏", remote = true) } + others
                if (pending.isNotEmpty()) requestReview()
                if (config.isSecureModeEnabled && PermissionsManager.hasRequiredPermissions(app)) {
                    setWatcher(app, true)
                    requestAssimilation(app)
                }
            }
        }
    }

    @Synchronized
    fun requestAssimilation(context: Context) {
        if (queued?.isActive == true) return
        val app = context.applicationContext ?: context
        queued = scope.launch {
            delay(600)
            assimilateNow(app)
        }
    }

    internal suspend fun assimilateNow(context: Context) = withContext(Dispatchers.IO) {
        worker.withLock {
            if (isProcessing() || !isSecureModeEnabled(context)) return@withLock
            val generation = revision.get()
            var conflicts = 0
            val failures = mutableListOf<Review>()
            for (id in getPrivateAlbumIds(context).distinct()) {
                if (revision.get() != generation) return@withLock
                try {
                    conflicts += applyAlbum(context, id, true, generation, incoming = true, legacyEnabled = true)
                } catch (e: Exception) {
                    failures.add((e as? NeedsReview)?.review ?: Review(id, e.message ?: "同化未完成"))
                }
            }
            if (failures.isNotEmpty()) {
                results.value = (results.value + failures).distinctBy { it.id }
                AppMessageBus.show("${failures.size} 本相册有内容尚未隐藏，请检查安全模式")
            } else if (conflicts > 0) AppMessageBus.show("已保留同名照片，$conflicts 项新文件加了序号")
        }
    }

    fun onForeground(context: Context) {
        val app = context.applicationContext ?: context
        scope.launch {
            if (isProcessing() || !PermissionsManager.hasRequiredPermissions(app)) return@launch
            val prefs = SecureLocations(app).prefs
            if (prefs.getBoolean("unfinished", false) && results.value.isEmpty()) {
                synchronized(submission) {
                    if (!isProcessing()) toggleFromUi(app, prefs.getBoolean("target", true)) { ok ->
                        AppMessageBus.show(if (ok) "已完成中断的相册切换" else "部分相册待处理，请检查安全模式")
                    }
                }
            } else if (ConfigManager.readSecurityConfig().pendingPublicAlbumIds.isNotEmpty() && results.value.isEmpty()) {
                onSharedPrivacyChanged(app)
            } else if (isSecureModeEnabled(app)) {
                setWatcher(app, true)
                requestAssimilation(app)
            }
        }
    }

    /** 同一目录始终只有一次扫描待提交。反向切换把尚未提交的路径交给最新任务。 */
    private val scans = mutableMapOf<File, LinkedHashSet<String>>()
    internal fun refreshPaths(context: Context, dir: File, names: List<String>) {
        val app = context.applicationContext ?: context
        val work = linkedSetOf<String>()
        synchronized(scans) {
            scans.put(dir, work)?.let(work::addAll)
            work.addAll(names)
        }
        scope.schedulePublicAlbumScan(dir, { synchronized(scans) { scans[dir] === work } },
            changed = synchronized(scans) { work.toList() }) { paths ->
            MediaScannerConnection.scanFile(app, paths, null, null)
            synchronized(scans) { paths.forEach { work.remove(File(it).name) } }
        }.invokeOnCompletion {
            synchronized(scans) { if (scans[dir] === work) scans.remove(dir) }
        }
    }
}
