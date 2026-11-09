package com.example.yumoflatimagemanager.feature.share.manager

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.temp.TemporaryFileCleanupWorker
import com.example.yumoflatimagemanager.ui.SelectionManager
import com.example.yumoflatimagemanager.utils.CloudGuard
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import com.example.yumoflatimagemanager.sync.media.MediaCloudDownloader
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 把选中图片"交给外部"的两个动作：
 * - [shareSelectedImages]：交给系统分享器（对方应用读一次即可）；
 * - [temporaryExposeSelectedImages]：复制到 `YuMoBox/temporary/`，让其它应用能在一分钟内看到。
 *
 * 共同难点是私密图：它们以 `file://` 形式存在（路径带 `.` 前缀，其它应用无权限），
 * 所以必须先复制到可授权的位置（cache/share 或 temporary），再用 FileProvider/扫描暴露。
 *
 * 见 ADR 0022 ⑤6。
 */
class ShareActions(
    private val context: Context,
    private val scope: CoroutineScope,
    private val selectionManager: SelectionManager,
    private val mediaContentManager: com.example.yumoflatimagemanager.media.MediaContentManager
) {

    /** 分享选中的图片（私密文件会先复制到缓存再经 FileProvider 暴露） */
    fun shareSelectedImages() {
        val selectedImages = selectionManager.selectedImages
        if (selectedImages.isEmpty()) {
            Toast.makeText(context, "请先选择要分享的图片", Toast.LENGTH_SHORT).show()
            return
        }
        // 含未下载云图：先下载到本地，再走原分享流程（规格：拦截→先下载→再走原流程）。
        if (selectedImages.any { it.isCloudOnly }) {
            scope.launch {
                val local = MediaCloudDownloader(context, scope, mediaContentManager).ensureLocal(selectedImages)
                withContext(Dispatchers.Main) { shareItems(local) }
            }
            return
        }
        shareItems(selectedImages)
    }

    private fun shareItems(localImagesRaw: List<ImageItem>) {
        if (localImagesRaw.isEmpty()) {
            Toast.makeText(context, "没有可分享的图片", Toast.LENGTH_SHORT).show()
            return
        }
        val localImages = localImagesRaw

        try {
            val uris = mutableListOf<Uri>()
            val fileProviderAuthority = "${context.packageName}.fileprovider"

            // 处理所有文件：私密文件（file://）复制到缓存再通过 FileProvider 暴露
            localImages.forEach { imageItem ->
                val uri = if (imageItem.uri.scheme == "file") {
                    val sourceFile = File(imageItem.uri.path!!)
                    // 复制到 cache/share/ 下，防止 . 前缀文件夹导致目标应用无法读取
                    val shareDir = File(context.cacheDir, "share")
                    if (!shareDir.exists()) shareDir.mkdirs()
                    val cacheFile = File(shareDir, sourceFile.name)
                    try {
                        if (!cacheFile.exists()) {
                            sourceFile.inputStream().use { input ->
                                cacheFile.outputStream().use { output ->
                                    input.copyTo(output)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "复制到缓存失败: ${imageItem.uri}", e)
                    }
                    FileProvider.getUriForFile(context, fileProviderAuthority, cacheFile)
                } else {
                    imageItem.uri
                }
                uris.add(uri)
            }

            if (uris.isEmpty()) {
                Toast.makeText(context, "没有找到可分享的图片", Toast.LENGTH_SHORT).show()
                return
            }

            val hasImage = localImages.any { !it.isVideo }
            val hasVideo = localImages.any { it.isVideo }
            val mimeType = when {
                hasImage && hasVideo -> "*/*"
                hasVideo -> "video/*"
                else -> "image/*"
            }
            val title = if (hasVideo && !hasImage) "分享视频" else "分享图片"

            val shareIntent = Intent().apply {
                action = Intent.ACTION_SEND_MULTIPLE
                type = mimeType
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

                // 通过 clipData 为所有 content URI 授予读权限
                clipData = ClipData.newRawUri("", uris[0]).also { clip ->
                    for (i in 1 until uris.size) {
                        clip.addItem(ClipData.Item(uris[i]))
                    }
                }
            }

            val chooserIntent = Intent.createChooser(shareIntent, title)
            chooserIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            chooserIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooserIntent)

            // 分享完成后异步清理缓存文件（延迟 30 秒以确保目标应用已读取）。
            // 用 GlobalScope 是有意的：ViewModel 可能先于清理被杀，但缓存仍需清掉。
            GlobalScope.launch(Dispatchers.IO) {
                delay(30_000L)
                val shareDir = File(context.cacheDir, "share")
                if (shareDir.exists()) {
                    shareDir.listFiles()?.forEach { it.delete() }
                    shareDir.delete()
                }
            }

            Log.d(TAG, "分享 ${uris.size} 个文件")
        } catch (e: Exception) {
            Log.e(TAG, "分享图片失败: ${e.message}", e)
            Toast.makeText(context, "分享失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /** 临时展示：将选中图片复制到 YuMoBox/temporary/，1 分钟后自动清理 */
    fun temporaryExposeSelectedImages() {
        val selectedRaw = selectionManager.selectedImages
        if (selectedRaw.isEmpty()) {
            Toast.makeText(context, "请先选择图片", Toast.LENGTH_SHORT).show()
            return
        }
        // 云图无本地文件，复制会静默失败：先剔除。
        val selected = CloudGuard.localOnly(context, selectedRaw, "临时展示")
        if (selected.isEmpty()) return

        scope.launch(Dispatchers.IO) {
            try {
                val tempDir = File(StoragePathCompat.getYuMoBoxDirectory(context), "temporary")
                if (!tempDir.exists()) tempDir.mkdirs()

                selected.forEach { imageItem ->
                    val name = imageItem.name ?: "temp_${System.currentTimeMillis()}_${imageItem.hashCode()}"
                    val target = File(tempDir, name)
                    try {
                        context.contentResolver.openInputStream(imageItem.uri)?.use { input ->
                            target.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "复制临时文件失败: ${imageItem.uri}", e)
                    }
                }

                // 通知系统扫描新文件，使其他应用也能看到
                val scannedFiles = tempDir.listFiles()?.filter { it.exists() && it.isFile } ?: emptyList()
                if (scannedFiles.isNotEmpty()) {
                    MediaScannerConnection.scanFile(
                        context,
                        scannedFiles.map { it.absolutePath }.toTypedArray(),
                        null,
                        null
                    )
                }

                TemporaryFileCleanupWorker.schedule(context)

                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        context,
                        "已复制到 YuMoBox/temporary，1 分钟后自动清理",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                Log.e(TAG, "临时展示失败", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "临时展示失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    companion object {
        private const val TAG = "ShareActions"
    }
}
