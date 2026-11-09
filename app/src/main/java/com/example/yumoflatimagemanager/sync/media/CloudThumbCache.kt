package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import java.io.File
import java.security.MessageDigest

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
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: return null
        val sink = file(ctx, remoteId, eTag, size)
        return when (val r = GraphClientManager.downloadThumbnail(token, remoteId, size, sink)) {
            is GraphResult.Ok -> {
                sink.takeIf { it.exists() && it.length() > 0 }
            }
            is GraphResult.Err -> {
                Log.w(TAG, "缩略图获取失败 $remoteId: ${r.code} ${r.message}")
                null
            }
        }
    }

    /** 按数量裁剪最旧的文件（简易 LRU：按修改时间升序删至上限内）。 */
    fun trim(ctx: Context) {
        try {
            val dir = File(ctx.cacheDir, DIR_NAME)
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            if (files.size <= MAX_FILES) return
            files.sortedBy { it.lastModified() }
                .take(files.size - MAX_FILES)
                .forEach { it.delete() }
        } catch (e: Exception) {
            Log.w(TAG, "裁剪缩略图缓存失败: ${e.message}")
        }
    }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
