package com.example.yumoflatimagemanager.media

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.text.TextUtils
import android.util.Log
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import java.io.File

/**
 * 相册路径管理器，用于获取和管理相册在系统中的实际详细路径
 * 解决不同Android版本和设备上获取相册实际路径的问题
 */
object AlbumPathManager {

    private const val TAG = "AlbumPathManager"

    /** 旧名单只能由唯一的已知目录认领。多个同名结果必须交给迁移确认。 */
    fun getAlbumRealPath(context: Context, albumId: String): String? =
        getAllAlbumRealPaths(context, albumId).singleOrNull()

    @androidx.annotation.VisibleForTesting
    internal var directoryProbe: (File) -> Boolean = { it.isDirectory }

    @androidx.annotation.VisibleForTesting
    internal var queryRunner: (Context, Uri, Array<String>, String?, Array<String>?, String?) -> Cursor? =
        { ctx, uri, projection, selection, selectionArgs, sortOrder ->
            ctx.contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)
        }

    /** 目录 ID 直接定位，绝不因卷暂时离线而改查同名目录。仅旧版裸名需要枚举。 */
    fun getAllAlbumRealPaths(context: Context, albumId: String): List<String> {
        if (albumId.isBlank() || albumId == "." || albumId == "..") return emptyList()
        return try {
            val exact = LocalAlbumKey.directory(albumId)
            when {
                exact != null -> listOfNotNull(exact.takeIf(directoryProbe)?.absolutePath)
                albumId.startsWith("cloud_") || albumId.startsWith("local_") -> emptyList()
                File(albumId).isAbsolute -> listOfNotNull(File(albumId).takeIf(directoryProbe)?.absolutePath)
                File.separatorChar in albumId -> emptyList()
                else -> legacyCandidates(context, albumId)
            }
        } catch (e: Exception) {
            Log.w(TAG, "无法确认相册原目录", e)
            emptyList()
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyCandidates(context: Context, name: String): List<String> {
        val candidates = linkedSetOf<File>()
        val projection = arrayOf(MediaStore.MediaColumns.DATA) + locationColumns()
        val mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE
        val selection = "${MediaStore.Images.Media.BUCKET_DISPLAY_NAME} = ? AND " +
            "$mediaType IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE},${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})"
        queryRunner(context, MediaStore.Files.getContentUri("external"), projection, selection, arrayOf(name), null)?.use { cursor ->
            val directories = MediaDirectories(context, cursor)
            while (cursor.moveToNext()) {
                directories.currentDirectory()?.takeIf { it.name == name }?.let { candidates.add(it) }
            }
        }
        candidates.add(File(StoragePathCompat.getExternalStorageDirectory(context), name))
        return candidates.filter(directoryProbe).map { it.absolutePath }
    }

    /** DATA 兼容 Android 8/9，Android 10 起优先按卷和相对目录定位。 */
    internal fun locationColumns(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        arrayOf(MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.RELATIVE_PATH)
    } else emptyArray()

    /** 每个查询只建一次卷映射，按目录复用 ID，避免逐文件 stat 或访问 StorageManager。 */
    internal class MediaDirectories(private val context: Context, private val cursor: Cursor) {
        private val data = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
        private val relative = cursor.getColumnIndex("relative_path")
        private val volume = cursor.getColumnIndex("volume_name")
        private val primary by lazy { StoragePathCompat.getExternalStorageDirectory(context) }
        private val roots by lazy {
            val manager = context.getSystemService(StorageManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                manager?.storageVolumes.orEmpty().mapNotNull { storage ->
                    val uuid = storage.uuid ?: return@mapNotNull null
                    storage.directory?.let { uuid.lowercase() to it }
                }.toMap()
            } else {
                context.getExternalFilesDirs(null).mapNotNull { files ->
                    val root = files?.parentFile?.parentFile?.parentFile?.parentFile ?: return@mapNotNull null
                    root.name.lowercase() to root
                }.toMap()
            }
        }
        private val ids = HashMap<File, String?>()

        private fun column(index: Int): String? = if (index >= 0) cursor.getString(index) else null

        fun currentDirectory(): File? {
            val rel = column(relative)?.trimEnd('/')
            if (!rel.isNullOrBlank()) {
                if (rel.startsWith('/') || rel.split('/').any { it == ".." || it == "." }) return null
                val volumeName = column(volume)?.lowercase()
                val root = when (volumeName) {
                    "external_primary" -> primary
                    null, "", "external" -> return dataParent()
                    else -> roots[volumeName]
                }
                if (root != null) return File(root, rel)
            }
            return dataParent()
        }

        private fun dataParent(): File? = column(data)?.let { File(it).takeIf { file -> file.isAbsolute }?.parentFile }

        fun publicAlbumId(): String? {
            val dir = currentDirectory() ?: return null
            if (dir in ids) return ids[dir]
            // 过滤切换期间 MediaStore 仍可能回报的点目录及其后代。
            val id = if (dir.path.split(File.separatorChar).any { it.startsWith('.') }) null else LocalAlbumKey.idFor(dir)
            ids[dir] = id
            return id
        }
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
