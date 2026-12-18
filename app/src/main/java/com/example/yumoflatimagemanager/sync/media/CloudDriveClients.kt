package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.cloud.CloudProvider

/** 按 [CloudProvider] 选具体云盘客户端（阶段 4a：仅分发，不改任何调用点）。 */
object CloudDriveClients {
    fun forProvider(
        provider: CloudProvider,
        accountId: String,
        tokenSource: CloudDriveTokenSource = DefaultCloudDriveTokenSource
    ): CloudDriveClient = when (provider) {
        CloudProvider.ONEDRIVE -> OneDriveCloudDriveClient(accountId, tokenSource)
        CloudProvider.ALIYUN -> AliyunCloudDriveClient(accountId = accountId, tokenSource = tokenSource)
    }
}
