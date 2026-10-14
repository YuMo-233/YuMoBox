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
    val newImagePosition: NewImagePosition = NewImagePosition.TOP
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
