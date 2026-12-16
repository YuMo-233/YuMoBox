package com.example.yumoflatimagemanager.ui.components

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 删除/移动图片后作废自建缓存时的"键归属"判定。
 *
 * 覆盖两类真实故障：
 * - **漏清**：只清 `model` 本身，漏掉 `model|size`（清晰图/低清）与 `model#size`（长条区域），
 *   已删除的图片会在滚回时被同步缓存首帧直接画出来。
 * - **误清**：裸 `startsWith(model)` 会把 `content://a/10` 的缓存当成 `content://a/1` 的，
 *   删一张图连带清掉另一张，滚回时多闪一片。
 */
class ImageCacheInvalidationTest {

    @Test
    fun `带竖线尺寸的清晰图键属于该图`() {
        assertThat(
            cacheKeyBelongsTo("content://media/1|338", "content://media/1")
        ).isTrue()
    }

    @Test
    fun `带井号的长条区域键属于该图`() {
        // 长条图区域解码用的是 '#' 分隔，与清晰图的 '|' 不一致，两种都得认
        assertThat(
            cacheKeyBelongsTo("content://media/1#512", "content://media/1")
        ).isTrue()
    }

    @Test
    fun `不带尺寸的源短边键属于该图`() {
        assertThat(cacheKeyBelongsTo("content://media/1", "content://media/1")).isTrue()
    }

    @Test
    fun `前缀相同的另一张图不被误清`() {
        // 关键回归：URI 是前缀包含的常客，删 1 不能顺手清掉 10
        assertThat(
            cacheKeyBelongsTo("content://media/10|338", "content://media/1")
        ).isFalse()
        assertThat(
            cacheKeyBelongsTo("content://media/10#512", "content://media/1")
        ).isFalse()
        assertThat(
            cacheKeyBelongsTo("content://media/10", "content://media/1")
        ).isFalse()
    }

    @Test
    fun `同目录另一文件不被误清`() {
        assertThat(
            cacheKeyBelongsTo("content://media/a.jpg|338", "content://media/a.jpg.bak")
        ).isFalse()
    }

    @Test
    fun `无分隔符的拼接串不算作该图的尺寸键`() {
        // A|338 与 A338 的差别就在分隔符；没有分隔符说明不是本图按尺寸存的条目
        assertThat(cacheKeyBelongsTo("content://media/1338", "content://media/1")).isFalse()
    }
}
