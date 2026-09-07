package com.example.yumoflatimagemanager.utils

import com.hankcs.hanlp.HanLP
import com.hankcs.hanlp.dictionary.py.Pinyin
import net.sourceforge.pinyin4j.PinyinHelper

/**
 * 拼音搜索工具类（双引擎：HanLP 上下文消歧为主，pinyin4j 首读音兜底）
 *
 * 为什么双引擎：
 * - pinyin4j 的 toHanyuPinyinStringArray 返回某字所有读音但无上下文，旧实现只取 [0]（首读音），
 *   导致多音字按错误读音搜索时永远命不中（如"重庆"首读音取 zhong，输入 chongqing 搜不到）。
 * - HanLP portable 内置词组级词典，按整段文字消歧（重庆→chong qing），多音字更准。
 *   但词典对生僻词/自造标签名仍可能猜错或读不到，因此保留 pinyin4j 单读音路径做兜底，
 *   保证搜索结果不劣于旧实现（兜底路径 = 旧行为），HanLP 命中时优先返回。
 *
 * 搜索能力（沿用旧评分矩阵）：
 * - 拼音全拼（"zhongwen" → "中文"）、前缀、子串
 * - 首字母缩写（"zw" → "中文"）
 * - 部分拼音模糊匹配（"zhonw" → "中文"）
 * - 多关键词 OR 匹配 + 按词序编码的排序
 *
 * 非汉字路径完全保留：emoji 走 EMOJI_PINYIN 映射，其他字符保留原字符。
 */
object PinyinUtils {

    private const val SCORE_NO_MATCH = 0
    private const val SCORE_FIRST_LETTER = 100
    private const val SCORE_PARTIAL_PINYIN = 500
    private const val SCORE_FULL_PINYIN_PREFIX = 1000
    private const val SCORE_EXACT_PINYIN = 2000
    private const val TERM_GROUP_WEIGHT = 10000

    // ============ HanLP 引擎就绪状态（后台预热后置 true，未就绪自动退回 pinyin4j） ============

    @Volatile
    private var hanLpReady = false

    val isHanLpReady: Boolean get() = hanLpReady

    /**
     * 触发 HanLP 词典惰性加载（阻塞，需在后台线程调用）。
     * 失败时不抛异常，仅保持未就绪状态，搜索自动走 pinyin4j 兜底，保证功能不中断。
     */
    fun initHanLpEngine(): Boolean {
        if (hanLpReady) return true
        return runCatching {
            // 用含多音字的样例触发 PinyinDictionary 等词典加载
            HanLP.convertToPinyinList("重庆银行音乐重载")
            hanLpReady = true
        }.isSuccess.also { /* 失败时保持 false */ }
    }

    // ============ 拼音结果缓存（LRU，避免每键对全量标签重算） ============

    data class PinyinMatchResult(
        val matched: Boolean,
        val score: Int,
        val matchPosition: Int = -1
    )

    /**
     * 一个文本的两种拼音变体：hanlp（上下文消歧，可为 null）与 pinyin4j 单读音兜底。
     * 每个变体是"与原文本逐字符对齐"的拼音数组，保证后续首字母/子串/混合匹配逻辑一致。
     */
    private data class PinyinVariants(
        val hanlp: Array<String>?,
        val fallback: Array<String>
    ) {
        // 数组相等用 contentEquals 而非 equals，避免缓存 key 误判
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is PinyinVariants) return false
            return (hanlp?.contentEquals(other.hanlp) ?: (other.hanlp == null)) &&
                fallback.contentEquals(other.fallback)
        }

        override fun hashCode(): Int {
            var result = hanlp?.contentHashCode() ?: 0
            result = 31 * result + fallback.contentHashCode()
            return result
        }
    }

    // 简单线程安全 LRU：搜索在 UI 派生态计算，预热在后台线程，需并发安全
    private class LruCache<K, V>(private val maxSize: Int) {
        private val map = object : LinkedHashMap<K, V>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
                size > maxSize
        }

        @Synchronized
        fun get(key: K): V? = map[key]

        @Synchronized
        fun put(key: K, value: V) {
            map[key] = value
        }
    }

    private val variantsCache = LruCache<String, PinyinVariants>(1024)

    // ============ 对外 API（5 处调用点不变） ============

    fun matchWithScore(text: String, query: String): PinyinMatchResult {
        if (query.isBlank()) return PinyinMatchResult(true, SCORE_EXACT_PINYIN, 0)
        if (text.isBlank()) return PinyinMatchResult(false, SCORE_NO_MATCH)

        val queryLower = query.lowercase()

        // 1. 先试原文本直接包含（用户直接输入中文）
        if (text.lowercase().contains(queryLower)) {
            return PinyinMatchResult(true, SCORE_EXACT_PINYIN + 100, text.lowercase().indexOf(queryLower))
        }

        val variants = getVariants(text)
        var best: PinyinMatchResult? = null
        val hanlpFull = variants.hanlp?.let { chars ->
            val full = chars.joinToString("").lowercase()
            val first = chars.map { it.first() }.joinToString("").lowercase()
            full to first
        }
        val fallbackFull = variants.fallback.joinToString("").lowercase()
        val fallbackLetters = variants.fallback.map { it.first() }.joinToString("").lowercase()

        // 2. HanLP 语境读音变体（如果有）：走完整评分矩阵。
        //    语境读音唯一且正确，前缀/子串/首字母/混合都不引入歧义噪声，全部放行。
        if (hanlpFull != null) {
            best = scoreVariant(hanlpFull.first, hanlpFull.second, queryLower)
        }

        if (hanlpFull == null) {
            // 3a. HanLP 无语境变体（引擎未就绪 / 含它读不出的生僻字）：
            //     整串没有"正确读音"可依，退回 pinyin4j 完整矩阵 = 旧行为，保证搜索能力不回退
            val r = scoreVariant(fallbackFull, fallbackLetters, queryLower)
            if (r != null && (best == null || r.score > best.score)) best = r
        } else {
            // 3b. HanLP 能定音时，pinyin4j 兑底只放行一条不会串词的通道：精确全拼。
            //     意义：用户完整打出"另一种读音"仍可找回（如 重庆→zhongqing），避免旧肌肉记忆完全失效。
            //     首字母缩写只认语境读音（HanLP 变体里已放行，如 重庆→cq），绝不认 pinyin4j 那套
            //     （重庆→zq、银行→yx 不命中）；前缀/子串/混合同理禁用——否则"行"的 xing 读音会
            //     以子串形式把"银行"(语境 yinhang) 带入 xing / x 查询，违背语境消歧意图。
            if (fallbackFull == queryLower) {
                best = PinyinMatchResult(true, SCORE_EXACT_PINYIN, 0)
            }
        }
        return best ?: PinyinMatchResult(false, SCORE_NO_MATCH)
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
     * 预热指定文本的拼音缓存（供后台线程在标签列表加载后调用，避免首次搜索卡顿）。
     * 仅在 HanLP 就绪后预热，避免把"仅兜底变体"提前写入缓存导致永远不走 HanLP。
     */
    fun warmUp(texts: Iterable<String>) {
        if (!hanLpReady) return
        for (text in texts) {
            if (text.isNotBlank()) getVariants(text)
        }
    }

    /**
     * 挂起版预热：标签加载与 HanLP 引擎初始化时序不定（引擎在后台服务中预热），
     * 调用方无法预知谁先完成，这里轮询等待引擎就绪后再真正预热。
     */
    suspend fun warmUpWhenReady(
        texts: Iterable<String>,
        maxWaitMillis: Long = 5_000L
    ) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val deadline = System.currentTimeMillis() + maxWaitMillis
            while (!hanLpReady && System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(200)
            }
            warmUp(texts)
        }
    }

    /**
     * 仅测试/调试用：返回文本的 HanLP 上下文消歧全拼（小写、无调），不可用时回退 pinyin4j 全拼。
     */
    fun debugFullPinyin(text: String): String {
        val variants = getVariants(text)
        return (variants.hanlp ?: variants.fallback).joinToString("").lowercase()
    }

    // ============ 内部实现 ============

    /** 沿用旧评分矩阵的各级匹配，返回命中结果；全不命中返回 null。 */
    private fun scoreVariant(fullPinyin: String, firstLetters: String, queryLower: String): PinyinMatchResult? {
        // 完全匹配拼音
        if (fullPinyin == queryLower) {
            return PinyinMatchResult(true, SCORE_EXACT_PINYIN, 0)
        }
        // 拼音前缀匹配
        if (fullPinyin.startsWith(queryLower)) {
            return PinyinMatchResult(true, SCORE_FULL_PINYIN_PREFIX, 0)
        }
        // 拼音子串匹配
        val pinyinPos = fullPinyin.indexOf(queryLower)
        if (pinyinPos >= 0) {
            return PinyinMatchResult(true, SCORE_PARTIAL_PINYIN - pinyinPos, pinyinPos)
        }
        // 首字母缩写匹配
        val letterPos = fuzzyMatch(firstLetters, queryLower)
        if (letterPos >= 0) {
            return PinyinMatchResult(true, SCORE_FIRST_LETTER - letterPos, letterPos)
        }
        // 混合匹配（拼音前缀 + 剩余首字母）
        val mixedScore = mixedPinyinMatch(fullPinyin, firstLetters, queryLower)
        if (mixedScore > 0) {
            return PinyinMatchResult(true, mixedScore, 0)
        }
        return null
    }

    private fun getVariants(text: String): PinyinVariants {
        // HanLP 未就绪时只算兜底变体且不写缓存：
        // 写缓存会让"仅兜底"版本长期生效，HanLP 就绪后也无法升级到上下文消歧结果
        if (!hanLpReady) {
            return PinyinVariants(hanlp = null, fallback = buildFallbackPinyinArray(text))
        }
        variantsCache.get(text)?.let { return it }
        val variants = PinyinVariants(
            hanlp = buildHanLpPinyinArray(text),
            fallback = buildFallbackPinyinArray(text)
        )
        // 若 HanLP 结果与 pinyin4j 完全相同则丢弃冗余变体，减少每键评分开销
        val effective = if (variants.hanlp != null &&
            variants.hanlp.contentEquals(variants.fallback)
        ) {
            variants.copy(hanlp = null)
        } else {
            variants
        }
        variantsCache.put(text, effective)
        return effective
    }

    /** pinyin4j 兜底：逐字取首读音（= 旧实现行为，保证无回归）。 */
    private fun buildFallbackPinyinArray(text: String): Array<String> {
        return text.map { ch ->
            val chStr = ch.toString()
            // 1. 先查 emoji 映射（多字拼音去掉空格，作为单字符整体参与匹配）
            EMOJI_PINYIN[chStr]?.let { pinyinStr ->
                pinyinStr.replace(" ", "")
            } ?: run {
                // 2. 汉字用 pinyin4j 单字首读音
                if (ch.code in 19968..40869) {
                    val pinyinArray = PinyinHelper.toHanyuPinyinStringArray(ch)
                    if (pinyinArray != null && pinyinArray.isNotEmpty()) {
                        pinyinArray[0].replace(Regex("[0-9]"), "")
                    } else {
                        chStr
                    }
                } else {
                    // 3. 其他字符保留原字符（含 emoji 未映射、标点、字母等）
                    chStr
                }
            }
        }.toTypedArray()
    }

    /**
     * HanLP 上下文消歧：按"连续汉字段"切分后整段送入 HanLP，使其能利用词组上下文定读音
     * （emoji/字母等非汉字夹在中间会打断词组，正好与 emoji 映射路径解耦）。
     * 任一字转换失败则整体放弃该变体（回退 pinyin4j），保证对齐不被破坏。
     */
    private fun buildHanLpPinyinArray(text: String): Array<String>? {
        val result = ArrayList<String>(text.length)
        var runStart = -1 // 当前汉字段起点，-1 表示不在段内

        fun flushRun(endExclusive: Int): Boolean {
            if (runStart < 0) return true
            val run = text.substring(runStart, endExclusive)
            val converted = runCatching { HanLP.convertToPinyinList(run) }.getOrNull()
            // HanLP 对段内每个汉字返回一个 Pinyin；长度不一致说明有字未覆盖，放弃该变体
            if (converted == null || converted.size != run.length) return false
            for ((i, p) in converted.withIndex()) {
                if (p === Pinyin.none5) return false // none5 表示非汉字占位，不应出现在纯汉字段内
                val syllable = p.getPinyinWithoutTone()
                if (syllable.isNullOrBlank()) return false
                result.add(syllable.lowercase())
            }
            runStart = -1
            return true
        }

        for ((index, ch) in text.withIndex()) {
            val isHanzi = ch.code in 19968..40869
            if (isHanzi) {
                if (runStart < 0) runStart = index
            } else {
                if (runStart >= 0) {
                    if (!flushRun(index)) return null
                }
                // 非汉字：逐字符走与兜底一致的逻辑，保证两个变体逐字对齐
                val chStr = ch.toString()
                val syllable = EMOJI_PINYIN[chStr]?.replace(" ", "") ?: chStr
                result.add(syllable)
            }
        }
        if (runStart >= 0) {
            if (!flushRun(text.length)) return null
        }
        return result.toTypedArray()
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
