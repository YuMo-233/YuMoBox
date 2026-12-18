package com.example.yumoflatimagemanager.data.cloud.dedup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Item 406 阶段 A：去重**判定层**单测（纯 JUnit，不碰 Android）。
 *
 * 覆盖：
 * ① 10/10 与 9/10 → CONFIRMED；② 0.8/0.6/0.5 → HINT；③ 0.4 → 不出相册建议；
 * ④ 两册均无哈希 → 仅 SUSPECT；⑤ hash 相等但 size 不等 → 不算同图；
 * ⑥ 图片级同 (hash,size) 两组 → CONFIRMED；⑦ 无哈希同名同大小跨册 → SUSPECT；
 * ⑧ 同册自身不配对；⑨ 输出顺序稳定（重复运行 + 乱序输入）；
 * ⑩ hashKind 不是 pixel-sha256-v1 → 不算有效哈希；⑪ 视频一律跳过。
 */
class DuplicateDetectionTest {

    private fun img(
        remoteId: String,
        size: Long = 1000L,
        name: String = "$remoteId.jpg",
        isVideo: Boolean = false
    ) = DedupImage(remoteId = remoteId, name = name, sizeBytes = size, isVideo = isVideo)

    private fun album(
        accountId: String,
        albumId: String,
        images: List<DedupImage>,
        albumName: String = albumId
    ) = DedupAlbum(accountId = accountId, albumId = albumId, albumName = albumName, images = images)

    /** 用 `accountId/remoteId` 查表；命中就给 (hash, hashKind)，未命中 = 无哈希。 */
    private fun resolver(table: Map<String, Pair<String, String>>): DuplicateHashResolver =
        { accountId: String, remoteId: String -> table["$accountId/$remoteId"] }

    private fun valid(vararg remoteIds: String): Map<String, Pair<String, String>> =
        remoteIds.associateWith { Pair(it, DuplicateDetection.VALID_HASH_KIND) }

    private fun List<DuplicateSuggestion>.albums() = filter { it.scope == DuplicateScope.ALBUM }
    private fun List<DuplicateSuggestion>.images() = filter { it.scope == DuplicateScope.IMAGE }

    // ---------- ① 10/10 与 9/10 → CONFIRMED ---------- //

    @Test
    fun `两册命中率10比10 → CONFIRMED 且命中率1比1`() {
        val a = album("acc1", "albA", (1..10).map { img("r$it") })
        val b = album("acc1", "albB", (1..10).map { img("r$it") })
        val table = buildTable(listOf(a, b))

        val out = DuplicateDetection.detect(listOf(a, b), resolver(table))
        val albumSuggestions = out.albums()

        assertEquals(1, albumSuggestions.size)
        assertEquals(DuplicateConfidence.CONFIRMED, albumSuggestions[0].confidence)
        assertEquals(1.0, albumSuggestions[0].hitRate, 1e-9)
        assertEquals(20, albumSuggestions[0].members.size)
        assertEquals("albA", albumSuggestions[0].members.first().albumId)
    }

    @Test
    fun `两册命中率9比10 → CONFIRMED（边界0比9）`() {
        val a = album("acc1", "albA", (1..10).map { img("r$it") })
        val b = album(
            "acc1", "albB",
            (1..9).map { img("r$it") } + listOf(img("r20", name = "r20.jpg"))
        )
        val table = buildTable(listOf(a, b))

        val albumSuggestions = DuplicateDetection.detect(listOf(a, b), resolver(table)).albums()

        assertEquals(1, albumSuggestions.size)
        assertEquals(DuplicateConfidence.CONFIRMED, albumSuggestions[0].confidence)
        assertEquals(0.9, albumSuggestions[0].hitRate, 1e-9)
    }

    // ---------- ② 0.8 / 0.6 / 0.5 → HINT ---------- //

    @Test
    fun `命中率0比8 0比6 0比5 → HINT`() {
        for (matched in listOf(8, 6, 5)) {
            val a = album("acc1", "albA", (1..10).map { img("r$it") })
            val bImages = (1..matched).map { img("r$it") } +
                (matched + 1..10).map { img("s$it", name = "s$it.jpg") }
            val b = album("acc1", "albB", bImages)
            val table = buildTable(listOf(a, b))

            val albumSuggestions = DuplicateDetection.detect(listOf(a, b), resolver(table)).albums()

            assertEquals("matched=$matched 时只有一条相册建议", 1, albumSuggestions.size)
            assertEquals("matched=$matched 时置信度应为 HINT", DuplicateConfidence.HINT, albumSuggestions[0].confidence)
            assertEquals("matched=$matched 时命中率应为 0.$matched", matched / 10.0, albumSuggestions[0].hitRate, 1e-9)
        }
    }

    // ---------- ③ 0.4 → 不出建议 ---------- //

    @Test
    fun `命中率4比10 → 不出相册建议（图片级确认照常）`() {
        val a = album("acc1", "albA", (1..10).map { img("r$it") })
        val b = album(
            "acc1", "albB",
            (1..4).map { img("r$it") } + (5..10).map { img("s$it", name = "s$it.jpg") }
        )
        val table = buildTable(listOf(a, b))
        val out = DuplicateDetection.detect(listOf(a, b), resolver(table))

        assertTrue(out.albums().isEmpty())
        // 命中的 4 张仍然各自构成图片级 CONFIRMED 组（说明过滤 scope 有效）。
        assertEquals(4, out.images().size)
        assertTrue(out.images().all { it.confidence == DuplicateConfidence.CONFIRMED })
    }

    // ---------- ④ 两册均无哈希 → 仅 SUSPECT ---------- //

    @Test
    fun `两册都无哈希 → 相册级只出 SUSPECT（无哈希只提示）`() {
        val a = album("acc1", "albA", listOf(img("r1", name = "a1.jpg"), img("r2", name = "a2.jpg")))
        val b = album("acc2", "albB", listOf(img("r3", name = "b1.jpg"), img("r4", name = "b2.jpg")))

        val out = DuplicateDetection.detect(listOf(a, b), resolver(emptyMap()))
        val albumSuggestions = out.albums()

        assertEquals(1, albumSuggestions.size)
        assertEquals(DuplicateConfidence.SUSPECT, albumSuggestions[0].confidence)
        assertEquals(0.0, albumSuggestions[0].hitRate, 1e-9)
        assertEquals(4, albumSuggestions[0].members.size)
        assertTrue(out.none { it.confidence == DuplicateConfidence.CONFIRMED })
    }

    // ---------- ⑤ hash 相等但 size 不等 → 不算同图 ---------- //

    @Test
    fun `同 hash 但 size 不等 → 不算同图（相册级与图片级都不出）`() {
        val a = album("acc1", "albA", listOf(img("r1", size = 1000L)))
        val b = album("acc2", "albB", listOf(img("r1", size = 2000L)))
        val table = mapOf(
            "acc1/r1" to Pair("h1", DuplicateDetection.VALID_HASH_KIND),
            "acc2/r1" to Pair("h1", DuplicateDetection.VALID_HASH_KIND)
        )

        val out = DuplicateDetection.detect(listOf(a, b), resolver(table))
        assertTrue(out.isEmpty())
    }

    // ---------- ⑥ 图片级同 (hash,size) 两组 → CONFIRMED ---------- //

    @Test
    fun `图片级两组同 hash 同 size → 各一条 CONFIRMED`() {
        val a = album("acc1", "albA", listOf(img("r1"), img("r2")))
        val b = album("acc2", "albB", listOf(img("r3"), img("r4")))
        val c = album("acc3", "albC", listOf(img("r5")))
        val table = mapOf(
            "acc1/r1" to Pair("h1", DuplicateDetection.VALID_HASH_KIND),
            "acc1/r2" to Pair("h2", DuplicateDetection.VALID_HASH_KIND),
            "acc2/r3" to Pair("h1", DuplicateDetection.VALID_HASH_KIND),
            "acc2/r4" to Pair("h2", DuplicateDetection.VALID_HASH_KIND),
            "acc3/r5" to Pair("h3", DuplicateDetection.VALID_HASH_KIND)
        )

        val out = DuplicateDetection.detect(listOf(a, b, c), resolver(table))
        val imageSuggestions = out.images()

        assertEquals(2, imageSuggestions.size)
        assertTrue(imageSuggestions.all { it.confidence == DuplicateConfidence.CONFIRMED })
        assertTrue(imageSuggestions.all { it.members.size == 2 })
        // 每一组的两个成员来自两本不同的相册。
        assertEquals(2, imageSuggestions.map { it.members.map { m -> m.albumId }.toSet().size }.distinct().size)
        // 相册级：albA 与 albB 命中率 1.0 → CONFIRMED；与 albC 配不上（<0.5）。
        val albumSuggestions = out.albums()
        assertEquals(1, albumSuggestions.size)
        assertEquals(DuplicateConfidence.CONFIRMED, albumSuggestions[0].confidence)
        val albumKey = albumSuggestions[0].key.removePrefix("album|")
        assertTrue(albumKey.contains("albA"))
        assertTrue(albumKey.contains("albB"))
    }

    // ---------- ⑦ 无哈希同名同大小跨册 → SUSPECT ---------- //

    @Test
    fun `无哈希同名同大小跨册 → 图片级 SUSPECT 且永不 CONFIRMED`() {
        val a = album("acc1", "albA", listOf(img("r1", name = "cat.jpg", size = 1000L)))
        val b = album("acc2", "albB", listOf(img("r1", name = "cat.jpg", size = 1000L)))

        val out = DuplicateDetection.detect(listOf(a, b), resolver(emptyMap()))
        val imageSuggestions = out.images()

        assertEquals(1, imageSuggestions.size)
        assertEquals(DuplicateConfidence.SUSPECT, imageSuggestions[0].confidence)
        assertEquals(2, imageSuggestions[0].members.size)
        assertTrue(out.none { it.confidence == DuplicateConfidence.CONFIRMED })
        // 相册级同样只是疑似（eligible == 0）。
        assertEquals(DuplicateConfidence.SUSPECT, out.albums()[0].confidence)
    }

    // ---------- ⑧ 同册自身不配对 ---------- //

    @Test
    fun `同一相册内的重复不配对`() {
        val a = album(
            "acc1", "albA",
            listOf(img("r1"), img("r2", name = "dup.jpg"), img("r3"))
        )
        val table = mapOf(
            "acc1/r1" to Pair("h1", DuplicateDetection.VALID_HASH_KIND),
            "acc1/r2" to Pair("h1", DuplicateDetection.VALID_HASH_KIND),
            "acc1/r3" to Pair("h2", DuplicateDetection.VALID_HASH_KIND)
        )

        val out = DuplicateDetection.detect(listOf(a), resolver(table))
        assertTrue(out.isEmpty())
    }

    // ---------- ⑨ 输出顺序稳定 ---------- //

    @Test
    fun `重复运行与乱序输入得到完全相同的结果`() {
        val a = album("acc1", "albA", listOf(img("r1"), img("r2"), img("r3", size = 2000L)))
        val b = album("acc2", "albB", listOf(img("r1"), img("r2")))
        val c = album("acc3", "albC", listOf(img("r1"), img("r3", size = 2000L)))
        val input = listOf(a, b, c)
        val table = buildTable(input)

        val first = DuplicateDetection.detect(input, resolver(table))
        val second = DuplicateDetection.detect(input, resolver(table))
        val shuffled = DuplicateDetection.detect(listOf(c, a, b), resolver(table))

        assertEquals(first, second)
        assertEquals(first, shuffled)
        // 成员顺序也是确定的（按 accountId/albumId/remoteId）。
        for (suggestion in first) {
            assertEquals(
                suggestion.members.sortedWith(compareBy({ it.accountId }, { it.albumId }, { it.remoteId })),
                suggestion.members
            )
        }
        // 建议顺序：CONFIRMED → HINT → SUSPECT，同级按 key。
        val ranks = first.map { it.confidence.ordinal }
        assertEquals(ranks.sorted(), ranks)
        // 相册级：albA~albB 与 albA~albC 都是 1.0 → CONFIRMED；albB~albC 只有 1/2 → HINT。
        assertEquals(3, first.albums().size)
        assertEquals(listOf(DuplicateConfidence.CONFIRMED, DuplicateConfidence.CONFIRMED, DuplicateConfidence.HINT), first.albums().map { it.confidence })
    }

    // ---------- ⑩ hashKind 不是 pixel-sha256-v1 → 不算有效哈希 ---------- //

    @Test
    fun `hashKind 非 pixel-sha256-v1 → 视为无哈希（只 SUSPECT，不 CONFIRMED）`() {
        val a = album("acc1", "albA", listOf(img("r1")))
        val b = album("acc2", "albB", listOf(img("r1")))
        val table = mapOf(
            "acc1/r1" to Pair("h1", "SHA256_FULL"),
            "acc2/r1" to Pair("h1", "SHA256_FULL")
        )

        val out = DuplicateDetection.detect(listOf(a, b), resolver(table))

        assertTrue(out.none { it.confidence == DuplicateConfidence.CONFIRMED })
        assertEquals(DuplicateConfidence.SUSPECT, out.albums()[0].confidence)
        assertEquals(DuplicateConfidence.SUSPECT, out.images()[0].confidence)
    }

    // ---------- ⑪ 视频一律跳过 ---------- //

    @Test
    fun `视频不参与去重判定`() {
        val a = album(
            "acc1", "albA",
            listOf(img("r1"), img("r1", name = "dup.jpg", isVideo = true))
        )
        val b = album("acc2", "albB", listOf(img("r1")))
        val table = mapOf(
            "acc1/r1" to Pair("hA", DuplicateDetection.VALID_HASH_KIND),
            "acc2/r1" to Pair("hB", DuplicateDetection.VALID_HASH_KIND)
        )
        val out = DuplicateDetection.detect(listOf(a, b), resolver(table))

        // 视频被跳过：albA 只剩 1 张有效哈希图，且两册 hash 不同 → 配不上。
        assertTrue(out.albums().isEmpty())
        // 同名同大小但一边是视频：视频不计入无哈希疑似。
        assertTrue(out.images().isEmpty())
    }

    // ---------- 辅助 ---------- //

    /**
     * 给每张云图按 remoteId 挂一个「同 hash 同 size」的哈希（跨相册一致），
     * 用于构造相册级命中率用例。
     */
    private fun buildTable(albums: List<DedupAlbum>): Map<String, Pair<String, String>> {
        val table = HashMap<String, Pair<String, String>>()
        for (album in albums) {
            for (image in album.images) {
                table["${album.accountId}/${image.remoteId}"] =
                    Pair(image.remoteId, DuplicateDetection.VALID_HASH_KIND)
            }
        }
        return table
    }
}
