package com.example.yumoflatimagemanager.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * 固定状态色 + 语义色 token。
 *
 * - 第一组（Success/Active/Warning/Gold/Danger/Destructive/PrivateBadge/Placeholder）：
 *   固定状态色，**不随预设 / 明暗变化**。M3 没有 success / warning / info 槽；这些色表达的是
 *   「功能状态」（迁移完成、已激活、待迁移、重复闪红），主题化会让「成功」在不同预设下变色，
 *   违背可辨识性。色值 = 改造前各处的现值，**禁止在此顺手调色**。
 * - 第二组（GoldInk/GreenInk/RedInk/AccentInk/SelectedFill/ExcludedFill/ChipOutline/CountInk 及
 *   深色亮版）：语义色 token（skill C2/D6）：浅底上承载信息的前景一律用同色相压深的 ink。
 *   值为 YuMoBox 实测 WCAG 2.1 AA 合规集（浅底 #FAF5FF / 白底），不照搬 worldbox 三套基线 hex。
 *   深色主题使用亮版（同色相提高明度）。
 */
object StatusColors {
    // —— 固定状态色（功能状态，不主题化）——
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

    // —— 语义 ink（浅底正文/图标 ≥ 4.5:1）——
    val GoldInk = Color(0xFF7A6000)      // 金：图片计数 (n) — 5.59:1 on #FAF5FF
    val GreenInk = Color(0xFF1B7E3A)     // 绿：已激活 ✓ — 5.13:1 on 白
    val RedInk = Color(0xFFC62828)       // 红：已排除 ✕ / 删除 — 5.24:1
    val AccentInk = Color(0xFF6C3483)    // 强调文字 / 选中 chip 文字 — 6.63~7.97:1

    // —— 浅底容器 ——
    val SelectedFill = Color(0xFFEADDFF) // 选中 chip 填充（secondary-container）
    val ExcludedFill = Color(0xFFFFE3E8) // 排除 chip 填充（低饱和红）
    val ChipOutline = Color(0xFFC3B1E1)  // 未选中 chip 1px 描边
    val CountInk = Color(0xFF636E72)     // 计数/辅助文字（≥ 4.6:1）

    // —— 深色主题亮版 ——
    val GoldOnDark = Color(0xFFFFC107)   // 11.21:1 on #12151C
    val GreenOnDark = Color(0xFF22C55E)
    val RedOnDark = Color(0xFFFF6B6B)    // 5.26:1 on #222936
    val AccentOnDark = Color(0xFF9B59B6)
}
