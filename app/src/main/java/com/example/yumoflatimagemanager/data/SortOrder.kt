package com.example.yumoflatimagemanager.data

import com.squareup.moshi.JsonClass
import java.io.Serializable

/**
 * 排序类型枚举，表示不同的排序方式
 */
enum class SortType {
    CAPTURE_TIME,    // 按拍摄时间
    MODIFY_TIME,     // 按修改时间
    CREATE_TIME,     // 按创建时间
    NAME,            // 按名称
    SIZE,            // 按大小
    IMAGE_COUNT,      // 按图片数量
    RANDOM            // 随机排序
}

/**
 * 排序方向枚举
 */
enum class SortDirection {
    ASCENDING,       // 正序
    DESCENDING       // 倒序
}

/**
 * 随机排序模式
 */
enum class RandomMode {
    FULL_RANDOM,           // 完全随机：每个图片位置完全随机
    RELEVANCE_RANDOM       // 相关性随机：按时间窗+内容相似度聚类后打乱
}

/**
 * 新增图片位置
 */
enum class NewImagePosition {
    TOP,       // 新图在顶部
    BOTTOM     // 新图在底部
}

/**
 * 随机排序子配置
 */
@JsonClass(generateAdapter = true)
data class RandomConfig(
    // 默认采用时间相关性随机：既随机又让相近时间拍摄的照片聚类，浏览体验比纯随机更连贯
    val mode: RandomMode = RandomMode.RELEVANCE_RANDOM,
    val timeWindowHours: Int = 1,
    val similarityThreshold: Float = 0.8f,
    val newImagePosition: NewImagePosition = NewImagePosition.TOP,
    // 全局随机排序开关：关闭后相册不再应用随机排序（排序菜单同步禁用该项）
    val enabled: Boolean = true
) : Serializable
) : Serializable

/**
 * 排序配置数据类，包含排序类型和方向
 */
@JsonClass(generateAdapter = true)
data class SortConfig(
    val type: SortType = SortType.CAPTURE_TIME,
    val direction: SortDirection = SortDirection.DESCENDING,
    val randomConfig: RandomConfig? = null
) : Serializable

/**
 * "进相册看图"的**默认排序**：相机相册按拍摄时间，其余按修改时间。
 *
 * 存在理由（用户拍板）：照片的"修改时间"在上传/下载链路上已保真（见 ADR 0031 增补），
 * 用户日常习惯按修改时间浏览；相机相册因为有明确的拍摄语义，仍按拍摄时间。
 *
 * 纯函数，便于单测/变异测试。**只作 `sortConfigs[id] ?: ...` 的兜底**——用户手动设过的
 * 相册在 map 里有条目，走条目、不受影响。
 *
 * @param albumIdOrPath 相册 id 或路径/名（相机相册名含 "相机" 或 "camera"，大小写不敏感）
 */
fun defaultSortConfigFor(albumIdOrPath: String): SortConfig {
    val p = albumIdOrPath.lowercase()
    val isCamera = p.contains("camera") || p.contains("相机")
    return if (isCamera) SortConfig(SortType.CAPTURE_TIME, SortDirection.DESCENDING)
    else SortConfig(SortType.MODIFY_TIME, SortDirection.DESCENDING)
}

/**
 * 某相册**生效的**排序配置：用户手动设过的（[saved] 里有）走它，否则用 [defaultSortConfigFor] 兜底。
 *
 * 存在理由（真机缺陷）：虚拟相册（视频/截图/录屏/云/标签）建卡封面时**写死了 `SortConfig()`**
 * （= 拍摄时间倒序）或另一套默认（标签卡用名称升序），而网格取数走的就是"保存值 ?: 默认"。
 * 封面与网格两套口径 → 用户按修改时间排序，网格顺序变了、封面不跟（"封面不是第一张"）。
 * 抽成纯函数作为单一事实源：封面与网格**必须**用同一个生效配置，才能"封面 == 排序后第一张"。
 */
fun effectiveSortConfigFor(
    saved: Map<String, SortConfig>,
    albumIdOrPath: String
): SortConfig = saved[albumIdOrPath] ?: defaultSortConfigFor(albumIdOrPath)
