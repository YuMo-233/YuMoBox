package com.example.yumoflatimagemanager.data.cloud.dedup

import java.util.TreeMap

/**
 * Item 406 阶段 A：云图去重**判定层**（ADR 0057 D4 / D8 / D9 / D10）。
 *
 * 纯 Kotlin、不碰 Android：输入 = 各账号各相册的云图清单（外加一个哈希来源注入点），
 * 输出 = 去重建议清单（`List<DuplicateSuggestion>`）。
 *
 * 写死的判定口径（D10）：
 * - **有效哈希**：哈希来源返回的 `hashKind == pixel-sha256-v1` 且 `hash` 非空白；其余（含 null、
 *   其他算法）一律视为**无哈希**。
 * - **图片级重复**：同一 `(有效 hash, sizeBytes)` 出现在 ≥2 个不同的 `(accountId, albumId, remoteId)`
 *   → CONFIRMED 组；哈希相等但 `sizeBytes` 不等 → **不算同图**；两份都无有效哈希、但 `name` 相同且
 *   `sizeBytes` 相同、来自不同 `(accountId, albumId)` → SUSPECT 组（**永不 CONFIRMED**）。
 * - **相册级重复**：对每对相册（`accountId` 或 `albumId` 不同；同一相册不配自己），
 *   `eligible = 两册各自有效哈希图片数的较小者`，`matched = 两册间按 (hash, sizeBytes) 配对的张数`，
 *   `hitRate = matched / eligible`。`eligible == 0` → 只出 SUSPECT（无哈希只提示）；
 *   `hitRate >= 0.9` → CONFIRMED；`0.5 <= hitRate < 0.9` → HINT；`< 0.5` → 不出建议。
 * - **只提示、不自动删**：本层不碰任何 UI / 触发 / 删除逻辑（全部留给 406 阶段 B），
 *   也不写库、不改主数据（落库在 [DuplicateGroupsStore]）。
 *
 * 输出顺序确定：按置信度（CONFIRMED → HINT → SUSPECT）、scope、稳定分组键、建议 id 排序；
 * 成员按 `(accountId, albumId, remoteId, name)` 排序。同一批输入（含乱序输入）永远得到同一结果。
 */

/** 哈希来源注入点：`(accountId, remoteId) → (hash, hashKind)`；算不出来 / 没有返回 null。 */
typealias DuplicateHashResolver = (accountId: String, remoteId: String) -> Pair<String, String>?

/** 云图清单中的一张图（`isVideo == true` 的一律跳过）。 */
data class DedupImage(
    val remoteId: String,
    val name: String,
    val sizeBytes: Long,
    val isVideo: Boolean = false
)

/** 一个账号上一个相册的云图清单。 */
data class DedupAlbum(
    val accountId: String,
    val albumId: String,
    val albumName: String = "",
    val images: List<DedupImage> = emptyList()
)

/** 去重建议里的一条成员（图片级 = 每个副本一条；相册级 = 两册全部云图）。 */
data class DuplicateMember(
    val accountId: String,
    val albumId: String,
    val albumName: String,
    val remoteId: String,
    val name: String,
    val sizeBytes: Long
)

/** 建议范围：单图重复 / 整本相册重复。 */
enum class DuplicateScope(val wire: String) {
    ALBUM("ALBUM"), IMAGE("IMAGE")
}

/** 建议置信度：CONFIRMED（可提示确认）/ HINT（只提示）/ SUSPECT（疑似，永不自动处理）。 */
enum class DuplicateConfidence(val wire: String) {
    CONFIRMED("CONFIRMED"), HINT("HINT"), SUSPECT("SUSPECT")
}

/**
 * 一条去重建议。`key` = 稳定分组键（图片级 = `pixel-sha256-v1 + hash + sizeBytes`，相册级 = 两册标识）；
 * `id` = 稳定建议 id，由 key + 成员指纹推出，重复运行不变。
 */
data class DuplicateSuggestion(
    val scope: DuplicateScope,
    val confidence: DuplicateConfidence,
    val hitRate: Double,
    val members: List<DuplicateMember>,
    val key: String,
    val id: String
)

/** 去重判定（阶段 A 只做判定，不做界面 / 触发 / 删除）。 */
object DuplicateDetection {

    /** 唯一算数的哈希算法（ADR 0059 / 0057 D10）。 */
    const val VALID_HASH_KIND = "pixel-sha256-v1"

    /** 相册级 CONFIRMED 阈值：命中率 ≥ 0.9。 */
    private const val CONFIRMED_HIT_RATE = 0.9

    /** 相册级 HINT 阈值：0.5 ≤ 命中率 < 0.9。 */
    private const val HINT_HIT_RATE = 0.5

    private class Resolved(
        val album: DedupAlbum,
        val image: DedupImage,
        /** 已校验算法 + 非空白的有效哈希；null = 视为无哈希。 */
        val hash: String?
    )

    fun detect(
        albums: List<DedupAlbum>,
        hashResolver: DuplicateHashResolver
    ): List<DuplicateSuggestion> {
        // 1) 同 (accountId, albumId) 的清单合并（同名相册不配自己；避免重复清单把命中率算重）。
        val albumOrder = ArrayList<String>()
        val albumByKey = HashMap<String, DedupAlbum>()
        val imagesByAlbum = HashMap<String, ArrayList<DedupImage>>()
        for (album in albums) {
            val albumKey = albumKeyOf(album)
            if (!albumByKey.containsKey(albumKey)) {
                albumByKey[albumKey] = album
                albumOrder.add(albumKey)
            }
            imagesByAlbum.getOrPut(albumKey) { ArrayList() }.addAll(album.images)
        }

        // 2) 展平 + 去重（同一 (accountId, albumId, remoteId) 只算一次）+ 解析有效哈希。
        val all = ArrayList<Resolved>()
        val seen = HashSet<String>()
        for (albumKey in albumOrder) {
            val album = albumByKey.getValue(albumKey)
            for (image in imagesByAlbum.getValue(albumKey)) {
                if (image.isVideo) continue
                val identity = "$albumKey|${image.remoteId}"
                if (!seen.add(identity)) continue
                all.add(Resolved(album, image, effectiveHash(album.accountId, image, hashResolver)))
            }
        }
        val hashedByAlbum = HashMap<String, ArrayList<Resolved>>()
        val allByAlbum = HashMap<String, ArrayList<Resolved>>()
        for (resolved in all) {
            val albumKey = albumKeyOf(resolved.album)
            allByAlbum.getOrPut(albumKey) { ArrayList() }.add(resolved)
            if (resolved.hash != null) {
                hashedByAlbum.getOrPut(albumKey) { ArrayList() }.add(resolved)
            }
        }

        val suggestions = ArrayList<DuplicateSuggestion>()

        // 3) 图片级 CONFIRMED：(有效 hash, sizeBytes) 相同且出现在 ≥2 个不同的 (accountId, albumId)。
        val byHashSize = TreeMap<String, ArrayList<Resolved>>()
        for (resolved in all) {
            val hash = resolved.hash ?: continue
            byHashSize.getOrPut(hashSizeKey(hash, resolved.image.sizeBytes)) { ArrayList() }.add(resolved)
        }
        for ((hashSize, group) in byHashSize) {
            if (distinctAlbumCount(group) < 2) continue
            val members = toMembers(group)
            suggestions += DuplicateSuggestion(
                scope = DuplicateScope.IMAGE,
                confidence = DuplicateConfidence.CONFIRMED,
                hitRate = 1.0,
                members = members,
                key = "image|$hashSize",
                id = suggestionId("image|$hashSize", members)
            )
        }

        // 4) 图片级 SUSPECT：两份都无有效哈希，但 name 相同 + sizeBytes 相同，来自不同 (accountId, albumId)。
        val byNameSize = TreeMap<String, ArrayList<Resolved>>()
        for (resolved in all) {
            if (resolved.hash != null) continue
            val name = resolved.image.name.trim()
            if (name.isEmpty()) continue
            byNameSize.getOrPut("$name|${resolved.image.sizeBytes}") { ArrayList() }.add(resolved)
        }
        for ((nameSize, group) in byNameSize) {
            if (distinctAlbumCount(group) < 2) continue
            val members = toMembers(group)
            suggestions += DuplicateSuggestion(
                scope = DuplicateScope.IMAGE,
                confidence = DuplicateConfidence.SUSPECT,
                hitRate = 0.0,
                members = members,
                key = "image-suspect|$nameSize",
                id = suggestionId("image-suspect|$nameSize", members)
            )
        }

        // 5) 相册级：每对不同相册配对一次。
        for (x in albumOrder.indices) {
            for (y in x + 1 until albumOrder.size) {
                val keyA = albumOrder[x]
                val keyB = albumOrder[y]
                val hashedA = hashedByAlbum[keyA].orEmpty()
                val hashedB = hashedByAlbum[keyB].orEmpty()
                val pairKey = "album|${pairKeyOf(keyA, keyB)}"
                val members = toMembers(allByAlbum[keyA].orEmpty() + allByAlbum[keyB].orEmpty())

                val eligible = minOf(hashedA.size, hashedB.size)
                if (eligible == 0) {
                    // 无哈希只提示（D10）：只出 SUSPECT，永远不自动处理。
                    suggestions += DuplicateSuggestion(
                        scope = DuplicateScope.ALBUM,
                        confidence = DuplicateConfidence.SUSPECT,
                        hitRate = 0.0,
                        members = members,
                        key = pairKey,
                        id = suggestionId(pairKey, members)
                    )
                    continue
                }
                val matched = matchCount(hashedA, hashedB)
                val hitRate = matched.toDouble() / eligible
                val confidence = when {
                    hitRate >= CONFIRMED_HIT_RATE -> DuplicateConfidence.CONFIRMED
                    hitRate >= HINT_HIT_RATE -> DuplicateConfidence.HINT
                    else -> continue // < 0.5 不出建议
                }
                suggestions += DuplicateSuggestion(
                    scope = DuplicateScope.ALBUM,
                    confidence = confidence,
                    hitRate = hitRate,
                    members = members,
                    key = pairKey,
                    id = suggestionId(pairKey, members)
                )
            }
        }

        return suggestions.sortedWith(
            compareBy(
                { it.confidence.ordinal },
                { it.scope.wire },
                { it.key },
                { it.id }
            )
        )
    }

    /**
     * 哈希来源给出的算法必须是 `pixel-sha256-v1` 且 hash 非空白才算有效哈希（D10）；
     * 其余（null / 其他算法 / 空白 hash）一律视为无哈希。
     */
    private fun effectiveHash(
        accountId: String,
        image: DedupImage,
        hashResolver: DuplicateHashResolver
    ): String? {
        val resolved = hashResolver(accountId, image.remoteId) ?: return null
        val (hash, hashKind) = resolved
        if (hashKind != VALID_HASH_KIND) return null
        if (hash.isBlank()) return null
        return hash
    }

    /** 图片级分组键：哈希 + 大小必须同时相等才算同一张图（D10）。 */
    private fun hashSizeKey(hash: String, sizeBytes: Long): String = "$hash|$sizeBytes"

    /** 相册级配对键：两册标识排序后拼（与输入顺序无关）。 */
    private fun pairKeyOf(keyA: String, keyB: String): String =
        if (keyA <= keyB) "$keyA~$keyB" else "$keyB~$keyA"

    private fun albumKeyOf(album: DedupAlbum): String = "${album.accountId}|${album.albumId}"

    private fun distinctAlbumCount(group: List<Resolved>): Int =
        group.map { albumKeyOf(it.album) }.distinct().size

    /** 两册间按 (hash, sizeBytes) 的多重集配对张数（哈希或大小任一不等都不算配上）。 */
    private fun matchCount(a: List<Resolved>, b: List<Resolved>): Int {
        val remaining = HashMap<String, Int>()
        for (resolved in a) {
            val hash = resolved.hash ?: continue
            val key = hashSizeKey(hash, resolved.image.sizeBytes)
            remaining[key] = (remaining[key] ?: 0) + 1
        }
        var matched = 0
        for (resolved in b) {
            val hash = resolved.hash ?: continue
            val key = hashSizeKey(hash, resolved.image.sizeBytes)
            val count = remaining[key] ?: 0
            if (count > 0) {
                matched++
                remaining[key] = count - 1
            }
        }
        return matched
    }

    private fun toMembers(resolved: List<Resolved>): List<DuplicateMember> =
        resolved
            .map {
                DuplicateMember(
                    accountId = it.album.accountId,
                    albumId = it.album.albumId,
                    albumName = it.album.albumName,
                    remoteId = it.image.remoteId,
                    name = it.image.name,
                    sizeBytes = it.image.sizeBytes
                )
            }
            .sortedWith(
                compareBy(
                    { it.accountId },
                    { it.albumId },
                    { it.remoteId },
                    { it.name }
                )
            )

    /** 稳定建议 id：分组键 + 成员指纹（FNV-1a，纯算术、与运行次数无关）。 */
    private fun suggestionId(key: String, members: List<DuplicateMember>): String {
        val memberFingerprint = members.joinToString(";") {
            "${it.accountId}/${it.albumId}/${it.remoteId}"
        }
        var h = -2128831035 // 0x811c9dc5（FNV-1a 32 位 offset basis）
        for (c in "$key|$memberFingerprint") {
            h = h xor c.code
            h *= 16777619 // FNV-1a 32 位 prime
        }
        return "dup-" + (h.toLong() and 0xffffffffL).toString(16)
    }
}
