package com.example.yumoflatimagemanager.data.cloud.hashmap

/**
 * 云端哈希映射表的纯逻辑操作（Item 404 阶段 1）。
 * 所有函数都返回新对象，不修改入参。
 */

/** 写入 entry 并清掉同 id 墓碑（后写覆盖）。 */
fun CloudHashMap.recordEntry(remoteId: String, entry: CloudHashMapEntry): CloudHashMap =
    copy(
        entries = entries + (remoteId to entry),
        tombstones = tombstones - remoteId
    )

/** 删 entry、写墓碑 deletedAt。 */
fun CloudHashMap.markDeleted(remoteId: String, deletedAt: Long): CloudHashMap =
    copy(
        entries = entries - remoteId,
        tombstones = tombstones + (remoteId to CloudHashMapTombstone(deletedAt = deletedAt))
    )

/** LWW 候选：entry 时间取 updatedAt，tombstone 时间取 deletedAt。 */
private data class MergeCandidate(
    val entry: CloudHashMapEntry?,
    val tombstone: CloudHashMapTombstone?
) {
    val time: Long get() = entry?.updatedAt ?: tombstone?.deletedAt ?: Long.MIN_VALUE
}

private fun mergeCandidate(entry: CloudHashMapEntry?, tombstone: CloudHashMapTombstone?): MergeCandidate? =
    when {
        entry != null -> MergeCandidate(entry = entry, tombstone = null)
        tombstone != null -> MergeCandidate(entry = null, tombstone = tombstone)
        else -> null
    }

/**
 * 两个候选择一（可交换）：时间大者胜；同时间 entry 胜 tombstone；
 * entry 对 entry 同时间取 hash 字典序大者；墓碑对墓碑同时间结果相同。
 */
private fun pickWinner(a: MergeCandidate?, b: MergeCandidate?): MergeCandidate? {
    if (a == null) return b
    if (b == null) return a
    if (a.time != b.time) return if (a.time > b.time) a else b
    val entryA = a.entry
    val entryB = b.entry
    if (entryA != null && entryB == null) return a
    if (entryA == null && entryB != null) return b
    if (entryA != null && entryB != null) {
        if (entryA.hash != entryB.hash) return if (entryA.hash > entryB.hash) a else b
        if (entryA.sizeBytes != entryB.sizeBytes) return if (entryA.sizeBytes > entryB.sizeBytes) a else b
        if (entryA.hashKind != entryB.hashKind) return if (entryA.hashKind > entryB.hashKind) a else b
        return a
    }
    return a
}

/** 按 remoteId 取并集，逐条 LWW 合并；两版本不等抛 IllegalArgumentException。 */
fun mergeCloudHashMaps(local: CloudHashMap, remote: CloudHashMap): CloudHashMap {
    require(local.version == remote.version) {
        "哈希映射表版本不一致: local=${local.version}, remote=${remote.version}"
    }
    val ids = LinkedHashSet<String>()
    ids.addAll(local.entries.keys)
    ids.addAll(local.tombstones.keys)
    ids.addAll(remote.entries.keys)
    ids.addAll(remote.tombstones.keys)
    val mergedEntries = HashMap<String, CloudHashMapEntry>()
    val mergedTombstones = HashMap<String, CloudHashMapTombstone>()
    for (id in ids) {
        val localCandidate = pickWinner(
            mergeCandidate(local.entries[id], local.tombstones[id]),
            null
        )
        val remoteCandidate = pickWinner(
            mergeCandidate(remote.entries[id], remote.tombstones[id]),
            null
        )
        // 同一个 id 若一侧同时有 entry 与墓碑，mergeCandidate 只取 entry（正常状态不会同时存在）。
        val winner = pickWinner(localCandidate, remoteCandidate) ?: continue
        val entry = winner.entry
        if (entry != null) {
            mergedEntries[id] = entry
        } else {
            winner.tombstone?.let { mergedTombstones[id] = it }
        }
    }
    return CloudHashMap(version = local.version, entries = mergedEntries, tombstones = mergedTombstones)
}

/**
 * 与列目录结果对账：entries 中 id 不在 remoteIds 的 → 删 entry 并写墓碑 deletedAt=now；
 * 已有墓碑不动；remoteIds 里索引没有的 id 不补录。
 */
fun CloudHashMap.reconcileWithListing(remoteIds: Set<String>, now: Long): CloudHashMap {
    val missing = entries.keys.filter { it !in remoteIds }
    if (missing.isEmpty()) return this
    val newEntries = entries - missing.toSet()
    var newTombstones = tombstones
    for (id in missing) {
        if (id !in newTombstones) {
            newTombstones = newTombstones + (id to CloudHashMapTombstone(deletedAt = now))
        }
    }
    return copy(entries = newEntries, tombstones = newTombstones)
}

/** 删掉 deletedAt <= now - retentionMillis 的墓碑，entries 不动。 */
fun CloudHashMap.compact(
    now: Long,
    retentionMillis: Long = 30L * 24 * 60 * 60 * 1000
): CloudHashMap {
    val cutoff = now - retentionMillis
    val kept = tombstones.filterValues { it.deletedAt > cutoff }
    return copy(tombstones = kept)
}
