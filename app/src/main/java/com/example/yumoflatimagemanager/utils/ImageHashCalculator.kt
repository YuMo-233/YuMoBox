package com.example.yumoflatimagemanager.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.security.MessageDigest

/**
 * 图片哈希计算器
 *
 * 功能：
 * - SHA-256 哈希：用于检测完全相同的图片（去重）
 * - dHash（差异哈希）：用于检测内容相似的图片（聚类）
 */
object ImageHashCalculator {

    private const val TAG = "ImageHashCalculator"

    /**
     * 计算图片的 SHA-256 哈希值
     */
    suspend fun calculateImageHash(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
            // file:// URI → 直接走文件路径方式，避免 contentResolver.openInputStream 在隐藏目录不可靠
            if (uri.scheme == "file") {
                val filePath = uri.path
                if (filePath != null) {
                    return@withContext calculateImageHash(filePath)
                }
            }
            val inputStream: InputStream? = context.contentResolver.openInputStream(uri)
            inputStream?.use { stream ->
                calculateHashFromStream(stream)
            }
        } catch (e: Exception) {
            Log.e(TAG, "计算图片哈希失败：uri=$uri", e)
            null
        }
    }

    /**
     * 计算图片的 SHA-256 哈希值（从文件路径）
     */
    suspend fun calculateImageHash(filePath: String): String? = withContext(Dispatchers.IO) {
        try {
            val file = java.io.File(filePath)
            if (!file.exists()) {
                Log.e(TAG, "文件不存在：$filePath")
                return@withContext null
            }
            val inputStream = file.inputStream()
            inputStream.use { stream ->
                calculateHashFromStream(stream)
            }
        } catch (e: Exception) {
            Log.e(TAG, "计算图片哈希失败：path=$filePath", e)
            null
        }
    }

    /**
     * 计算图片的 dHash（差异哈希），用于内容相似度比较
     *
     * dHash 算法：
     * 1. 将图片缩放到 9x8 像素
     * 2. 转为灰度图
     * 3. 比较相邻像素（左 vs 右），左 > 右 则对应 bit=1，否则 0
     * 4. 返回 64bit 哈希值（Long）
     */
    suspend fun calculateDHash(context: Context, uri: Uri): Long? = withContext(Dispatchers.IO) {
        try {
            val inputStream: InputStream? = context.contentResolver.openInputStream(uri)
            inputStream?.use { stream ->
                calculateDHashFromStream(stream)
            }
        } catch (e: Exception) {
            Log.e(TAG, "计算dHash失败：uri=$uri", e)
            null
        }
    }

    /**
     * 计算 dHash（从文件路径）
     */
    suspend fun calculateDHash(filePath: String): Long? = withContext(Dispatchers.IO) {
        try {
            val file = java.io.File(filePath)
            if (!file.exists()) {
                Log.e(TAG, "文件不存在：$filePath")
                return@withContext null
            }
            val inputStream = file.inputStream()
            inputStream.use { stream ->
                calculateDHashFromStream(stream)
            }
        } catch (e: Exception) {
            Log.e(TAG, "计算dHash失败：path=$filePath", e)
            null
        }
    }

    /**
     * 从输入流计算 dHash
     */
    private fun calculateDHashFromStream(stream: InputStream): Long {
        // 1. 解码并缩放到 9x8 像素
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = false
            inSampleSize = calculateInSampleSizeForTarget(stream, 9, 8)
        }

        // 重新打开流（第一次读取破坏了流）
        // 我们直接用 decodeStream 并手动缩放
        val original = BitmapFactory.decodeStream(stream, null, null)
            ?: throw IllegalStateException("无法解码图片")

        val small = Bitmap.createScaledBitmap(original, 9, 8, true)
        if (original != small) original.recycle()

        // 2. 提取灰度像素值
        val pixels = IntArray(9 * 8)
        small.getPixels(pixels, 0, 9, 0, 0, 9, 8)
        small.recycle()

        // 3. 转灰度并计算差分哈希
        var hash = 0L
        for (row in 0 until 8) {
            for (col in 0 until 8) {
                val leftGray = getGrayFromPixel(pixels[row * 9 + col])
                val rightGray = getGrayFromPixel(pixels[row * 9 + col + 1])
                if (leftGray > rightGray) {
                    hash = hash or (1L shl (row * 8 + col))
                }
            }
        }

        return hash
    }

    /**
     * 计算两个 dHash 值之间的汉明距离（不同的比特位数）
     */
    fun hammingDistance(hash1: Long, hash2: Long): Int {
        var xor = hash1 xor hash2
        var count = 0
        while (xor != 0L) {
            count++
            xor = xor and (xor - 1)
        }
        return count
    }

    /**
     * 计算两张图片的相似度 (0.0 ~ 1.0)
     * 1.0 表示完全相同
     */
    fun similarity(hash1: Long, hash2: Long): Float {
        val distance = hammingDistance(hash1, hash2)
        return 1.0f - (distance.toFloat() / 64.0f)
    }

    /**
     * 从 ARGB 像素值中提取灰度值
     */
    private fun getGrayFromPixel(pixel: Int): Int {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    /**
     * 计算合适的采样率以缩小到目标尺寸
     */
    private fun calculateInSampleSizeForTarget(stream: InputStream, targetW: Int, targetH: Int): Int {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeStream(stream, null, options)
        val (origW, origH) = options.outWidth to options.outHeight
        var inSampleSize = 1
        if (origH > targetH || origW > targetW) {
            val halfH = origH / 2
            val halfW = origW / 2
            while (halfH / inSampleSize >= targetH && halfW / inSampleSize >= targetW) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    /**
     * 从输入流计算 SHA-256 哈希值
     */
    private fun calculateHashFromStream(stream: InputStream): String {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inJustDecodeBounds = false
        }
        val bitmap = BitmapFactory.decodeStream(stream, null, options)
            ?: throw IllegalStateException("无法解码图片为 Bitmap")

        val byteCount = bitmap.byteCount
        val buffer = java.nio.ByteBuffer.allocate(byteCount)
        bitmap.copyPixelsToBuffer(buffer)
        if (!bitmap.isRecycled) bitmap.recycle()

        val sha256 = MessageDigest.getInstance("SHA-256")
        val hashBytes = sha256.digest(buffer.array())
        return hashBytes.toHexString()
    }

    /**
     * 计算 Bitmap 的 SHA-256 哈希值
     */
    suspend fun calculateHashFromBitmap(bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        try {
            val byteCount = bitmap.byteCount
            val buffer = java.nio.ByteBuffer.allocate(byteCount)
            bitmap.copyPixelsToBuffer(buffer)
            val sha256 = MessageDigest.getInstance("SHA-256")
            val hashBytes = sha256.digest(buffer.array())
            hashBytes.toHexString()
        } catch (e: Exception) {
            Log.e(TAG, "计算 Bitmap 哈希失败", e)
            throw e
        }
    }

    /**
     * 批量计算图片哈希值
     */
    suspend fun calculateBatchImageHash(
        context: Context,
        uris: List<Uri>,
        onProgress: ((Int, Int) -> Unit)? = null
    ): List<String?> = withContext(Dispatchers.IO) {
        val results = mutableListOf<String?>()
        val total = uris.size
        uris.forEachIndexed { index, uri ->
            try {
                val hash = calculateImageHash(context, uri)
                results.add(hash)
            } catch (e: Exception) {
                Log.e(TAG, "批量计算失败：index=$index, uri=$uri", e)
                results.add(null)
            }
            onProgress?.invoke(index + 1, total)
        }
        results
    }

    /**
     * 批量计算 dHash
     */
    suspend fun calculateBatchDHash(
        context: Context,
        uris: List<Uri>,
        onProgress: ((Int, Int) -> Unit)? = null
    ): List<Long?> = withContext(Dispatchers.IO) {
        val results = mutableListOf<Long?>()
        val total = uris.size
        uris.forEachIndexed { index, uri ->
            try {
                val hash = calculateDHash(context, uri)
                results.add(hash)
            } catch (e: Exception) {
                Log.e(TAG, "批量计算dHash失败：index=$index", e)
                results.add(null)
            }
            onProgress?.invoke(index + 1, total)
        }
        results
    }

    /**
     * 字节数组转十六进制字符串
     */
    private fun ByteArray.toHexString(): String {
        return joinToString("") { "%02x".format(it) }
    }

    /**
     * 验证哈希计算的一致性
     */
    suspend fun verifyHashConsistency(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val hash1 = calculateImageHash(context, uri)
        val hash2 = calculateImageHash(context, uri)
        hash1 != null && hash1 == hash2
    }
}
