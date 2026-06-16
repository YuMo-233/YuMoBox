package com.example.yumoflatimagemanager.utils

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

object MediaStoreCompat {

    fun getFilePath(context: Context, uri: Uri): String? {
        return try {
            val projection = arrayOf(
                MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.DATA
            )
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val relativePathIndex = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                        val displayNameIndex = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                        if (relativePathIndex >= 0 && displayNameIndex >= 0) {
                            val relativePath = cursor.getString(relativePathIndex)
                            val displayName = cursor.getString(displayNameIndex)
                            if (relativePath != null && displayName != null) {
                                return "${StoragePathCompat.getExternalStorageDirectory(context).absolutePath}/$relativePath/$displayName"
                            }
                        }
                    }
                    val dataIndex = cursor.getColumnIndex(MediaStore.Images.Media.DATA)
                    if (dataIndex >= 0) {
                        cursor.getString(dataIndex)
                    } else null
                } else null
            }
        } catch (e: Exception) {
            null
        }
    }

    fun getMediaStorePath(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.DATA), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(MediaStore.Images.Media.DATA)
                    if (index >= 0) {
                        val data = cursor.getString(index)
                        if (data != null) return data
                    }
                }
                null
            } ?: getFilePath(context, uri)
        } catch (e: Exception) {
            null
        }
    }
}
