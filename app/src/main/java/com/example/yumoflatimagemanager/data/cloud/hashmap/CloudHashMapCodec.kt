package com.example.yumoflatimagemanager.data.cloud.hashmap

import org.json.JSONException
import org.json.JSONObject

/**
 * 云端哈希映射表的确定性 JSON 编解码（Item 404 阶段 1）。
 * 输出结构：{"version":1,"entries":{...},"tombstones":{...}}，
 * entries / tombstones 的 key 按字典序排序后输出，便于 diff 与单测。
 */
fun CloudHashMap.toJson(): String {
    val root = JSONObject()
    root.put("version", version)
    val entriesObj = JSONObject()
    for (id in entries.keys.sorted()) {
        val entry = entries.getValue(id)
        val obj = JSONObject()
        obj.put("hash", entry.hash)
        obj.put("hashKind", entry.hashKind)
        obj.put("sizeBytes", entry.sizeBytes)
        obj.put("updatedAt", entry.updatedAt)
        entriesObj.put(id, obj)
    }
    root.put("entries", entriesObj)
    val tombstonesObj = JSONObject()
    for (id in tombstones.keys.sorted()) {
        val tombstone = tombstones.getValue(id)
        val obj = JSONObject()
        obj.put("deletedAt", tombstone.deletedAt)
        tombstonesObj.put(id, obj)
    }
    root.put("tombstones", tombstonesObj)
    return root.toString()
}

/**
 * 解析云端哈希映射表 JSON。JSON 非法或 version != 1 一律抛 IllegalArgumentException。
 */
fun parseCloudHashMap(json: String): CloudHashMap {
    val root = try {
        JSONObject(json)
    } catch (e: JSONException) {
        throw IllegalArgumentException("哈希映射表 JSON 非法: ${e.message}", e)
    }
    val version = if (root.has("version")) root.optInt("version", -1) else -1
    if (version != CLOUD_HASH_MAP_VERSION) {
        throw IllegalArgumentException("不支持的哈希映射表版本: $version")
    }
    val entries = LinkedHashMap<String, CloudHashMapEntry>()
    val entriesObj = root.optJSONObject("entries")
    if (entriesObj != null) {
        val it = entriesObj.keys()
        while (it.hasNext()) {
            val id = it.next()
            val obj = entriesObj.optJSONObject(id)
                ?: throw IllegalArgumentException("entries[$id] 不是对象")
            val hash = obj.optString("hash", "")
            val hashKind = obj.optString("hashKind", "")
            if (!obj.has("hash") || !obj.has("hashKind") || !obj.has("sizeBytes") || !obj.has("updatedAt")) {
                throw IllegalArgumentException("entries[$id] 缺少字段")
            }
            entries[id] = CloudHashMapEntry(
                hash = hash,
                hashKind = hashKind,
                sizeBytes = obj.optLong("sizeBytes", 0L),
                updatedAt = obj.optLong("updatedAt", 0L)
            )
        }
    }
    val tombstones = LinkedHashMap<String, CloudHashMapTombstone>()
    val tombstonesObj = root.optJSONObject("tombstones")
    if (tombstonesObj != null) {
        val it = tombstonesObj.keys()
        while (it.hasNext()) {
            val id = it.next()
            val obj = tombstonesObj.optJSONObject(id)
                ?: throw IllegalArgumentException("tombstones[$id] 不是对象")
            if (!obj.has("deletedAt")) throw IllegalArgumentException("tombstones[$id] 缺少字段")
            tombstones[id] = CloudHashMapTombstone(deletedAt = obj.optLong("deletedAt", 0L))
        }
    }
    return CloudHashMap(version = version, entries = entries, tombstones = tombstones)
}
