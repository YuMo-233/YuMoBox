package com.example.yumoflatimagemanager.update

/**
 * 语义化版本（SemVer 2.0）解析与比较。全应用唯一的版本比较入口。
 *
 * 不许用字符串比较版本："1.10.0" 必须大于 "1.9.9"；预发布（1.0.0-beta）
 * 优先级低于同号的正式版；预发布内部按数字/字母标识排序（数字标识优先级更低）。
 * 解析失败返回 0（视为不更新），宁可漏报也不误报。
 */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<String> = emptyList()
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        major.compareTo(other.major).takeIf { it != 0 }?.let { return it }
        minor.compareTo(other.minor).takeIf { it != 0 }?.let { return it }
        patch.compareTo(other.patch).takeIf { it != 0 }?.let { return it }
        if (preRelease.isEmpty() && other.preRelease.isEmpty()) return 0
        if (preRelease.isEmpty()) return 1 // 正式版高于同号预发布
        if (other.preRelease.isEmpty()) return -1
        val n = minOf(preRelease.size, other.preRelease.size)
        for (i in 0 until n) {
            val a = preRelease[i]
            val b = other.preRelease[i]
            val ai = a.toIntOrNull()
            val bi = b.toIntOrNull()
            val cmp = when {
                ai != null && bi != null -> ai.compareTo(bi)
                ai != null -> -1 // 数字标识优先级低于字母标识
                bi != null -> 1
                else -> a.compareTo(b)
            }
            if (cmp != 0) return cmp
        }
        return preRelease.size.compareTo(other.preRelease.size)
    }
}

object Version {
    private val PATTERN = Regex(
        "^[vV]?(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$"
    )

    /** 解析失败返回 null。容忍 v 前缀、缺省段（1.2 → 1.2.0）与 +build 元数据。 */
    fun parse(raw: String): SemVer? {
        val m = PATTERN.matchEntire(raw.trim()) ?: return null
        return SemVer(
            major = m.groupValues[1].toIntOrNull() ?: return null,
            minor = m.groupValues[2].toIntOrNull() ?: 0,
            patch = m.groupValues[3].toIntOrNull() ?: 0,
            preRelease = m.groupValues[4].split('.').filter { it.isNotEmpty() }
        )
    }

    /** 任一侧无法解析时视为相等（返回 0），调用方据此降级为「不提示」。 */
    fun compare(a: String, b: String): Int {
        val pa = parse(a) ?: return 0
        val pb = parse(b) ?: return 0
        return pa.compareTo(pb)
    }

    fun isNewer(candidate: String, current: String): Boolean = compare(candidate, current) > 0
}
