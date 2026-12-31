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
    // 当前设备的有效名单，已绑定的云相册用本机 ID。
    var privateAlbumIds: List<String> = emptyList(),
    // 其他设备已取消私密，仍需本机用户确认后才可公开。
    var pendingPublicAlbumIds: List<String> = emptyList()
)

/** 仅本机保存。绑定以稳定的云端三元组为键，不能拿相册显示名重新匹配。 */
@JsonClass(generateAdapter = true)
internal data class AlbumBindingState(
    val localIds: Map<String, String> = emptyMap(),
    val detached: Set<String> = emptySet()
)

/** 仅此文件参与配置同步。每册独立保留取消记录，避免另一台离线设备将旧标记重新发布。 */
@JsonClass(generateAdapter = true)
internal data class SharedAlbumPrivacy(val marks: Map<String, PrivacyMark> = emptyMap())

@JsonClass(generateAdapter = true)
internal data class PrivacyMark(val isPrivate: Boolean, val changedAt: Long)

/** 沿用旧版的两个顶层字段。共享标记和本机绑定在同一次原子写中生效。 */
@JsonClass(generateAdapter = true)
internal data class DevicePrivacy(
    val isSecureModeEnabled: Boolean = false,
    val privateAlbumIds: List<String> = emptyList(),
    val pendingPublicAlbumIds: List<String> = emptyList(),
    val shared: SharedAlbumPrivacy = SharedAlbumPrivacy(),
    val bindings: AlbumBindingState = AlbumBindingState()
) {
    fun policy() = AlbumPrivacy(
        SecurityConfig(isSecureModeEnabled, privateAlbumIds, pendingPublicAlbumIds), shared, bindings
    )
}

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
    val offset: Int = 0,
    // 顶部可见相册的 id（列数/增删导致的扁平索引漂移锚点）。为空表示旧数据或顶部是标题项，
    // 恢复时回退到 index 方案。KSP 生成的 Moshi 适配器对旧 JSON 缺字段自动取默认值 null，向后兼容。
    val albumId: String? = null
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

// 说明：原先的 CloudSyncConfig / UploadedFileRecord（单向上传的断点续传进度，ADR 0027）
// 已随 CloudUploader 一并删除——双向同步改用 data/SyncModels.kt 的 SyncStateFile 基线。
