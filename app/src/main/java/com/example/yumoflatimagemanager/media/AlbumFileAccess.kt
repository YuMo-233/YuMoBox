package com.example.yumoflatimagemanager.media

import android.content.Context
import android.os.Environment
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.CloudAlbumBinding
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.secure.DirectMedia
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.sync.media.CloudMediaDownloadCore
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** 固定相册身份和原始目录。当前写入哪一侧只在提交时决定。 */
internal class AlbumFileAccess(
    val publicDir: File,
    val binding: CloudAlbumBinding? = null
) {
    val id = LocalAlbumKey.idFor(publicDir)

    fun verifyBinding() {
        if (binding != null && CloudAlbumBindings.find(id) != binding) {
            throw IOException("相册绑定已变更，请刷新后重试")
        }
    }

    fun owns(context: Context, file: File): Boolean {
        if (!isAlbumLeaf(file.name) || !DirectMedia.eligible(file) || file.canonicalFile != file) return false
        val dir = file.parentFile ?: return false
        if (!Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) return false
        return dir == publicDir || (dir.name.startsWith('.') &&
            dir == SecureModeManager.resolvePrivateAlbumDir(context, id) &&
            (SecureModeManager.isAlbumPrivate(context, id) || SecureModeManager.shouldHide(context, id)))
    }

    /** 必须在本册锁里调用，不接收界面缓存的私密标记。 */
    fun writeLocation(context: Context): AlbumWriteLocation {
        verifyBinding()
        if (SecureModeManager.publicAlbumDir(context, id) != publicDir || SecureModeManager.needsLocationReview(id)) {
            throw IOException("请先确认相册的原位置")
        }
        if (SecureModeManager.shouldHide(context, id)) {
            val hidden = SecureModeManager.ensurePrivateAlbumDir(context, id)
            return AlbumWriteLocation(hidden, publicDir, hidden = true)
        }
        if (!publicDir.isDirectory && !publicDir.mkdir()) throw IOException("目标相册所在存储不可用")
        if (!Files.isDirectory(publicDir.toPath(), NOFOLLOW_LINKS)) throw IOException("目标目录已变化")
        return AlbumWriteLocation(publicDir, SecureModeManager.resolvePrivateAlbumDir(context, id), hidden = false)
    }

    /** 同一对相册双向移动时都按 ID 顺序取得短锁。 */
    fun <T> withLocks(other: AlbumFileAccess, block: () -> T): T {
        if (id == other.id) return SecureModeManager.withAlbumLock(id, block)
        return SecureModeManager.withAlbumLock(minOf(id, other.id)) {
            SecureModeManager.withAlbumLock(maxOf(id, other.id), block)
        }
    }

    companion object {
        /** 只读系统路径，不查媒体库，用于移动前的归属判断。 */
        fun projectedId(context: Context, album: Album): String =
            album.localAlbumId ?: fixedDirectory(context, album)?.let(LocalAlbumKey::idFor) ?: album.id

        private fun fixedDirectory(context: Context, album: Album): File? {
            LocalAlbumKey.directory(album.id)?.let { return it }
            if (album.type == AlbumType.MAIN || album.type == AlbumType.SYSTEM) {
                return when (album.id) {
                    "camera", "video" -> File(StoragePathCompat.getPublicDirectory(context, Environment.DIRECTORY_DCIM), "Camera")
                    "screenshots" -> File(StoragePathCompat.getPublicDirectory(context, Environment.DIRECTORY_PICTURES), "Screenshots")
                    else -> null
                }
            }
            if (album.type == AlbumType.CUSTOM && album.id.startsWith("custom_") && isAlbumLeaf(album.name)) {
                return File(StoragePathCompat.getPublicDirectory(context, Environment.DIRECTORY_PICTURES), album.name)
            }
            return null
        }

        fun target(context: Context, album: Album): AlbumFileAccess {
            val cloud = album.cloudDriveId != null || album.type == AlbumType.CLOUD || album.id.startsWith("cloud_")
            if (cloud) {
                val binding = CloudAlbumBindings.find(album.id) ?: throw IOException("无法确认目标云相册")
                if ((album.localAlbumId != null && album.localAlbumId != binding.localAlbumId) ||
                    (album.cloudDriveId != null && binding.driveId != album.cloudDriveId)
                ) {
                    throw IOException("目标云相册已变化")
                }
                val id = binding.localAlbumId ?: run {
                    val cached = ConfigManager.readMediaSyncState(binding.accountId).albums[binding.driveId]
                        ?: throw IOException("目标云相册不可用")
                    CloudMediaDownloadCore.bindLocalAlbum(context, binding.accountId, cached)
                        ?: throw IOException("无法创建本机相册")
                }
                val bound = CloudAlbumBindings.find(id)
                if (bound == null || bound.cloudAlbumId != binding.cloudAlbumId || bound.localAlbumId != id) {
                    throw IOException("相册绑定已变更")
                }
                val original = SecureModeManager.publicAlbumDir(context, id) ?: throw IOException("未知本机目录")
                return AlbumFileAccess(original, bound)
            }
            val dir = fixedDirectory(context, album) ?: SecureModeManager.publicAlbumDir(context, album.id)
                ?: throw IOException("无法唯一确认目标目录")
            if (!isAlbumLeaf(dir.name)) throw IOException("目标目录无效")
            val id = LocalAlbumKey.idFor(dir)
            if (SecureModeManager.publicAlbumDir(context, id) != dir) throw IOException("相册位置已变化")
            return AlbumFileAccess(dir)
        }

        fun source(context: Context, albumId: String, file: File, linked: Boolean): AlbumFileAccess {
            val binding = if (linked || albumId.startsWith("cloud_")) CloudAlbumBindings.find(albumId) else null
            if (linked && binding == null) throw IOException("无法确认来源账号")
            val dir = SecureModeManager.publicAlbumDir(context, binding?.localAlbumId ?: albumId)
                ?: throw IOException("无法确认源相册")
            val album = AlbumFileAccess(dir, binding)
            if (!album.owns(context, file)) throw IOException("文件已不在源相册本层")
            return album
        }
    }
}
