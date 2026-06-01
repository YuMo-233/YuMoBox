package com.example.yumoflatimagemanager.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DeletedImageDao {
    
    @Query("SELECT * FROM deleted_images ORDER BY deletedAtMillis DESC")
    fun getAllDeletedImages(): Flow<List<DeletedImageEntity>>
    
    @Query("SELECT * FROM deleted_images ORDER BY deletedAtMillis DESC")
    suspend fun getAllDeletedImagesSync(): List<DeletedImageEntity>
    
    @Insert
    suspend fun insert(deletedImage: DeletedImageEntity): Long
    
    @Delete
    suspend fun delete(deletedImage: DeletedImageEntity)
    
    @Query("DELETE FROM deleted_images WHERE id = :id")
    suspend fun deleteById(id: Long)
    
    @Query("DELETE FROM deleted_images")
    suspend fun deleteAll()
    
    @Query("SELECT COUNT(*) FROM deleted_images")
    suspend fun getCount(): Int
    
    @Query("SELECT SUM(length(thumbnailPath)) FROM deleted_images")
    suspend fun getTotalThumbnailSize(): Long?
    
    @Query("DELETE FROM deleted_images WHERE deletedAtMillis < :cutoffMillis")
    suspend fun deleteOlderThan(cutoffMillis: Long)
    
    @Query("SELECT * FROM deleted_images ORDER BY deletedAtMillis ASC LIMIT :limit")
    suspend fun getOldest(limit: Int): List<DeletedImageEntity>
    
    @Query("UPDATE deleted_images SET thumbnailPath = :thumbnailPath WHERE id = :id")
    suspend fun updateThumbnailPath(id: Long, thumbnailPath: String)
    
    @Query("SELECT * FROM deleted_images WHERE sha256Hash = :hash LIMIT 1")
    suspend fun getByHash(hash: String): DeletedImageEntity?
    
    @Query("DELETE FROM deleted_images WHERE sha256Hash = :hash")
    suspend fun deleteByHash(hash: String)
}
