package com.example.yumoflatimagemanager.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "deleted_images")
data class DeletedImageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    
    val originalPath: String,
    
    val thumbnailPath: String,
    
    val sha256Hash: String,
    
    val associatedTagNames: String,
    
    val associatedTagIds: String,
    
    val deletedAtMillis: Long
)
