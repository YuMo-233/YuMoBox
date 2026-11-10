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
     * 接入若干本地相册（上传其全部图片）。
     * @param albums 相册名 → 其本地图片列表
     * @param onDone 完成后回调（刷新云清单/UI）
     */
    fun attachAlbums(albums: Map<String, List<ImageItem>>, onDone: () -> Unit) {
        if (albums.isEmpty()) return
        Log.i(TAG, "接入开始：${albums.size} 个相册，共 ${albums.values.sumOf { it.size }} 张")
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

            for ((albumName, images) in albums) {
                val folderPath = "${SyncRoot.ROOT_NAME}/album/$albumName"
                GraphClientManager.ensureFolder(token, "${SyncRoot.ROOT_NAME}/album", albumName)
                // 云端已有文件名，用于跳过
                val existing = when (val r = GraphClientManager.listChildren(token, folderPath)) {
                    is GraphResult.Ok -> r.value.mapNotNull { it.name }.toMutableSet()
                    is GraphResult.Err -> mutableSetOf()
                }

                for (img in images) {
                    if (img.isCloudOnly) { skipped++; continue }
                    val name = img.name ?: "img_${img.id}.jpg"
                    if (name in existing) { skipped++; continue }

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
                            // 登记云图门牌号：本机有真实文件，用内容哈希关联，日后释放空间标签不丢
                            if (id != null) {
                                CloudTagLinker.linkLocalToRemote(
                                    context, img.uri, id, img.isVideo, img.size
                                )
                            }
                            existing.add(name)
                            uploaded++
                        }
                        is GraphResult.Err -> {
                            Log.w(TAG, "上传失败 $remotePath: ${up.code} ${up.message}")
                            failed++
                        }
                        null -> failed++
                    }
                }
            }

            withContext(Dispatchers.Main) {
                val msg = "接入完成：上传 $uploaded，跳过 $skipped，失败 $failed"
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                onDone()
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
