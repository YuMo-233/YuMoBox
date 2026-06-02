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
    val sortConfig: SortConfig = SortConfig(),
    val images: List<ImageItem> = emptyList(),
    val isPrivate: Boolean = false,
    val folderPath: String? = null,
    val isPending: Boolean = false
) : Serializable {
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
            folderPath = folderPath,
            isPending = isPending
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
                images = emptyList(),
                isPrivate = cacheable.isPrivate,
                folderPath = cacheable.folderPath,
                isPending = cacheable.isPending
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
    val folderPath: String? = null,
    val isPending: Boolean = false
) : Serializable
