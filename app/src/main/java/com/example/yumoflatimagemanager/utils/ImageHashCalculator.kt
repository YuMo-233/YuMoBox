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
 * 图片 SHA-256 哈希计算器
 * 
 * 功能：
 * - 基于图片像素内容计算 SHA-256 哈希值
 * - 排除 EXIF、文件名、路径等元数据影响
 * - 支持异步计算
 * 
 * 注意：
 * - 仅考虑图片像素内容，不考虑拍摄日期、文件名等元数据
 * - 相同像素内容的图片（即使文件路径、EXIF 不同）会产生相同的哈希值
 */
object ImageHashCalculator {
    
    private const val TAG = "ImageHashCalculator"
    
    /**
     * 计算图片的 SHA-256 哈希值
     * 
     * @param context Android 上下文
     * @param uri 图片的 URI
     * @return 64 字符的十六进制哈希字符串，失败返回 null
     */
    suspend fun calculateImageHash(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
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
     * 
     * @param filePath 图片文件路径
     * @return 64 字符的十六进制哈希字符串，失败返回 null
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
     * 从输入流计算哈希值
     * 
     * 核心逻辑：
     * 1. 解码图片为 Bitmap（仅提取像素数据，忽略 EXIF）
     * 2. 将像素数据复制到 ByteBuffer
     * 3. 计算 ByteBuffer 内容的 SHA-256
     * 
     * @param stream 图片输入流
     * @return 哈希字符串
     */
    private fun calculateHashFromStream(stream: InputStream): String {
        // 1. 解码图片为 Bitmap
        // 使用 BitmapFactory.Options 仅解码像素数据，不处理 EXIF
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            // 不解码 EXIF 信息
            inJustDecodeBounds = false
        }
        
        val bitmap = BitmapFactory.decodeStream(stream, null, options)
            ?: throw IllegalStateException("无法解码图片为 Bitmap")
        
        // 2. 提取像素数据到 ByteBuffer
        // 计算图片大小（字节数）
        val byteCount = bitmap.byteCount
        val buffer = java.nio.ByteBuffer.allocate(byteCount)
        
        // 复制像素数据到 buffer
        bitmap.copyPixelsToBuffer(buffer)
        
        // 回收 Bitmap 释放内存
        if (!bitmap.isRecycled) {
            bitmap.recycle()
        }
        
        // 3. 计算 SHA-256
        val sha256 = MessageDigest.getInstance("SHA-256")
        val hashBytes = sha256.digest(buffer.array())
        
        // 4. 转换为十六进制字符串
        return hashBytes.toHexString()
    }
    
    /**
     * 计算 Bitmap 的 SHA-256 哈希值
     * 
     * @param bitmap 已经解码的 Bitmap 对象
     * @return 哈希字符串
     */
    suspend fun calculateHashFromBitmap(bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        try {
            // 提取像素数据
            val byteCount = bitmap.byteCount
            val buffer = java.nio.ByteBuffer.allocate(byteCount)
            bitmap.copyPixelsToBuffer(buffer)
            
            // 计算 SHA-256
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
     * 
     * @param context Android 上下文
     * @param uris 图片 URI 列表
     * @param onProgress 进度回调（已处理数量，总数量）
     * @return 哈希值列表（与输入顺序对应，失败位置为 null）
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
            
            // 进度回调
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
     * 用于测试目的
     * 
     * @param context Android 上下文
     * @param uri 图片 URI
     * @return 连续计算两次的哈希值是否一致
     */
    suspend fun verifyHashConsistency(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val hash1 = calculateImageHash(context, uri)
        val hash2 = calculateImageHash(context, uri)
        
        hash1 != null && hash1 == hash2
    }
}
