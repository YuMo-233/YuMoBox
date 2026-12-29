package com.example.yumoflatimagemanager.data.cloud

/**
 * 云盘服务商（ADR 0057 D2）：存储池按 provider 维度组成，不跨 provider 组成池。
 * 落库值为 [wire]（TEXT，`ONEDRIVE` / `ALIYUN`）。
 */
enum class CloudProvider(val wire: String) {
    ONEDRIVE("ONEDRIVE"),
    ALIYUN("ALIYUN");

    companion object {
        fun parse(raw: String?): CloudProvider? =
            entries.firstOrNull { it.wire.equals(raw, ignoreCase = true) }
    }
}

/**
 * 云端身份（ADR 0057）：从裸 `remoteId` 升级为「服务商 + 账号 + 远端 id」三元组。
 * 同一 `remoteId` 在不同账号/服务商下可能撞车，所以账号必须进键。
 *
 * @param accountId 本地稳定账号 id（[CloudAccount.id]，如 `od_default` / `ali_xxx`）
 * @param remoteId 云端文件/目录 id（OneDrive driveItem.id / 阿里云盘 file_id）
 */
data class CloudRef(
    val provider: CloudProvider,
    val accountId: String,
    val remoteId: String
)
