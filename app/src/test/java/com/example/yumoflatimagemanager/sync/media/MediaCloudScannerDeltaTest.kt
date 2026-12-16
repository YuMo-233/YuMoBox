package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.graph.DeletedFacet
import com.example.yumoflatimagemanager.graph.DriveItemDto
import com.example.yumoflatimagemanager.graph.FileFacet
import com.example.yumoflatimagemanager.graph.FolderFacet
import com.example.yumoflatimagemanager.graph.ParentReferenceDto
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * delta 变更应用到相册缓存（纯函数）：新增/更新/删除目录与文件。
 * 对应 ADR 0032 的"仅变更项"增量维护。
 */
class MediaCloudScannerDeltaTest {

    private fun folder(id: String, name: String, childCount: Int = 0) =
        DriveItemDto(id = id, name = name, folder = FolderFacet(childCount))

    private fun file(id: String, name: String, parentId: String, size: Long = 100, deleted: Boolean = false) =
        DriveItemDto(
            id = id, name = name, size = size,
            file = FileFacet(mimeType = "image/jpeg"),
            parentReference = ParentReferenceDto(id = parentId),
            deleted = if (deleted) DeletedFacet(state = "deleted") else null
        )

    private fun album(id: String, name: String, vararg imgs: CachedCloudImage) =
        CachedCloudAlbum(cloudDriveId = id, name = name, images = imgs.toMutableList())

    private fun img(id: String, name: String) = CachedCloudImage(remoteId = id, name = name, size = 100)

    @Test
    fun `首轮全量建立基线`() {
        val merged = MediaCloudScanner.applyDelta(
            emptyMap(),
            listOf(folder("F1", "旅行"), file("I1", "a.jpg", "F1"), file("I2", "b.jpg", "F1"))
        )
        assertThat(merged.keys).containsExactly("F1")
        assertThat(merged["F1"]!!.images.map { it.remoteId }).containsExactly("I1", "I2")
    }

    @Test
    fun `新增文件被加入对应相册`() {
        val existing = mapOf("F1" to album("F1", "旅行", img("I1", "a.jpg")))
        val merged = MediaCloudScanner.applyDelta(existing, listOf(file("I2", "b.jpg", "F1")))
        assertThat(merged["F1"]!!.images.map { it.remoteId }).containsExactly("I1", "I2")
    }

    @Test
    fun `删除文件从相册移除`() {
        val existing = mapOf("F1" to album("F1", "旅行", img("I1", "a.jpg"), img("I2", "b.jpg")))
        val merged = MediaCloudScanner.applyDelta(existing, listOf(file("I1", "a.jpg", "F1", deleted = true)))
        assertThat(merged["F1"]!!.images.map { it.remoteId }).containsExactly("I2")
    }

    @Test
    fun `更新文件按 remoteId 覆盖不重复`() {
        val existing = mapOf("F1" to album("F1", "旅行", CachedCloudImage(remoteId = "I1", name = "old.jpg", size = 50)))
        val merged = MediaCloudScanner.applyDelta(existing, listOf(file("I1", "new.jpg", "F1", size = 999)))
        val imgs = merged["F1"]!!.images
        assertThat(imgs).hasSize(1)
        assertThat(imgs[0].name).isEqualTo("new.jpg")
        assertThat(imgs[0].size).isEqualTo(999)
    }

    @Test
    fun `新增相册目录`() {
        val merged = MediaCloudScanner.applyDelta(emptyMap(), listOf(folder("F2", "家人")))
        assertThat(merged.keys).containsExactly("F2")
        assertThat(merged["F2"]!!.name).isEqualTo("家人")
    }

    @Test
    fun `删除相册目录整册移除`() {
        val existing = mapOf("F1" to album("F1", "旅行", img("I1", "a.jpg")))
        val merged = MediaCloudScanner.applyDelta(
            existing,
            listOf(DriveItemDto(id = "F1", deleted = DeletedFacet(state = "deleted")))
        )
        assertThat(merged).isEmpty()
    }

    @Test
    fun `未变更项保留`() {
        val existing = mapOf(
            "F1" to album("F1", "旅行", img("I1", "a.jpg")),
            "F2" to album("F2", "家人", img("I9", "z.jpg"))
        )
        // delta 只给 F1 的一个新文件；F2 未提及，必须原样保留
        val merged = MediaCloudScanner.applyDelta(existing, listOf(file("I2", "b.jpg", "F1")))
        assertThat(merged["F2"]!!.images.map { it.remoteId }).containsExactly("I9")
    }

    @Test
    fun `文件先于目录出现也能归位`() {
        // delta 项顺序不保证：文件在目录项之前
        val merged = MediaCloudScanner.applyDelta(
            emptyMap(),
            listOf(file("I1", "a.jpg", "F1"), folder("F1", "旅行"))
        )
        assertThat(merged["F1"]!!.images.map { it.remoteId }).containsExactly("I1")
    }

    @Test
    fun `无父引用的文件被忽略`() {
        val merged = MediaCloudScanner.applyDelta(
            emptyMap(),
            listOf(DriveItemDto(id = "X", name = "loose.jpg", file = FileFacet(mimeType = "image/jpeg")))
        )
        assertThat(merged).isEmpty()
    }

    @Test
    fun `deleted目录不返回folder facet也能整册移除`() {
        // 真机回归：Graph 的删除项只有 id + deleted，没有 folder facet。
        // 旧实现以 folder==null 判定"非目录"，导致删相册永远无效。
        val existing = mapOf("F1" to album("F1", "旅行", img("I1", "a.jpg")))
        val merged = MediaCloudScanner.applyDelta(
            existing,
            listOf(DriveItemDto(id = "F1", deleted = DeletedFacet(state = "deleted")))
        )
        assertThat(merged).isEmpty()
    }

    @Test
    fun `作用域根目录被排除不当作相册`() {
        // 真机回归：delta 作用于 album/ 时首项就是 album 目录自身；
        // 若不排除，主页会多出一个 0 项的 "album" 相册。
        val merged = MediaCloudScanner.applyDelta(
            emptyMap(),
            listOf(
                folder("ROOT", "album"),
                folder("F1", "旅行"),
                file("I1", "a.jpg", "F1")
            ),
            scopeRootId = "ROOT"
        )
        assertThat(merged.keys).containsExactly("F1")
    }

    @Test
    fun `删除项无父引用时按id全表移除`() {
        val existing = mapOf(
            "F1" to album("F1", "旅行", img("I1", "a.jpg"), img("I2", "b.jpg")),
            "F2" to album("F2", "家人", img("I3", "c.jpg"))
        )
        val merged = MediaCloudScanner.applyDelta(
            existing,
            listOf(DriveItemDto(id = "I2", deleted = DeletedFacet(state = "deleted")))
        )
        assertThat(merged["F1"]!!.images.map { it.remoteId }).containsExactly("I1")
        assertThat(merged["F2"]!!.images.map { it.remoteId }).containsExactly("I3")
    }

    // ==================== 云端移动图片：旧父无幻影（审查 P0-7） ====================

    @Test
    fun `云端移动图片后旧父不再残留同一张`() {
        val existing = mapOf(
            "F1" to album("F1", "旅行", img("I1", "a.jpg")),
            "F2" to album("F2", "家人")
        )
        // 同一 remoteId I1 的父目录从 F1 移到 F2
        val merged = MediaCloudScanner.applyDelta(
            existing,
            listOf(file("I1", "a.jpg", "F2"))
        )
        assertThat(merged["F1"]!!.images.map { it.remoteId }).doesNotContain("I1")
        assertThat(merged["F2"]!!.images.map { it.remoteId }).contains("I1")
    }

    @Test
    fun `移动时新父未知不丢旧父项`() {
        // 新父 F3 不在缓存（新目录未随批返回）→ 不应把旧父里的 I1 移除（宁可下轮纠正也别丢）
        val existing = mapOf("F1" to album("F1", "旅行", img("I1", "a.jpg")))
        val merged = MediaCloudScanner.applyDelta(existing, listOf(file("I1", "a.jpg", "F3")))
        assertThat(merged["F1"]!!.images.map { it.remoteId }).contains("I1")
    }

    // ==================== 云端目录改名的映射（审查 P0-6） ====================

    @Test
    fun `目录改名返回旧名映射`() {
        val existing = mapOf("F1" to album("F1", "旧名", img("I1", "a.jpg")))
        val res = MediaCloudScanner.applyDeltaDetailed(existing, listOf(folder("F1", "新名")))
        assertThat(res.albums["F1"]!!.name).isEqualTo("新名")
        assertThat(res.renamed["F1"]).isEqualTo("旧名")
    }

    @Test
    fun `名字未变不返回改名映射`() {
        val existing = mapOf("F1" to album("F1", "旅行", img("I1", "a.jpg")))
        val res = MediaCloudScanner.applyDeltaDetailed(existing, listOf(folder("F1", "旅行")))
        assertThat(res.renamed).isEmpty()
    }
}
