package com.example.yumoflatimagemanager.update

import com.squareup.moshi.JsonClass
import java.util.Locale

/** 一条发行版（已归一化，UI 与缓存只认这个模型，不认 GitHub 原始 JSON）。 */
@JsonClass(generateAdapter = true)
data class ReleaseInfo(
    val version: String,
    val tag: String,
    val title: String,
    val notes: String,
    val publishedAt: String,
    val prerelease: Boolean,
    val htmlUrl: String,
    val apkUrl: String?,
    val apkName: String?,
    val apkSizeBytes: Long
)

/**
 * GitHub Release 正文是 Markdown（偶有内嵌 HTML）。更新页只做轻量渲染：
 * 去标签、解实体、标题/列表转换行与项目符号、去掉强调符号，不做完整 Markdown 引擎。
 */
object ReleaseNotes {
    private val TAG = Regex("<[^>]{0,512}>")
    private val LINK = Regex("\\[([^\\]]{1,200})\\]\\(([^)\\s]{1,500})\\)")
    private val BOLD = Regex("(\\*\\*|__)(.{1,400}?)(\\1)")
    private val BULLET = Regex("^\\s*[-*+]\\s+")
    private val HEADING = Regex("^\\s*#{1,6}\\s*")
    private val BLANK_RUN = Regex("\\n{3,}")

    fun toPlain(markdown: String?): String {
        if (markdown.isNullOrBlank()) return ""
        var s = decodeEntities(markdown)
        s = TAG.replace(s, "")
        s = LINK.replace(s, "$1（$2）")
        s = BOLD.replace(s, "$2")
        s = s.replace("\r\n", "\n").replace('\r', '\n')
        s = s.lines().joinToString("\n") { raw ->
            val line = raw.trimEnd()
            when {
                line.isBlank() -> ""
                HEADING.containsMatchIn(line) -> HEADING.replace(line, "")
                BULLET.containsMatchIn(line) -> "• " + BULLET.replace(line, "")
                else -> line
            }
        }
        s = BLANK_RUN.replace(s.trim(), "\n\n")
        return s
    }

    private fun decodeEntities(text: String): String = text
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
}

/** 把 tag 归一成可比较的版本号（去 v 前缀、补全三段）。 */
internal fun normalizeVersion(tag: String): String {
    val parsed = Version.parse(tag) ?: return tag.trim().removePrefix("v").removePrefix("V")
    val base = "${parsed.major}.${parsed.minor}.${parsed.patch}"
    return if (parsed.preRelease.isEmpty()) base else base + "-" + parsed.preRelease.joinToString(".")
}

internal fun String.lower(): String = lowercase(Locale.ROOT)
