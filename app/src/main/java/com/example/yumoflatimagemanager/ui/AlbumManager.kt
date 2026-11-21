package com.example.yumoflatimagemanager.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.R

/**
 * 相册管理器，负责处理相册相关的状态和逻辑
 */
interface AlbumManager {
    // 当前选中的相册
    var selectedAlbum: Album?
    
    // 主要相册列表
    var mainAlbums: List<Album>
    
    // 自定义相册列表
    var customAlbums: List<Album>
    
    // 合并后的相册列表
    var mergedAlbums: List<Album>
    
    // 切换到指定相册
    fun switchToAlbum(album: Album)
    
    // 创建新相册
    fun createAlbum(name: String): Album
    
    // 更新相册排序配置
    fun updateAlbumSortConfig(album: Album, sortConfig: SortConfig): Album
    
    // 删除相册
    fun deleteAlbum(album: Album)
    
    // 重命名相册
    fun renameAlbum(album: Album, newName: String): Boolean

    // 批量设置相册数据（替代直接赋值状态变量）
    fun setAlbumsData(main: List<Album>, custom: List<Album>, merged: List<Album>)

    // 排序相册列表
    fun sortAlbums(albums: List<Album>, sortConfig: SortConfig): List<Album>
}

/**
 * AlbumManager的具体实现
 */
class AlbumManagerImpl : AlbumManager {
    override var selectedAlbum: Album? by mutableStateOf(null)
    override var mainAlbums: List<Album> by mutableStateOf(emptyList())
    override var customAlbums: List<Album> by mutableStateOf(emptyList())
    override var mergedAlbums: List<Album> by mutableStateOf(emptyList())
    
    override fun switchToAlbum(album: Album) {
        selectedAlbum = album
    }
    
    override fun deleteAlbum(album: Album) {
        // 根据相册类型从相应的列表中移除
        if (album.type == AlbumType.MAIN) {
            mainAlbums = mainAlbums.filter { it.id != album.id }
        } else {
            customAlbums = customAlbums.filter { it.id != album.id }
        }
        
        // 从合并后的列表中移除
        mergedAlbums = mergedAlbums.filter { it.id != album.id }
        
        // 如果删除的是当前选中的相册，清除选中状态
        if (selectedAlbum?.id == album.id) {
            selectedAlbum = null
        }
    }
    
    override fun createAlbum(name: String): Album {
        val newAlbum = Album(
            id = "custom_${System.currentTimeMillis()}",
            name = name,
            coverImage = R.drawable.ic_launcher_background, // 默认封面图片
            coverUri = null, // 初始没有封面
            count = 0,
            type = AlbumType.CUSTOM,
            sortConfig = SortConfig() // 设置默认排序配置
        )
        
        // 更新自定义相册列表
        customAlbums = customAlbums + newAlbum
        
        // 更新合并后的相册列表
        mergedAlbums = mergedAlbums + newAlbum
        
        return newAlbum
    }
    
    override fun updateAlbumSortConfig(album: Album, sortConfig: SortConfig): Album {
        val updatedAlbum = album.copy(sortConfig = sortConfig)
        
        // 根据相册类型更新相应的列表
        if (album.type == AlbumType.MAIN) {
            mainAlbums = mainAlbums.map { if (it.id == album.id) updatedAlbum else it }
        } else {
            customAlbums = customAlbums.map { if (it.id == album.id) updatedAlbum else it }
        }
        
        // 更新合并后的相册列表
        mergedAlbums = mergedAlbums.map { if (it.id == album.id) updatedAlbum else it }
        
        // 如果是当前选中的相册，也更新选中的相册
        if (selectedAlbum?.id == album.id) {
            selectedAlbum = updatedAlbum
        }
        
        return updatedAlbum
    }
    
    override fun renameAlbum(album: Album, newName: String): Boolean {
        // 主要相册不能重命名
        if (album.type == AlbumType.MAIN) {
            return false
        }
        
        // 创建重命名后的相册对象
        val renamedAlbum = album.copy(name = newName)
        
        // 更新自定义相册列表
        customAlbums = customAlbums.map { if (it.id == album.id) renamedAlbum else it }
        
        // 更新合并后的相册列表
        mergedAlbums = mergedAlbums.map { if (it.id == album.id) renamedAlbum else it }
        
        // 如果是当前选中的相册，也更新选中的相册
        if (selectedAlbum?.id == album.id) {
            selectedAlbum = renamedAlbum
        }
        
        return true
    }

    override fun setAlbumsData(main: List<Album>, custom: List<Album>, merged: List<Album>) {
        // 内容未变则跳过：媒体观察者会在启动后兜底触发一次 loadAlbumData，
        // 重扫结果与首帧一致（无新增/删除/改名），再写一遍只是让 LazyGrid 空转一轮。
        // 用 Album.equals（data class）逐项比较——重扫每次都是新列表对象，引用相等没用。
        val unchanged = mainAlbums == main && customAlbums == custom && mergedAlbums == merged
        // 场景四观测（仅 chroma）：每次**调用**打点并标 same=（打点先于跳过，测量不误报）。
        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onAlbumsUiWrite(
                main = main, custom = custom, merged = merged, unchanged = unchanged,
                tag = com.example.yumoflatimagemanager.ui.performance.ChromaProbe.currentEnterTag
            )
        }
        if (unchanged) return
        mainAlbums = main
        customAlbums = custom
        mergedAlbums = merged
    }

    override fun sortAlbums(albums: List<Album>, sortConfig: SortConfig): List<Album> {
        return when (sortConfig.type) {
            com.example.yumoflatimagemanager.data.SortType.NAME -> albums.sortedBy { it.name }
            com.example.yumoflatimagemanager.data.SortType.IMAGE_COUNT -> albums.sortedBy { it.count }
            else -> albums
        }
    }
}

/**
 * 在Compose中创建AlbumManager实例的辅助函数
 */
fun createAlbumManager(): AlbumManager {
    return AlbumManagerImpl()
}