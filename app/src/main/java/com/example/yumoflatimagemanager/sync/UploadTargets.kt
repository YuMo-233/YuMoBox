package com.example.yumoflatimagemanager.sync

import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.repo.tagsRootDirectory
import com.example.yumoflatimagemanager.data.model.TagGroupFileManager
import com.example.yumoflatimagemanager.data.model.TagRecycleManager
import com.example.yumoflatimagemanager.feature.watermark.WatermarkStore
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import com.example.yumoflatimagemanager.utils.SyncRoot
import java.io.File

/**
 * 一个上传目标：本地某个目录 → 云端 `YuMoBox/<dirName>/`。
 *
 * @param dirName 同时充当云端子目录名与进度 key 前缀
 * @param localDir 惰性取本地目录（避开启动期 AppApplication 依赖；目录可能尚不存在）
 * @param filter 只收本目标该传的文件
 */
internal data class UploadTarget(
    val dirName: String,
    val localDir: () -> File?,
    val filter: (File) -> Boolean
)

/**
 * 云端镜像的上传目标清单（ADR 0027）。
 *
 * **安全红线**：绝不递归整个 `YuMoBox/` —— 该目录下可能出现 `.<私密相册>/` 私密照片。
 * 只上传下列明确列出的目录，且每个目录都用明确过滤（config 用白名单）。
 */
internal object UploadTargets {

    /** 云端根目录名，布局固定。走 SyncRoot：Debug 版 YuMoBox_Debug / 正式版 YuMoBox。 */
    val REMOTE_ROOT: String get() = SyncRoot.ROOT_NAME

    /** Graph 简单 PUT 的上限；超过的文件跳过并报告（分片上传留 TODO）。 */
    const val MAX_SIMPLE_UPLOAD_BYTES = 4L * 1024 * 1024

    /** config 目标的目录名（本地子目录名 = 云端子目录名）。 */
    const val CONFIG_DIR_NAME = "config"
    const val ALBUM_SETTINGS_PATH = "$CONFIG_DIR_NAME/album.json"
    const val SHARED_PRIVACY_PATH = "$CONFIG_DIR_NAME/${ConfigManager.FILE_NAME_SHARED_PRIVACY}"

    /**
     * config 目录白名单：只传真实用户设置。
     * 刻意排除 `tag_cloud_sync.json`（上传进度）、`sync_state.json`（双向同步基线）、
     * `migration.json`（内部迁移标记）、`collection.json`（历史残留）、`watermark.json`（死配置）
     * 以及未来任何未知文件。
     *
     * 上传（[all]）与同步扫描（LocalScanner）共用此集合，保证两处范围逐字一致。
     */
    // 旧 security.json 含本机开关和路径，旧基线、云端同名文件也不得恢复其同步资格。
    val CONFIG_SYNC_WHITELIST: Set<String> = setOf(
        "album.json", "tag.json", "theme.json", ConfigManager.FILE_NAME_SHARED_PRIVACY
    )

    val all: List<UploadTarget>
        get() = listOf(
            UploadTarget(
                dirName = "tags",
                localDir = { tagsRootDirectory() },
                // 排除 _recycle.json：回收站档案虽有 tag_ 前缀，但属于另一个目标
                filter = {
                    it.name.startsWith("tag_") && it.name.endsWith(".json") &&
                        !it.name.endsWith("_recycle.json")
                }
            ),
            UploadTarget(
                dirName = "tag_groups",
                localDir = { TagGroupFileManager.getTagGroupsRootDirectory() },
                filter = { it.name.startsWith("group_") && it.name.endsWith(".json") }
            ),
            UploadTarget(
                dirName = "tags_recycle",
                localDir = { TagRecycleManager.getTagsRecycleDirectory() },
                filter = { it.name.startsWith("tag_") && it.name.endsWith("_recycle.json") }
            ),
            UploadTarget(
                dirName = "watermarks",
                localDir = {
                    // WatermarkStore.presetDir 是 private，这里按同样的规则自建路径
                    File(StoragePathCompat.getYuMoBoxDirectory(AppApplication.appContext), "watermarks")
                },
                filter = { it.name.endsWith(WatermarkStore.PACKAGE_EXTENSION) }
            ),
            UploadTarget(
                dirName = CONFIG_DIR_NAME,
                localDir = { ConfigManager.getConfigRootDirectory() },
                filter = { it.name in CONFIG_SYNC_WHITELIST }
            )
        )

    /** 云端相对路径：`tags/tag_1.json`。同时用作进度 key 与自检 key。 */
    fun recordKey(dirName: String, fileName: String): String = "$dirName/$fileName"

    /**
     * 相对路径（`dirName/fileName`）→ 本地文件。[all] 里没有该 dirName 时返回 null。
     * 供双向同步把计划项落到具体本地路径（下载写入 / 上传读取）。
     */
    fun localFileFor(relPath: String): File? {
        val slash = relPath.indexOf('/')
        if (slash <= 0) return null
        val dirName = relPath.substring(0, slash)
        val fileName = relPath.substring(slash + 1)
        val target = all.firstOrNull { it.dirName == dirName } ?: return null
        if (fileName.isBlank() || '/' in fileName || '\\' in fileName || !target.filter(File(fileName))) return null
        val dir = target.localDir() ?: return null
        return File(dir, fileName)
    }

    /**
     * 是否超过简单上传上限。抽成纯函数便于单测。
     */
    fun isOversize(length: Long): Boolean = length > MAX_SIMPLE_UPLOAD_BYTES

    /**
     * 收集某个目标的本地文件（按名排序，保证稳定）。
     */
    fun collectFiles(target: UploadTarget): List<File> {
        val dir = target.localDir() ?: return emptyList()
        val includePrivacy = target.dirName == CONFIG_DIR_NAME && run {
            ConfigManager.readSecurityConfig() // 在首次配置同步前处理可明确归属的旧目录 ID。
            ConfigManager.preparePrivacyExport()
        }
        if (!dir.exists()) return emptyList()
        return dir.listFiles { f ->
            f.isFile && target.filter(f) && (f.name != ConfigManager.FILE_NAME_SHARED_PRIVACY || includePrivacy)
        }
            ?.sortedBy { it.name }
            ?: emptyList()
    }
}
