package com.example.yumoflatimagemanager.sync

import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.data.model.TagGroupFileManager
import com.example.yumoflatimagemanager.data.model.TagRecycleManager
import com.example.yumoflatimagemanager.feature.watermark.WatermarkStore
import com.example.yumoflatimagemanager.utils.StoragePathCompat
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

    /** 云端根目录名，布局固定。 */
    const val REMOTE_ROOT = "YuMoBox"

    /** Graph 简单 PUT 的上限；超过的文件跳过并报告（分片上传留 TODO）。 */
    const val MAX_SIMPLE_UPLOAD_BYTES = 4L * 1024 * 1024

    /**
     * config 目录上传白名单：只传真实用户设置。
     * 刻意排除 `tag_cloud_sync.json`（同步进度，传上去会把自己的续传基线也镜像了）、
     * `migration.json`（内部迁移标记）、`collection.json`（历史残留）、`watermark.json`（死配置）
     * 以及未来任何未知文件。
     */
    private val CONFIG_WHITELIST = setOf("album.json", "tag.json", "theme.json", "security.json")

    /** 显式守卫：即使将来有人误把进度文件加进白名单，也永远不传它。 */
    private const val SYNC_PROGRESS_FILE = "tag_cloud_sync.json"

    val all: List<UploadTarget>
        get() = listOf(
            UploadTarget(
                dirName = "tags",
                localDir = { TagFileManager.getTagsRootDirectory() },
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
                dirName = "config",
                localDir = { ConfigManager.getConfigRootDirectory() },
                filter = { it.name in CONFIG_WHITELIST && it.name != SYNC_PROGRESS_FILE }
            )
        )

    /** 云端相对路径：`tags/tag_1.json`。同时用作进度 key 与自检 key。 */
    fun recordKey(dirName: String, fileName: String): String = "$dirName/$fileName"

    /**
     * 是否超过简单上传上限。抽成纯函数便于单测。
     */
    fun isOversize(length: Long): Boolean = length > MAX_SIMPLE_UPLOAD_BYTES

    /**
     * 收集某个目标的本地文件（按名排序，保证稳定）。
     */
    fun collectFiles(target: UploadTarget): List<File> {
        val dir = target.localDir() ?: return emptyList()
        if (!dir.exists()) return emptyList()
        return dir.listFiles { f -> f.isFile && target.filter(f) }
            ?.sortedBy { it.name }
            ?: emptyList()
    }
}
