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
        val targetSeconds = takenTimeMillis / 1000
        val ext = file.extension.lowercase(Locale.ROOT)
        // **EXIF 必须先写、mtime 后设**：`exif.saveAttributes()` 会重写文件、把 mtime 顶回"现在"；
        // 若先设 mtime 再写 EXIF，mtime 会被覆盖掉（真机实测：日期写不进去）。
        if (ext in EXIF_WRITABLE_EXTENSIONS) {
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
        }
        // **mtime 不受扩展名白名单限制**：gif/mp4 等写不了 EXIF，但 mtime 必须对齐，
        // 否则它们下载后日期永远停在"下载时刻"（真机缺陷）。
        if (file.lastModified() / 1000 != targetSeconds) {
            if (!file.setLastModified(targetSeconds * 1000L)) return false
        }
        rescan(context, file)
        return true
    }

    // ==================== 下载后时间校正（保序红线） ==================== //

    /**
     * 只把文件 mtime 对齐到 [takenTimeMillis]（并重扫），**不碰 EXIF**。不受扩展名限制。
     * 用于"下载文件自带正确 EXIF"时：拍摄时间以文件为准，只需让媒体库排序键(mtime)一致。
     */
    fun alignModifyTime(context: Context, uri: Uri, takenTimeMillis: Long): Boolean {
        val file = resolveWritableFile(uri) ?: return false
        val targetSeconds = takenTimeMillis / 1000
        if (file.lastModified() / 1000 != targetSeconds) {
            if (!file.setLastModified(targetSeconds * 1000L)) return false
        }
        rescan(context, file)
        return true
    }

    /**
     * 从已下载文件读取其自带的拍摄时间（EXIF `DateTimeOriginal`，退 `DateTime`）。
     * 读到即说明这个文件"知道自己何时拍的"，下载侧就不该用云端值覆盖它。
     * @return 毫秒；无 EXIF / 解析失败返回 null
     */
    fun readTakenTimeFromExif(file: File): Long? {
        if (file.extension.lowercase(Locale.ROOT) !in EXIF_WRITABLE_EXTENSIONS) return null
        return runCatching {
            val exif = ExifInterface(file.absolutePath)
            val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            val offset = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
                ?: exif.getAttribute(ExifInterface.TAG_OFFSET_TIME)
            parseExifDateToMillis(raw, offset, java.time.ZoneId.systemDefault())
        }.getOrNull()
    }

    /**
     * 下载落盘后的**统一时间校正入口**（保序红线）。优先级：
     * 1. 文件自带 EXIF 拍摄时间 → **只对齐 mtime，绝不动 EXIF**（原图真实时间优先）；
     * 2. 无 EXIF 且云端时间可信（真来自 `createdDateTime`）→ 写回 EXIF + mtime；
     * 3. 都不可用 → 不动（绝不拿"上传时刻"冒充拍摄时间）。
     *
     * @param cloudMillis 云端记录的拍摄时间
     * @param cloudTrusted 该值是否可信（来自 `createdDateTime` 而非 `lastModifiedDateTime` 回退）
     * @return 是否做了任何写入
     */
    fun finalizeDownloadedTime(
        context: Context,
        file: File,
        cloudMillis: Long,
        cloudTrusted: Boolean
    ): Boolean {
        if (!file.exists()) return false
        val uri = Uri.fromFile(file)
        val ownExif = readTakenTimeFromExif(file)
        if (ownExif != null && ownExif > 0) {
            return alignModifyTime(context, uri, ownExif)
        }
        if (cloudTrusted && cloudMillis > 0) {
            return updateTakenTimeWithExif(context, uri, cloudMillis)
        }
        return false
    }

    /**
     * EXIF 日期串 + 时区偏移 → 毫秒。纯函数，便于 JVM 单测。
     *
     * EXIF 格式 `yyyy:MM:dd HH:mm:ss`；offset 形如 `+08:00`。offset 缺失/非法时用 [zone]
     * （与写入侧 [toExifTime] 使用系统默认时区一致，保证来回一致）。拒绝占位值 `0000:00:00 00:00:00`。
     */
    fun parseExifDateToMillis(raw: String?, offset: String?, zone: java.time.ZoneId): Long? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.startsWith("0000:00:00")) return null
        val local = runCatching {
            java.time.LocalDateTime.parse(
                trimmed,
                java.time.format.DateTimeFormatter.ofPattern(EXIF_DATE_PATTERN, Locale.US)
            )
        }.getOrNull() ?: return null
        if (local.year < 1970) return null
        val zoned = runCatching {
            val z = if (offset != null && Regex("^[+-]\\d{2}:\\d{2}$").matches(offset.trim())) {
                java.time.ZoneOffset.of(offset.trim())
            } else zone
            java.time.ZonedDateTime.of(local, z)
        }.getOrNull() ?: return null
        return zoned.toInstant().toEpochMilli()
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
