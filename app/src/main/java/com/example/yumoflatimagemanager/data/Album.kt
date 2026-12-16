package com.example.yumoflatimagemanager.data

import android.net.Uri
import androidx.annotation.DrawableRes
import com.example.yumoflatimagemanager.data.SortConfig
import java.io.Serializable

/**
 * 相册数据模型
 */
data class Album(
    val id: String,
    val name: String,
    @DrawableRes val coverImage: Int,
    val coverUri: Uri? = null,
    val count: Int,
    val type: AlbumType,
    val sortConfig: SortConfig = SortConfig(), // 添加排序配置，默认使用标准配置
    val images: List<ImageItem> = emptyList(), // 添加相册中的图片列表
    val isPrivate: Boolean = false, // 标识相册是否为私密相册
    /**
     * 云端相册的 Graph driveItem id（纯云/已接入相册；纯本地相册为 null）。
     * 云相册身份用它而非名字——名字可改，改名走改名接口，同名不算同一相册。
     */
    val cloudDriveId: String? = null
) : Serializable {

    /** 是否是"纯云"相册（本机无对应本地目录，仅在云端 `album/` 下存在）。 */
    val isCloudOnly: Boolean get() = cloudDriveId != null && type == AlbumType.CLOUD

    // 创建一个用于缓存的版本，不包含Uri
    fun toCacheable(): AlbumCacheable {
        return AlbumCacheable(
            id = id,
            name = name,
            coverImage = coverImage,
            coverUriString = coverUri?.toString(),
            count = count,
            type = type,
            sortConfig = sortConfig,
            isPrivate = isPrivate,
            cloudDriveId = cloudDriveId
        )
    }

    companion object {
        fun fromCacheable(cacheable: AlbumCacheable): Album {
            val coverUri = cacheable.coverUriString?.let { Uri.parse(it) }
            return Album(
                id = cacheable.id,
                name = cacheable.name,
                coverImage = cacheable.coverImage,
                coverUri = coverUri,
                count = cacheable.count,
                type = cacheable.type,
                sortConfig = cacheable.sortConfig,
                images = emptyList(), // 缓存版本不包含图片列表
                isPrivate = cacheable.isPrivate,
                cloudDriveId = cacheable.cloudDriveId
            )
        }
    }
}

// 用于缓存的相册数据类，不包含Uri对象
data class AlbumCacheable(
    val id: String,
    val name: String,
    @DrawableRes val coverImage: Int,
    val coverUriString: String? = null,
    val count: Int,
    val type: AlbumType,
    val sortConfig: SortConfig = SortConfig(),
    val isPrivate: Boolean = false,
    val cloudDriveId: String? = null
) : Serializable