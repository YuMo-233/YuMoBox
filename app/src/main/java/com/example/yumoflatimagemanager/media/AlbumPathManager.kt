package com.example.yumoflatimagemanager.media

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.TextUtils
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File

/**
 * 相册路径管理器，用于获取和管理相册在系统中的实际详细路径
 * 解决不同Android版本和设备上获取相册实际路径的问题
 */
object AlbumPathManager {

    private const val TAG = "AlbumPathManager"

    /**
     * 获取相册的实际系统路径
     * @param context 上下文
     * @param albumId 相册ID，通常是文件夹名称或路径
     * @return 相册的实际系统路径，如果无法获取则返回null
     */
    fun getAlbumRealPath(context: Context, albumId: String): String? {
        try {
            // 获取所有匹配的路径，返回第一个
            val allPaths = getAllAlbumRealPaths(context, albumId)
            return allPaths.firstOrNull()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get album path for $albumId", e)
            return null
        }
    }
    
    /**
     * 获取所有匹配的相册实际系统路径
     * @param context 上下文
     * @param albumId 相册ID，通常是文件夹名称或路径
     * @return 所有匹配的相册实际系统路径列表
     */
    fun getAllAlbumRealPaths(context: Context, albumId: String): List<String> {
        try {
            // 对于Android 10及以上版本，使用MediaStore API
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return getAllAlbumRealPathsForQ(context, albumId)
            } else {
                // 对于Android 9及以下版本，使用传统方法
                return getAllAlbumRealPathsForLegacy(context, albumId)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get all album paths for $albumId", e)
            return emptyList()
        }
    }

    /**
     * Android 10及以上版本获取相册路径的方法
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun getAlbumRealPathForQ(context: Context, albumId: String): String? {
        return getAllAlbumRealPathsForQ(context, albumId).firstOrNull()
    }
    
    /**
     * Android 10及以上版本获取所有匹配相册路径的方法
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun getAllAlbumRealPathsForQ(context: Context, albumId: String): List<String> {
        val paths = mutableSetOf<String>()
        
        // 在Android 10及以上版本，我们需要通过MediaStore查询来获取实际路径
        val projection = arrayOf(
            MediaStore.Files.FileColumns.BUCKET_ID,
            MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME,
            MediaStore.Files.FileColumns.RELATIVE_PATH
        )

        // 先尝试通过bucket_display_name匹配
        val selection = "${MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME} = ?"
        val selectionArgs = arrayOf(albumId)
        
        var cursor: Cursor? = null
        try {
            cursor = context.contentResolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                projection,
                selection,
                selectionArgs,
                null
            )

            if (cursor != null) {
                while (cursor.moveToNext()) {
                    val relativePathIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.RELATIVE_PATH)
                    val relativePath = cursor.getString(relativePathIndex)
                    
                    // 构建完整路径
                    val externalStorageDir = com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(context).absolutePath
                    val fullPath = "$externalStorageDir/$relativePath"
                    val file = File(fullPath)
                    if (file.exists() && file.isDirectory) {
                        paths.add(fullPath)
                    }
                }
            }
        } finally {
            cursor?.close()
        }

        // 如果通过bucket_display_name没有找到，尝试直接使用albumId作为路径
        val directPath = if (albumId.startsWith(File.separator)) albumId else "${com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(context).absolutePath}/$albumId"
        val directFile = File(directPath)
        if (directFile.exists() && directFile.isDirectory) {
            paths.add(directFile.absolutePath)
        }

        return paths.toList()
    }

    /**
     * Android 9及以下版本获取相册路径的方法
     * 增强了健壮性，确保在Android 9上能够正确获取相册路径
     */
    private fun getAlbumRealPathForLegacy(context: Context, albumId: String): String? {
        return getAllAlbumRealPathsForLegacy(context, albumId).firstOrNull()
    }
    
    /**
     * Android 9及以下版本获取所有匹配相册路径的方法
     */
    private fun getAllAlbumRealPathsForLegacy(context: Context, albumId: String): List<String> {
        val paths = mutableSetOf<String>()
        
        try {
            // 检查所有可能的直接路径
            val potentialPaths = mutableListOf<String>()
            
            // 首先检查albumId是否已经是完整路径
            potentialPaths.add(if (albumId.startsWith(File.separator)) {
                albumId
            } else {
                "${com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(context).absolutePath}/$albumId"
            })
            
            // 检查是否可能是私密相册（带有点号前缀）
            val privateAlbumId = if (!albumId.startsWith(".")) ".${albumId}" else albumId
            potentialPaths.add(if (privateAlbumId.startsWith(File.separator)) {
                privateAlbumId
            } else {
                "${com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(context).absolutePath}/${privateAlbumId}"
            })
            
            // 检查所有直接路径
            for (potentialPath in potentialPaths) {
                val potentialFile = File(potentialPath)
                if (potentialFile.exists() && potentialFile.isDirectory) {
                    Log.d(TAG, "Found album path directly: $potentialPath")
                    paths.add(potentialFile.absolutePath)
                }
            }

            // 如果不是完整路径，尝试通过MediaStore查询所有匹配的路径
            val projection = arrayOf(
                MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.DATA
            )
            
            val selection = "${MediaStore.Images.Media.BUCKET_DISPLAY_NAME} = ?"
            val selectionArgs = arrayOf(albumId)
            
            var cursor: Cursor? = null
            try {
                cursor = context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    null
                )

                if (cursor != null) {
                    while (cursor.moveToNext()) {
                        val dataColumnIndex = cursor.getColumnIndex(MediaStore.Images.Media.DATA)
                        var filePath: String? = null
                        if (dataColumnIndex >= 0) {
                            filePath = cursor.getString(dataColumnIndex)
                        }
                        if (filePath == null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                            val relativePathIdx = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                            val displayNameIdx = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                            if (relativePathIdx >= 0 && displayNameIdx >= 0) {
                                val relPath = cursor.getString(relativePathIdx)
                                val dispName = cursor.getString(displayNameIdx)
                                if (relPath != null && dispName != null) {
                                    filePath = "${com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(context).absolutePath}/$relPath/$dispName"
                                }
                            }
                        }
                        
                        if (filePath != null) {
                            val file = File(filePath)
                            val directory = file.parentFile
                            if (directory != null && directory.exists() && directory.isDirectory) {
                                val dirPath = directory.absolutePath
                                if (!paths.contains(dirPath)) {
                                    Log.d(TAG, "Found album path via MediaStore: $dirPath")
                                    paths.add(dirPath)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error querying MediaStore for album path", e)
            } finally {
                cursor?.close()
            }

            val externalStorage = com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(context).absolutePath
            val commonPaths = arrayOf(
                "$externalStorage/DCIM/$albumId",
                "$externalStorage/Pictures/$albumId",
                "$externalStorage/Download/$albumId",
                "$externalStorage/DCIM/.thumbnails/$albumId",
                "${context.getExternalFilesDir(null)?.absolutePath}/$albumId"
            )
            
            for (path in commonPaths) {
                val file = File(path)
                if (file.exists() && file.isDirectory) {
                    if (!paths.contains(path)) {
                        Log.d(TAG, "Found album path in common locations: $path")
                        paths.add(path)
                    }
                }
            }

            // 最后尝试直接使用Environment.DIRECTORY_PICTURES等API
            val publicDirs = listOf(
                Environment.DIRECTORY_DCIM,
                Environment.DIRECTORY_PICTURES,
                Environment.DIRECTORY_DOWNLOADS,
                "Documents"
            )
            
            for (dir in publicDirs) {
                val publicPath = "$externalStorage/$dir/$albumId"
                val publicFile = File(publicPath)
                if (publicFile.exists() && publicFile.isDirectory) {
                    if (!paths.contains(publicPath)) {
                        Log.d(TAG, "Found album path in public directory: $publicPath")
                        paths.add(publicPath)
                    }
                }
            }

            Log.d(TAG, "Found all album paths for $albumId: $paths")
        } catch (e: Exception) {
            Log.e(TAG, "Error in getAllAlbumRealPathsForLegacy", e)
        }

        return paths.toList()
    }

    /**
     * 验证相册路径是否有效
     * @param path 要验证的路径
     * @return 路径是否有效
     */
    fun isValidAlbumPath(path: String?): Boolean {
        if (TextUtils.isEmpty(path)) {
            return false
        }
        
        val file = File(path!!)  // 使用非空断言，因为我们已经检查了path不为空
        return file.exists() && file.isDirectory
    }

    /**
     * 格式化相册路径，确保路径格式一致
     * @param path 要格式化的路径
     * @return 格式化后的路径
     */
    fun formatAlbumPath(path: String?): String? {
        if (path == null) {
            return null
        }
        
        return File(path).absolutePath
    }

    /**
     * 获取相册的显示名称，从路径中提取
     * @param path 相册路径
     * @return 相册的显示名称
     */
    fun getAlbumDisplayNameFromPath(path: String?): String {
        if (path == null) {
            return ""
        }
        
        val file = File(path)
        return file.name
    }
}