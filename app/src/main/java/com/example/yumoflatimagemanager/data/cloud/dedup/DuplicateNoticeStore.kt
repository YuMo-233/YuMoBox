package com.example.yumoflatimagemanager.data.cloud.dedup

import android.content.Context
import com.example.yumoflatimagemanager.data.PreferencesManager

/**
 * Item 406 阶段 B：重复提示的「一次性已提示」标记（PreferencesManager 的 KEY_ 布尔）。
 * 只存标记，绝不存重复内容本身（本地副本敏感，D9）。
 */
object DuplicateNoticeStore {

    private const val KEY_DEDUP_HINT_SHOWN = "cloud_duplicate_hint_shown"

    /** 是否已经弹过首次提示（弹过即永不主动再弹）。 */
    fun isHintShown(context: Context): Boolean =
        runCatching {
            PreferencesManager.getInstance(context).getBoolean(KEY_DEDUP_HINT_SHOWN, false)
        }.getOrDefault(false)

    /** 标记首次提示已弹（只在真正弹出时调用）。 */
    fun markHintShown(context: Context) {
        runCatching {
            PreferencesManager.getInstance(context).putBoolean(KEY_DEDUP_HINT_SHOWN, true)
        }
    }
}
