/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                    https://www.apache.org/licenses/LICENSE-2.0

Copyright (c) 2025 YuMo
*/
package com.example.yumoflatimagemanager.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 视频时长索引（进程级）。
 *
 * 为什么需要它：视频格上显示的时长原本靠 `MediaMetadataRetriever` **逐条抽帧时才读到**，
 * 而抽帧只在"停稳档"发起、且抽帧未完成前界面先显示占位文字 `0:00`。结果是——
 * 首次进入视频相册、以及快速甩动时，时长角标一行行全是 `0:00`，等轮廓停下来才逐个变对。
 *
 * 这里另开一条**只读元数据**的批量通道：一次 `MediaStore` 查询把整页视频的时长全取回，
 * 单条只做一次游标读（微秒级），不碰解码器、不抽帧，成本与"查文件名"同级。
 * 查到即写入本表，格子挂载时**同步命中**，因此首帧就是真实时长。
 *
 * 数据来源优先级：
 * 1. `MediaStore.Video.Media.DURATION`（Android 10+ 由扫描器填好，绝大多数情况直接可用）；
 * 2. 系统查不到时（部分机型的云盘/新入库文件）退回一次 `MediaMetadataRetriever`，
 *    仅在显式请求补全时执行，绝不在组合期触发。
 *
 * 键取 `uri.toString()`：视频格的 `image.uri` 就是它，命中无需再做字符串归一。
 */
object VideoDurationIndex {

    private const val TAG = "VideoDurationIndex"

    /** uri 字符串 → 时长（毫秒）。已写入的格子挂载时同步命中。 */
    private val durations = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** 正在补全中的 uri，避免同一张视频被多个调用方重复查。 */
    private val inflight = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bulkReady = AtomicBoolean(false)

    /** 批量扫描时顺手写入（来自同一次 MediaStore 游标，零额外查询）。 */
    fun put(uri: Uri, ms: Long) {
        if (ms > 0L) durations[uri.toString()] = ms
    }

    /** 命中返回毫秒数；未索引返回 null（调用方按"还不知道"处理，不要当成 0）。 */
    fun get(uri: Uri): Long? {
        val value = durations[uri.toString()] ?: return null
        return value.takeIf { it > 0L }
    }

    /** 已知就返回，未知则后台读一次并回填；本函数**不做任何阻塞读**。 */
    fun request(context: Context, uri: Uri) {
        val key = uri.toString()
        if (durations.containsKey(key)) return
        if (!inflight.add(key)) return
        val app = context.applicationContext
        scope.launch {
            try {
                val ms = readDuration(app, uri)
                if (ms > 0L) durations[key] = ms
            } catch (e: Exception) {
                Log.w(TAG, "读取视频时长失败: ${e.message}")
            } finally {
                inflight.remove(key)
            }
        }
    }

    /**
     * 批量预热：把 MediaStore 里所有视频的时长一次灌进索引。
     *
     * 调用时机由调用方掌握（进视频相册时），只跑一次；之后再进相册全量命中，
     * 不再有任何查询开销。失败静默——索引缺失只会退回"先显示 `--:--`"的老路径。
     */
    fun warmUp(context: Context) {
        if (!bulkReady.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            try {
                val projection = arrayOf(
                    android.provider.MediaStore.Video.Media._ID,
                    android.provider.MediaStore.Video.Media.DURATION
                )
                app.contentResolver.query(
                    android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    projection, null, null, null
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(
                        android.provider.MediaStore.Video.Media._ID
                    )
                    val durCol = cursor.getColumnIndexOrThrow(
                        android.provider.MediaStore.Video.Media.DURATION
                    )
                    while (cursor.moveToNext()) {
                        val ms = cursor.getLong(durCol)
                        if (ms <= 0L) continue
                        val contentUri = android.content.ContentUris.withAppendedId(
                            android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            cursor.getLong(idCol)
                        )
                        durations[contentUri.toString()] = ms
                    }
                }
                Log.d(TAG, "视频时长批量预热完成: ${durations.size} 条")
            } catch (e: Exception) {
                // 预热失败不影响功能：格子会走单条按需读取。
                Log.w(TAG, "视频时长批量预热失败: ${e.message}")
            }
        }
    }

    /** 单条读取：先问 MediaStore，查不到才动 MediaMetadataRetriever（会开文件，慎用）。 */
    private fun readDuration(context: Context, uri: Uri): Long {
        if (uri.scheme == android.content.ContentResolver.SCHEME_CONTENT) {
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(android.provider.MediaStore.Video.Media.DURATION),
                    null, null, null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val ms = c.getLong(0)
                        if (ms > 0L) return ms
                    }
                }
            }
        }
        var retriever: MediaMetadataRetriever? = null
        return try {
            retriever = MediaMetadataRetriever()
            retriever.setDataSource(context, uri)
            val text = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )
            text?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            runCatching { retriever?.release() }
        }
    }

    /**
     * 毫秒 → `m:ss` / `h:mm:ss`。
     *
     * 未知（<=0）返回 `--:--` 而不是 `0:00`：`0:00` 是一个**合法时长**，
     * 用它表示"还不知道"会让人误以为视频是零长度。
     */
    fun format(ms: Long): String {
        if (ms <= 0L) return "--:--"
        val totalSeconds = ms / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
        else "%d:%02d".format(minutes, seconds)
    }
}
