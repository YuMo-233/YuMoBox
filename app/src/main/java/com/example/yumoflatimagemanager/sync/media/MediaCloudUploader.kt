package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.example.yumoflatimagemanager.auth.MsalAuthManager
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
    private val scope: CoroutineScope
) {

    /**
     * 接入进行中的互斥锁。**存在理由（真机实测缺陷）**：接入没有即时反馈，用户会以为没反应而
     * 反复点击；旧实现每次都新起一个上传协程，多个任务并发抢同一批文件名 → 大量 409、云端几乎没图。
     * 这里以"已有接入在跑就拒绝"根治，配合即时 Toast 让用户知道正在干活。
     */
    private val inProgress = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 接入进行中状态（可观察）。供 UI **把按钮变灰**——只弹 Toast 不够：按钮不变灰用户仍会觉得能点
     * （真机反馈）。null = 空闲；非 null = 进行中，值 = (已处理数, 总数)。
     */
    private val _attachProgress = kotlinx.coroutines.flow.MutableStateFlow<Pair<Int, Int>?>(null)
    val attachProgress: kotlinx.coroutines.flow.StateFlow<Pair<Int, Int>?> = _attachProgress

    /**
     * 接入若干本地相册（上传其全部图片）。
     * @param albums 相册名 → 其本地图片列表
     * @param onDone 完成后回调（刷新云清单/UI）
     */
    fun attachAlbums(albums: Map<String, List<ImageItem>>, onDone: () -> Unit) {
        if (albums.isEmpty()) return
        // 防重入：已有接入在跑 → 直接拒绝，避免重复点击产生并发上传任务互相撞名（真机 409 根因）
        if (!inProgress.compareAndSet(false, true)) {
            Toast.makeText(context, "正在接入中，请稍候…", Toast.LENGTH_SHORT).show()
            return
        }
        val total = albums.values.sumOf { it.size }
        Log.i(TAG, "接入开始：${albums.size} 个相册，共 $total 张")
        // 即时反馈：让用户知道已开始（缺此反馈是重复点击的诱因）
        Toast.makeText(context, "正在接入 ${albums.size} 个相册（共 $total 张）…", Toast.LENGTH_SHORT).show()
        // 私密相册接入 = 明文上云（用户已决策，放宽 UploadTargets 的"绝不传私密"红线），明告。
        val hasPrivate = albums.keys.any { name ->
            com.example.yumoflatimagemanager.secure.SecureModeManager.getPrivateAlbumIds(context)
                .any { name == it || name == ".$it" || it == name.removePrefix(".") }
        }
        if (hasPrivate) {
            Toast.makeText(
                context,
                "注意：私密相册将明文上传到 OneDrive（云端可读），不做加密",
                Toast.LENGTH_LONG
            ).show()
        }
        scope.launch(Dispatchers.IO) {
          try {
            val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "请先登录 Microsoft 账户", Toast.LENGTH_SHORT).show()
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
            _attachProgress.value = 0 to total

            for ((albumName, images) in albums) {
                val folderPath = "${SyncRoot.ROOT_NAME}/album/$albumName"
                GraphClientManager.ensureFolder(token, "${SyncRoot.ROOT_NAME}/album", albumName)
                // 云端已有文件名，用于跳过
                val existing = when (val r = GraphClientManager.listChildren(token, folderPath)) {
                    is GraphResult.Ok -> r.value.mapNotNull { it.name }.toMutableSet()
                    is GraphResult.Err -> mutableSetOf()
                }

                for (img in images) {
                    if (img.isCloudOnly) { skipped++; processed++; _attachProgress.value = processed to total; continue }
                    val name = img.name ?: "img_${img.id}.jpg"
                    if (name in existing) { skipped++; processed++; _attachProgress.value = processed to total; continue }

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
                    processed++
                    _attachProgress.value = processed to total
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
                    CloudTagLinker.linkByPathKeys(context, links)
                }.onFailure { Log.w(TAG, "cloudId 批量登记失败（接入已完成，不影响上传）", it) }
            }

            withContext(Dispatchers.Main) {
                val msg = "接入完成：上传 $uploaded，跳过 $skipped，失败 $failed"
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                onDone()
            }
          } catch (e: Exception) {
            Log.e(TAG, "接入异常", e)
            withContext(Dispatchers.Main) {
                Toast.makeText(context, "接入失败：${e.message}", Toast.LENGTH_LONG).show()
                onDone()
            }
          } finally {
            // 无论成功/失败/取消都释放防重入锁并清进度，否则控件会永久处于"接入中"
            inProgress.set(false)
            _attachProgress.value = null
          }
        }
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
