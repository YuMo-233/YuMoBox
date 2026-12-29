package com.example.yumoflatimagemanager.data.cloud.hashmap

/** 云端哈希映射表的 JSON 版本号（Item 404 阶段 1）。 */
const val CLOUD_HASH_MAP_VERSION = 1

/**
 * 标签身份 = 本地解码像素的 SHA-256（pixel-sha256-v1）。
 * 绝不使用云盘列目录返回的文件字节哈希（算法不同，不能当标签身份）。
 */
const val CLOUD_HASH_KIND_PIXEL_SHA256_V1 = "pixel-sha256-v1"

/** 一条映射：remoteId -> { hash, hashKind, sizeBytes, updatedAt }。 */
data class CloudHashMapEntry(
    val hash: String,
    val hashKind: String,
    val sizeBytes: Long,
    val updatedAt: Long
)

/** 墓碑：云端已删除的 remoteId 只记删除时间，留待 compact 清理。 */
data class CloudHashMapTombstone(
    val deletedAt: Long
)

/** 每账号一份的云端哈希映射表（内存模型）。 */
data class CloudHashMap(
    val version: Int = CLOUD_HASH_MAP_VERSION,
    val entries: Map<String, CloudHashMapEntry> = emptyMap(),
    val tombstones: Map<String, CloudHashMapTombstone> = emptyMap()
)
