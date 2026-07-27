package com.example.yumoflatimagemanager.data.local

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(tableName = "tags")
data class TagEntity(
	@PrimaryKey(autoGenerate = true) val id: Long = 0,
	val parentId: Long? = null,
    val name: String,
    val sortOrder: Int = 0,
    val referencedGroupSortOrder: Int = 0,
    val normalGroupSortOrder: Int = 0,
    val isExpanded: Boolean = true,
    val imageCount: Int = 0,
    val imageHashes: String = "[]",
    val needsMigration: Boolean = false,
    val migrationStatus: String = "NOT_STARTED",
    val hashToPathMap: String = "{}"
)

@Entity(
	tableName = "media_tag_cross_ref",
	primaryKeys = ["mediaPath", "tagId"],
	indices = [Index("tagId")]
)
data class MediaTagCrossRef(
	val mediaPath: String,
	val tagId: Long
)

@Entity(
	tableName = "tag_references",
	primaryKeys = ["parentTagId", "childTagId"],
	indices = [Index("childTagId")]
)
data class TagReferenceEntity(
	val parentTagId: Long,
	val childTagId: Long,
	val sortOrder: Int = 0
)

data class TagWithChildren(
	@Embedded val tag: TagEntity,
	@Relation(parentColumn = "id", entityColumn = "parentId")
	val children: List<TagEntity>,
	@Relation(
		parentColumn = "id",
		entityColumn = "parentTagId",
		entity = TagReferenceEntity::class
	)
	val referencedTags: List<TagReferenceEntity>
)

data class TagStatistics(
	val tagId: Long,
	val directImageCount: Int,
	val totalImageCount: Int,
	val referencedCount: Int
)
