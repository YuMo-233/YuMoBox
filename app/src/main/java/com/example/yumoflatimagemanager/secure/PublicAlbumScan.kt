package com.example.yumoflatimagemanager.secure

import ando.file.core.FileLogger
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// 多个相册同时公开时也只保留两条目录流，避免扫描挤占相册刷新的 I/O。
private val scanPermits = Semaphore(2)
private const val BATCH_SIZE = 200

/** 重命名和移除隐藏标志必须完成后才能调用。目录枚举、逐文件检查和提交都在后台。 */
internal fun CoroutineScope.schedulePublicAlbumScan(
    folder: File,
    isCurrent: () -> Boolean,
    submit: (Array<String>) -> Unit,
) = launch {
    scanPermits.withPermit {
        val marker = File(folder, ".nomedia")
        fun canScan() = isCurrent() && !folder.name.startsWith('.') && folder.isDirectory && !marker.exists()
        try {
            if (!canScan()) return@withPermit
            val batch = ArrayList<String>(BATCH_SIZE)
            Files.newDirectoryStream(folder.toPath()).use { entries ->
                for (entry in entries) {
                    if (!isCurrent()) return@withPermit
                    if (entry.fileName.toString().startsWith('.')) continue
                    if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) continue
                    batch.add(entry.toString())
                    if (batch.size == BATCH_SIZE) {
                        if (!canScan()) return@withPermit
                        submit(batch.toTypedArray())
                        batch.clear()
                        delay(250)
                    }
                }
                if (batch.isNotEmpty() && canScan()) submit(batch.toTypedArray())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w("媒体库目录扫描失败：${e.javaClass.simpleName}")
        }
    }
}
