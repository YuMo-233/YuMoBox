package com.example.yumoflatimagemanager.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 主页相册网格滚动位的**会话内存**（缺陷 ① 修复的主体，JVM，无 Android 依赖）。
 *
 * 缺陷：从底部快速滚回顶部后立刻进相册，离开页面那一刻位置是 (0,0)，被磁盘守卫拒绝落盘 →
 * 磁盘仍是旧底部位置 → 退回主页按磁盘恢复而回弹。
 *
 * 修复口径：会话内以本内存为权威，**顶部 (0,0) 也是有效位置**，无条件记住；磁盘值只在没有
 * 会话记忆（冷启动/进程重建）时兜底。冷启动清盘时要一并作废内存，保住"冷启动从顶部开始"。
 *
 * 每个用例 new 一个实例而非用 [AlbumsGridScrollMemory.shared]：单例会被各用例互相串味。
 */
class AlbumsGridScrollMemoryTest {

    private val top = ScrollPosition(0, 0, null)
    private val bottom = ScrollPosition(42, 300, "y")

    @Test
    fun `初始无记忆时回落到磁盘值`() {
        val memory = AlbumsGridScrollMemory()
        assertThat(memory.resolveForRestore(bottom)).isEqualTo(bottom)
    }

    @Test
    fun `记住顶部位置后优先于磁盘旧底部值`() {
        // 这就是缺陷 ① 的核心回归：磁盘还是 bottom，但本会话已滚到顶部，退回必须落在顶部
        val memory = AlbumsGridScrollMemory()
        memory.remember(top)
        assertThat(memory.resolveForRestore(bottom)).isEqualTo(top)
    }

    @Test
    fun `记住的位置含相册 id 锚点`() {
        val memory = AlbumsGridScrollMemory()
        memory.remember(bottom)
        assertThat(memory.resolveForRestore(ScrollPosition())).isEqualTo(bottom)
        assertThat(memory.peek()?.albumId).isEqualTo("y")
    }

    @Test
    fun `clear 后回到磁盘兜底`() {
        val memory = AlbumsGridScrollMemory()
        memory.remember(top)
        memory.clear()
        assertThat(memory.peek()).isNull()
        // 冷启动清空内存 + 清盘 → 磁盘此刻也被清成默认，于是从顶部开始
        assertThat(memory.resolveForRestore(ScrollPosition())).isEqualTo(ScrollPosition())
    }

    @Test
    fun `后来记住的位置覆盖先前位置`() {
        val memory = AlbumsGridScrollMemory()
        memory.remember(bottom)
        memory.remember(top)
        assertThat(memory.peek()).isEqualTo(top)
    }

    @Test
    fun `两个实例互不影响`() {
        // 防止有人把状态误写成伴生对象字段：独立实例必须各自持有自己的记忆
        val a = AlbumsGridScrollMemory()
        val b = AlbumsGridScrollMemory()
        a.remember(top)
        assertThat(b.peek()).isNull()
    }
}