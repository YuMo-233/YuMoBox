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
 * - 首字母缩写（"zw" → "中文"），且三档排序：紧邻 > 隔分隔符相邻 > 跳字（ADR 0021）
 * - 缩写精确命中（"nl" → "南梁"，查询整体等于首字母序列）高于全拼子串（ADR 0040）
 * - 部分拼音模糊匹配（"zhonw" → "中文"）
 * - 多关键词 OR 匹配 + 按词序编码的排序
 *
 * 非汉字路径完全保留：emoji 走 EMOJI_PINYIN 映射，其他字符保留原字符。
 */
object PinyinUtils {

    private const val SCORE_NO_MATCH = 0
    // 首字母三档（ADR 0021）：连词 > 跨分隔符连词 > 跳字。三档各自带"档内扣分上限"，
    // 保证档位永远压得住档内位置——否则一个超长标签名里靠后的紧邻命中会被短名字的跳字命中反超。
    private const val SCORE_LETTER_ADJACENT = 100 // 首字母紧邻（不含分隔符）
    private const val SCORE_LETTER_ACROSS_SEPARATOR = 70 // 首字母之间夹着分隔符（/ ； | 等）
    private const val SCORE_LETTER_SCATTERED = 50 // 首字母跳字（中间空过了别的字）
    private const val SCORE_LETTER_FLOOR = 20 // 跳字档下限，永不跌破（0 是"不匹配"）
    private const val MAX_PENALTY_ADJACENT = SCORE_LETTER_ADJACENT - SCORE_LETTER_ACROSS_SEPARATOR - 1
    private const val MAX_PENALTY_ACROSS = SCORE_LETTER_ACROSS_SEPARATOR - SCORE_LETTER_SCATTERED - 1
    private const val SCORE_PARTIAL_PINYIN = 500
    // 首字母缩写精确命中（ADR 0040）：查询整体等于标签名首字母序列（如 南梁→nl、抱枕→bz）。
    // 高于全拼子串(500)低于全拼前缀(1000)。"整体等于"意味着位置恒为 0，故不扣位置分。
    private const val SCORE_LETTER_ABBREV_EXACT = 800
    private const val SCORE_FULL_PINYIN_PREFIX = 1000
    private const val SCORE_EXACT_PINYIN = 2000
    private const val TERM_GROUP_WEIGHT = 10000

    /**
     * 分隔符白名单（ADR 0021）：标签名里起切段作用、本身不承担读音的符号。
     * 只收"看上去就在分段"的四族，按符号逐个人工收录——不按"是否为标点"泛化：
     * 连接符（- _ ~ + &）、括号（【】「」()）、句读问叹（。？！）、# 与装饰图形（★☆♥）、
     * 以及全部 emoji 一律**不算**分隔符，它们按普通格子参与"跳字"判定。
     * 空白也不在白名单里：标签名本身禁止空白（TagCrudManager.validateTagName）。
     */
    private val TAG_SEPARATORS: Set<Char> = setOf(
        // 斜杠竖线
        '/', '\\', '／', '＼', '｜', '|', '丨', '¦',
        // 分号冒号
        ';', '；', ':', '：',
        // 逗号顿号
        ',', '，', '、',
        // 间隔号
        '·', '・', '‧'
    )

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
     * 每个变体预先压成 [PinyinForm]（全拼串 + 首字母链），搜索时只剩字符串扫描。
     */
    private class PinyinVariants(
        val hanlp: Array<String>?,
        val fallback: Array<String>
    ) {
        val hanlpForm: PinyinForm? = hanlp?.let { PinyinForm.of(it) }
        val fallbackForm: PinyinForm = PinyinForm.of(fallback)
    }

    /**
     * 首字母链（ADR 0021）：把"逐字符对齐的拼音数组"压成只含有读音格子的序列，
     * **分隔符不占坑**——`布料/褶皱` 的链是 `blzz` 而不是 `bl/zz`。
     * `slots[i]` 是第 i 个字母在原始数组里的下标，用来回算"两个字母之间夹了几个分隔符"，
     * 从而把"紧邻 / 隔符号相邻 / 跳字"分成三档而不重复计账。
     */
    private class LetterChain(
        val letters: String,
        private val slots: IntArray,
        private val separatorSlots: BooleanArray
    ) {
        /** 第 [from] 个与第 [to] 个字母之间（不含两端）夹着的分隔符个数。 */
        fun crossedSeparators(from: Int, to: Int): Int {
            if (to <= from) return 0
            var count = 0
            for (i in slots[from] + 1 until slots[to]) {
                if (separatorSlots[i]) count++
            }
            return count
        }
    }

    /** 一个拼音变体的搜索形态：全拼串（含分隔符，全拼匹配不允许跨分隔符）+ 首字母链。 */
    private class PinyinForm(
        val full: String,
        val chain: LetterChain
    ) {
        companion object {
            fun of(chars: Array<String>): PinyinForm {
                val letters = StringBuilder(chars.size)
                val slots = IntArray(chars.size)
                val separatorSlots = BooleanArray(chars.size)
                var letterCount = 0
                chars.forEachIndexed { index, syllable ->
                    val isSeparator = syllable.length == 1 && syllable[0] in TAG_SEPARATORS
                    separatorSlots[index] = isSeparator
                    if (!isSeparator) {
                        // 逐字符小写化（不用整串 lowercase）以保证 slots 下标仍与 chars 一一对应
                        letters.append(syllable[0].lowercaseChar())
                        slots[letterCount++] = index
                    }
                }
                return PinyinForm(
                    full = chars.joinToString("").lowercase(),
                    chain = LetterChain(letters.toString(), slots.copyOf(letterCount), separatorSlots)
                )
            }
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
        val hanlpForm = variants.hanlpForm
        val fallbackForm = variants.fallbackForm

        // 2. HanLP 语境读音变体（如果有）：走完整评分矩阵。
        //    语境读音唯一且正确，前缀/子串/首字母/混合都不引入歧义噪声，全部放行。
        if (hanlpForm != null) {
            best = scoreVariant(hanlpForm, queryLower)
        }

        if (hanlpForm == null) {
            // 3a. HanLP 无语境变体（引擎未就绪 / 含它读不出的生僻字）：
            //     整串没有"正确读音"可依，退回 pinyin4j 完整矩阵 = 旧行为，保证搜索能力不回退
            val r = scoreVariant(fallbackForm, queryLower)
            if (r != null && (best == null || r.score > best.score)) best = r
        } else {
            // 3b. HanLP 能定音时，pinyin4j 兑底只放行一条不会串词的通道：精确全拼。
            //     意义：用户完整打出"另一种读音"仍可找回（如 重庆→zhongqing），避免旧肌肉记忆完全失效。
            //     首字母缩写只认语境读音（HanLP 变体里已放行，如 重庆→cq），绝不认 pinyin4j 那套
            //     （重庆→zq、银行→yx 不命中）；前缀/子串/混合同理禁用——否则"行"的 xing 读音会
            //     以子串形式把"银行"(语境 yinhang) 带入 xing / x 查询，违背语境消歧意图。
            if (fallbackForm.full == queryLower) {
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
    private fun scoreVariant(form: PinyinForm, queryLower: String): PinyinMatchResult? {
        val fullPinyin = form.full
        // 完全匹配拼音
        if (fullPinyin == queryLower) {
            return PinyinMatchResult(true, SCORE_EXACT_PINYIN, 0)
        }
        // 拼音前缀匹配
        if (fullPinyin.startsWith(queryLower)) {
            return PinyinMatchResult(true, SCORE_FULL_PINYIN_PREFIX, 0)
        }
        // 首字母缩写精确命中（ADR 0040）：查询整体等于标签名首字母序列，如 南梁(nl)、抱枕(bz)。
        // 必须排在子串判定之前——否则 nanliang 的 indexOf("nl")=2 会先返回 498，抢在缩写命中前面。
        if (queryLower.length >= 2 && form.chain.letters == queryLower) {
            return PinyinMatchResult(true, SCORE_LETTER_ABBREV_EXACT, 0)
        }
        // 拼音子串匹配（全拼串里分隔符自身占位，因此子串天然不可能跨分隔符）
        val pinyinPos = fullPinyin.indexOf(queryLower)
        if (pinyinPos >= 0) {
            return PinyinMatchResult(true, SCORE_PARTIAL_PINYIN - pinyinPos, pinyinPos)
        }
        // 首字母缩写匹配（三档：紧邻 / 隔符号相邻 / 跳字）
        lettersHit(form.chain, queryLower)?.let { return it }
        // 混合匹配（拼音前缀 + 剩余首字母）
        val mixedScore = mixedPinyinMatch(fullPinyin, form.chain.letters, queryLower)
        if (mixedScore > 0) {
            return PinyinMatchResult(true, mixedScore, 0)
        }
        return null
    }

    /**
     * 首字母命中打分（ADR 0021：连词优先于分隔，分隔优先于跳字）。
     *
     * 1. **紧邻**：字母在链里逐个挨着、中间无分隔符 → [SCORE_LETTER_ADJACENT]，按位置扣分（上限 29）
     * 2. **隔符号相邻**：字母挨着但中间夹着分隔符 → [SCORE_LETTER_ACROSS_SEPARATOR]，按位置 + 跨符号数扣分（上限 19）
     * 3. **跳字**：字母作为子序列命中但不相邻 → [SCORE_LETTER_SCATTERED]，按位置 + 2×跨度扣分，下限 20
     *
     * 搜索 `bz` 时"抱枕"(bz 紧邻) 落在第 1 档、"布料/褶皱"(blzz 跳过 l) 落在第 3 档，
     * 从而不再像旧实现那样并列 100 分、退化成列表原始顺序。
     */
    private fun lettersHit(chain: LetterChain, query: String): PinyinMatchResult? {
        val letters = chain.letters
        var best: PinyinMatchResult? = null

        // 第 1/2 档：连续命中。同一查询可能在名字里出现多次，取"档更高、位置更前"的那一次。
        var from = 0
        while (true) {
            val pos = letters.indexOf(query, from)
            if (pos < 0) break
            val crossed = chain.crossedSeparators(pos, pos + query.length - 1)
            val score = if (crossed == 0) {
                SCORE_LETTER_ADJACENT - pos.coerceAtMost(MAX_PENALTY_ADJACENT)
            } else {
                SCORE_LETTER_ACROSS_SEPARATOR - (pos + crossed).coerceAtMost(MAX_PENALTY_ACROSS)
            }
            val hit = PinyinMatchResult(true, score, pos)
            if (best == null || hit.score > best.score) best = hit
            from = pos + 1
        }
        if (best != null) return best

        // 第 3 档：跳字命中（子序列），跨度越大扣得越狠
        val span = subsequenceSpan(letters, query) ?: return null
        val gap = span.last - span.first + 1 - query.length
        val penalty = (span.first + 2 * gap)
            .coerceAtMost(SCORE_LETTER_SCATTERED - SCORE_LETTER_FLOOR)
        return PinyinMatchResult(true, SCORE_LETTER_SCATTERED - penalty, span.first)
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
            PinyinVariants(hanlp = null, fallback = variants.fallback)
        } else {
            variants
        }
        variantsCache.put(text, effective)
        return effective
    }

    /** 文本按码点切出的一个逻辑字符：字面串 + 它在原串里的起始 char 下标。 */
    private class CharUnit(val text: String, val charStart: Int, val charCount: Int)

    /**
     * 把文本按**码点**切成逻辑字符。为什么不用 `text.map { }`：⭐(U+2B50)/✨(U+2728) 在 BMP 内占 1 个
     * char，但 🌟(U+1F31F)/💫(U+1F4AB)/🌠(U+1F320) 是**增补平面**字符，UTF-16 里占 2 个 char（代理对）。
     * 按 char 遍历会把这类 emoji 劈成两个孤立代理，既查不到 EMOJI_PINYIN 也匹配不上——这是旧实现的隐形 bug。
     *
     * 兜底变体与 HanLP 变体**共用**本函数（HanLP 靠 charStart/charCount 切汉字段），保证两条路径
     * 对增补平面 emoji 的处理一致；变异测试盯这一处即可覆盖两路。
     */
    private fun codePointUnits(text: String): List<CharUnit> {
        val out = ArrayList<CharUnit>(text.length)
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val charCount = Character.charCount(cp)
            out.add(CharUnit(text.substring(i, i + charCount), i, charCount))
            i += charCount
        }
        return out
    }

    /**
     * 一个**逻辑字符**（按码点切出，可能是多 char 的 emoji）的 emoji 读音格：
     * 值用空格分音节，**每音节各占一格**（`"xing xing star"` → 三格）。非 emoji 返回 null。
     *
     * 单一事实源：兜底路径与 HanLP 路径共用，保证两个变体逐格对齐（变异测试也只需盯这一处）。
     * 旧实现把整串 `replace(" ","")` 压成一格 → ⭐ 只贡献单字母 x，"xingxing"/"xx" 都命中不了。
     */
    private fun emojiSyllablesOf(chStr: String): List<String>? =
        EMOJI_PINYIN[chStr]?.split(' ')?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }

    /** pinyin4j 兜底：逐字取首读音（= 旧实现行为，保证无回归）。emoji 按空格拆成多格。 */
    private fun buildFallbackPinyinArray(text: String): Array<String> {
        return codePointUnits(text).flatMap { unit ->
            val chStr = unit.text
            // 1. 先查 emoji 映射（按空格拆成多格）
            val emojiSyllables = emojiSyllablesOf(chStr)
            when {
                emojiSyllables != null -> emojiSyllables
                // 2. 汉字用 pinyin4j 单字首读音（汉字恒为单个 char/码点）
                chStr.codePointAt(0) in 19968..40869 -> {
                    val pinyinArray = PinyinHelper.toHanyuPinyinStringArray(chStr[0])
                    val single = if (pinyinArray != null && pinyinArray.isNotEmpty()) {
                        pinyinArray[0].replace(Regex("[0-9]"), "")
                    } else {
                        chStr
                    }
                    listOf(single)
                }
                // 3. 其他字符保留原字符（含 emoji 未映射、标点、字母等）
                else -> listOf(chStr)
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
        var runStart = -1 // 当前汉字段起点（char 下标），-1 表示不在段内

        fun flushRun(endExclusive: Int): Boolean {
            if (runStart < 0) return true
            val run = text.substring(runStart, endExclusive)
            val converted = runCatching { HanLP.convertToPinyinList(run) }.getOrNull()
            // HanLP 对段内每个汉字返回一个 Pinyin；长度不一致说明有字未覆盖，放弃该变体
            if (converted == null || converted.size != run.length) return false
            for (p in converted) {
                if (p === Pinyin.none5) return false // none5 表示非汉字占位，不应出现在纯汉字段内
                val syllable = p.getPinyinWithoutTone()
                if (syllable.isNullOrBlank()) return false
                result.add(syllable.lowercase())
            }
            runStart = -1
            return true
        }

        // 与兜底同源：按码点遍历（共用 codePointUnits），增补平面 emoji 不会被劈成两个代理。
        for (unit in codePointUnits(text)) {
            val cp = unit.text.codePointAt(0)
            val isHanzi = cp in 19968..40869
            if (isHanzi) {
                if (runStart < 0) runStart = unit.charStart
            } else {
                if (runStart >= 0) {
                    if (!flushRun(unit.charStart)) return null
                }
                // 非汉字：emoji 按空格拆成**多格**（与兜底同口径，共用 emojiSyllablesOf），其余字符保留原字符。
                val emojiSyllables = emojiSyllablesOf(unit.text)
                if (emojiSyllables != null) {
                    result.addAll(emojiSyllables)
                } else {
                    result.add(unit.text)
                }
            }
        }
        if (runStart >= 0) {
            if (!flushRun(text.length)) return null
        }
        return result.toTypedArray()
    }

    /**
     * 子序列匹配：按顺序逐个找字符，返回"首个命中位置 ~ 末个命中位置"。
     * 不命中返回 null。跨度（last - first + 1）是"跳字档"扣分的依据。
     */
    private class Span(val first: Int, val last: Int)

    private fun subsequenceSpan(target: String, query: String): Span? {
        var targetIdx = 0
        var firstPos = -1
        var lastPos = -1
        for (qChar in query) {
            val pos = target.indexOf(qChar, targetIdx)
            if (pos < 0) return null
            if (firstPos < 0) firstPos = pos
            lastPos = pos
            targetIdx = pos + 1
        }
        return Span(firstPos, lastPos)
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
                val letterMatchPos = subsequenceSpan(firstLetters, remaining)?.first ?: -1
                if (letterMatchPos >= 0) {
                    return SCORE_PARTIAL_PINYIN - pinyinPos - letterMatchPos
                }
            }
        }
        return 0
    }
}
