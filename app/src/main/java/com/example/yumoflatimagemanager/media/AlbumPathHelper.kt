package com.example.yumoflatimagemanager.media

import android.os.Environment
import java.io.File

/**
 * 相册路径辅助工具，负责生成和验证相册文件夹路径
 */
object AlbumPathHelper {

    /**
     * 不允许作为文件夹名的字符
     */
    private val INVALID_CHARS = setOf('/', '\\', '*', '?', '"', '<', '>', '|', ':')

    /**
     * 检查相册名称是否可以作为有效的文件夹名
     */
    fun isValidAlbumName(name: String): Boolean {
        if (name.isBlank()) return false
        if (name.startsWith(".")) return false
        if (name.any { it in INVALID_CHARS }) return false
        return true
    }

    /**
     * 获取新相册的目标文件夹路径
     * 根据设备默认相册存储位置决定（Pictures 目录）
     */
    fun getNewAlbumFolderPath(albumName: String): String {
        val baseDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        return File(baseDir, albumName).absolutePath
    }

    /**
     * 创建相册文件夹
     */
    fun createAlbumFolder(path: String): Boolean {
        return try {
            val dir = File(path)
            if (!dir.exists()) {
                dir.mkdirs()
            }
            dir.exists() && dir.isDirectory
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 删除空相册文件夹
     */
    fun deleteEmptyAlbumFolder(path: String): Boolean {
        return try {
            val dir = File(path)
            if (dir.exists() && dir.isDirectory) {
                val files = dir.listFiles()
                if (files == null || files.isEmpty()) {
                    dir.delete()
                } else {
                    false
                }
            } else {
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 检查文件夹是否为空
     */
    fun isFolderEmpty(path: String): Boolean {
        return try {
            val dir = File(path)
            if (dir.exists() && dir.isDirectory) {
                val files = dir.listFiles()
                files == null || files.isEmpty()
            } else {
                true
            }
        } catch (e: Exception) {
            true
        }
    }
}
