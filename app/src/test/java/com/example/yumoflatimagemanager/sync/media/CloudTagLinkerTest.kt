package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.model.TagData
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 云图门牌号（cloudId 槽）登记的配对规则（阶段二，零哈希）。
 *
 * 锁死的红线：**只认本机确知的对应（磁盘路径 → remoteId），绝不按名字/字节大小反推**。
 * 见 ADR 0031/0032：配对键是磁盘路径（由 pathKeyOf 归一 file:// 与 content://），
 * 天然区分不同相册下的同名文件。
 */
class CloudTagLinkerTest {

    private fun identity(path: String? = null, uri: String? = null, cloudId: String? = null) =
        TagData.ImageIdentity(uri = uri, path = path, cloudId = cloudId)

    /** 模拟 pathKeyOf：file:// 去前缀取裸路径（与生产口径一致）。 */
    private val keyOf: (TagData.ImageIdentity) -> String? = { id ->
        (id.path ?: id.uri)?.removePrefix("file://")?.substringBefore('?')
    }

    @Test
    fun `路径命中的身份卡被登记`() {
        val byKey = mapOf("/sdcard/DCIM/相册/a.jpg" to "yumocloud://remoteA")
        val got = CloudTagLinker.matchIdentities(
            listOf("h1" to identity(path = "/sdcard/DCIM/相册/a.jpg")), byKey, keyOf
        )
        assertThat(got).containsExactly("h1" to "yumocloud://remoteA")
    }

    @Test
    fun `路径不命中则不登记`() {
        val byKey = mapOf("/sdcard/DCIM/相册/a.jpg" to "yumocloud://remoteA")
        val got = CloudTagLinker.matchIdentities(
            listOf("h1" to identity(path = "/sdcard/DCIM/相册/b.jpg")), byKey, keyOf
        )
        assertThat(got).isEmpty()
    }

    @Test
    fun `不同相册的同名文件不互串`() {
        // 配对键是完整磁盘路径，两个相册下同名的 a.jpg 各自命中自己的 remoteId
        val byKey = mapOf(
            "/sdcard/DCIM/A/a.jpg" to "yumocloud://rA",
            "/sdcard/DCIM/B/a.jpg" to "yumocloud://rB"
        )
        val got = CloudTagLinker.matchIdentities(
            listOf(
                "hA" to identity(path = "/sdcard/DCIM/A/a.jpg"),
                "hB" to identity(path = "/sdcard/DCIM/B/a.jpg")
            ),
            byKey, keyOf
        )
        assertThat(got).containsExactly("hA" to "yumocloud://rA", "hB" to "yumocloud://rB")
    }

    @Test
    fun `已写过同一地址则不重复登记`() {
        val byKey = mapOf("/a.jpg" to "yumocloud://rA")
        val got = CloudTagLinker.matchIdentities(
            listOf("h1" to identity(path = "/a.jpg", cloudId = "yumocloud://rA")), byKey, keyOf
        )
        assertThat(got).isEmpty()
    }

    @Test
    fun `无任何地址槽的身份卡跳过`() {
        val byKey = mapOf("/a.jpg" to "yumocloud://rA")
        val got = CloudTagLinker.matchIdentities(
            listOf("h1" to identity()), byKey, keyOf
        )
        assertThat(got).isEmpty()
    }

    @Test
    fun `path 缺失时回退 uri 槽`() {
        val byKey = mapOf("/storage/emulated/0/Pictures/A/a.png" to "yumocloud://rA")
        val got = CloudTagLinker.matchIdentities(
            listOf("h1" to identity(uri = "file:///storage/emulated/0/Pictures/A/a.png")), byKey, keyOf
        )
        assertThat(got).containsExactly("h1" to "yumocloud://rA")
    }

    @Test
    fun `空对应表返回空`() {
        val got = CloudTagLinker.matchIdentities(
            listOf("h1" to identity(path = "/a.jpg")), emptyMap(), keyOf
        )
        assertThat(got).isEmpty()
    }
}

