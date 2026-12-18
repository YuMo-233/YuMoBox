package com.example.yumoflatimagemanager.ui.cloud

import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider

/**
 * 接入云盘前的账号判定结果（ADR 0057 D5/D15）：按动作发起那一刻的账号列表算一次，
 * 不引入全局「当前云盘」状态。
 */
sealed interface CloudAttachDecision {
    /** 可用账号 = 0：提示去云盘中心接入 / 重新授权。 */
    data object NeedCloudAccount : CloudAttachDecision
    /** 可用账号 = 1：自动选中，不弹选择器。 */
    data class AutoSelected(val accountId: String, val privacyHint: String?) : CloudAttachDecision
    /** 可用账号 >= 2：弹云盘选择器。 */
    data class PickAccount(val items: List<CloudPickItem>, val hint: String?) : CloudAttachDecision
}

/** 可用账号：状态必须为 ACTIVE（NEEDS_REAUTH / REMOVED 不参与选择）。 */
fun usableCloudAccounts(accounts: List<CloudAccountUi>): List<CloudAccountUi> =
    accounts.filter { it.status == CloudAccountStatus.ACTIVE }

/**
 * 接入云盘时按可用账号数决定走向：
 * - 0 个 → [CloudAttachDecision.NeedCloudAccount]
 * - 1 个 → [CloudAttachDecision.AutoSelected]（私密相册 + 阿里云盘仍带风险提示，不能省）
 * - >=2 个 → [CloudAttachDecision.PickAccount]（私密相册 OneDrive 置顶推荐 + 隐私提示）
 */
fun cloudAttachDecision(accounts: List<CloudAccountUi>, privateAlbum: Boolean): CloudAttachDecision {
    val usable = usableCloudAccounts(accounts)
    return when {
        usable.isEmpty() -> CloudAttachDecision.NeedCloudAccount
        usable.size == 1 -> {
            val only = usable.single()
            CloudAttachDecision.AutoSelected(
                accountId = only.id,
                privacyHint = cloudPickRiskHint(only.provider, privateAlbum),
            )
        }
        else -> CloudAttachDecision.PickAccount(
            items = buildCloudPickItems(usable, privateAlbum),
            hint = cloudPickHint(privateAlbum),
        )
    }
}

/** 私密相册 + 阿里云盘 → 风险提示文案；其余组合 null。 */
fun cloudPickRiskHint(provider: CloudProvider, privateAlbum: Boolean): String? =
    if (privateAlbum && provider == CloudProvider.ALIYUN) CLOUD_PRIVACY_HINT else null
