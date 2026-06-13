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
     * Emoji 到拼音的自定义映射
     * 支持多组读音，用空格分隔，如 "liuxing xing"
     */
    private val EMOJI_PINYIN = mapOf(
        // === 星星类 ===
        "⭐" to "xing",
        "🌟" to "xing",
        "✨" to "xing",
        "🌠" to "liuxing xing",
        "💫" to "xing",
        
        // === 表情类 ===
        "😀" to "xiaolian xiao",
        "😃" to "xiaolian xiao",
        "😄" to "xiaolian xiao ha",
        "😁" to "xiaolian xiao",
        "😆" to "xiaolian xiao",
        "😅" to "xiaolian xiao",
        "😂" to "xiaolian xiao ku",
        "🤣" to "xiaolian xiao",
        "😊" to "xiaolian xiao",
        "😇" to "xiaolian xiao",
        "🙂" to "xiaolian xiao",
        "😉" to "xiaolian xiao zha",
        "😌" to "xiaolian xiao",
        "😍" to "xiaolian xiao ai",
        "🥰" to "xiaolian xiao ai",
        "😘" to "xiaolian xiao qin",
        "😗" to "xiaolian xiao",
        "😙" to "xiaolian xiao qin",
        "😚" to "xiaolian xiao qin",
        "😋" to "xiaolian xiao she",
        "😛" to "xiaolian xiao she",
        "😜" to "xiaolian xiao zha",
        "🤪" to "xiaolian xiao feng",
        "😝" to "xiaolian xiao",
        "🤑" to "xiaolian xiao qian",
        "🤗" to "xiaolian xiao bao",
        "🤭" to "xiaolian xiao wu",
        "🤫" to "xiaolian xu jing",
        "🤔" to "xiaolian si kao",
        "🤐" to "xiaolian wu zui",
        "🤨" to "xiaolian huai yi",
        "😐" to "xiaolian mian wu",
        "😑" to "xiaolian wu yu",
        "😶" to "xiaolian wu yu",
        "😏" to "xiaolian xiao de yi",
        "😒" to "xiaolian bu gao xing",
        "🙄" to "xiaolian fan bai yan",
        "😬" to "xiaolian gan ga",
        "😮" to "xiaolian jing ya",
        "😯" to "xiaolian jing ya",
        "😲" to "xiaolian jing ya",
        "😳" to "xiaolian lian hong",
        "🥺" to "xiaolian ke lian",
        "😦" to "xiaolian jing kong",
        "😧" to "xiaolian jing huang",
        "😨" to "xiaolian hai pa",
        "😰" to "xiaolian han",
        "😥" to "xiaolian shi wang",
        "😢" to "xiaolian ku",
        "😭" to "xiaolian ku qi",
        "😱" to "xiaolian jing kong",
        "😖" to "xiaolian tong ku",
        "😣" to "xiaolian tong ku",
        "😞" to "xiaolian shi luo",
        "😓" to "xiaolian han",
        "😩" to "xiaolian lei",
        "😫" to "xiaolian lei",
        "🥱" to "xiaolian kun",
        "😤" to "xiaolian sheng qi",
        "😡" to "xiaolian nu",
        "😠" to "xiaolian sheng qi",
        "🤬" to "xiaolian ma ren",
        "😈" to "xiaolian e mo",
        "👿" to "xiaolian e mo",
        "💀" to "xiaolian ku lou",
        "☠" to "xiaolian ku lou",
        "💩" to "xiaolian shi",
        "🤡" to "xiaolian xiao",
        "👹" to "xiaolian yao guai",
        "👺" to "xiaolian yao guai",
        "👻" to "xiaolian gui",
        "👽" to "xiaolian wai xing ren",
        "👾" to "xiaolian wai xing ren",
        "🤖" to "xiaolian ji qi ren",
        
        // === 手势类 ===
        "👍" to "zan hao",
        "👎" to "cai",
        "✊" to "wo quan",
        "👊" to "wo quan",
        "🤛" to "wo quan",
        "🤜" to "wo quan",
        "🤞" to "shi zi shou",
        "🤟" to "wo ai ni",
        "✌" to "ye",
        "🤘" to "jiao le shou",
        "🤙" to "da dian hua",
        "👋" to "zhao hu",
        "🤚" to "shou zhang",
        "🖐" to "shou zhang",
        "✋" to "shou zhang",
        "🖖" to "li xing shou",
        "👌" to "ok",
        "🤌" to "nian shou zhi",
        "🤏" to "nie",
        "👈" to "zuo",
        "👉" to "you",
        "👆" to "shang",
        "👇" to "xia",
        "☝" to "shang",
        "✍" to "xie",
        "🙏" to "he shi",
        "🤝" to "wo shou",
        "💪" to "ji rou",
        "🙌" to "ju shou",
        "👏" to "gu zhang",
        "👐" to "zhang kai shou",
        "🤲" to "zhang kai shou",
        "🤗" to "yong bao",
        
        // === 心形类 ===
        "❤" to "xin",
        "🧡" to "xin",
        "💛" to "xin",
        "💚" to "xin",
        "💙" to "xin",
        "💜" to "xin",
        "🖤" to "xin hei",
        "🤍" to "xin bai",
        "🤎" to "xin",
        "💔" to "xin sui",
        "❣" to "xin",
        "💕" to "xin ai",
        "💞" to "xin",
        "💓" to "xin tiao",
        "💗" to "xin",
        "💖" to "xin",
        "💘" to "xin",
        "💝" to "xin li",
        "💟" to "xin",
        
        // === 自然类 ===
        "🌸" to "hua",
        "🌺" to "hua",
        "🌻" to "xiang ri kui",
        "🌼" to "hua",
        "🌷" to "yu jin xiang",
        "🌹" to "mei gui",
        "🥀" to "ku hua",
        "🌿" to "cao",
        "🍀" to "si ye cao",
        "🍁" to "feng ye",
        "🍂" to "luo ye",
        "🍃" to "ye zi",
        "🌱" to "ya miao",
        "🌾" to "dao gu",
        "🌵" to "xian ren zhang",
        "🌴" to "zong lü shu",
        "🌳" to "shu",
        "🌲" to "song shu",
        "🌊" to "hai lang",
        "🌈" to "cai hong",
        "🌙" to "yue liang",
        "🌛" to "yue liang",
        "🌜" to "yue liang",
        "🌝" to "yue liang",
        "🌞" to "tai yang",
        "☀" to "tai yang",
        "⛅" to "duo yun",
        "☁" to "yun",
        "🌤" to "qing duo yun",
        "🌥" to "yin tian",
        "🌦" to "zhen yu",
        "🌧" to "xia yu",
        "🌨" to "xia xue",
        "❄" to "xue hua",
        "☃" to "xue ren",
        "⛄" to "xue ren",
        "🔥" to "huo",
        "💧" to "shui di",
        "💦" to "shui zhu",
        "☂" to "san",
        
        // === 动物类 ===
        "🐶" to "gou",
        "🐕" to "gou",
        "🐕‍🦺" to "dao mang quan",
        "🐩" to "gui bin quan",
        "🦮" to "dao mang quan",
        "🐱" to "mao",
        "🐈" to "mao",
        "🐈‍⬛" to "hei mao",
        "🐀" to "lao shu",
        "🐁" to "lao shu",
        "🐂" to "niu",
        "🐃" to "niu",
        "🐄" to "niu",
        "🐅" to "lao hu",
        "🐆" to "bao zi",
        "🐇" to "tu zi",
        "🐈" to "mao",
        "🐉" to "long",
        "🐍" to "she",
        "🐎" to "ma",
        "🐏" to "yang",
        "🐐" to "shan yang",
        "🐑" to "mian yang",
        "🐒" to "hou zi",
        "🐓" to "ji",
        "🐔" to "ji",
        "🐕" to "gou",
        "🐖" to "zhu",
        "🐗" to "zhu",
        "🐘" to "da xiang",
        "🐦" to "niao",
        "🐧" to "qi e",
        "🐨" to "kao la",
        "🐻" to "xiong",
        "🐼" to "xiong mao",
        "🐺" to "lang",
        "🐷" to "zhu",
        "🐸" to "qing wa",
        "🦊" to "hu li",
        "🦁" to "shi zi",
        "🦄" to "du jiao shou",
        "🦅" to "lao ying",
        "🦋" to "hu die",
        "🦉" to "mao tou ying",
        "🦊" to "hu li",
        "🐝" to "mi feng",
        "🐛" to "mao mao chong",
        "🐞" to "piao chong",
        "🦟" to "wen zi",
        "🦠" to "bing du",
        "🦀" to "pang xie",
        "🐠" to "yu",
        "🐟" to "yu",
        "🐬" to "hai tun",
        "🐳" to "jing yu",
        "🐋" to "jing yu",
        "🐊" to "e yu",
        "🦖" to "kong long",
        "🦕" to "kong long",
        
        // === 食物类 ===
        "🍎" to "ping guo",
        "🍊" to "ju zi",
        "🍋" to "ning meng",
        "🍌" to "xiang jiao",
        "🍉" to "xi gua",
        "🍇" to "pu tao",
        "🍓" to "cao mei",
        "🍒" to "che li zi",
        "🍑" to "tao zi",
        "🍍" to "bo luo",
        "🥝" to "mi hou tao",
        "🍔" to "han bao",
        "🍟" to "shu tiao",
        "🍕" to "pi sa",
        "🌭" to "re gou",
        "🍜" to "mian",
        "🍚" to "mi fan",
        "🍙" to "fan tuan",
        "🍣" to "shou si",
        "🍦" to "bing qi lin",
        "🍩" to "tian quan quan",
        "🍪" to "bing gan",
        "🎂" to "dan gao",
        "☕" to "ka fei",
        "🍵" to "cha",
        "🍺" to "pi jiu",
        "🍷" to "hong jiu",
        "🥤" to "yin liao",
        "🧃" to "guo zhi",
        
        // === 物体/符号类 ===
        "🎵" to "yin yue",
        "🎶" to "yin yue",
        "🎸" to "ji ta",
        "🎹" to "gang qin",
        "🎺" to "xiao hao",
        "🥁" to "gu",
        "🎤" to "mai ke feng",
        "🎧" to "er ji",
        "📱" to "shou ji",
        "💻" to "dian nao",
        "⌨" to "jian pan",
        "🖥" to "dian nao",
        "📷" to "zhao xiang ji",
        "🎮" to "you xi",
        "🎯" to "ba zi",
        "🎪" to "ma xi",
        "🎨" to "diao se ban",
        "📚" to "shu",
        "📖" to "shu",
        "✏" to "qian bi",
        "✒" to "gang bi",
        "🖊" to "bi",
        "📝" to "ji shi",
        "💡" to "deng pao",
        "🔔" to "ling dang",
        "🔑" to "yao shi",
        "🔒" to "suo",
        "🔓" to "suo",
        "⚡" to "shan dian",
        "💥" to "bao zha",
        "🌪" to "long juan feng",
        "🌫" to "wu",
        "🔴" to "hong",
        "🟠" to "cheng",
        "🟡" to "huang",
        "🟢" to "lü",
        "🔵" to "lan",
        "🟣" to "zi",
        "⚫" to "hei",
        "⚪" to "bai",
        "✅" to "dui",
        "❌" to "cuo",
        "⭕" to "quan",
        "❓" to "wen hao",
        "❗" to "gan tan hao",
        "‼" to "gan tan hao",
        "⁉" to "wen tan hao",
        "⚠" to "jing gao",
        "💯" to "bai fen",
        "🏆" to "jiang bei",
        "🏅" to "jiang pai",
        "🥇" to "jin pai",
        "🥈" to "yin pai",
        "🥉" to "tong pai",
        "🎉" to "li hua",
        "🎊" to "cai dai",
        "🎁" to "li wu",
        "🎈" to "qi qiu",
        "🎀" to "hu die jie",
        "💰" to "qian",
        "💎" to "zuan shi",
        "🕊" to "ge zi",
        
        // === 人物类 ===
        "👶" to "ying er",
        "🧒" to "hai zi",
        "👦" to "nan hai",
        "👧" to "nv hai",
        "🧑" to "ren",
        "👨" to "nan ren",
        "👩" to "nv ren",
        "🧓" to "lao ren",
        "👴" to "lao tou",
        "👵" to "lao tai",
        "👨‍👩‍👦" to "jia ting",
        "👨‍👩‍👧" to "jia ting",
        "👫" to "qing lu",
        "👬" to "xiong di",
        "👭" to "jie mei",
        "🤴" to "wang zi",
        "👸" to "gong zhu",
        "🦸" to "chao ji ying xiong",
        "🦹" to "chao ji fan pai",
        "🥷" to "ren zhe",
        "👨‍⚕" to "yi sheng",
        "👨‍🎓" to "xue sheng",
        "👨‍🏫" to "lao shi",
        "👨‍⚖" to "fa guan",
        "👨‍🚀" to "yu hang yuan",
        "👨‍🚒" to "xiao fang yuan",
        "👮" to "jing cha",
        "🧙" to "wu shi",
        "🧝" to "jing ling",
        "🧛" to "xi xue gui",
        "🧜" to "mei ren yu",
        "🧚" to "xiao jing ling",
        
        // === 建筑/地点类 ===
        "🏠" to "fang zi",
        "🏡" to "fang zi",
        "🏫" to "xue xiao",
        "🏥" to "yi yuan",
        "🏨" to "jiu dian",
        "🏪" to "shang dian",
        "🏦" to "yin hang",
        "🏛" to "bo wu guan",
        "🕌" to "qing zhen si",
        "🕍" to "you tai jiao tang",
        "⛪" to "jiao tang",
        "🗼" to "tie ta",
        "🗽" to "zi you nv shen",
        "⛲" to "pen quan",
        "🎢" to "guo shan che",
        "🎡" to "mo tian lun",
        "🎠" to "xuan zhuan mu ma",
        
        // === 交通类 ===
        "🚗" to "qi che",
        "🚕" to "chu zu che",
        "🚙" to "ji pu che",
        "🚌" to "gong jiao che",
        "🚎" to "dian che",
        "🏎" to "sai che",
        "🚓" to "jing che",
        "🚑" to "jiu hu che",
        "🚒" to "xiao fang che",
        "🚐" to "mian bao che",
        "🚚" to "huo che",
        "🚛" to "ka che",
        "✈" to "fei ji",
        "🛩" to "fei ji",
        "🚁" to "zhi sheng ji",
        "🚂" to "huo che",
        "🚄" to "dong che",
        "🚅" to "gao tie",
        "🚆" to "huo che",
        "🚇" to "di tie",
        "🚢" to "chuan",
        "⛵" to "fan chuan",
        "🚲" to "zi xing che",
        "🛴" to "hua ban che",
        "🛹" to "hua ban",
        "🛵" to "mo tuo che",
        "🏍" to "mo tuo che",
        
        // === 体育/活动类 ===
        "⚽" to "zu qiu",
        "🏀" to "lan qiu",
        "🏈" to "mei shi zu qiu",
        "⚾" to "bang qiu",
        "🥎" to "bang qiu",
        "🎾" to "wang qiu",
        "🏐" to "pai qiu",
        "🏉" to "gan lan qiu",
        "🥏" to "fei pan",
        "🎱" to "tai qiu",
        "🏓" to "ping pang qiu",
        "🏸" to "yu mao qiu",
        "🏒" to "bing qiu",
        "🏑" to "qu gun qiu",
        "🥊" to "quan ji",
        "🥋" to "wu dao fu",
        "🎽" to "pao bu fu",
        "⛳" to "gao er fu",
        "🎣" to "diao yu",
        "🤿" to "qian shui",
        "🎿" to "hua xue",
        "🏄" to "chong lang",
        "🏊" to "you yong",
        "🚴" to "qi che",
        "🚵" to "shan di che",
        "🏇" to "ma shu",
        "🧘" to "yu jia",
        "🏋" to "ju zhong",
        "🤸" to "ti cao",
        "🤺" to "jian ji",
        "🤾" to "shou qiu",
        "🤹" to "za ji",
        
        // === 时间/符号类 ===
        "⏰" to "nao zhong",
        "🕐" to "shi zhong",
        "⌚" to "shou biao",
        "📅" to "ri li",
        "📆" to "ri li",
        "🗓" to "ri li",
        "⏳" to "sha lou",
        "⌛" to "sha lou",
        "🔥" to "huo",
        "💨" to "feng",
        
        // === 其他常见emoji ===
        "🏠" to "jia fang zi",
        "📍" to "ding wei",
        "🗺" to "di tu",
        "🧭" to "zhi nan zhen",
        "🔮" to "shui jing qiu",
        "🪄" to "mo fa bang",
        "🎭" to "xi ju",
        "🎨" to "hua jia",
        "🎬" to "chang ji ban",
        "📺" to "dian shi",
        "📻" to "shou yin ji",
        "🔊" to "yin liang",
        "📞" to "dian hua",
        "📧" to "you jian",
        "📨" to "xin jian",
        "📮" to "you tong",
        "📦" to "bao guo",
        "🛒" to "gou wu che",
        "🛍" to "gou wu dai",
        "💳" to "yin hang ka",
        "🪙" to "ying bi",
        "💴" to "ri yuan",
        "💵" to "mei yuan",
        "💶" to "ou yuan",
        "💷" to "ying bang",
    )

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
