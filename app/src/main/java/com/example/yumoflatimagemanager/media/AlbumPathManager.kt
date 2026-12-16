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
            // 只要第一条：走 O(1) 早返回入口（命中首个存在的目录即返回），
            // 不再把整相册文件清单逐行 stat 一遍只为取 firstOrNull()（Item 356-A）。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return getFirstAlbumRealPathForQ(context, albumId)
            }
            return getAllAlbumRealPathsForLegacy(context, albumId).firstOrNull()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get album path for $albumId", e)
            return null
        }
    }

    /**
     * 目录探测统一入口：生产实现是 `File.exists() && isDirectory`。
     * 测试用它统计「枚举一个相册目录到底 stat 了几次」（Item 356-A 的判据口径）。
     * 生产代码不要改这个函数指针。
     */
    @androidx.annotation.VisibleForTesting
    internal var directoryProbe: (File) -> Boolean = { file -> file.exists() && file.isDirectory }

    /**
     * MediaStore 查询出口（测试接缝）：生产走 contentResolver.query；测试可替换以精确喂回游标。
     * 生产代码不要改这个函数指针。
     */
    @androidx.annotation.VisibleForTesting
    internal var queryRunner: (Context, Uri, Array<String>, String?, Array<String>?, String?) -> Cursor? =
        { ctx, uri, projection, selection, selectionArgs, sortOrder ->
            ctx.contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)
        }

    /** 目录是否存在（唯一 stat 出口） */
    private fun isExistingDirectory(file: File): Boolean = directoryProbe(file)

    /**
     * Android 10+ 「只要第一条」入口：**结果与 [getAllAlbumRealPathsForQ] 的首项逐条等价**，
     * 但只做「命中首个存在的目录即返回」——全程最多 1 次目录探测（老实现是「每一行文件一次
     * stat」，相册里 1 万个文件就 1 万次）。行序沿用老查询（sortOrder 为 null），因此与老实现
     * `getAllAlbumRealPaths().firstOrNull()` 完全一致。
     * 找不到时仍保留原来的「直接按 albumId 当路径」兜底分支，只是让它更早命中。
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun getFirstAlbumRealPathForQ(context: Context, albumId: String): String? {
        val externalDir =
            com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(context).absolutePath
        val projection = arrayOf(
            MediaStore.Files.FileColumns.BUCKET_ID,
            MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME,
            MediaStore.Files.FileColumns.RELATIVE_PATH
        )
        val selection = "${MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME} = ?"
        val selectionArgs = arrayOf(albumId)

        var cursor: Cursor? = null
        try {
            // 与 getAllAlbumRealPathsForQ 同一条查询（sortOrder 为 null，游标顺序与老实现一致）。
            // 不硬编码 "LIMIT 1"：老实现是「整表行序里第一个存在的目录」，直接 LIMIT 1 会漏掉
            // 「首行目录已失效、后续行目录还在」的场景，破坏与老实现的逐条等价。
            // 这里按行序逐行看、同一路径只探一次、命中首个存在的目录立即返回 —— 正常相册只有
            // 一个目录且首行即命中，因此 exists 仍是最多 1 次；行游标读取很廉价，stat 才是瓶颈。
            cursor = queryRunner(
                context,
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                projection,
                selection,
                selectionArgs,
                null
            )
            if (cursor != null) {
                val probed = mutableSetOf<String>()
                val relativePathIndex =
                    cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.RELATIVE_PATH)
                while (cursor.moveToNext()) {
                    val relativePath = cursor.getString(relativePathIndex) ?: continue
                    val fullPath = "$externalDir/$relativePath"
                    if (!probed.add(fullPath)) continue
                    if (isExistingDirectory(File(fullPath))) return fullPath
                }
            }
        } finally {
            cursor?.close()
        }

        // MediaStore 无行 / 目录都不在 → 保留原兜底：直接拿 albumId 当目录路径（最多再探一次）
        return directAlbumDirectoryOrNull(context, albumId)
    }

    /** 「直接按 albumId 当路径」兜底（与 [getAllAlbumRealPathsForQ] 尾部同一口径） */
    private fun directAlbumDirectoryOrNull(context: Context, albumId: String): String? {
        val directPath = if (albumId.startsWith(File.separator)) albumId
        else "${com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(context).absolutePath}/$albumId"
        val directFile = File(directPath)
        return if (isExistingDirectory(directFile)) directFile.absolutePath else null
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
            cursor = queryRunner(
                context,
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                projection,
                selection,
                selectionArgs,
                null
            )

            // 同一目录只探一次：相册里 N 个文件会返回 N 行同一个 RELATIVE_PATH，
            // 老实现每行一次 stat（1 万文件 = 1 万次），这里按路径去重后每个不同目录只探一次。
            // 结果集与顺序与老实现完全一致（去重的只是「同一路径的重复探测」）。
            val probed = mutableSetOf<String>()
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    val relativePathIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.RELATIVE_PATH)
                    val relativePath = cursor.getString(relativePathIndex) ?: continue

                    // 构建完整路径
                    val externalStorageDir = com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(context).absolutePath
                    val fullPath = "$externalStorageDir/$relativePath"
                    if (!probed.add(fullPath)) continue
                    if (isExistingDirectory(File(fullPath))) {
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
        if (isExistingDirectory(directFile)) {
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