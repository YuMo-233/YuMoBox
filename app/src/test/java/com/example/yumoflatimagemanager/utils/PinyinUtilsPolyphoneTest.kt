package com.example.yumoflatimagemanager.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * 拼音搜索多音字/emoji 回归测试（纯 JVM）。
 *
 * 为什么需要：拼音搜索涉及 HanLP(主) + pinyin4j(兜底) 双引擎 + emoji 映射 + LRU 缓存，
 * 任一层回归都会让多音字或 emoji 搜索悄悄失效，必须用固定用例锁定行为。
 */
class PinyinUtilsPolyphoneTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun initHanLp() {
            // HanLP 词典惰性加载较重，跑用例前先预热一次（失败时用例会继续验证 pinyin4j 兜底路径）
            println("HanLP ready=" + PinyinUtils.initHanLpEngine())
        }
    }

    // ============ 多音字：上下文消歧 ============

    @Test
    fun 重庆可按正确读音chongqing搜到() {
        // 旧 pinyin4j 首读音实现（重→zhong）会让 chongqing 永远搜不到，此处锁定修复效果
        val r = PinyinUtils.matchWithScore("重庆", "chongqing")
        println("重庆/chongqing matched=${r.matched} score=${r.score}")
        assertTrue("重庆 应按 chongqing 命中", r.matched)
    }

    @Test
    fun 重庆保留精确全拼兜底读音zhongqing也能搜到() {
        // 兜底只放行"精确全拼"：用户完整打出另一种读音（旧肌肉记忆）仍可找回
        val r = PinyinUtils.matchWithScore("重庆", "zhongqing")
        println("重庆/zhongqing matched=${r.matched} score=${r.score}")
        assertTrue("重庆 用旧读音 zhongqing 精确全拼仍应命中", r.matched)
    }

    @Test
    fun 重庆语境首字母cq命中() {
        // 首字母只用 HanLP 语境读音（重→chong），cq 必须命中
        val r = PinyinUtils.matchWithScore("重庆", "cq")
        println("重庆/cq matched=${r.matched} score=${r.score}")
        assertTrue("重庆 语境首字母 cq 应命中", r.matched)
    }

    @Test
    fun 重庆错误读音首字母zq不命中() {
        // zq 对应 pinyin4j 的错误读音 zhong-，语境定音后不得把重庆带进 z 系缩写
        val r = PinyinUtils.matchWithScore("重庆", "zq")
        println("重庆/zq matched=${r.matched} score=${r.score}")
        assertFalse("重庆 不应命中 zq（语境读音是 chong）", r.matched)
    }

    @Test
    fun 银行可按hang子串搜到() {
        val r = PinyinUtils.matchWithScore("银行", "hang")
        println("银行/hang matched=${r.matched} score=${r.score}")
        assertTrue("银行 中'行'读 hang，输入 hang 应命中", r.matched)
    }

    @Test
    fun 银行不命中另一读音xing() {
        // 语境 yinhang；"行"的 xing 读音是 pinyin4j 误读，不得以任何形式把银行带入 xing 查询
        val r = PinyinUtils.matchWithScore("银行", "xing")
        println("银行/xing matched=${r.matched} score=${r.score}")
        assertFalse("银行 不应命中 xing（语境读音 yinhang）", r.matched)
    }

    @Test
    fun 银行语境首字母yh命中() {
        assertTrue(PinyinUtils.matchWithScore("银行", "yh").matched)
    }

    @Test
    fun 行走语境读音xing命中() {
        // "行"在"行走"中确实读 xing，xing 应命中行走（与"银行不命中xing"互补验证语境定音）
        val r = PinyinUtils.matchWithScore("行走", "xing")
        println("行走/xing matched=${r.matched} score=${r.score}")
        assertTrue("行走 读 xingzou，xing 应命中", r.matched)
    }

    // ============ 原有能力不回归 ============

    @Test
    fun 中文全文直接命中() {
        assertTrue(PinyinUtils.matchWithScore("风景", "风景").matched)
    }

    @Test
    fun 全拼命中() {
        assertTrue(PinyinUtils.matchWithScore("中文", "zhongwen").matched)
    }

    @Test
    fun 首字母缩写命中() {
        assertTrue(PinyinUtils.matchWithScore("中文", "zw").matched)
    }

    @Test
    fun 部分拼音模糊命中() {
        assertTrue(PinyinUtils.matchWithScore("中文", "zhonw").matched)
    }

    @Test
    fun 多关键词OR匹配() {
        val r = PinyinUtils.matchMultiTerm(listOf("重庆"), "cq chong")
        println("multiTerm matched=${r.matched} score=${r.score}")
        assertTrue(r.matched)
    }

    // ============ emoji / 非汉字保留（用户明确要求不丢） ============

    @Test
    fun emoji星星可按拼音xing搜到() {
        val r = PinyinUtils.matchWithScore("⭐", "xing")
        println("⭐/xing matched=${r.matched} score=${r.score}")
        assertTrue("emoji ⭐ 应通过 EMOJI_PINYIN 映射命中 xing", r.matched)
    }

    @Test
    fun emoji星星可按叠音全拼xingxing搜到() {
        // 用户验收：输入 xingxing 应能搜到 ⭐（表里值是"xing xing star"，拆成三格）
        listOf("⭐", "✨", "🌟", "💫").forEach { emoji ->
            val r = PinyinUtils.matchWithScore(emoji, "xingxing")
            println("$emoji/xingxing matched=${r.matched} score=${r.score}")
            assertTrue("emoji $emoji 应按 xingxing 命中", r.matched)
        }
    }

    @Test
    fun emoji星星可按首字母缩写xx搜到() {
        // 用户验收：输入 xx 应能联想出星星类 emoji（首字母缩写命中）
        listOf("⭐", "✨", "🌟", "💫").forEach { emoji ->
            val r = PinyinUtils.matchWithScore(emoji, "xx")
            println("$emoji/xx matched=${r.matched} score=${r.score}")
            assertTrue("emoji $emoji 应按 xx 命中", r.matched)
        }
    }

    @Test
    fun emoji星星可被中文加emoji标签的叠音查询命中() {
        // "风景⭐" 既保留中文拼音，又带上 emoji 的叠音别名
        assertTrue(PinyinUtils.matchWithScore("风景⭐", "xingxing").matched)
        assertTrue(PinyinUtils.matchWithScore("风景⭐", "xx").matched)
    }

    @Test
    fun 中文加emoji混合可搜到() {
        assertTrue(PinyinUtils.matchWithScore("风景⭐", "fengjing").matched)
        assertTrue(PinyinUtils.matchWithScore("风景⭐", "xing").matched)
    }

    @Test
    fun 纯数字与字母原样保留() {
        assertTrue(PinyinUtils.matchWithScore("2026", "2026").matched)
        assertTrue(PinyinUtils.matchWithScore("test", "test").matched)
    }

    @Test
    fun 无匹配返回false() {
        val r = PinyinUtils.matchWithScore("风景", "zzzzzz")
        assertFalse(r.matched)
    }

    // ============ 调试输出（人工确认 HanLP 实际消歧结果） ============

    @Test
    fun 打印多音字HanLP消歧全拼() {
        listOf("重庆", "银行", "行走", "音乐", "长大", "长沙", "中文", "风景⭐")
            .forEach { println("debug[$it] = ${PinyinUtils.debugFullPinyin(it)}") }
    }
}
