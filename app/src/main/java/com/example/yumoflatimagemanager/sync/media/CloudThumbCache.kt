package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 云端缩略图磁盘缓存（阶段二）。
 *
 * 键 = `remoteId + eTag`：内容变化 → eTag 变 → 自动失效重取，无需时间戳比对。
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

    /** 网格/封面用固定裁切尺寸；文档实测 `c300x300_crop` 可用（CloudSyncProbeActivity）。 */
    const val SIZE_GRID = "c300x300_crop"

    /** 查看器"大档"缩略图（屏幕级）：秒开用，放大超过它才需要拉原图。 */
    const val SIZE_VIEW = "c1024x1024"

    /**
     * 缓存文件。key = `id`+`etag` 的 md5，避免非法文件名字符。
     * etag 为空（尚未拿到）时退化为只用 id，仍能命中；内容变后 etag 出现会换键重取。
     */
    fun file(ctx: Context, remoteId: String, eTag: String, size: String = SIZE_GRID): File {
        val dir = File(ctx.cacheDir, DIR_NAME)
        return File(dir, "cloud_${md5("$remoteId|$eTag|$size")}.jpg")
    }

    /** 已缓存的缩略图；不存在返回 null。 */
    fun cached(ctx: Context, remoteId: String, eTag: String, size: String = SIZE_GRID): File? =
        file(ctx, remoteId, eTag, size).takeIf { it.exists() && it.length() > 0 }

    /**
     * 确保缩略图落在本地：命中直接返回；未命中则取 token 拉一次并落盘。
     * @param size 缩略图尺寸语法（网格 = [SIZE_GRID]，查看器大档 = [SIZE_VIEW]）。
     * @return 本地文件；失败返回 null（调用方按"加载失败"处理，不崩）。
     */
    suspend fun ensure(ctx: Context, remoteId: String, eTag: String, size: String = SIZE_GRID): File? {
        cached(ctx, remoteId, eTag, size)?.let { return it }
        // 缩略图按 remoteId 归属账号/服务商路由（Item 377 阶段 4b）。
        val acct = com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
            .accountIdForRemoteId(remoteId, ctx)
        if (acct != null) {
            val provider = com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
                .providerOf(acct, ctx) ?: com.example.yumoflatimagemanager.data.cloud.CloudProvider.ONEDRIVE
            val client = CloudDriveClients.forProvider(provider, acct)
            if (!client.capabilities.supportsThumbnail) {
                // 能力缺口显式跳过（如阿里云盘），绝不拿原图冒充缩略图。
                Log.i(TAG, "$provider 无缩略图能力，跳过 $remoteId")
                return null
            }
            val sink = file(ctx, remoteId, eTag, size)
            return when (val r = client.downloadThumbnail(remoteId, size, sink)) {
                is CloudDriveResult.Ok -> afterThumbWritten(ctx, sink)
                is CloudDriveResult.Err -> {
                    Log.w(TAG, "缩略图获取失败 $remoteId: ${r.error.httpCode()} ${r.error.describe()}")
                    null
                }
            }
        }
        // 旧单账号档（库里无账号行）保持 Graph 原路径。
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: return null
        val sink = file(ctx, remoteId, eTag, size)
        return when (val r = GraphClientManager.downloadThumbnail(token, remoteId, size, sink)) {
            is GraphResult.Ok -> afterThumbWritten(ctx, sink)
            is GraphResult.Err -> {
                Log.w(TAG, "缩略图获取失败 $remoteId: ${r.code} ${r.message}")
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
