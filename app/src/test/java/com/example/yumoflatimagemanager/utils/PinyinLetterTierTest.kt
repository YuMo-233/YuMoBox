package com.example.yumoflatimagemanager.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * 首字母三档排序回归测试（ADR 0021）：紧邻 > 隔分隔符相邻 > 跳字。
 *
 * 为什么需要：旧实现里"抱枕"（bz 紧邻）与"布料/褶皱"（b…z 跳过 l 与 /）都是 100 分，
 * 同分退化成列表原始顺序，用户看到的是"分隔命中随机压住连词命中"。
 * 这些用例锁定档位差值与相邻判定口径，任何把三档合并回一档的改动都会立刻红灯。
 */
class PinyinLetterTierTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun initHanLp() {
            // 与 PinyinUtilsPolyphoneTest 一致：先预热 HanLP，失败则用例继续验证 pinyin4j 兜底路径
            println("HanLP ready=" + PinyinUtils.initHanLpEngine())
        }

        private fun score(text: String, query: String): Int =
            PinyinUtils.matchWithScore(text, query).score
    }

    // ============ 三档阶梯（改档位数值时这条会故意红灯，提醒同步 ADR 0021） ============

    @Test
    fun 三档阶梯数值锁定() {
        assertEquals("紧邻 + 位置 0", 100, score("抱枕", "bz"))
        assertEquals("隔符号相邻：70 - (位置 1 + 跨 1 个分隔符)", 68, score("抱枕/大号", "zd"))
        assertEquals("跳字：50 - (位置 1 + 2×跳 1 格)", 47, score("抱枕-大号", "zd"))
    }

    // ============ 用户场景：bz 搜抱枕 vs 搜布料/褶皱 ============

    @Test
    fun 紧邻优先于跳字_抱枕压过布料褶皱() {
        val adjacent = score("抱枕", "bz")
        val scattered = score("布料/褶皱", "bz")
        println("抱枕/bz=$adjacent  布料/褶皱/bz=$scattered")
        assertEquals("抱枕 bz 应落在紧邻档满分", 100, adjacent)
        assertTrue("离散命中 $scattered 必须低于紧邻命中 $adjacent", scattered < adjacent)
    }

    @Test
    fun 离散命中仍然可以搜到只是靠后() {
        // 降权而非淘汰：长名字的跨字命中不能从结果里消失
        assertTrue(PinyinUtils.matchWithScore("布料/褶皱", "bz").matched)
    }

    @Test
    fun 多关键词入口继承三档排序() {
        val adjacent = PinyinUtils.matchMultiTerm(listOf("抱枕"), "bz").score
        val scattered = PinyinUtils.matchMultiTerm(listOf("布料/褶皱"), "bz").score
        assertTrue("多关键词入口（五个搜索界面共用）必须同样分档", adjacent > scattered)
    }

    // ============ 相邻判定的口径 ============

    @Test
    fun 分隔符不占坑_斜杠不影响紧邻判定() {
        // 抱枕/大号 搜 bz：b 与 z 在首字母链里挨着，中间的 / 在 bz 之后，不该扣分
        assertEquals(100, score("抱枕/大号", "bz"))
    }

    @Test
    fun 隔分隔符相邻介于紧邻与跳字之间() {
        val adjacent = score("抱枕大号", "zd") // 链 bzd，z/d 紧邻
        val across = score("抱枕/大号", "zd") // 链 bzd，z/d 紧邻但夹着 /
        val scattered = score("抱枕-大号", "zd") // 链 bz-d，- 不是分隔符，只能跳字
        println("zd 三档：紧邻=$adjacent 隔符号=$across 跳字=$scattered")
        assertTrue("紧邻 $adjacent 应高于隔符号 $across", adjacent > across)
        assertTrue("隔符号 $across 应高于跳字 $scattered", across > scattered)
    }

    @Test
    fun 连接符与空白都不算分隔符() {
        // 白名单只收斜杠竖线/分号冒号/逗号顿号/间隔号四族（ADR 0021）
        val slash = score("抱枕/大号", "zd")
        assertTrue("连字符不该享受\"隔符号相邻\"档", score("抱枕-大号", "zd") < slash)
        assertTrue("空白不该享受\"隔符号相邻\"档", score("抱枕 大号", "zd") < slash)
    }

    @Test
    fun 档位压得住档内位置_超长名字里靠后的紧邻仍压住隔符号命中() {
        // 40 个字母之后才出现 bz：若不设档内扣分上限，100 - 40 = 60 会被"隔符号相邻"的 68 反超
        val lateAdjacent = score("红色".repeat(20) + "抱枕", "bz")
        val acrossEarly = score("抱枕/大号", "zd")
        println("超长名字 bz=$lateAdjacent  隔符号 zd=$acrossEarly")
        assertTrue("档位必须永远压得住档内位置：$lateAdjacent > $acrossEarly", lateAdjacent > acrossEarly)
    }

    // ============ 全拼路径不受影响（Q10=A：分隔符仍是全拼层的硬断点） ============

    @Test
    fun 全拼匹配不跨分隔符() {
        // 全拼串是 buliao/zhezhou，liaozhe 被 / 截断 → 不应命中
        assertTrue(!PinyinUtils.matchWithScore("布料/褶皱", "liaozhe").matched)
        // 单个音节仍然正常
        assertTrue(PinyinUtils.matchWithScore("布料/褶皱", "zhezhou").matched)
    }
}
