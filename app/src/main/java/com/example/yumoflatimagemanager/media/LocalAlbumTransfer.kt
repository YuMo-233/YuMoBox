package com.example.yumoflatimagemanager.media

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes

/** 文件名只能表示本层的一项。不能让路径分隔符、隐藏名或目录进入文件操作。 */
internal fun isAlbumLeaf(name: String): Boolean =
    name.isNotBlank() && !name.startsWith('.') && name.none { it == '/' || it == '\\' || it.isISOControl() }

/** 一次选中的文件版本，换成同名新文件时不能继续删源。 */
internal data class LocalFileVersion(val key: Any?, val size: Long, val modifiedMillis: Long) {
    companion object {
        fun read(file: File): LocalFileVersion {
            val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!attrs.isRegularFile || attrs.size() == 0L) throw IOException("源文件不可用或还在写入")
            return LocalFileVersion(attrs.fileKey(), attrs.size(), attrs.lastModifiedTime().toMillis())
        }
    }
}

/** 锁内按最新目标生成。另一侧可能仍有尚未归位的同名照片。 */
internal data class AlbumWriteLocation(val directory: File, val other: File, val hidden: Boolean) {
    fun destination(name: String, allowSuffix: Boolean = true): File {
        if (!isAlbumLeaf(name)) throw IOException("文件名无效")
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) throw IOException("目标目录不可用")
        fun available(candidate: String): Boolean =
            Files.notExists(File(directory, candidate).toPath(), NOFOLLOW_LINKS) &&
                Files.notExists(File(other, candidate).toPath(), NOFOLLOW_LINKS)
        if (available(name)) return File(directory, name)
        if (!allowSuffix) throw IOException("相册已有同名文件")
        val stem = name.substringBeforeLast('.')
        val extension = name.removePrefix(stem)
        val suffix = Regex("""\((\d+)\)$""").find(stem)
        val base = suffix?.let { stem.take(it.range.first) } ?: stem
        var n = suffix?.groupValues?.get(1)?.toIntOrNull() ?: 0
        // 不可读的位置不能靠无限尝试新名字绕开。
        repeat(10_000) {
            if (n == Int.MAX_VALUE) n = 0
            val candidate = "$base(${++n})$extension"
            if (available(candidate)) return File(directory, candidate)
        }
        throw IOException("无法确认可用文件名")
    }
}

/** 只有最终的文件位置变更在相册锁内，临时副本不会进入图库。 */
internal object LocalAlbumTransfer {
    data class Result(val file: File, val hidden: Boolean, val renamed: Boolean, val version: LocalFileVersion)

    /**
     * 仅适用于用户明确发起的本机移动或复制。安全模式切换本身不走跨卷复制。
     * [commit] 负责在源册、目标册短锁里复核绑定和目录，失败直接抛出，不能退回公开路径。
     */
    fun transfer(
        source: File,
        version: LocalFileVersion,
        name: String,
        move: Boolean,
        stagingParent: () -> File,
        commit: ((AlbumWriteLocation) -> Result?) -> Result?,
        checkActive: () -> Unit = {},
        beforePublish: (AlbumWriteLocation) -> Unit = {}
    ): Result {
        if (!isAlbumLeaf(name)) throw IOException("文件名无效")
        fun publish(temp: File?): Result? = commit { location ->
            checkActive()
            if (version != LocalFileVersion.read(source)) throw IOException("源文件已变更")
            if (move && source.parentFile in listOf(location.directory, location.other)) {
                throw IOException("文件已在目标相册")
            }
            val target = location.destination(name)
            val incoming = temp ?: source
            val finalVersion = if (temp == null) version else LocalFileVersion.read(temp)
            beforePublish(location)
            if (version != LocalFileVersion.read(source) || !Files.notExists(target.toPath(), NOFOLLOW_LINKS) ||
                !Files.notExists(File(location.other, target.name).toPath(), NOFOLLOW_LINKS)
            ) {
                throw IOException("源文件或目标位置已变化")
            }
            if (!incoming.renameTo(target)) {
                if (temp != null) throw IOException("无法写入目标目录")
                null
            } else {
                if (move && temp != null && (LocalFileVersion.read(source) != version || !source.delete())) {
                    // 保留已写入的副本，不把本次失败记作允许删除云端原件的成功。
                    throw IOException("已复制，但未能移除原文件")
                }
                Result(target, location.hidden, temp == null, finalVersion)
            }
        }
        if (move) publish(null)?.let { return it }

        // 临时副本放到同卷应用缓存，整册切换不会改变它的路径。
        val temp = File.createTempFile(".yumobox-", ".pending", stagingParent())
        try {
            val copied = source.inputStream().use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var bytes = 0L
                    while (true) {
                        checkActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        bytes += count
                    }
                    bytes
                }
            }
            if (copied != version.size || temp.length() != copied) throw IOException("复制不完整")
            temp.setLastModified(version.modifiedMillis)
            return publish(temp) ?: throw IOException("未能写入目标相册")
        } finally {
            temp.delete()
        }
    }
}
