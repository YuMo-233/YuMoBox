package com.example.yumoflatimagemanager.media

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import ando.file.core.FileLogger
import ando.file.core.FileUri
import androidx.exifinterface.media.ExifInterface
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 媒体时间戳更新器。
 *
 * 本类不自研底层实现，只做编排：
 * - Uri -> 真实文件路径：委托 FileOperator（FileUri.getPathByUri，兼容分区存储的成熟适配）；
 * - 拍摄时间写入 EXIF：委托 androidx.exifinterface（官方库）；
 * - 剩余平台必需动作：File.setLastModified + MediaScannerConnection.scanFile（让 MediaStore 的
 *   DATE_MODIFIED/DATE_TAKEN 与文件/EXIF 同步），以及 ContentResolver 回退。
 *
 * 关键背景：MediaStore 的 DATE_MODIFIED 由文件 mtime 同步而来，直接 update 该列对非本应用
 * 创建的媒体无效（即使已授予“所有文件访问”），因此必须改真实文件再触发重扫。
 */
object TimeMetadataUpdater {

    private const val TAG = "TimeMetadataUpdater"

    /** EXIF 时间字段要求形如 yyyy:MM:dd HH:mm:ss */
    private const val EXIF_DATE_PATTERN = "yyyy:MM:dd HH:mm:ss"

    /** 支持 exifinterface 属性写入的图片格式白名单（视频/GIF 等只能走回退路径） */
    private val EXIF_WRITABLE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "webp", "heic", "heif",
        "dng", "cr2", "nef", "nrw", "arw", "rw2", "orf", "pef", "srw", "raf"
    )

    /**
     * 更新媒体的“修改时间”。
     *
     * 先尝试改真实文件 mtime 并触发重扫；文件不可写时回退为直接更新 MediaStore 的
     * DATE_MODIFIED（对本应用自有媒体或旧系统有效）。
     *
     * @return 是否成功
     */
    fun updateModifyTime(context: Context, uri: Uri, modifyTimeMillis: Long): Boolean {
        if (applyModifyTimeToFile(context, uri, modifyTimeMillis)) {
            return true
        }
        // 回退路径：适合本应用自有媒体 / Android 10 以下等系统仍允许直接改库的场景
        val updated = runCatching {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DATE_MODIFIED, modifyTimeMillis / 1000)
            }
            context.contentResolver.update(uri, values, null, null) > 0
        }.getOrDefault(false)
        Log.w(TAG, "modifyTime: 文件路径失败, fallback update=$updated uri=$uri")
        return updated
    }

    /**
     * 更新媒体的“拍摄时间”：同时写 EXIF（DateTimeOriginal 系列）与文件 mtime，
     * 让系统相册按拍摄时间与修改时间排序都一致。
     *
     * @return 是否成功
     */
    fun updateTakenTimeWithExif(context: Context, uri: Uri, takenTimeMillis: Long): Boolean {
        if (applyTakenTimeToFile(context, uri, takenTimeMillis)) {
            return true
        }
        // 回退路径：无法写真实文件时，直接更新 MediaStore 的 DATE_TAKEN / DATE_MODIFIED
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DATE_TAKEN, takenTimeMillis)
                put(MediaStore.MediaColumns.DATE_MODIFIED, takenTimeMillis / 1000)
            }
            context.contentResolver.update(uri, values, null, null) > 0
        }.getOrDefault(false)
    }

    /**
     * 文件路径方案：改文件 mtime（同步修改时间）并重扫。
     * MediaStore 的 DATE_MODIFIED 在重扫后会取文件 mtime，故对“所有文件访问”的真机有效。
     */
    private fun applyModifyTimeToFile(context: Context, uri: Uri, modifyTimeMillis: Long): Boolean {
        val file = resolveWritableFile(uri)
        if (file == null) {
            Log.w(TAG, "modifyTime: 解析可写文件路径失败 uri=$uri")
            return false
        }
        val targetSeconds = modifyTimeMillis / 1000
        if (file.lastModified() / 1000 == targetSeconds) {
            Log.i(TAG, "modifyTime: 文件已是目标时间 path=${file.path}")
            return true
        }
        val setOk = file.setLastModified(targetSeconds * 1000L)
        Log.i(TAG, "modifyTime: setLastModified=$setOk targetSeconds=$targetSeconds path=${file.path}")
        if (!setOk) return false
        // 回读校验：部分机型 setLastModified 返回 true 但实际未生效
        val actual = file.lastModified() / 1000
        if (actual != targetSeconds) {
            Log.w(TAG, "modifyTime: 回读校验不符 actual=$actual target=$targetSeconds path=${file.path}")
            return false
        }
        rescan(context, file)
        Log.i(TAG, "takenTime: EXIF+mtime 已写入 targetSeconds=$targetSeconds path=${file.path}")
        return true
    }

    /**
     * 文件路径方案：写 EXIF 拍摄时间（含时区偏移）再把文件 mtime 同步为同一时刻并重扫。
     * EXIF 写入由 androidx.exifinterface 完成；重扫后系统会从 EXIF 反填 DATE_TAKEN。
     */
    private fun applyTakenTimeToFile(context: Context, uri: Uri, takenTimeMillis: Long): Boolean {
        val file = resolveWritableFile(uri) ?: return false
        if (file.extension.lowercase(Locale.ROOT) !in EXIF_WRITABLE_EXTENSIONS) return false

        val exifWritten = runCatching {
            val exif = ExifInterface(file.absolutePath)
            // EXIF 记录的是本地墙钟时间，需同时写入相对 UTC 的偏移，否则扫描器可能把无偏移
            // 时间误判为 UTC，导致最终 DATE_TAKEN 相差一个时区
            val (localTime, offset) = toExifTime(takenTimeMillis)
            exif.setAttribute(ExifInterface.TAG_DATETIME, localTime)
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, localTime)
            exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, localTime)
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset)
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset)
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset)
            exif.saveAttributes()
            true
        }.getOrElse { e ->
            FileLogger.e("$TAG write exif failed: ${e.message}")
            false
        }
        if (!exifWritten) return false

        val targetSeconds = takenTimeMillis / 1000
        if (file.lastModified() / 1000 != targetSeconds) {
            if (!file.setLastModified(targetSeconds * 1000L)) return false
        }
        rescan(context, file)
        return true
    }

    /** 解析真实路径并确保可写；解析失败 / 无写权限时返回 null（交由回退路径处理） */
    private fun resolveWritableFile(uri: Uri): File? {
        // file:// 直用路径即可；FileOperator 对 file uri 会走 MediaStore 反查，像私密相册这类
        // 未入 MediaStore 的文件会反查不到而返回 null，故此处直接取 uri.path
        val path = if (uri.scheme == ContentResolver.SCHEME_FILE) {
            uri.path
        } else {
            runCatching { FileUri.getPathByUri(uri) }.getOrNull()
        }
        if (path.isNullOrBlank()) {
            Log.w(TAG, "resolveWritableFile: 未解析到文件路径 uri=$uri")
            return null
        }
        val file = File(path)
        if (!file.exists()) {
            Log.w(TAG, "resolveWritableFile: 文件不存在 path=$path uri=$uri")
            return null
        }
        if (!file.canWrite()) {
            Log.w(TAG, "resolveWritableFile: 无写权限 path=$path uri=$uri")
            return null
        }
        return file
    }

    /** 触发媒体扫描，使 MediaStore 重扫后按文件 mtime / EXIF 刷新 DATE_MODIFIED 与 DATE_TAKEN */
    private fun rescan(context: Context, file: File) {
        runCatching {
            android.media.MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                null,
                null
            )
        }
    }

    /** 毫秒时间戳 -> EXIF 字符串与当前时区偏移；分钟取整可被 ±HH:mm 表示 */
    private fun toExifTime(timeMillis: Long): Pair<String, String> {
        val zone = TimeZone.getDefault()
        val formatter = SimpleDateFormat(EXIF_DATE_PATTERN, Locale.getDefault()).apply {
            timeZone = zone
        }
        val offsetMs = zone.getOffset(timeMillis)
        val absMinutes = kotlin.math.abs(offsetMs) / 60000L
        val sign = if (offsetMs < 0) "-" else "+"
        val hh = (absMinutes / 60).toString().padStart(2, '0')
        val mm = (absMinutes % 60).toString().padStart(2, '0')
        return formatter.format(Date(timeMillis)) to "$sign$hh:$mm"
    }
}
