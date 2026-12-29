package com.example.yumoflatimagemanager.auth

import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore

/**
 * provider → 授权源 注册表（Item 388）。
 *
 * [CloudTokenSource] 按账号 provider 从这里取源，实现「按 provider 分派到 [CloudAuthSource] 接口」：
 * OneDrive 走 [OneDriveAuthSource]（MSAL），阿里云盘走 [AliyunPanAuthSource]（网页版扫码直连）。
 * 换源不换账号身份：阿里云盘源内部再按候选端点轮换，上层只看到账号是否可用。
 */
class CloudAuthSourceRegistry(
    private val byProvider: Map<CloudProvider, CloudAuthSource>,
) {

    /** 按 provider 取源；无对应源返回 null。 */
    fun sourceFor(provider: CloudProvider): CloudAuthSource? = byProvider[provider]

    /** 全部已注册源（界面/诊断用）。 */
    fun all(): List<CloudAuthSource> = byProvider.values.toList()

    companion object {
        /** 用给定的库/会话 + 阿里云盘源构造注册表。 */
        fun from(
            openStore: () -> CloudStore,
            session: OneDriveAccountSession,
            aliyun: CloudAuthSource = AliyunPanAuthSource.Default,
        ): CloudAuthSourceRegistry = CloudAuthSourceRegistry(
            mapOf(
                CloudProvider.ONEDRIVE to OneDriveAuthSource(openStore, session),
                CloudProvider.ALIYUN to aliyun,
            )
        )

        /** 生产实例。 */
        val Default: CloudAuthSourceRegistry by lazy {
            from(
                openStore = { CloudStore(AppApplication.appContext) },
                session = MsalAuthManager,
            )
        }
    }
}