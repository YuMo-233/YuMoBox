package com.example.yumoflatimagemanager.utils

/**
 * 自然排序比较器：将字符串分段（数字段/文字段）逐段比较。
 * 数字段按数值大小比较，文字段按字典序（忽略大小写）比较。
 *
 * 例如：A1 < A2 < A10 < A11
 */
fun naturalCompare(s1: String, s2: String): Int {
    var i1 = 0
    var i2 = 0

    while (i1 < s1.length && i2 < s2.length) {
        val c1 = s1[i1]
        val c2 = s2[i2]

        val isDigit1 = c1.isDigit()
        val isDigit2 = c2.isDigit()

        return when {
            isDigit1 && isDigit2 -> {
                val end1 = findNumberEnd(s1, i1)
                val end2 = findNumberEnd(s2, i2)

                val numStr1 = s1.substring(i1, end1)
                val numStr2 = s2.substring(i2, end2)

                val len1 = numStr1.length
                val len2 = numStr2.length

                val lenCompare = len1.compareTo(len2)
                if (lenCompare != 0) {
                    return lenCompare
                }

                val numCompare = numStr1.compareTo(numStr2)
                if (numCompare != 0) {
                    return numCompare
                }

                i1 = end1
                i2 = end2
                continue
            }
            !isDigit1 && !isDigit2 -> {
                if (c1.lowercaseChar() != c2.lowercaseChar()) {
                    return c1.lowercaseChar().compareTo(c2.lowercaseChar())
                }
                i1++
                i2++
                continue
            }
            isDigit1 -> return 1
            else -> return -1
        }
    }

    return (s1.length - i1).compareTo(s2.length - i2)
}

private fun findNumberEnd(s: String, start: Int): Int {
    var i = start
    while (i < s.length && s[i].isDigit()) {
        i++
    }
    return i
}
