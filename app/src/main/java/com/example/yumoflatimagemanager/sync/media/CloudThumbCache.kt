package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudRef
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 云端缩略图磁盘缓存（阶段二）。
 *
 * 服务商、账号、文件、版本和缩略图尺寸共同决定缓存键。
 * 文件落在 `cacheDir/cloud_thumbnails/`（进程私有，随卸载清除；debug/release 已由
 * applicationIdSuffix 天然隔离）。按数量裁剪，避免无限增长。
 *
 * 供 Coil 的 [CloudImageFetcher] 在渲染 `yumocloud://<id>` 时调用：命中缓存直接返回文件，
 * 未命中则拉一次云端缩略图并落盘。
 */
object CloudThumbCache {

    private const val TAG = "CloudThumbCache"
    private const val DIR_NAME = "cloud_thumbnails"
    private const val MAX_FILES = 500

    /**
     * 磁盘占用硬上限（字节）。
     *
     * 单靠文件数上限管不住体积：网格档每张几 KB、查看器大档每张数百 KB，
     * 同样 500 个文件可以从几 MB 到上百 MB。用户要求"日常使用云缓存不超过 100MB"，
     * 因此按字节收紧；两者同时生效，无论哪个先触发都裁到限内。
     */
    private const val MAX_BYTES = 100L * 1024 * 1024

    /** 写入计数：每 [TRIM_EVERY] 次落盘后顺手裁一次，避免只在清单刷新时才收敛体积。 */
    private val writesSinceTrim = java.util.concurrent.atomic.AtomicInteger(0)
    private const val TRIM_EVERY = 24

    /** Graph 的宽高是边界。省略 _crop 后等比缩放，长边最多 300，网格与查看器共用。 */
    const val SIZE_GRID = "c300x300"

    /**
     * 缓存键包含尺寸，旧版方形裁切图不会被当成完整预览。
     * etag 为空（尚未拿到）时退化为只用 id，仍能命中；内容变后 etag 出现会换键重取。
     */
    fun file(ctx: Context, ref: CloudRef, eTag: String, size: String = SIZE_GRID): File {
        val dir = File(ctx.cacheDir, DIR_NAME)
        return File(dir, "cloud_${md5("${CloudUri.format(ref)}|$eTag|$size")}.jpg")
    }

    fun file(ctx: Context, remoteId: String, eTag: String, size: String = SIZE_GRID): File =
        file(ctx, CloudUri.oneDriveRef(remoteId), eTag, size)

    fun cached(ctx: Context, ref: CloudRef, eTag: String, size: String = SIZE_GRID): File? =
        file(ctx, ref, eTag, size).takeIf { it.isFile && it.length() > 0 }

    /** 预览与原图都沿用清单提供的账号，不凭同名 remoteId 或当前默认账号寻址。 */
    internal fun clientFor(ctx: Context, ref: CloudRef): CloudDriveClient? {
        val account = runCatching { CloudStore(ctx).use { it.accountById(ref.accountId) } }.getOrNull()
            ?: return null
        if (account.status != CloudAccountStatus.ACTIVE || account.provider != ref.provider ||
            account.providerAccountId.isBlank()) return null
        return CloudDriveClients.forProvider(ref.provider, ref.accountId)
    }

    internal fun originalFile(ctx: Context, ref: CloudRef): File {
        val dir = File(ctx.cacheDir, "cloud_view").apply { mkdirs() }
        val identity = CloudUri.format(ref) + "|" + CloudThumbIndex.eTagOf(ref)
        return File(dir, "full_${md5(identity)}.img")
    }

    suspend fun ensure(ctx: Context, ref: CloudRef, eTag: String, size: String = SIZE_GRID): File? {
        cached(ctx, ref, eTag, size)?.let { return it }
        val client = clientFor(ctx, ref) ?: return null
        if (!client.capabilities.supportsThumbnail) return null
        val sink = file(ctx, ref, eTag, size)
        return when (val r = client.downloadThumbnail(ref.remoteId, size, sink)) {
            is CloudDriveResult.Ok -> afterThumbWritten(ctx, sink)
            is CloudDriveResult.Err -> {
                Log.w(TAG, "缩略图获取失败 ${ref.remoteId}: ${r.error.httpCode()} ${r.error.describe()}")
                null
            }
        }
    }

    /** 落盘成功才计数/裁剪；失败(空文件)不占体积。 */
    private suspend fun afterThumbWritten(ctx: Context, sink: File): File? {
        val ok = sink.takeIf { it.exists() && it.length() > 0 }
        if (ok != null && writesSinceTrim.incrementAndGet() >= TRIM_EVERY) {
            writesSinceTrim.set(0)
            withContext(Dispatchers.IO) { trim(ctx) }
        }
        return ok
    }

    /**
     * 裁剪最旧的文件（简易 LRU：按修改时间升序删）。
     *
     * 双上限同时执行：文件数 ≤ [MAX_FILES] **且** 总字节 ≤ [MAX_BYTES]。
     * 先按数量裁，再按体积继续删最旧的，直到两条都满足。
     */
    fun trim(ctx: Context) {
        try {
            val dir = File(ctx.cacheDir, DIR_NAME)
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            if (files.isEmpty()) return
            val ordered = files.sortedBy { it.lastModified() }   // 最旧在前
            var drop = (files.size - MAX_FILES).coerceAtLeast(0)
            var bytes = ordered.drop(drop).sumOf { it.length() }
            while (bytes > MAX_BYTES && drop < ordered.size) {
                bytes -= ordered[drop].length()
                drop++
            }
            ordered.take(drop).forEach { it.delete() }
        } catch (e: Exception) {
            Log.w(TAG, "裁剪缩略图缓存失败: ${e.message}")
        }
    }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
