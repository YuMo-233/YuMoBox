package com.example.yumoflatimagemanager.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 「主页相册网格滚动位要不要写盘」的纯判定（真机缺陷 ① 的回归护栏，JVM，无 Android 依赖）。
 *
 * 两道守卫都是红线：它们的职责是**不许**把"默认位置/无变化"落盘，避免无配置启动时造出
 * album.json 覆盖云端配置。这里逐个钉死边界，防止日后有人"顺手"删掉 (0,0) 守卫——
 * 那会让本轮修复变成"用默认覆盖云端"的更大事故。
 */
class AlbumsGridScrollPolicyTest {

    @Test
    fun `无旧值且位置在顶部时不写盘`() {
        // 全新安装/无配置：磁盘里没有记录，此时落盘会造出"默认＋新 mtime"覆盖云端
        assertThat(AlbumsGridScrollPolicy.shouldWriteToDisk(null, ScrollPosition(0, 0, null)))
            .isFalse()
    }

    @Test
    fun `无旧值且位置非顶部时写盘`() {
        assertThat(AlbumsGridScrollPolicy.shouldWriteToDisk(null, ScrollPosition(5, 120, "camera")))
            .isTrue()
    }

    @Test
    fun `与磁盘旧值完全一致时不写盘`() {
        val prev = ScrollPosition(3, 40, "all")
        assertThat(AlbumsGridScrollPolicy.shouldWriteToDisk(prev, ScrollPosition(3, 40, "all")))
            .isFalse()
    }

    @Test
    fun `位置没动但顶部相册 id 变了要写盘`() {
        // 列数/增删后同一裸下标指向另一张卡：id 必须一起存，否则恢复锚点会指错相册
        val prev = ScrollPosition(3, 40, "all")
        assertThat(AlbumsGridScrollPolicy.shouldWriteToDisk(prev, ScrollPosition(3, 40, "video")))
            .isTrue()
    }

    @Test
    fun `同一相册内滚动位置变化要写盘`() {
        // 顶部相册 id 没变、但下标/垂直偏移变了，是真滚动，必须落盘
        val prev = ScrollPosition(3, 40, "all")
        assertThat(AlbumsGridScrollPolicy.shouldWriteToDisk(prev, ScrollPosition(7, 0, "all")))
            .isTrue()
        assertThat(AlbumsGridScrollPolicy.shouldWriteToDisk(prev, ScrollPosition(3, 88, "all")))
            .isTrue()
    }

    @Test
    fun `旧值存在时回到顶部仍不写盘`() {
        // 这条是红线：即使磁盘已有记录，(0,0) 也不覆盖（顶部是"没有有意义的位置"）
        val prev = ScrollPosition(9, 0, "y")
        assertThat(AlbumsGridScrollPolicy.shouldWriteToDisk(prev, ScrollPosition(0, 0, null)))
            .isFalse()
    }

    @Test
    fun `planSave 磁盘拒绝落盘时内存照样记本次位置`() {
        // 缺陷 ① 的核心：磁盘守卫拒绝 (0,0)，但内存必须记住 —— 否则退回主页按磁盘旧底部值回弹
        val plan = AlbumsGridScrollPolicy.planSave(ScrollPosition(42, 300, "y"), ScrollPosition(0, 0, null))
        assertThat(plan.remember).isEqualTo(ScrollPosition(0, 0, null))
        assertThat(plan.writeToDisk).isFalse()
    }

    @Test
    fun `planSave 允许写盘时内存与磁盘取同一本次值`() {
        val next = ScrollPosition(5, 120, "camera")
        val plan = AlbumsGridScrollPolicy.planSave(null, next)
        assertThat(plan.remember).isEqualTo(next)
        assertThat(plan.writeToDisk).isTrue()
    }

    @Test
    fun `首行但垂直偏移非零时写盘`() {
        // index=0 但 offset>0（顶部标题露一半）是真实位置，不是"默认值"
        assertThat(AlbumsGridScrollPolicy.shouldWriteToDisk(null, ScrollPosition(0, 37, null)))
            .isTrue()
    }

    // ==================== 接线层（缺陷①真正生效的接缝）====================
    //
    // 上面测的是「判定」，下面测的是「判定被正确执行」：MediaActionsImpl 的三条路径
    // （保存/恢复/冷启动清盘）现在全部经这三个函数。若有人把 applySave 里的
    // `memory.remember(...)` 删掉、或让 resolveRestore 直接返回 disk，
    // 缺陷① 会原样复发（滚回顶部→退出→回弹），下面几条必须变红。

    @Test
    fun `applySave_磁盘拒绝落盘时内存仍记住顶部位置`() {
        // 缺陷①现场：磁盘已有旧底部值 → 用户滚回顶部 (0,0) → 磁盘守卫拒绝 → 内存必须记！
        val memory = AlbumsGridScrollMemory()
        var written: ScrollPosition? = null
        val wrote = AlbumsGridScrollPolicy.applySave(
            memory = memory,
            previous = ScrollPosition(42, 300, "y"),
            next = ScrollPosition(0, 0, null),
        ) { written = it }

        assertThat(wrote).isFalse()
        assertThat(written).isNull() // 红线：一个字节都不许写
        assertThat(memory.peek()).isEqualTo(ScrollPosition(0, 0, null))
    }

    @Test
    fun `applySave_允许写盘时两侧同时更新`() {
        val memory = AlbumsGridScrollMemory()
        var written: ScrollPosition? = null
        val next = ScrollPosition(5, 120, "camera")
        val wrote = AlbumsGridScrollPolicy.applySave(memory, previous = null, next = next) {
            written = it
        }

        assertThat(wrote).isTrue()
        assertThat(written).isEqualTo(next)
        assertThat(memory.peek()).isEqualTo(next)
    }

    @Test
    fun `resolveRestore_内存优先于磁盘旧底部值`() {
        // 端到端复现缺陷①：磁盘仍是旧底部，但本会话已滚到顶部 → 恢复必须给顶部。
        val memory = AlbumsGridScrollMemory()
        AlbumsGridScrollPolicy.applySave(
            memory = memory,
            previous = ScrollPosition(42, 300, "y"),
            next = ScrollPosition(0, 0, null),
        ) { }

        assertThat(
            AlbumsGridScrollPolicy.resolveRestore(memory, disk = ScrollPosition(42, 300, "y"))
        ).isEqualTo(ScrollPosition(0, 0, null))
    }

    @Test
    fun `resolveRestore_无会话记忆时用磁盘值`() {
        val memory = AlbumsGridScrollMemory()
        assertThat(
            AlbumsGridScrollPolicy.resolveRestore(memory, disk = ScrollPosition(42, 300, "y"))
        ).isEqualTo(ScrollPosition(42, 300, "y"))
    }

    @Test
    fun `prepareClear_冷启动先作废记忆再决定是否写盘`() {
        // 磁盘上有记录 → 允许清；且内存必须已被作废，否则冷启动会"接着旧位置"。
        val memory = AlbumsGridScrollMemory()
        memory.remember(ScrollPosition(0, 0, null))
        assertThat(AlbumsGridScrollPolicy.prepareClear(memory, hadDiskEntry = true)).isTrue()
        assertThat(memory.peek()).isNull()

        // 磁盘本来就没有记录 → 返回 false（调用方不许写盘，否则造出 album.json 覆盖云端）。
        val clean = AlbumsGridScrollMemory()
        clean.remember(ScrollPosition(9, 0, "z"))
        assertThat(AlbumsGridScrollPolicy.prepareClear(clean, hadDiskEntry = false)).isFalse()
        assertThat(clean.peek()).isNull()
    }
}