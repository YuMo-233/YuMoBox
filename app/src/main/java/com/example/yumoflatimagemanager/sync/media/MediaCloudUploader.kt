package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 把本地相册**接入**云端（阶段二 P2a）：建 `{ROOT}/album/<相册名>/`，把相册内图片上传，
 * 并把每张图的**拍摄时间**写入云端 `fileSystemInfo.createdDateTime`（保序——下载回本地才能复原顺序）。
 *
 * 幂等：以"云端已有同名文件（按名匹配）"判定跳过，避免重复上传；单张失败不拖垮整册。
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
     * 接入若干本地相册（上传其全部图片）。
     * @param albums 相册名 → 其本地图片列表
     * @param onDone 完成后回调（刷新云清单/UI）
     */
    fun attachAlbums(albums: Map<String, List<ImageItem>>, onDone: () -> Unit) {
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
        // 即时反馈：让用户知道已开始（缺此反馈是重复点击的诱因）
        AppMessageBus.show("正在接入 ${fresh.size} 个相册（共 $total 张）…")
        // 私密相册接入 = 明文上云（用户已决策，放宽 UploadTargets 的"绝不传私密"红线），明告。
        val hasPrivate = fresh.keys.any { name ->
            com.example.yumoflatimagemanager.secure.SecureModeManager.getPrivateAlbumIds(context)
                .any { name == it || name == ".$it" || it == name.removePrefix(".") }
        }
        if (hasPrivate) {
            AppMessageBus.show("注意：私密相册将明文上传到 OneDrive（云端可读），不做加密")
        }
        scope.launch(Dispatchers.IO) {
          try {
            val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("请先登录 Microsoft 账户")
                }
                return@launch
            }
            GraphClientManager.ensureFolder(token, "", SyncRoot.ROOT_NAME)
            GraphClientManager.ensureFolder(token, SyncRoot.ROOT_NAME, "album")

            var uploaded = 0
            var skipped = 0
            var failed = 0
            var processed = 0
            // (上传成功的本地图, 其云端 remoteId)：循环后统一批量登记云图槽（避免逐张 IO → ANR）
            val linkPending = mutableListOf<Pair<ImageItem, String>>()
            // 按相册的进度（互不覆盖）：每个相册自己 done/total，UI 只读选中相册那一条。
            val processedByAlbum = HashMap<String, Int>()
            val totalByAlbum = fresh.mapValues { it.value.size }
            fresh.keys.forEach { processedByAlbum[it] = 0 }
            publishProgress(processedByAlbum, totalByAlbum)

            for ((albumName, images) in fresh) {
                val folderPath = "${SyncRoot.ROOT_NAME}/album/$albumName"
                GraphClientManager.ensureFolder(token, "${SyncRoot.ROOT_NAME}/album", albumName)
                // 云端已有文件名，用于跳过
                val existing = when (val r = GraphClientManager.listChildren(token, folderPath)) {
                    is GraphResult.Ok -> r.value.mapNotNull { it.name }.toMutableSet()
                    is GraphResult.Err -> mutableSetOf()
                }

                for (img in images) {
                    if (img.isCloudOnly) {
                        skipped++
                        bumpProgress(albumName, processedByAlbum, totalByAlbum)
                        continue
                    }
                    val name = img.name ?: "img_${img.id}.jpg"
                    if (name in existing) {
                        skipped++
                        bumpProgress(albumName, processedByAlbum, totalByAlbum)
                        continue
                    }

                    val remotePath = "$folderPath/$name"
                    val up = when {
                        // <4MB：直读字节走简单 PUT
                        img.size in 1..(4L * 1024 * 1024) && img.uri.scheme == "content" ->
                            readBytes(img)?.let { GraphClientManager.uploadSmallFile(token, remotePath, it) }
                        img.uri.scheme == "file" -> {
                            val f = img.uri.path?.let { File(it) }
                            if (f == null || !f.exists()) null
                            else if (f.length() <= 4L * 1024 * 1024)
                                GraphClientManager.uploadSmallFile(token, remotePath, f.readBytes())
                            else GraphClientManager.uploadLargeFile(token, remotePath, f)
                        }
                        // content:// 且 >4MB：先落临时文件再分片上传
                        else -> copyToTemp(img)?.let { GraphClientManager.uploadLargeFile(token, remotePath, it) }
                            ?.also { tempFiles.remove(img.id)?.delete() }
                    }
                    when (up) {
                        is GraphResult.Ok -> {
                            // 保序：把拍摄时间写进云端 createdDateTime
                            val id = up.value.id
                            if (id != null && img.captureTime > 0) {
                                GraphClientManager.patchItemFileSystem(
                                    token, id,
                                    createdDateTime = GraphClientManager.mtimeMillisToIso(img.captureTime)
                                )
                            }
                            // 上传成功的图登记 cloudId 槽，**延后到循环结束统一批量做**（见下方 linkPending）。
                            // 为什么不在每张后立刻登记：它会"读全部标签 + 每个标签写盘"，50 张逐张做
                            // 会形成 100+ 秒的密集 IO，把主线程挤爆 → ANR（真机实测：点接入后 5s 超时）。
                            if (id != null) {
                                linkPending.add(img to id)
                            }
                            existing.add(name)
                            uploaded++
                        }
                        is GraphResult.Err -> {
                            // 409 = 云端已有同名文件（并发/重试撞名），按"已存在→跳过"处理，不算失败。
                            // （与 ensureFolder 对 409 的口径一致；旧实现把它计入 failed，误导用户以为接入失败。）
                            if (up.code == 409) {
                                Log.i(TAG, "跳过（云端已存在）$remotePath")
                                existing.add(name)
                                skipped++
                            } else {
                                Log.w(TAG, "上传失败 $remotePath: ${up.code} ${up.message}")
                                failed++
                            }
                        }
                        null -> failed++
                    }
                    bumpProgress(albumName, processedByAlbum, totalByAlbum)
                }
            }

            // 批量登记 cloudId 槽：此时本机有文件、且刚拿到权威 remoteId（零哈希、零猜测）。
            // 一次读全部标签、每个被改标签写一次盘——相比"逐张算内容哈希"（2.5s/张 → ANR）快几个数量级。
            if (linkPending.isNotEmpty()) {
                runCatching {
                    val links = HashMap<String, String>(linkPending.size)
                    for ((img, id) in linkPending) {
                        links[CloudTagLinker.pathKeyOf(context, img.uri.toString())] = id
                    }
                    CloudTagLinker.linkByPathKeys(context, links, tagRepo)
                }.onFailure { Log.w(TAG, "cloudId 批量登记失败（接入已完成，不影响上传）", it) }
            }

            withContext(Dispatchers.Main) {
                val msg = "接入完成：上传 $uploaded，跳过 $skipped，失败 $failed"
                AppMessageBus.show(msg)
                onDone()
            }
          } catch (e: Exception) {
            Log.e(TAG, "接入异常", e)
            withContext(Dispatchers.Main) {
                AppMessageBus.show("接入失败：${e.message}")
                onDone()
            }
          } finally {
            // 无论成功/失败/取消都释放本批的防重入键并清掉这些相册的进度，否则控件会永久处于"接入中"
            inProgressKeys.removeAll(ackdKeys.toSet())
            _attachProgress.value = _attachProgress.value - ackdKeys.toSet()
          }
        }
    }

    /** 把当前各相册进度快照推给 UI（整表覆盖，天然互不干扰）。 */
    private fun publishProgress(processed: Map<String, Int>, totals: Map<String, Int>) {
        _attachProgress.value = processed.mapValues { (key, done) ->
            AttachProgress(done = done, total = totals[key] ?: 0)
        }
    }

    /** 推进某个相册的已处理数并发布（只影响该相册那一条，不覆盖别的相册）。 */
    private fun bumpProgress(albumName: String, processed: HashMap<String, Int>, totals: Map<String, Int>) {
        processed[albumName] = (processed[albumName] ?: 0) + 1
        publishProgress(processed, totals)
    }

    /** content:// 直读字节（小文件）。 */
    private fun readBytes(img: ImageItem): ByteArray? = try {
        context.contentResolver.openInputStream(img.uri)?.use { it.readBytes() }
    } catch (e: Exception) {
        Log.w(TAG, "读取失败 ${img.uri}: ${e.message}")
        null
    }

    /** content:// 大文件：复制到 cache 临时文件，供 upload session 分片读。 */
    private fun copyToTemp(img: ImageItem): File? = try {
        val dir = File(context.cacheDir, "cloud_upload").apply { mkdirs() }
        val tmp = File(dir, "up_${img.id}.tmp")
        context.contentResolver.openInputStream(img.uri)?.use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        tempFiles[img.id] = tmp
        tmp
    } catch (e: Exception) {
        Log.w(TAG, "复制临时文件失败 ${img.uri}: ${e.message}")
        null
    }

    /** 上传用的临时文件登记，便于失败/完成后清理。 */
    private val tempFiles = HashMap<String, File>()

    private companion object {
        const val TAG = "MediaCloudUploader"
    }
}
