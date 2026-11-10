package com.example.yumoflatimagemanager.sync.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 云图门牌号（cloudId 槽）补登记的配对规则（阶段二）。
 *
 * 锁死的红线：**只认已知的一一对应（remoteId → 本机落点），绝不按名字/字节大小反推**。
 * 见 ADR 0031：标签身份只认内容哈希与已登记地址槽，名字/大小只是线索。
 */
class CloudTagLinkerTest {

    @Test
    fun `落点仍在列表的对应关系才被选中`() {
        val locations = mapOf(
            "remoteA" to "file:///sdcard/DCIM/相册/a.jpg",
            "remoteB" to "file:///sdcard/DCIM/相册/gone.jpg"
        )
        val live = setOf("file:///sdcard/DCIM/相册/a.jpg")

        val matched = CloudTagLinker.matchKnownLocations(locations, live)

        assertThat(matched).containsExactly("remoteA" to "file:///sdcard/DCIM/相册/a.jpg")
    }

    @Test
    fun `落点已消失（被释放或删除）则跳过`() {
        val locations = mapOf("remoteA" to "file:///gone.jpg")
        assertThat(CloudTagLinker.matchKnownLocations(locations, emptySet())).isEmpty()
    }

    @Test
    fun `空对应表返回空`() {
        assertThat(CloudTagLinker.matchKnownLocations(emptyMap(), setOf("x"))).isEmpty()
    }

    @Test
    fun `精确匹配不做模糊`() {
        // 同目录不同文件名、或仅前缀相同，都不算命中（防张冠李戴）
        val locations = mapOf("remoteA" to "file:///sdcard/DCIM/相册/a.jpg")
        val live = setOf("file:///sdcard/DCIM/相册/a.jpg.bak", "file:///sdcard/DCIM/相册/ab.jpg")
        assertThat(CloudTagLinker.matchKnownLocations(locations, live)).isEmpty()
    }

    @Test
    fun `多对已知对应按落点各自选中`() {
        val locations = mapOf(
            "r1" to "file:///a.jpg",
            "r2" to "file:///b.jpg"
        )
        val live = setOf("file:///a.jpg", "file:///b.jpg")
        assertThat(CloudTagLinker.matchKnownLocations(locations, live))
            .containsExactly("r1" to "file:///a.jpg", "r2" to "file:///b.jpg")
    }
}
