package com.example.yumoflatimagemanager.update

/**
 * 提示节流策略：什么时候允许为某个远端版本弹一次「有新版本」提示条。
 *
 * 三条同时满足才弹：
 * 1. 候选版本号能解析、且严格高于当前版本（[Version.isNewer]）；
 * 2. 候选版本号严格高于已提示过的版本（[UpdateState.dismissedVersion]）——
 *    同一版本弹过一次（无视/关掉/点进更新页都算）就再也不弹；
 * 3. 当前版本不比候选新（已更新到更高版本时不弹）。
 *
 * 纯函数，不碰 IO：重试/节流的判定逻辑只有这一处，方便变异测试盯着。
 */
object UpdateNoticePolicy {

    fun shouldNotify(candidateVersion: String, currentVersion: String, dismissedVersion: String?): Boolean {
        if (!Version.isNewer(candidateVersion, currentVersion)) return false
        if (dismissedVersion.isNullOrBlank()) return true
        return Version.isNewer(candidateVersion, dismissedVersion)
    }
}
