package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.CloudAlbumBinding
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapUploadRecorder
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import java.io.File

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.sync.SyncConcurrency
import com.example.yumoflatimagemanager.sync.forEachConcurrent
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 把本地相册**接入**云端（阶段二 P2a）：建 `{ROOT}/album/<相册名>/`，把相册内图片上传，
 * 并把每张图的**拍摄时间**写入云端 `fileSystemInfo.createdDateTime`（保序——下载回本地才能复原顺序）。
 *
 * 续传需要已登记的云端 ID 和版本，同名文件不自动认领。
 */
class MediaCloudUploader(
    private val context: Context,
    private val scope: CoroutineScope,
    /** 标签仓库（cloudId 槽登记经它读写，业务层不直连 TagFileManager，见 ADR 0039）。 */
    private val tagRepo: com.example.yumoflatimagemanager.data.repo.TagRepository
) {

    /**
     * 正在接入的相册键（`cloudDriveId ?: name`）。**按相册维度**互斥，而不是全局单值：
     * 旧实现是全局 `AtomicBoolean`，导致给甲相册接入时，乙相册的按钮也被判"在接入"而变灰、
     * 并显示甲的进度（真机实测缺陷）。同一相册重复接入仍被拒（避免并发抢同名文件 → 409）。
     */
    private val inProgressKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * 接入进行中状态（可观察）：相册键 → 进度。空 Map = 全空闲。
     * UI 只对「选中的相册」与这里的 key 求交集决定是否变灰/显示哪个相册的进度（见 CloudBusyState）。
     */
    private val _attachProgress = kotlinx.coroutines.flow.MutableStateFlow<Map<String, AttachProgress>>(emptyMap())
    val attachProgress: kotlinx.coroutines.flow.StateFlow<Map<String, AttachProgress>> = _attachProgress

    /**
     * 正在跑的接入 Job：相册名 → Job。用于"取消接入"（打断上传）。
     * 此前 launch 的返回值被丢弃 → 没有任何手段叫停上传（真机 bug：接入中只能干等）。
     */
    private val attachJobs = ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    /**
     * 取消若干相册的接入上传。已上传的**保留**（可续传）；已落盘的进度标为 PAUSED。
     * @return 取消到的 Job 列表（调用方可 joinAll 等收尾）
     */
    fun cancelAttach(albumNames: Collection<String>): List<kotlinx.coroutines.Job> {
        val jobs = albumNames.mapNotNull { name ->
            attachJobs.remove(name)?.also { it.cancel() }
        }
        return jobs
    }

    /**
     * 接入若干本地相册（上传其全部图片）。
     * @param albums 相册名 → 其本地图片列表
     * @param onDone 完成后回调（刷新云清单/UI）
     */
    fun attachAlbums(
        albums: Map<String, List<ImageItem>>,
        preferredAccountId: String? = null,
        onDone: () -> Unit,
    ) {
        if (albums.isEmpty()) return
        // 按相册去重：只接管「当前没在接入」的相册；全被占用才算重复点击。
        val fresh = albums.filterKeys { inProgressKeys.add(it) }
        if (fresh.isEmpty()) {
            AppMessageBus.show("正在接入中，请稍候…")
            return
        }
        val ackdKeys = fresh.keys.toList()
        val total = fresh.values.sumOf { it.size }
        Log.i(TAG, "接入开始：${fresh.size} 个相册，共 $total 张（跳过已在接入的 ${albums.size - fresh.size} 个）")
        // 操作链 token：本条「正在接入…」与本次接入的结果提示共享（每批唯一）。
        val opToken = "attach:" + fresh.keys.sorted().hashCode().toUInt().toString(16) + "@" +
            System.nanoTime().toString(16)
        // 私密相册接入 = 明文上云（用户已决策，放宽 UploadTargets 的"绝不传私密"红线），明告。
        val snapshot = CloudTransferGuard.snapshot()
        val hasPrivate = fresh.keys.any { SecureModeManager.isAlbumPrivate(context, it) }
        // 即时反馈：让用户知道已开始（缺此反馈是重复点击的诱因）。私密提示**并入同一句**，
        // 不能先发"正在接入"再发"私密…"——单条提示新覆盖旧，会把"开始了"这条顶掉（用户看不到）。
        AppMessageBus.showIndeterminate(
            "正在接入 ${fresh.size} 个相册（共 $total 张）…" +
                if (hasPrivate) "（注意：私密相册将以明文上传，云盘客户端可见）" else "",
            opToken = opToken
        )
        // 媒体活动：设置页进度条据此显示"接入 X/Y"（按相册名逐路登记，各相册独立互不覆盖）。
        fresh.keys.forEach { name ->
            MediaActivityTracker.begin("attach_$name", MediaActivityTracker.Kind.ATTACH, fresh.getValue(name).size)
        }
        // 按相册归属账号路由（Item 377 阶段 2b）：每本相册用自己的账号取令牌/写分片，不读全局默认账号。
        val accountByAlbum: Map<String, String?> = fresh.keys.associateWith { id ->
            preferredAccountId ?: CloudAlbumBindings.find(id)?.accountId
                ?: CloudAccountRouting.defaultOneDriveAccountId(context)
        }
        // 先建 LAZY Job、按相册登记，再统一 start：保证 cancelAttach 一定能找到 Job（哪怕刚启动还没跑）。
        lateinit var job: kotlinx.coroutines.Job
        job = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
          var gateHeld = false
          try {
            // **上传通道互斥**：拿不到说明同步 reconcile 正在传（罕见），挂起等它收尾再传，避免同文件双会话 409。
            MediaUploadGate.acquire()
            gateHeld = true
            // **最先落盘"接入中"**（任何网络调用之前）：这样任何时刻被杀/取消都留得下"未完成"记录，
            // 重启显示"继续接入"。放前面正是为了防止"取消发生在建目录/拿 token 阶段 → 完全无痕"。
            fresh.keys.forEach { name ->
                com.example.yumoflatimagemanager.data.ConfigManager.markAttachUploading(
                    name, fresh.getValue(name).size, 0, accountByAlbum[name]
                )
            }
            val uploaded = AtomicInteger(0)
            val skipped = AtomicInteger(0)
            val failed = AtomicInteger(0)
            val patchFailed = AtomicInteger(0)
            // 按相册的进度（互不覆盖）：每个相册自己 done/total，UI 只读选中相册那一条。
            val processedByAlbum = ConcurrentHashMap<String, AtomicInteger>()
            val totalByAlbum = fresh.mapValues { it.value.size }
            fresh.keys.forEach { processedByAlbum[it] = AtomicInteger(0) }
            publishProgress(processedByAlbum, totalByAlbum)

            for ((albumId, images) in fresh) {
                currentCoroutineContext().ensureActive()
                val account = accountByAlbum[albumId]
                if (account == null || CloudTokenSource.accessTokenOrNull(account) == null) {
                    failed.addAndGet(images.size.coerceAtLeast(1))
                    ConfigManager.pauseAttach(albumId, 0, account)
                    continue
                }
                val client = CloudDriveClients.forAccount(account, context)
                val binding = resolveDestination(client, account, albumId)
                if (binding == null) {
                    failed.addAndGet(images.size.coerceAtLeast(1))
                    ConfigManager.pauseAttach(albumId, 0, account)
                    continue
                }
                val before = failed.get()
                val links = ConcurrentHashMap<String, String>()
                val names = images.groupingBy { it.name }.eachCount()
                images.forEachConcurrent(SyncConcurrency.MEDIA_UPLOAD) { img ->
                    currentCoroutineContext().ensureActive()
                    val file = File(CloudTagLinker.pathKeyOf(context, img.uri.toString()))
                    val known = CloudReplicaVersions.remoteIdFor(account, binding.driveId, file)
                    when {
                        img.isCloudOnly -> skipped.incrementAndGet()
                        img.albumId != albumId || names[img.name] != 1 -> failed.incrementAndGet()
                        known != null -> {
                            val item = (client.itemById(known) as? CloudDriveResult.Ok)?.value
                            if (item != null && item.parentId == binding.driveId && !item.deleted &&
                                CloudReplicaVersions.matches(account, binding.driveId, known, item.versionKey(), file)) {
                                skipped.incrementAndGet()
                            } else failed.incrementAndGet()
                        }
                        else -> {
                            val receipt = BoundCloudUpload.send(context, client, binding, img, snapshot)
                            if (receipt == null) failed.incrementAndGet()
                            else {
                                if (!receipt.timePatched) patchFailed.incrementAndGet()
                                links[receipt.file.path] = receipt.id
                                uploaded.incrementAndGet()
                            }
                        }
                    }
                    bumpProgress(albumId, processedByAlbum, totalByAlbum, account)
                }
                if (CloudAlbumBindings.find(albumId) == binding) {
                    val checked = links.filter { (path, id) ->
                        CloudTransferGuard.isCurrent(account, id, snapshot) &&
                            !CloudRemovalLedger.isDeleting(account, binding.driveId, id) &&
                            CloudReplicaVersions.sameFile(account, binding.driveId, id, File(path))
                    }
                    CloudTagLinker.linkByPathKeys(context, checked, tagRepo, account)
                    checked.forEach { (path, id) ->
                        CloudHashMapUploadRecorder.enqueueFileHash(context, account, id, File(path))
                    }
                    if (before == failed.get()) ConfigManager.clearAttach(albumId, account)
                    else ConfigManager.pauseAttach(albumId, images.size - (failed.get() - before), account)
                } else {
                    failed.incrementAndGet()
                    ConfigManager.pauseAttach(albumId, 0, account)
                }
            }

            withContext(Dispatchers.Main) {
                val pf = patchFailed.get()
                val msg = buildString {
                    append("接入完成：上传 ${uploaded.get()}，跳过 ${skipped.get()}，失败 ${failed.get()}")
                    if (pf > 0) append("，拍摄时间回写失败 $pf（排序可能受影响）")
                }
                // 全成功（无失败、无跳过）才带 token；有告警必弹，不受抑制影响。
                AppMessageBus.show(msg, opToken = if (failed.get() == 0 && skipped.get() == 0) opToken else null)
                onDone()
            }
          } catch (e: CancellationException) {
            // 取消/中断：已上传的保留，进度标 PAUSED（可续传）。不发提示、不回调 onDone——
            // 由编排层 join 后统一收尾（取消态里发提示/切主线程会立即再抛异常）。
            Log.i(TAG, "接入被取消：$ackdKeys（已上传的保留，可续传）")
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                ackdKeys.forEach { name ->
                    val done = _attachProgress.value[name]?.done ?: 0
                    val r = runCatching { com.example.yumoflatimagemanager.data.ConfigManager.pauseAttach(name, done, accountByAlbum[name]) }
                    Log.i(TAG, "取消落盘 pauseAttach($name, $done) -> ${r.getOrNull()} (err=${r.exceptionOrNull()?.message})")
                }
            }
            throw e
          } catch (e: Exception) {
            Log.e(TAG, "接入异常", e)
            // 异常中断同样标 PAUSED（保留已完成部分，可续传）。
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                ackdKeys.forEach { name ->
                    val done = _attachProgress.value[name]?.done ?: 0
                    runCatching { com.example.yumoflatimagemanager.data.ConfigManager.pauseAttach(name, done, accountByAlbum[name]) }
                }
            }
            withContext(Dispatchers.Main) {
                AppMessageBus.show("接入失败：${e.message}")
                onDone()
            }
          } finally {
            // 无论成功/失败/取消都释放本批的防重入键并清掉这些相册的进度，否则控件会永久处于"接入中"
            inProgressKeys.removeAll(ackdKeys.toSet())
            _attachProgress.update { it - ackdKeys.toSet() }
            // 只移除"还是本 Job"的登记，避免误删同名相册的新一轮接入。
            ackdKeys.forEach { attachJobs.remove(it, job) }
            // 媒体活动收尾：不 finish 进度条会永久停在"接入中"。
            ackdKeys.forEach { MediaActivityTracker.finish("attach_$it") }
            // 释放上传通道（仅当确实拿到了；acquire 挂起中被取消时没拿到，不能误释放）。
            if (gateHeld) MediaUploadGate.release()
          }
        }
        // 先登记 Job 再启动，保证取消按钮一出现就能命中。
        ackdKeys.forEach { attachJobs[it] = job }
        job.start()
    }

    /** 续传只沿用已确认的目录 ID。创建冲突时另取序号，绝不接管同名目录。 */
    private suspend fun resolveDestination(
        client: CloudDriveClient, account: String, albumId: String
    ): CloudAlbumBinding? {
        val local = LocalAlbumKey.directory(albumId) ?: return null
        val existing = CloudAlbumBindings.find(albumId)
        if (existing != null) {
            if (existing.accountId != account || existing.localAlbumId != albumId) return null
            val folder = (client.itemById(existing.driveId) as? CloudDriveResult.Ok)?.value ?: return null
            return existing.takeIf { folder.id == it.driveId && !folder.deleted && folder.isFolder }
        }
        if (!isSafeCloudComponent(local.name)) return null
        if (client.ensureFolder("", SyncRoot.ROOT_NAME) is CloudDriveResult.Err ||
            client.ensureFolder(SyncRoot.ROOT_NAME, "album") is CloudDriveResult.Err) return null
        val drive = createDistinctAlbum(client, local.name) ?: return null
        if (!CloudAlbumBindings.bind(account, drive, albumId)) return null
        return CloudAlbumBindings.find(albumId)?.takeIf { it.accountId == account && it.driveId == drive }
    }

    /** 把当前各相册进度快照推给 UI（整表覆盖，天然互不干扰）。 */
    private fun publishProgress(processed: Map<String, AtomicInteger>, totals: Map<String, Int>) {
        val snapshot = processed.mapValues { (key, done) ->
            AttachProgress(done = done.get(), total = totals[key] ?: 0)
        }
        _attachProgress.update { cur -> cur + snapshot }
        syncActivityProgress()
    }

    /** 推进某个相册的已处理数并发布（只影响该相册那一条，不覆盖别的相册）。并行下计数用 AtomicInteger。 */
    private fun bumpProgress(
        albumName: String,
        processed: ConcurrentHashMap<String, AtomicInteger>,
        totals: Map<String, Int>,
        accountId: String? = null
    ) {
        val done = processed[albumName]?.incrementAndGet() ?: 0
        // 只更新这一条（CAS），不重建整表——并行下避免互相覆盖其它相册的进度。
        _attachProgress.update { cur -> cur + (albumName to AttachProgress(done, totals[albumName] ?: 0)) }
        syncActivityProgress()
        // 限流落盘进度（每 20 张一次），供被杀重启后显示"继续接入 X/Y"。不逐张写，避免密集 IO → ANR。
        if (done % 20 == 0) {
            runCatching {
                com.example.yumoflatimagemanager.data.ConfigManager.updateAttachProgress(albumName, done, accountId)
            }
        }
    }

    /** 把接入进度投给媒体活动跟踪器（设置页进度条用）。按相册名逐路推进。 */
    private fun syncActivityProgress() {
        _attachProgress.value.forEach { (albumName, progress) ->
            MediaActivityTracker.progress("attach_$albumName", progress.done)
        }
    }

    // 传输（直读字节 / 临时文件 / 4MB 分片）已统一到 CloudMediaUploadCore.putImageBytes，
    // 原 readBytes/copyToTemp/tempFiles 一并移除。

    private companion object {
        const val TAG = "MediaCloudUploader"
    }
}

internal suspend fun createDistinctAlbum(client: CloudDriveClient, display: String): String? {
    if (!isSafeCloudComponent(display)) return null
    for (index in 0..100) {
        val name = if (index == 0) display else "$display ($index)"
        when (val created = client.createAlbum(name)) {
            is CloudDriveResult.Ok -> return created.value.takeIf { it.isNotBlank() }
            is CloudDriveResult.Err -> if (created.error.httpCode() != 409) return null
        }
    }
    return null
}
