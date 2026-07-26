package com.example.yumoflatimagemanager.utils

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File

object StoragePathCompat {

    private const val YUMOBOX_DIR_NAME = "YuMoBox"

    fun getExternalStorageDirectory(context: Context): File {
        val primary = try {
            Environment.getExternalStorageDirectory()
        } catch (e: Exception) {
            null
        }
        if (primary != null && primary.exists()) {
            return primary
        }
        val fallback = context.getExternalFilesDir(null)?.parentFile
        if (fallback != null && fallback.exists()) {
            return fallback
        }
        return primary ?: context.getExternalFilesDir(null)?.parentFile ?: File("")
    }

    fun getYuMoBoxDirectory(context: Context): File {
        return File(Environment.getExternalStorageDirectory(), YUMOBOX_DIR_NAME).also { dir ->
            if (!dir.exists()) dir.mkdirs()
        }
    }

    fun getPublicDirectory(context: Context, type: String): File {
        val dir = when (type) {
            Environment.DIRECTORY_PICTURES -> Environment.DIRECTORY_PICTURES
            Environment.DIRECTORY_DCIM -> Environment.DIRECTORY_DCIM
            Environment.DIRECTORY_MOVIES -> Environment.DIRECTORY_MOVIES
            Environment.DIRECTORY_DOWNLOADS -> Environment.DIRECTORY_DOWNLOADS
            else -> Environment.DIRECTORY_PICTURES
        }
        return try {
            Environment.getExternalStoragePublicDirectory(dir)
        } catch (e: Exception) {
            val externalStorage = getExternalStorageDirectory(context)
            when (type) {
                Environment.DIRECTORY_DCIM -> File(externalStorage, "DCIM")
                Environment.DIRECTORY_MOVIES -> File(externalStorage, "Movies")
                Environment.DIRECTORY_DOWNLOADS -> File(externalStorage, "Download")
                else -> File(externalStorage, "Pictures")
            }
        }
    }

    fun isDirectoryAccessible(file: File): Boolean {
        return try {
            file.exists() && file.isDirectory
        } catch (e: Exception) {
            false
        }
    }
}
