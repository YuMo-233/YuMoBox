package com.example.yumoflatimagemanager.utils

import net.sourceforge.pinyin4j.PinyinHelper

/**
 * 拼音搜索工具类（基于 pinyin4j）
 * 
 * 支持：
 * - 拼音搜索（"zhongwen" → "中文"）
 * - 首字母缩写搜索（"zw" → "中文"）
 * - 部分拼音匹配（"zhonw" → "中文"）
 * - 三级相似度排序
 */
object PinyinUtils {

    private const val SCORE_NO_MATCH = 0
    private const val SCORE_FIRST_LETTER = 100
    private const val SCORE_PARTIAL_PINYIN = 500
    private const val SCORE_FULL_PINYIN_PREFIX = 1000
    private const val SCORE_EXACT_PINYIN = 2000
    private const val TERM_GROUP_WEIGHT = 10000

    data class PinyinMatchResult(
        val matched: Boolean,
        val score: Int,
        val matchPosition: Int = -1
    )

    fun matchWithScore(text: String, query: String): PinyinMatchResult {
        if (query.isBlank()) return PinyinMatchResult(true, SCORE_EXACT_PINYIN, 0)
        if (text.isBlank()) return PinyinMatchResult(false, SCORE_NO_MATCH)

        val queryLower = query.lowercase()

        // 1. 先试原文本直接包含
        if (text.lowercase().contains(queryLower)) {
            return PinyinMatchResult(true, SCORE_EXACT_PINYIN + 100, text.lowercase().indexOf(queryLower))
        }

        // 2. 获取完整拼音（小写）和首字母缩写
        val pinyinChars = getPinyinArray(text)
        val fullPinyin = pinyinChars.joinToString("").lowercase()
        val firstLetters = pinyinChars.map { it.first() }.joinToString("").lowercase()

        // 3. 完全匹配拼音
        if (fullPinyin == queryLower) {
            return PinyinMatchResult(true, SCORE_EXACT_PINYIN, 0)
        }

        // 4. 拼音前缀匹配
        if (fullPinyin.startsWith(queryLower)) {
            return PinyinMatchResult(true, SCORE_FULL_PINYIN_PREFIX, 0)
        }

        // 5. 拼音子串匹配
        val pinyinPos = fullPinyin.indexOf(queryLower)
        if (pinyinPos >= 0) {
            return PinyinMatchResult(true, SCORE_PARTIAL_PINYIN - pinyinPos, pinyinPos)
        }

        // 6. 首字母缩写匹配
        val letterPos = fuzzyMatch(firstLetters, queryLower)
        if (letterPos >= 0) {
            return PinyinMatchResult(true, SCORE_FIRST_LETTER - letterPos, letterPos)
        }

        // 7. 混合匹配
        val mixedScore = mixedPinyinMatch(fullPinyin, firstLetters, queryLower)
        if (mixedScore > 0) {
            return PinyinMatchResult(true, mixedScore, 0)
        }

        return PinyinMatchResult(false, SCORE_NO_MATCH)
    }

    /**
     * 多关键词匹配（OR 语义）：按空白拆分 query，texts 中任一文本命中任一关键词即匹配。
     * 结果按关键词顺序优先：越靠前的关键词命中，得分编码越高，排序时自然排在前面
     * （例如搜索 "A B" 时，命中 A 的结果一定在命中 B 的结果上方）。
     */
    fun matchMultiTerm(texts: List<String>, query: String): PinyinMatchResult {
        val terms = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (terms.isEmpty()) return PinyinMatchResult(true, SCORE_EXACT_PINYIN, 0)
        for ((index, term) in terms.withIndex()) {
            var termBest: PinyinMatchResult? = null
            for (text in texts) {
                val result = matchWithScore(text, term)
                if (result.matched && (termBest == null || result.score > termBest.score)) {
                    termBest = result
                }
            }
            if (termBest != null) {
                return PinyinMatchResult(true, termBest.score - index * TERM_GROUP_WEIGHT, termBest.matchPosition)
            }
        }
        return PinyinMatchResult(false, SCORE_NO_MATCH)
    }

    /**
     * 获取拼音数组
     * "中文" → ["zhong", "wen"]
     * 非汉字保留原字符，emoji 查映射表
     */
    private fun getPinyinArray(text: String): Array<String> {
        return text.map { ch ->
            val chStr = ch.toString()
            
            // 1. 先查 emoji 映射
            EMOJI_PINYIN[chStr]?.let { pinyinStr ->
                return@map pinyinStr.replace(" ", "")
            }
            
            // 2. 汉字用 pinyin4j
            if (ch.code in 19968..40869) {
                val pinyinArray = PinyinHelper.toHanyuPinyinStringArray(ch)
                if (pinyinArray != null && pinyinArray.isNotEmpty()) {
                    return@map pinyinArray[0].replace(Regex("[0-9]"), "")
                }
            }
            
            // 3. 其他字符保留
            chStr
        }.toTypedArray()
    }

    private fun fuzzyMatch(target: String, query: String): Int {
        var targetIdx = 0
        var firstPos = -1
        for (qChar in query) {
            val pos = target.indexOf(qChar, targetIdx)
            if (pos < 0) return -1
            if (firstPos < 0) firstPos = pos
            targetIdx = pos + 1
        }
        return firstPos
    }

    private fun mixedPinyinMatch(fullPinyin: String, firstLetters: String, query: String): Int {
        if (query.length < 2) return 0

        for (len in query.length downTo 2) {
            val prefix = query.substring(0, len)
            val pinyinPos = fullPinyin.indexOf(prefix)
            if (pinyinPos >= 0) {
                val remaining = query.substring(len)
                if (remaining.isEmpty()) {
                    return SCORE_PARTIAL_PINYIN - pinyinPos
                }
                val letterMatchPos = fuzzyMatch(firstLetters, remaining)
                if (letterMatchPos >= 0) {
                    return SCORE_PARTIAL_PINYIN - pinyinPos - letterMatchPos
                }
            }
        }
        return 0
    }
}
