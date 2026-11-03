package com.example.yumoflatimagemanager.data

import com.squareup.moshi.JsonClass

/**
 * 配置数据模型类，定义了应用中所有配置项的数据结构
 *
 * 全部使用 Moshi codegen（@JsonClass）：反射适配器在 release(R8) 下遇到"文件里缺失的字段"
 * 不会应用 Kotlin 默认值、而是留成 null（见 ADR 0009）。
 */

/**
 * 安全模式配置
 */
@JsonClass(generateAdapter = true)
data class SecurityConfig(
    // 是否启用安全模式
    var isSecureModeEnabled: Boolean = false,
    // 私密相册ID列表
    var privateAlbumIds: List<String> = emptyList()
)

/**
 * 横竖屏网格列数配置
 */
@JsonClass(generateAdapter = true)
data class OrientationGridColumns(
    // 竖屏时的网格列数
    var portrait: Int = 4,
    // 横屏时的网格列数
    var landscape: Int = 6
)

/**
 * 相册配置
 */
@JsonClass(generateAdapter = true)
data class AlbumConfig(
    // 相册网格列数配置，key为相册ID，value为横竖屏列数配置
    val gridColumns: MutableMap<String, OrientationGridColumns> = mutableMapOf(),
    // 相册排序配置，key为相册ID，value为排序配置
    val sortConfigs: MutableMap<String, SortConfig> = mutableMapOf(),
    // 标签相册封面URI缓存，key为 "tag_$tagId"，value为封面URI字符串
    val tagCoverUris: MutableMap<String, String> = mutableMapOf(),
    // 相册列表排序配置（自定义相册）
    var albumsSortConfig: SortConfig = SortConfig(SortType.MODIFY_TIME, SortDirection.DESCENDING),
    // 主要相册排序配置
    var mainAlbumsSortConfig: SortConfig = SortConfig(SortType.IMAGE_COUNT, SortDirection.DESCENDING),
    // 主页面相册列表网格列数配置（区分横竖屏）
    var albumsGridColumns: OrientationGridColumns = OrientationGridColumns(),
    // 网格滚动位置配置
    val gridScrollPositions: MutableMap<String, ScrollPosition> = mutableMapOf(),
    // 分类相册包含的子相册ID列表
    val groupedAlbumChildIds: MutableList<String> = mutableListOf(),
    // 随机排序全局默认配置
    var randomConfig: RandomConfig = RandomConfig(),
    // 像素画判断阈值，打开图像时最短边小于此值则禁用抗锯齿
    var pixelArtThreshold: Int = 256
)

/**
 * 滚动位置配置
 */
@JsonClass(generateAdapter = true)
data class ScrollPosition(
    val index: Int = 0,
    val offset: Int = 0
)

/**
 * 标签配置
 */
@JsonClass(generateAdapter = true)
data class TagConfig(
    // 展开的标签ID集合
    var expandedTagIds: Set<Long> = emptySet(),
    // 激活的标签过滤ID集合
    var activeTagFilterIds: Set<Long> = emptySet(),
    // 排除模式的标签ID集合
    var excludedTagIds: Set<Long> = emptySet(),
    // 展开的引用标签ID集合
    var expandedReferencedTagIds: Set<Long> = emptySet(),
    // 标签抽屉滚动索引
    var tagDrawerScrollIndex: Int = 0,
    // 当前选中的标签组ID，0 表示未选中
    var selectedTagGroupId: Long? = 1L,
    // 图片哈希失效时间（天）：删除图片后删除档案保留多久，0=删除后立即解绑
    var deletionRecordTtlDays: Int = 1,
    // debug 调试：图片哈希失效时间（分钟），>0 时优先于 deletionRecordTtlDays，用于快速验证时间窗口逻辑
    var deletionRecordTtlDebugMinutes: Int = 0
)

/**
 * 水印配置
 */
@JsonClass(generateAdapter = true)
data class WatermarkConfig(
    // 是否显示水印
    var isWatermarkVisible: Boolean = false,
    // 默认水印预设ID
    var defaultPresetId: Long = 0
)

/**
 * 迁移标记配置
 */
@JsonClass(generateAdapter = true)
data class MigrationConfig(
    var isConfigMigrated: Boolean = false,
    var isTagMigrationCompleted: Boolean = false,
    // 标签地址回填（为已有身份补文件大小/文件路径槽）是否已完成，避免重复跑
    var isTagAddressBackfillCompleted: Boolean = false
)

/**
 * 设置云端镜像的同步进度（ADR 0027，前身 ADR 0026 的 TagCloudSyncConfig）。
 * 用来支持断点续传：已上传文件的指纹记录在此，重跑时指纹未变即跳过。
 * 磁盘文件名保持 `tag_cloud_sync.json` 不变（改名会丢老进度）。
 */
@JsonClass(generateAdapter = true)
data class CloudSyncConfig(
    // 上一次完整跑完的时间戳（毫秒）
    var lastCompletedAt: Long = 0,
    // 相对路径（如 "tags/tag_1.json"）→ 上传时的指纹；老进度里是纯文件名，读取时回退兼容
    var uploadedFiles: MutableMap<String, UploadedFileRecord> = mutableMapOf()
)

/** 单个已上传文件的指纹：以本地大小 + 修改时间判定"没变过"。 */
@JsonClass(generateAdapter = true)
data class UploadedFileRecord(
    var size: Long = 0,
    var lastModified: Long = 0,
    var uploadedAt: Long = 0
)
