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

/** 切换用明确的变更清单。完整重扫只在没有清单且公开目录仍可用时执行。 */
internal fun CoroutineScope.schedulePublicAlbumScan(
    folder: File,
    isCurrent: () -> Boolean,
    changed: List<String>? = null,
    submit: (Array<String>) -> Unit,
) = launch {
    scanPermits.withPermit {
        val marker = File(folder, ".nomedia")
        fun canScan() = isCurrent() && !folder.name.startsWith('.') && folder.isDirectory && !marker.exists()
        try {
            if (changed != null) {
                // 目录已改名或照片已移入隐藏位置时，原路径不存在也要通知系统。
                for (part in changed.chunked(BATCH_SIZE)) {
                    if (!isCurrent() || folder.name.startsWith('.') || marker.exists()) return@withPermit
                    val paths = part.asSequence().filter { it == File(it).name }
                        .map { File(folder, it) }.filter { file ->
                            DirectMedia.isMediaName(file) && (Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                                Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
                        }.map { it.path }.toList()
                    if (paths.isNotEmpty() && isCurrent()) submit(paths.toTypedArray())
                    if (part.size == BATCH_SIZE) delay(50)
                }
                return@withPermit
            }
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
