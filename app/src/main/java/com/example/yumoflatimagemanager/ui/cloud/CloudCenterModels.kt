package com.example.yumoflatimagemanager.ui.cloud

import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import java.util.Locale

/**
 * 云盘中心与云盘选择列表共用的纯展示模型（ADR 0057 阶段 3 · 方案 A）。
 *
 * 纯函数 / 不可变数据，不依赖 Compose 与 Android 框架，便于单测直接断言：
 * 账号状态文案、剩余空间、进度条比例、按服务商分组、私密相册推荐 OneDrive、
 * 空间不足 / 不可选置灰原因。
 */

const val CLOUD_ADD_ONEDRIVE_LABEL = "添加 OneDrive 账号"
const val CLOUD_ADD_ALIYUN_LABEL = "通过 OpenList 访问阿里云盘"
const val CLOUD_CENTER_EMPTY_TITLE = "还没有接入云盘账号"
const val CLOUD_CENTER_EMPTY_NOTE = "OneDrive 云相册可在主页查看。OpenList 的照片和视频请从下方入口浏览或手动备份。"
const val CLOUD_PICK_DISABLED_SPACE = "剩余空间不足"
/** 私密相册接入页的隐私风险提示（ADR 0057 D5）：接入页与后续迁移确认弹窗两处共用同一句。 */
const val CLOUD_PRIVACY_HINT = "私密相册推荐用 OneDrive：阿里云盘会做云端内容检测，存在封号风险。"

/** 云盘账号展示态（云盘中心账号卡与选择列表共用同一份数据）。 */
data class CloudAccountUi(
    val id: String,
    val provider: CloudProvider,
    val providerLabel: String,
    val displayName: String,
    val accountLabel: String,
    val quotaBytes: Long?,
    val usedBytes: Long?,
    val status: CloudAccountStatus,
    /** 是否配置同步唯一绑定的主账号（ADR 0060 D3）。 */
    val isPrimary: Boolean = false,
) {
    val statusLabel: String get() = cloudAccountStatusLabel(status)
    val remainingBytes: Long? get() = remainingBytesOf(quotaBytes, usedBytes)
    val remainingLabel: String get() = remainingSpaceLabel(quotaBytes, usedBytes)
    val usedFraction: Float get() = usedFractionOf(quotaBytes, usedBytes)
}

fun cloudProviderLabel(provider: CloudProvider): String = when (provider) {
    CloudProvider.ONEDRIVE -> "OneDrive"
    CloudProvider.ALIYUN -> "阿里云盘"
}

/** 状态文案：ACTIVE 已连接 / NEEDS_REAUTH 需重新授权 / REMOVED 已登出。 */
fun cloudAccountStatusLabel(status: CloudAccountStatus): String = when (status) {
    CloudAccountStatus.ACTIVE -> "已连接"
    CloudAccountStatus.NEEDS_REAUTH -> "需重新授权"
    CloudAccountStatus.REMOVED -> "已登出"
}

fun remainingBytesOf(quotaBytes: Long?, usedBytes: Long?): Long? {
    if (quotaBytes == null || quotaBytes <= 0L) return null
    return (quotaBytes - (usedBytes ?: 0L)).coerceAtLeast(0L)
}

fun usedFractionOf(quotaBytes: Long?, usedBytes: Long?): Float {
    if (quotaBytes == null || quotaBytes <= 0L) return 0f
    return ((usedBytes ?: 0L).toFloat() / quotaBytes.toFloat()).coerceIn(0f, 1f)
}

fun formatCloudSize(bytes: Long): String {
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 0.1) {
        String.format(Locale.US, "%.1f GB", gb)
    } else {
        String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))
    }
}

fun remainingSpaceLabel(quotaBytes: Long?, usedBytes: Long?): String {
    val remaining = remainingBytesOf(quotaBytes, usedBytes) ?: return "剩余空间未知"
    return "剩余 " + formatCloudSize(remaining)
}

/** [CloudAccount] → 展示态（displayName 缺省回落到邮箱 / 服务商名）。 */
fun cloudAccountUi(account: CloudAccount): CloudAccountUi {
    val providerLabel = cloudProviderLabel(account.provider)
    val email = account.emailOrPhone.orEmpty()
    val fallbackName = email.ifBlank { providerLabel }
    return CloudAccountUi(
        id = account.id,
        provider = account.provider,
        providerLabel = providerLabel,
        displayName = account.displayName.ifBlank { fallbackName },
        accountLabel = email.ifBlank { account.providerAccountId },
        quotaBytes = account.quotaBytes,
        usedBytes = account.usedBytes,
        status = account.status,
        isPrimary = account.isPrimary,
    )
}

/** 云盘中心按服务商分组（空组也保留，用于承载「添加账号」入口）。 */
data class CloudProviderGroup(
    val provider: CloudProvider,
    val providerLabel: String,
    val accounts: List<CloudAccountUi>,
)

fun cloudProviderGroups(accounts: List<CloudAccountUi>): List<CloudProviderGroup> =
    CloudProvider.entries.map { provider ->
        CloudProviderGroup(
            provider = provider,
            providerLabel = cloudProviderLabel(provider),
            accounts = accounts.filter { it.provider == provider },
        )
    }

/**
 * 按服务商分池的容量池（ADR 0060 D5/D6）：OneDrive 一块、阿里云盘一块，
 * 各自算各自的剩余空间，不跨服务商求和。
 * [remainingBytes] 只汇总有配额数据的 ACTIVE 账号；null = 剩余空间未知。
 */
data class CloudProviderPool(
    val provider: CloudProvider,
    val providerLabel: String,
    val accountCount: Int,
    val remainingBytes: Long?,
) {
    val remainingLabel: String get() =
        remainingBytes?.let { "剩余 " + formatCloudSize(it) } ?: "剩余空间未知"
}

/** 汇总单个服务商的容量池：账号数含该服务商全部账号；剩余空间只算有配额数据的 ACTIVE 账号。 */
fun cloudProviderPool(provider: CloudProvider, accounts: List<CloudAccountUi>): CloudProviderPool {
    val own = accounts.filter { it.provider == provider }
    val known = own
        .filter { it.status == CloudAccountStatus.ACTIVE }
        .mapNotNull { it.remainingBytes }
    return CloudProviderPool(
        provider = provider,
        providerLabel = cloudProviderLabel(provider),
        accountCount = own.size,
        remainingBytes = if (known.isEmpty()) null else known.sum(),
    )
}

/** 全部服务商的容量池（按 [CloudProvider] 声明顺序）。 */
fun cloudProviderPools(accounts: List<CloudAccountUi>): List<CloudProviderPool> =
    CloudProvider.entries.map { cloudProviderPool(it, accounts) }

/** 云盘选择列表的一行：服务商 + 账号名 + 剩余空间 + 可选 / 置灰原因 / 推荐。 */
data class CloudPickItem(
    val accountId: String,
    val provider: CloudProvider,
    val providerLabel: String,
    val displayName: String,
    val accountLabel: String,
    val remainingLabel: String,
    val enabled: Boolean,
    val disabledReason: String?,
    val recommended: Boolean,
)

/**
 * 云盘选择列表（ADR 0057 P3：接入 / 迁移 / 管理页共用）。
 *
* - 私密相册：OneDrive 卡排最前并标「推荐」（隐私提示见 [cloudPickHint]）；
* - 非 ACTIVE（需重新授权 / 已登出）→ 置灰并写明原因；
 * - [requiredBytes] 超过该账号剩余空间 → 置灰「剩余空间不足」。
 */
fun buildCloudPickItems(
    accounts: List<CloudAccountUi>,
    privateAlbum: Boolean,
    requiredBytes: Long? = null,
): List<CloudPickItem> {
    val ordered = if (privateAlbum) {
        accounts.sortedBy { if (it.provider == CloudProvider.ONEDRIVE) 0 else 1 }
    } else {
        accounts
    }
    return ordered.map { account ->
        val remaining = account.remainingBytes
        val reason: String? = when {
            account.status != CloudAccountStatus.ACTIVE -> account.statusLabel
            requiredBytes != null && remaining != null && remaining < requiredBytes -> CLOUD_PICK_DISABLED_SPACE
            else -> null
        }
        CloudPickItem(
            accountId = account.id,
            provider = account.provider,
            providerLabel = account.providerLabel,
            displayName = account.displayName,
            accountLabel = account.accountLabel,
            remainingLabel = account.remainingLabel,
            enabled = reason == null,
            disabledReason = reason,
            recommended = privateAlbum && account.provider == CloudProvider.ONEDRIVE && reason == null,
        )
    }
}

/** 私密相册场景的隐私提示；非私密相册不提示。 */
fun cloudPickHint(privateAlbum: Boolean): String? = if (privateAlbum) CLOUD_PRIVACY_HINT else null
