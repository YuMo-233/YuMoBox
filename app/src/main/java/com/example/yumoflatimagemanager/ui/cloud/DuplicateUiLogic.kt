package com.example.yumoflatimagemanager.ui.cloud

import com.example.yumoflatimagemanager.data.cloud.dedup.DuplicateConfidence
import com.example.yumoflatimagemanager.data.cloud.dedup.DuplicateMember

/**
 * Item 406 阶段 B：去重提示 / 删除确认的纯逻辑（不碰 UI、不碰存储）。
 *
 * - 首次提示弹一次：有建议且没弹过才弹；
 * - 删除确认 D9：CONFIRMED 才给「都删」，默认「只删这一份」；HINT / SUSPECT 不给「都删」；
 * - 文案：只提示不自动删。
 */
object DuplicateUiLogic {

    /** 有重复建议且未提示过 → 该弹首次提示。 */
    fun shouldShowFirstHint(hasSuggestions: Boolean, alreadyShown: Boolean): Boolean =
        hasSuggestions && !alreadyShown

    /** 删除动作选项（D9）：CONFIRMED 才有两份删；其余只给「只删这一份」。 */
    fun deleteScopeOptions(confidence: DuplicateConfidence?): List<DuplicateDeleteChoice> =
        if (confidence == DuplicateConfidence.CONFIRMED) {
            listOf(DuplicateDeleteChoice.ONLY_THIS, DuplicateDeleteChoice.BOTH)
        } else {
            listOf(DuplicateDeleteChoice.ONLY_THIS)
        }

    /** 删除确认默认动作（D9）：只删这一份。 */
    fun defaultDeleteChoice(): DuplicateDeleteChoice = DuplicateDeleteChoice.ONLY_THIS

    /** 首次提示文案：N 组重复，只提示不自动删。 */
    fun firstHintMessage(groupCount: Int): String =
        "发现 " + groupCount + " 组重复，只提示不自动删除"

    /** 重复份说明：另一份在 <相册/账号>。 */
    fun partnerText(member: DuplicateMember, all: List<DuplicateMember>): String? {
        val partner = all.firstOrNull {
            it.albumId != member.albumId || it.accountId != member.accountId
        } ?: return null
        val place = partner.albumName.ifBlank { partner.accountId }
        return "另一份在 " + place
    }

    /** 角标数量：建议组数。 */
    fun badgeCount(suggestions: List<*>): Int = suggestions.size
}

/** 删除确认里可选的动作（D9）。 */
enum class DuplicateDeleteChoice {
    ONLY_THIS,
    BOTH,
}
