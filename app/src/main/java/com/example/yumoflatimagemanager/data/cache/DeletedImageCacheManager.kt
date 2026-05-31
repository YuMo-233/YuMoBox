package com.example.yumoflatimagemanager.data.cache

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class DeletedImageCacheManager(
    private val context: Context
) {
    private val cacheDir by lazy {
        File(context.filesDir, "deleted_images_cache").apply { mkdirs() }
    }

    companion object {
        private const val THUMBNAIL_MAX_WIDTH = 200
        private const val THUMBNAIL_QUALITY = 70
        private const val MAX_CACHE_AGE_DAYS = 30
        private const val MAX_CACHE_SIZE_BYTES = 100L * 1024 * 1024 // 100 MB
    }

    fun getThumbnailFile(id: Long): File {
        return File(cacheDir, "${id}.jpg")
    }

    suspend fun saveThumbnail(
        id: Long,
        uri: Uri
    ): String = withContext(Dispatchers.IO) {
        val thumbnailFile = getThumbnailFile(id)
        
        try {
            val bitmap = decodeSampledBitmap(uri, THUMBNAIL_MAX_WIDTH)
            if (bitmap != null) {
                FileOutputStream(thumbnailFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, THUMBNAIL_QUALITY, out)
                }
                bitmap.recycle()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        
        thumbnailFile.absolutePath
    }

    private fun decodeSampledBitmap(uri: Uri, maxDim: Int): Bitmap? {
        return try {
            val inputStream = context.contentResolver.openInputStream(uri) ?: return null
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeStream(inputStream, null, options)
            inputStream.close()

            val (width, height) = options.outWidth to options.outHeight
            val scale = calculateScaleFactor(width, height, maxDim)

            val inputStream2 = context.contentResolver.openInputStream(uri) ?: return null
            val options2 = BitmapFactory.Options().apply {
                inJustDecodeBounds = false
                inSampleSize = scale
            }
            val bitmap = BitmapFactory.decodeStream(inputStream2, null, options2)
            inputStream2.close()
            bitmap
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun calculateScaleFactor(width: Int, height: Int, maxDim: Int): Int {
        if (width <= 0 || height <= 0) return 1
        val scale = maxOf(width, height).toFloat() / maxDim.toFloat()
        return maxOf(1, Integer.highestOneBit((scale * 2).toInt()) / 2)
    }

    fun loadThumbnailBitmap(id: Long): Bitmap? {
        val file = getThumbnailFile(id)
        return if (file.exists()) {
            BitmapFactory.decodeFile(file.absolutePath)
        } else {
            null
        }
    }

    suspend fun deleteThumbnail(id: Long) = withContext(Dispatchers.IO) {
        val file = getThumbnailFile(id)
        if (file.exists()) {
            file.delete()
        }
    }

    suspend fun deleteAllThumbnails() = withContext(Dispatchers.IO) {
        cacheDir.listFiles()?.forEach { it.delete() }
    }

    suspend fun getCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        var total = 0L
        cacheDir.listFiles()?.forEach { total += it.length() }
        total
    }

    suspend fun purgeExpired() = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - (MAX_CACHE_AGE_DAYS * 24L * 60 * 60 * 1000)
        cacheDir.listFiles()?.forEach { file ->
            if (file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }

    suspend fun purgeOverLimit() = withContext(Dispatchers.IO) {
        val files = cacheDir.listFiles()?.toList() ?: return@withContext
        var totalSize = files.sumOf { it.length() }

        if (totalSize > MAX_CACHE_SIZE_BYTES) {
            val sortedFiles = files.sortedBy { it.lastModified() }
            for (file in sortedFiles) {
                file.delete()
                totalSize -= file.length()
                if (totalSize <= MAX_CACHE_SIZE_BYTES) break
            }
        }
    }
}
