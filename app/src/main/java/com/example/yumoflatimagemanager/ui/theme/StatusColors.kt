package com.example.yumoflatimagemanager.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * 固定状态色：**不随预设 / 明暗变化**。
 *
 * 为什么不用 M3 语义槽：M3 没有 success / warning / info 槽；这些色表达的是
 * 「功能状态」（迁移完成、已激活、待迁移、重复闪红），主题化会让「成功」在不同预设下
 * 变色，违背可辨识性。
 *
 * 色值 = 改造前各处的现值，**禁止在此顺手调色**（本轮只收口、不重设计）。
 */
object StatusColors {
    /** 迁移完成 / 操作成功 / 新增闪绿 */
    val Success = Color(0xFF4CAF50)

    /** 标签已激活 */
    val Active = Color(0xFF22C55E)

    /** 待迁移 / 移除引用底 */
    val Warning = Color(0xFFFFA000)

    /** 直接图片数括号 */
    val Gold = Color(0xFFFFC107)

    /** 已排除 / 失败 / 重复闪红 */
    val Danger = Color(0xFFF44336)

    /** 滑动删除底 */
    val Destructive = Color(0xFFFF5252)

    /** 「私」角标 */
    val PrivateBadge = Color(0xFFFF6B6B)

    /** 虚线占位 */
    val Placeholder = Color(0xFF9E9E9E)
}
