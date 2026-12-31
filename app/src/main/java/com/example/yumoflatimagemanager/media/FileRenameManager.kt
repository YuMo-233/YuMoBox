package com.example.yumoflatimagemanager.media

import android.content.Context
import android.media.MediaScannerConnection
import android.util.Log
import com.example.yumoflatimagemanager.permissions.PermissionsManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import java.io.File

object FileRenameManager {
    /** 相册改显示名，保留原目录、相册 ID 和全部下级的路径。 */
    fun renameFolder(context: Context, oldPath: String, newName: String): Boolean {
        val dir = File(oldPath)
        if (!dir.isAbsolute || !dir.isDirectory || !isAlbumLeaf(dir.name) || !isAlbumLeaf(newName)) return false
        LocalAlbumKey.setDisplayName(context, LocalAlbumKey.idFor(dir), newName)
        return true
    }

    /** 单文件改名不得覆盖另一侧待恢复的同名文件，也不能顺带把隐藏中的文件公开。 */
    fun renameFile(context: Context, oldPath: String, newName: String, albumId: String? = null): Boolean {
        if (!isAlbumLeaf(newName) || !PermissionsManager.hasRequiredPermissions(context)) return false
        val source = File(oldPath)
        val dir = source.parentFile ?: return false
        if (!source.isAbsolute || !isAlbumLeaf(source.name)) return false
        return try {
            val id = albumId ?: if (dir.name.startsWith('.')) {
                SecureModeManager.getPrivateAlbumIds(context).singleOrNull {
                    SecureModeManager.resolvePrivateAlbumDir(context, it) == dir
                } ?: return false
            } else LocalAlbumKey.idFor(dir)
            val album = AlbumFileAccess.source(context, id, source, linked = false)
            val name = if (source.extension.isBlank()) newName else "$newName.${source.extension}"
            val before = LocalFileVersion.read(source)
            val result = SecureModeManager.withAlbumLock(album.id) {
                if (!album.owns(context, source) || LocalFileVersion.read(source) != before) return@withAlbumLock null
                val location = album.writeLocation(context)
                // 等待原文件完成切换后再改名，避免把隐藏状态的旧路径当作公开目录。
                if (location.directory != dir) return@withAlbumLock null
                val target = location.destination(name, allowSuffix = false)
                if (SecureModeManager.shouldHide(context, album.id) != location.hidden ||
                    LocalFileVersion.read(source) != before || target.exists() || !source.renameTo(target)
                ) return@withAlbumLock null
                if (location.hidden) {
                    runCatching {
                        val times = SecureModeManager.loadAlbumTimestampsCache(dir.path)[source.name]
                        if (times != null) SecureModeManager.upsertAlbumTimestampCache(
                            dir.path, name, times.first, times.second, times.third
                        )
                    }.onFailure { Log.w("FileRenameManager", "改名后更新私密时间失败", it) }
                }
                target
            } ?: return false
            if (!dir.name.startsWith('.')) {
                runCatching {
                    if (SecureModeManager.shouldHide(context, album.id)) return@runCatching
                    MediaScannerConnection.scanFile(context, arrayOf(result.path, source.path), null, null)
                }.onFailure { Log.w("FileRenameManager", "改名后更新媒体库失败", it) }
            }
            true
        } catch (e: Exception) {
            Log.w("FileRenameManager", "文件改名失败", e)
            false
        }
    }
}
