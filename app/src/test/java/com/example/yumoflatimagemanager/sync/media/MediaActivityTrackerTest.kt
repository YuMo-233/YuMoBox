package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.sync.media.MediaActivityTracker.Kind
import com.example.yumoflatimagemanager.sync.media.MediaActivityTracker.Op
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 媒体活动分组纯逻辑：`groupActivities`。
 *
 * 核心口径：**同类相加**（同时接入 3 个相册 → 一条合计）、**异类分行**（下载与同步各自一条，不串味）。
 * 这条口径易被改错——把异类也相加会串味（标签只显示一类、进度数字含义混乱），把同类拆开会刷屏。
 */
class MediaActivityTrackerTest {

    @Test
    fun `空输入返回空列表`() {
        assertThat(MediaActivityTracker.groupActivities(emptyList())).isEmpty()
    }

    @Test
    fun `同类多路相加成一条`() {
        val out = MediaActivityTracker.groupActivities(
            listOf(
                Op(Kind.ATTACH, done = 5, total = 10),
                Op(Kind.ATTACH, done = 3, total = 10)
            )
        )
        assertThat(out).hasSize(1)
        assertThat(out[0].kind).isEqualTo(Kind.ATTACH)
        assertThat(out[0].done).isEqualTo(8)
        assertThat(out[0].total).isEqualTo(20)
    }

    @Test
    fun `异类各占一条 不合并`() {
        val out = MediaActivityTracker.groupActivities(
            listOf(
                Op(Kind.DOWNLOAD, done = 3, total = 8),
                Op(Kind.SYNC, done = 0, total = 0)
            )
        )
        assertThat(out).hasSize(2)
        assertThat(out.map { it.kind }).containsExactly(Kind.DOWNLOAD, Kind.SYNC).inOrder()
        // 各自的进度互不污染（异类不相加）
        assertThat(out.first { it.kind == Kind.DOWNLOAD }.done).isEqualTo(3)
        assertThat(out.first { it.kind == Kind.SYNC }.done).isEqualTo(0)
    }

    @Test
    fun `输出按 Kind 声明序 稳定不抖动`() {
        // 输入顺序颠倒，输出仍按 Kind.entries 顺序（DOWNLOAD 在 SYNC 之前）
        val out = MediaActivityTracker.groupActivities(
            listOf(
                Op(Kind.SYNC, done = 1, total = 1),
                Op(Kind.DOWNLOAD, done = 1, total = 2),
                Op(Kind.ATTACH, done = 1, total = 3)
            )
        )
        assertThat(out.map { it.kind })
            .containsExactly(Kind.DOWNLOAD, Kind.SYNC, Kind.ATTACH).inOrder()
    }

    @Test
    fun `进度 total 未知时为 null`() {
        val out = MediaActivityTracker.groupActivities(listOf(Op(Kind.SYNC, done = 0, total = 0)))
        assertThat(out).hasSize(1)
        assertThat(out[0].progress).isNull()
    }

    @Test
    fun `进度按 done 比 total`() {
        val out = MediaActivityTracker.groupActivities(listOf(Op(Kind.DOWNLOAD, done = 3, total = 4)))
        assertThat(out[0].progress).isEqualTo(0.75f)
    }
}
