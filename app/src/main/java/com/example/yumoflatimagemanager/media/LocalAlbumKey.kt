package com.example.yumoflatimagemanager.media

import android.content.Context
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.CloudAlbumKey
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import java.io.File
import java.util.Base64

/** 只编码原目录的绝对路径（包含卷）。隐藏、暂时离线和显示名变化均不需要访问文件系统。 */
object LocalAlbumKey {
    private const val PREFIX = "local_"
    private const val ALIASES = "local_album_display_names"

    fun idFor(directory: File): String {
        val path = directory.absoluteFile.normalize().path
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(path.toByteArray())
    }

    fun directory(id: String): File? {
        if (!id.startsWith(PREFIX)) return null
        val path = try {
            Base64.getUrlDecoder().decode(id.substring(PREFIX.length)).toString(Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            return null
        }
        // 非规范编码、路径穿越、卷根以外的相对地址都不能成为目录绑定。
        val dir = File(path)
        return dir.takeIf { it.isAbsolute && it.parent != null && '\u0000' !in path && idFor(it) == id }
    }

    /** 供系统相册识别和旧名迁移使用，永远返回真实原目录的末级名。 */
    fun displayName(id: String): String = directory(id)?.name ?: id

    /** 旧排序和分类引用仅在目录唯一时继承，绝不据此写文件或接入云端。 */
    internal fun uniqueLegacyIds(ids: Iterable<String>): Map<String, String> =
        ids.distinct().filter { directory(it) != null }.groupBy(::displayName)
            .mapNotNull { (name, matches) -> matches.singleOrNull()?.let { name to it } }.toMap()

    /** 先比较最近一级父目录，只有同一级仍然相同时才向上比较，直到存储卷。 */
    internal fun withLocations(albums: List<Album>): List<Album> {
        val duplicates = albums.groupBy { it.name }.values.filter { it.size > 1 }
        val labels = mutableMapOf<String, String>()
        for (group in duplicates) {
            val choices = group.associate { it.id to locations(it) }
            val proposed = choices.mapValues { (id, parts) ->
                parts.withIndex().firstOrNull { (index, label) ->
                    choices.none { (otherId, other) -> otherId != id && other.getOrNull(index) == label }
                }?.value ?: parts.first()
            }
            for ((label, matches) in proposed.entries.groupBy { it.value }) {
                matches.sortedBy { it.key }.forEachIndexed { index, entry ->
                    labels[entry.key] = if (matches.size == 1) label else "$label ${index + 1}"
                }
            }
        }
        return albums.map { if (it.locationLabel == labels[it.id]) it else it.copy(locationLabel = labels[it.id]) }
    }

    private fun locations(album: Album): List<String> {
        val dir = directory(album.id)
        if (dir != null) {
            val parts = generateSequence(dir.parentFile) { it.parentFile }.map { parent ->
                when {
                    parent.path.startsWith("/storage/emulated/") && parent.parent == "/storage/emulated" -> "内部存储"
                    parent.parent == "/storage" -> "存储卡 ${parent.name}"
                    else -> parent.name.ifBlank { "本机" }
                }
            }.toList()
            return if (dir.name == album.name) parts else listOf(dir.name) + parts
        }
        val key = CloudAlbumKey.parse(album.id)
        if (key != null) {
            val provider = if (key.provider == CloudProvider.ONEDRIVE) "OneDrive" else "阿里云盘"
            return listOf("$provider · ${key.home.take(6)}", "$provider · ${key.driveId.takeLast(6)}")
        }
        return listOf(when (album.type) {
            AlbumType.CLOUD -> "云端 · ${album.cloudDriveId?.takeLast(6).orEmpty()}"
            AlbumType.MAIN, AlbumType.GROUPED -> "系统相册"
            else -> "本机"
        })
    }

    fun setDisplayName(context: Context, albumId: String, name: String) {
        if (directory(albumId) == null || name.isBlank()) return
        context.getSharedPreferences(ALIASES, Context.MODE_PRIVATE).edit().putString(albumId, name).apply()
    }

    internal fun title(context: Context, albumId: String, fallback: String = displayName(albumId)): String =
        context.getSharedPreferences(ALIASES, Context.MODE_PRIVATE).getString(albumId, null) ?: fallback
}
