package com.example.yumoflatimagemanager.ui.viewmodel

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.yumoflatimagemanager.data.cache.DeletedImageCacheManager
import com.example.yumoflatimagemanager.data.local.AppDatabase
import com.example.yumoflatimagemanager.data.local.DeletedImageEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

class DeletedImagesViewModel(application: Application) : AndroidViewModel(application) {
    private val db = AppDatabase.get(application)
    private val deletedImageDao = db.deletedImageDao()
    private val tagDao = db.tagDao()
    private val cacheManager = DeletedImageCacheManager(application)
    private val tagFileManager = com.example.yumoflatimagemanager.data.model.TagFileManager

    private val _deletedImages = MutableStateFlow<List<DeletedImageEntity>>(emptyList())
    val deletedImages: StateFlow<List<DeletedImageEntity>> = _deletedImages.asStateFlow()

    private val _selectedIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedIds: StateFlow<Set<Long>> = _selectedIds.asStateFlow()

    val isSelectionMode: StateFlow<Boolean> = _selectedIds.map { it.isNotEmpty() }.stateIn(
        viewModelScope,
        kotlinx.coroutines.flow.SharingStarted.Eagerly,
        false
    )

    private val _cacheSizeBytes = MutableStateFlow(0L)
    val cacheSizeBytes: StateFlow<Long> = _cacheSizeBytes.asStateFlow()

    private val _cacheItemCount = MutableStateFlow(0)
    val cacheItemCount: StateFlow<Int> = _cacheItemCount.asStateFlow()

    private val _currentTags = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val currentTags: StateFlow<Map<String, List<String>>> = _currentTags.asStateFlow()

    init {
        loadDeletedImages()
        updateCacheStats()
    }

    private fun loadDeletedImages() {
        viewModelScope.launch(Dispatchers.IO) {
            deletedImageDao.getAllDeletedImages().collect { list ->
                withContext(Dispatchers.Main) {
                    _deletedImages.value = list
                    _cacheItemCount.value = list.size
                }
                refreshCurrentTags(list)
            }
        }
    }

    private suspend fun refreshCurrentTags(deletedImages: List<DeletedImageEntity>) {
        val tagsMap = mutableMapOf<String, List<String>>()
        val allTagData = tagFileManager.getAllTags()
        for (item in deletedImages) {
            val matchedTags = allTagData.filter { tagData ->
                tagData.imageHashes.contains(item.sha256Hash)
            }.map { it.name }
            tagsMap[item.sha256Hash] = matchedTags
        }
        withContext(Dispatchers.Main) {
            _currentTags.value = tagsMap
        }
    }

    fun updateCacheStats() {
        viewModelScope.launch(Dispatchers.IO) {
            val size = cacheManager.getCacheSizeBytes()
            withContext(Dispatchers.Main) {
                _cacheSizeBytes.value = size
            }
        }
    }

    fun toggleSelection(id: Long) {
        _selectedIds.value = if (_selectedIds.value.contains(id)) {
            _selectedIds.value - id
        } else {
            _selectedIds.value + id
        }
    }

    fun selectAll() {
        _selectedIds.value = _deletedImages.value.map { it.id }.toSet()
    }

    fun clearSelection() {
        _selectedIds.value = emptySet()
    }

    fun deleteSelected() {
        viewModelScope.launch(Dispatchers.IO) {
            val allItems = deletedImageDao.getAllDeletedImagesSync()
            val itemsMap = allItems.associateBy { it.id }
            _selectedIds.value.forEach { id ->
                itemsMap[id]?.let { entity ->
                    removeFromAllTags(entity)
                    tagDao.deleteAllTagsFromMedia(entity.originalPath)
                }
                deletedImageDao.deleteById(id)
                cacheManager.deleteThumbnail(id)
            }
            withContext(Dispatchers.Main) {
                clearSelection()
                updateCacheStats()
            }
        }
    }

    fun deleteSingle(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val entity = deletedImageDao.getAllDeletedImagesSync().find { it.id == id }
            if (entity != null) {
                removeFromAllTags(entity)
                tagDao.deleteAllTagsFromMedia(entity.originalPath)
            }
            deletedImageDao.deleteById(id)
            cacheManager.deleteThumbnail(id)
            withContext(Dispatchers.Main) {
                _selectedIds.value -= id
                updateCacheStats()
            }
        }
    }

    fun clearAll() {
        viewModelScope.launch(Dispatchers.IO) {
            val allItems = deletedImageDao.getAllDeletedImagesSync()
            allItems.forEach { entity ->
                removeFromAllTags(entity)
                tagDao.deleteAllTagsFromMedia(entity.originalPath)
            }
            deletedImageDao.deleteAll()
            cacheManager.deleteAllThumbnails()
            withContext(Dispatchers.Main) {
                clearSelection()
                updateCacheStats()
            }
        }
    }

    private suspend fun removeFromAllTags(entity: DeletedImageEntity) {
        val allTagData = tagFileManager.getAllTags()
        for (tagData in allTagData) {
            if (tagData.imageHashes.contains(entity.sha256Hash)) {
                tagData.removeImageHash(entity.sha256Hash)
                tagFileManager.writeTag(tagData)
            }
        }
        tagFileManager.clearCache()
    }

    fun loadThumbnailBitmap(id: Long): Bitmap? {
        return cacheManager.loadThumbnailBitmap(id)
    }

    fun formatCacheSize(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    fun formatDeletedTime(millis: Long): String {
        val sdf = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        return sdf.format(millis)
    }

    companion object {
        private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    }
}
