package com.example.yumoflatimagemanager.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * 首字母档位回归测试：缩写精确命中（ADR 0040）> 三档阶梯（ADR 0021：紧邻 > 隔分隔符相邻 > 跳字）。
 *
 * 为什么需要：
 * - 旧实现里"抱枕"（bz 紧邻）与"布料/褶皱"（b…z 跳过 l 与 /）都是 100 分，同分退化成列表原始顺序，
 *   用户看到的是"分隔命中随机压住连词命中" → 锁定三档差值与相邻判定口径。
 * - 搜 nl 时"南梁"（缩写 nl）本应排在"分类"（全拼串里跨字撞出的 nl）之前，却因全拼子串判定抢先
 *   而并列 498 → 锁定缩写精确档（查询整体等于首字母序列）必须高于全拼子串。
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
        // 用「抱枕套」(bzt) 而非「抱枕」(bz) 测紧邻档：后者的首字母序列整体等于查询，
        // 会落在缩写精确档（ADR 0040）拿下 800，掩盖紧邻档本身的值。这里要锁的是
        // "紧邻但未盖满整条序列" = 100。
        assertEquals("紧邻 + 位置 0", 100, score("抱枕套", "bz"))
        assertEquals("隔符号相邻：70 - (位置 1 + 跨 1 个分隔符)", 68, score("抱枕/大号", "zd"))
        assertEquals("跳字：50 - (位置 1 + 2×跳 1 格)", 47, score("抱枕-大号", "zd"))
    }

    // ============ 缩写精确命中档（ADR 0040）：查询整体等于首字母序列 ============

    @Test
    fun 缩写精确命中数值锁定() {
        assertEquals("南梁 nl 整体等于首字母序列", 800, score("南梁", "nl"))
        assertEquals("抱枕 bz 整体等于首字母序列", 800, score("抱枕", "bz"))
    }

    // ============ 用户场景：nl 搜南梁 vs 搜分类（ADR 0040） ============

    @Test
    fun 缩写精确命中压过全拼子串命中() {
        // 分类 fenlei 里的 n|l 是跨字巧合（indexOf("nl")=2 → 498）；
        // 南梁 nanliang 的 nl 是正牌缩写 → 800，必须排在分类之上
        val nanliang = score("南梁", "nl")
        val fenlei = score("分类", "nl")
        println("南梁/nl=$nanliang  分类/nl=$fenlei")
        assertTrue("南梁($nanliang) 必须排在分类($fenlei) 之上", nanliang > fenlei)
    }

    @Test
    fun 跨分隔符的整体缩写同样精确命中() {
        // 南/梁 的首字母序列仍是 nl（分隔符不占坑），应与南梁同档
        assertEquals(800, score("南/梁", "nl"))
    }

    @Test
    fun 长名字不享受缩写精确档() {
        // 南梁好 的首字母序列是 nlh，不等于 nl，不能抢 800；只靠全拼子串命中（498）
        val longName = score("南梁好", "nl")
        println("南梁好/nl=$longName")
        assertTrue("南梁好($longName) 必须低于缩写精确档 800", longName < 800)
    }

    @Test
    fun 多关键词入口继承缩写精确档() {
        val exact = PinyinUtils.matchMultiTerm(listOf("南梁"), "nl").score
        val substring = PinyinUtils.matchMultiTerm(listOf("分类"), "nl").score
        assertTrue("多关键词入口（五个搜索界面共用）同样要分出缩写精确档", exact > substring)
        assertEquals(800, exact)
    }

    // ============ 用户场景：bz 搜抱枕 vs 搜布料/褶皱 ============

    @Test
    fun 紧邻优先于跳字_抱枕压过布料褶皱() {
        val adjacent = score("抱枕套", "bz")
        val scattered = score("布料/褶皱", "bz")
        println("抱枕套/bz=$adjacent  布料/褶皱/bz=$scattered")
        assertEquals("抱枕套 bz 应落在紧邻档满分", 100, adjacent)
        assertTrue("离散命中 $scattered 必须低于紧邻命中 $adjacent", scattered < adjacent)
    }

    @Test
    fun 离散命中仍然可以搜到只是靠后() {
        // 降权而非淘汰：长名字的跨字命中不能从结果里消失
        assertTrue(PinyinUtils.matchWithScore("布料/褶皱", "bz").matched)
    }

    @Test
    fun 多关键词入口继承三档排序() {
        // 用 抱枕套(bzt) 而非 抱枕(bz)：后者已被缩写精确档接管，测不到三档本身
        val adjacent = PinyinUtils.matchMultiTerm(listOf("抱枕套"), "bz").score
        val scattered = PinyinUtils.matchMultiTerm(listOf("布料/褶皱"), "bz").score
        assertTrue("多关键词入口（五个搜索界面共用）必须同样分档", adjacent > scattered)
    }

    // ============ 相邻判定的口径 ============

    @Test
    fun 分隔符不占坑_斜杠不影响紧邻判定() {
        // 抱枕/大号 搜 bz：b 与 z 在首字母序列里挨着，中间的 / 在 bz 之后，不该扣分。
        // 序列是 bzdh（不等于 bz），故走紧邻档而非缩写精确档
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
