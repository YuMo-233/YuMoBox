package com.example.yumoflatimagemanager.update

import android.content.Context
import android.content.SharedPreferences

/**
 * 更新检查的持久状态（SharedPreferences，键少、写入稀疏）：
 * - [dismissedVersion]：已被无视/关掉的最新版本号 → 同版本不再提示；
 * - [lastCheckAt]：上次成功检查时间（仅成功才更新，失败下次重试）；
 * - [lastKnownVersion]：上次看到的远端最新版本号（后台只拿这个，不拉详情）。
 */
class UpdateState(private val prefs: SharedPreferences) {

    var dismissedVersion: String?
        get() = prefs.getString(KEY_DISMISSED, null)
        set(value) {
            prefs.edit().putString(KEY_DISMISSED, value).apply()
        }

    var lastCheckAt: Long
        get() = prefs.getLong(KEY_LAST_CHECK, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_CHECK, value).apply()
        }

    var lastKnownVersion: String?
        get() = prefs.getString(KEY_LAST_VERSION, null)
        set(value) {
            prefs.edit().putString(KEY_LAST_VERSION, value).apply()
        }

    companion object {
        const val PREFS_NAME = "update_state"
        private const val KEY_DISMISSED = "dismissed_version"
        private const val KEY_LAST_CHECK = "last_check_at"
        private const val KEY_LAST_VERSION = "last_known_version"

        fun of(context: Context): UpdateState =
            UpdateState(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }
}
