package com.example.yumoflatimagemanager.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.PendingAlbumStorage
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.media.AlbumPathHelper
import com.example.yumoflatimagemanager.R

/**
 * 相册管理器，负责处理相册相关的状态和逻辑
 */
interface AlbumManager {
    var selectedAlbum: Album?
    var mainAlbums: List<Album>
    var customAlbums: List<Album>
    var mergedAlbums: List<Album>
    
    fun switchToAlbum(album: Album)
    fun createAlbum(name: String, pendingAlbumStorage: PendingAlbumStorage? = null): Album
    fun updateAlbumSortConfig(album: Album, sortConfig: SortConfig): Album
    fun deleteAlbum(album: Album, pendingAlbumStorage: PendingAlbumStorage? = null)
    fun renameAlbum(album: Album, newName: String): Boolean
    fun graduatePendingAlbum(album: Album, pendingAlbumStorage: PendingAlbumStorage): Album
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
    
    override fun deleteAlbum(album: Album, pendingAlbumStorage: PendingAlbumStorage?) {
        if (album.type == AlbumType.MAIN) {
            mainAlbums = mainAlbums.filter { it.id != album.id }
        } else {
            customAlbums = customAlbums.filter { it.id != album.id }
        }
        
        mergedAlbums = mergedAlbums.filter { it.id != album.id }
        
        if (selectedAlbum?.id == album.id) {
            selectedAlbum = null
        }
        
        if (album.isPending && album.folderPath != null) {
            pendingAlbumStorage?.removePendingPath(album.folderPath)
            AlbumPathHelper.deleteEmptyAlbumFolder(album.folderPath)
        }
    }
    
    override fun createAlbum(name: String, pendingAlbumStorage: PendingAlbumStorage?): Album {
        val folderPath = AlbumPathHelper.getNewAlbumFolderPath(name)
        AlbumPathHelper.createAlbumFolder(folderPath)
        pendingAlbumStorage?.addPendingPath(folderPath)
        
        val newAlbum = Album(
            id = "custom_${System.currentTimeMillis()}",
            name = name,
            coverImage = R.drawable.ic_launcher_background,
            coverUri = null,
            count = 0,
            type = AlbumType.CUSTOM,
            sortConfig = SortConfig(),
            folderPath = folderPath,
            isPending = true
        )
        
        customAlbums = customAlbums + newAlbum
        mergedAlbums = mergedAlbums + newAlbum
        
        return newAlbum
    }
    
    override fun graduatePendingAlbum(album: Album, pendingAlbumStorage: PendingAlbumStorage): Album {
        if (!album.isPending || album.folderPath == null) return album
        
        pendingAlbumStorage.removePendingPath(album.folderPath)
        
        val graduatedAlbum = album.copy(isPending = false)
        
        customAlbums = customAlbums.map { if (it.id == album.id) graduatedAlbum else it }
        mergedAlbums = mergedAlbums.map { if (it.id == album.id) graduatedAlbum else it }
        
        if (selectedAlbum?.id == album.id) {
            selectedAlbum = graduatedAlbum
        }
        
        return graduatedAlbum
    }
    
    override fun updateAlbumSortConfig(album: Album, sortConfig: SortConfig): Album {
        val updatedAlbum = album.copy(sortConfig = sortConfig)
        
        if (album.type == AlbumType.MAIN) {
            mainAlbums = mainAlbums.map { if (it.id == album.id) updatedAlbum else it }
        } else {
            customAlbums = customAlbums.map { if (it.id == album.id) updatedAlbum else it }
        }
        
        mergedAlbums = mergedAlbums.map { if (it.id == album.id) updatedAlbum else it }
        
        if (selectedAlbum?.id == album.id) {
            selectedAlbum = updatedAlbum
        }
        
        return updatedAlbum
    }
    
    override fun renameAlbum(album: Album, newName: String): Boolean {
        if (album.type == AlbumType.MAIN) {
            return false
        }
        
        val renamedAlbum = album.copy(name = newName)
        
        customAlbums = customAlbums.map { if (it.id == album.id) renamedAlbum else it }
        mergedAlbums = mergedAlbums.map { if (it.id == album.id) renamedAlbum else it }
        
        if (selectedAlbum?.id == album.id) {
            selectedAlbum = renamedAlbum
        }
        
        return true
    }
}

/**
 * 在Compose中创建AlbumManager实例的辅助函数
 */
fun createAlbumManager(): AlbumManager {
    return AlbumManagerImpl()
}
