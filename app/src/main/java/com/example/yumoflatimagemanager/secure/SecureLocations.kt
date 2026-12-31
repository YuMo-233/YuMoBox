package com.example.yumoflatimagemanager.secure

import android.content.Context
import android.os.Environment
import com.example.yumoflatimagemanager.media.AlbumPathManager
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import com.example.yumoflatimagemanager.utils.SyncRoot
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID

internal object DirectMedia {
    private val videos = setOf("mp4", "3gp", "3gpp", "webm", "mkv", "mov", "m4v", "avi", "mpeg", "mpg", "ts", "mts", "m2ts", "flv", "wmv")
    private val photos = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "dng", "tif", "tiff", "jpe", "jxl", "arw", "cr2", "cr3", "nef", "orf", "raf", "rw2", "pef", "srw")
    fun isVideo(file: File) = file.extension.lowercase() in videos
    fun isMediaName(file: File) = !file.name.startsWith('.') &&
        (isVideo(file) || file.extension.lowercase() in photos)
    fun eligible(file: File) = isMediaName(file) && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)
}

internal fun requireSafe(ok: Boolean, message: String) {
    if (!ok) throw IOException(message)
}

internal fun File.occupied() = !Files.notExists(toPath(), NOFOLLOW_LINKS)
internal fun File.realDirectory() = Files.isDirectory(toPath(), NOFOLLOW_LINKS)

/** 每个位置的归属只在本机保存。隐藏目录必须同时匹配本机记录和目录内的随机标记。 */
internal class SecureLocations(private val context: Context) {
    val prefs = context.getSharedPreferences("secure_locations_v1", Context.MODE_PRIVATE)
    private val roots by lazy { storageRoots(context) }

    private fun checked(dir: File): File {
        val path = dir.absoluteFile
        requireSafe(path.name.isNotBlank() && !path.name.startsWith('.') &&
            path.canonicalFile == path && roots.any { path != it && path.startsWith(it) } &&
            path.parentFile?.realDirectory() == true, "原目录不可用或存储卷已离线")
        return path
    }

    fun original(id: String): File? {
        LocalAlbumKey.directory(id)?.let { return checked(it) }
        prefs.getString("origin:$id", null)?.let { return checked(File(it)) }
        val candidates = candidates(id)
        requireSafe(candidates.size <= 1, "旧相册重名，请重新选择位置")
        return candidates.singleOrNull()?.let(::checked)
    }

    fun candidates(id: String): List<File> {
        if (id.startsWith("cloud_") || id.startsWith("local_") || id.isBlank() ||
            File(id).name != id || id.startsWith('.')) return emptyList()
        // 仅旧版裸名需要探测。公开目录和同位置的点号目录算作同一个候选。
        val candidates = linkedSetOf<File>()
        for (name in listOf(id, ".$id")) {
            val paths = AlbumPathManager.getAllAlbumRealPaths(context, name).map(::File) +
                roots.flatMap { root -> listOf("", "DCIM", "Pictures", "Download", SyncRoot.ROOT_NAME).map {
                    File(File(root, it), name)
                } }
            paths.filter { it.name == name && it.realDirectory() }.forEach { candidates.add(File(it.parentFile, id)) }
        }
        return candidates.sortedBy { it.path }
    }

    fun remember(id: String, dir: File) {
        if (LocalAlbumKey.directory(id) == null && prefs.getString("origin:$id", null) == null) {
            requireSafe(prefs.edit().putString("origin:$id", checked(dir).path).commit(), "无法保存相册位置")
        }
    }

    fun markManaged(dir: File) {
        val path = checked(dir).path
        requireSafe(prefs.edit().putBoolean("managed:$path", true).commit(), "无法登记新目录")
    }

    fun managed(dir: File) = prefs.getBoolean("managed:${dir.path}", false)
    fun disown(dir: File) = prefs.edit().remove("managed:${dir.path}").commit()

    data class Location(val original: File, val hidden: File, val key: String) {
        val marker get() = File(hidden, ".ym-$key")
        val nomedia get() = File(hidden, ".nomedia")
        fun owns() = hidden.realDirectory() && Files.isRegularFile(marker.toPath(), NOFOLLOW_LINKS) && marker.length() == 0L
        fun ready() = owns() && Files.isRegularFile(nomedia.toPath(), NOFOLLOW_LINKS)
        fun initialize() {
            requireSafe(hidden.realDirectory() && (owns() || marker.createNewFile()), "无法登记隐藏目录")
            if (!nomedia.occupied()) requireSafe(nomedia.createNewFile(), "无法设置隐藏标记")
            requireSafe(ready(), "隐藏标记不可用")
        }
    }

    fun registered(dir: File): Location? {
        val token = prefs.getString("token:${dir.path}", null) ?: return null
        val name = prefs.getString("hidden:${dir.path}", null) ?: return null
        requireSafe(name == ".${dir.name}" || name == ".ym-private-$token", "隐藏位置记录错误")
        return Location(dir, File(dir.parentFile, name), token)
    }

    fun reserve(dir: File, adoptLegacy: Boolean = false): Location {
        registered(dir)?.let { return it }
        val token = UUID.randomUUID().toString()
        val dot = File(dir.parentFile, ".${dir.name}")
        val dest = if (adoptLegacy || !dot.occupied() && dot.name.toByteArray().size <= 255) dot
            else File(dir.parentFile, ".ym-private-$token")
        requireSafe(prefs.edit().putString("token:${dir.path}", token)
            .putString("hidden:${dir.path}", dest.name).commit(), "无法记录隐藏位置")
        return Location(dir, dest, token)
    }

    fun ensureHidden(dir: File): File {
        val location = reserve(checked(dir))
        if (!location.hidden.occupied()) {
            requireSafe(location.hidden.mkdir(), "无法创建私密目录")
            location.initialize()
        }
        requireSafe(location.ready(), "隐藏位置已被占用，保留原件")
        return location.hidden
    }

    fun release(location: Location) {
        if (!location.hidden.occupied()) {
            requireSafe(prefs.edit().remove("token:${location.original.path}")
                .remove("hidden:${location.original.path}").commit(), "无法更新相册位置")
        }
    }

    private fun storageRoots(context: Context): Set<File> {
        val roots = mutableSetOf<java.io.File>()
        // 主存储
        try {
            val primary = Environment.getExternalStorageDirectory()
            if (primary.exists()) roots.add(primary)
        } catch (_: Exception) {}

        // 通过 getExternalFilesDirs 发现所有外部卷（含 SD 卡）
        try {
            val filesDirs = context.getExternalFilesDirs(null)
            filesDirs.forEach { dir ->
                if (dir != null && dir.exists()) {
                    // 从 /storage/XXXX/Android/data/... 回溯到 /storage/XXXX
                    var p = dir.parentFile
                    while (p != null && p.name != "Android") { p = p.parentFile }
                    p?.parentFile?.let { if (it.exists()) roots.add(it) }
                }
            }
        } catch (_: Exception) {}
        return roots.filterTo(linkedSetOf()) { it.isDirectory }
    }

}
