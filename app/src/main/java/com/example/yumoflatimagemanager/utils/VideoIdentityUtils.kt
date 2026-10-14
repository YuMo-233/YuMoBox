package com.example.yumoflatimagemanager.utils

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.cache.ImageHashCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 视频的内容身份：封面帧 dHash + 文件大小护栏（见 ADR 0006）。
 *
 * 为什么不是"文件字节哈希"：字节哈希要求特定解码器/参数才能 bit-exact，为此集成纯软件
 * 解码器的代价与本项目严重不匹配；而封面帧的 dHash 天生抗解码微扰、零新增依赖。
 *
 * 取帧走**固定候选序列** 0s → 1s → 3s（最多 3 次）：遇到近乎纯色的帧就顺延到下一个固定
 * 候选点，但候选点与上限都是固定的——刻意不用"动态找第一个非黑帧"，否则两台设备可能
 * 顺延不同的次数、取到不同的帧，而"换机后仍能对上"正是这套机制的前提。
 *
 * 文件大小是必需护栏而非可选优化：黑屏/渐入开场的视频可能在候选帧上算出相同 dHash，
 * 而两个不同视频的字节数几乎不可能相同。
 *
 * 取帧失败（云占位文件、损坏文件、不支持的编码）→ 返回 null，该视频退化为"只靠地址"。
 */
object VideoIdentityUtils {

    private const val TAG = "VideoIdentityUtils"

    /** dHash 十六进制串长度，用于与图片的 SHA-256（64 位）区分 */
    const val VIDEO_IDENTITY_LENGTH = 16

    private val FRAME_CANDIDATE_MS = longArrayOf(0L, 1_000L, 3_000L)

    /**
     * 计算视频的封面帧身份（16 位十六进制），失败返回 null
     */
    suspend fun computeFrameDHash(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            for ((index, timeMs) in FRAME_CANDIDATE_MS.withIndex()) {
                val frame = retriever.getFrameAtTime(
                    timeMs * 1000,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: continue
                try {
                    val isLastCandidate = index == FRAME_CANDIDATE_MS.lastIndex
                    if (!isLastCandidate && ImageHashCalculator.isBlankFrame(frame)) {
                        // 近乎纯色（黑屏/渐入开场）→ 顺延到下一个固定候选点
                        continue
                    }
                    return@withContext ImageHashCalculator.calculateDHashHex(frame)
                } finally {
                    if (!frame.isRecycled) frame.recycle()
                }
            }
            Log.d(TAG, "取帧失败或候选帧均为纯色，放弃身份：$uri")
            null
        } catch (e: Exception) {
            Log.d(TAG, "视频身份计算失败：$uri (${e.message})")
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * 取媒体身份（缓存优先）：视频走封面帧 dHash，图片走 SHA-256。
     * 打标签、删除建档、筛选回退等所有需要"这张图/这段视频是谁"的地方都用它。
     */
    suspend fun identityOf(context: Context, uri: Uri, isVideo: Boolean, fileSize: Long = -1L): String? {
        val cacheKey = uri.toString()
        ImageHashCache.peekHash(cacheKey)?.let { return it }
        return if (isVideo) {
            computeFrameDHash(context, uri)?.also {
                ImageHashCache.cacheHash(cacheKey, it, System.currentTimeMillis(), fileSize)
            }
        } else {
            ImageHashCache.getOrComputeHash(context, uri)
        }
    }

    /** 该身份是否来自视频（按长度区分：dHash 16 位 / SHA-256 64 位） */
    fun isVideoIdentity(hash: String): Boolean = hash.length == VIDEO_IDENTITY_LENGTH
}
