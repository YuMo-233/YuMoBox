package com.example.yumoflatimagemanager.data.cloud

import android.content.Context
import com.example.yumoflatimagemanager.AppApplication

/**
 * 云端资源 → 归属账号（cloud_accounts.id）的解析（Item 377 阶段 2b）。
 *
 * 解析顺序：
 * 1. 资源自身的归属记录（cloud_images.account_id / album_landings.account_id）；
 * 2. 服务商默认账号（单账号旧档兜底 —— 迁移后的旧相册能继续用唯一那个账号）；
 * 3. null（无可用账号）。
 *
 * 注意：会查库，务必在 IO 线程调用（取令牌链路本身就在 IO 上）。
 */
object CloudAccountRouting {

    /** 按云端 remoteId 反查归属账号（先 cloud_images，其次默认账号兜底）。 */
    fun accountIdForRemoteId(
        remoteId: String?,
        context: Context = AppApplication.appContext
    ): String? = withStore(context) { store ->
        remoteId?.takeIf { it.isNotBlank() }?.let { store.accountIdOfCloudImage(it) }
            ?: defaultAccountId(store)
    }

    /** 按相册归属（命名字段 / 云端目录 id）查账号，落不到落点表时回退默认账号。 */
    fun accountIdForAlbum(
        albumName: String?,
        driveId: String? = null,
        context: Context = AppApplication.appContext
    ): String? = withStore(context) { store ->
        driveId?.takeIf { it.isNotBlank() }?.let { store.primaryAccountIdOfAlbumDrive(it) }
            ?: albumName?.takeIf { it.isNotBlank() }?.let { store.primaryAccountIdOfAlbumName(it) }
            ?: defaultAccountId(store)
    }

    /** 账号行 id → 服务商；查不到返回 null。 */
    fun providerOf(accountId: String?, context: Context = AppApplication.appContext): CloudProvider? {
        if (accountId.isNullOrBlank()) return null
        return withStore(context) { store -> store.accountById(accountId)?.provider }
    }

    /** 服务商默认账号（优先 ACTIVE，其次最早创建；REMOVED 不返回）。 */
    fun defaultOneDriveAccountId(context: Context = AppApplication.appContext): String? =
        withStore(context) { defaultAccountId(it) }

    /** 配置同步唯一绑定的主账号（ADR 0060 D2/D3）；没设主账号返回 null。 */
    fun primaryOneDriveAccountId(context: Context = AppApplication.appContext): String? =
        withStore(context) { store ->
            store.primaryAccount()?.takeIf { it.status != CloudAccountStatus.REMOVED }?.id
        }

    /** 当前所有 ACTIVE 的 OneDrive 账号（后台任务按账号逐条跑）。 */
    fun activeOneDriveAccountIds(context: Context = AppApplication.appContext): List<String> =
        withStore(context) { store -> store.activeAccounts(CloudProvider.ONEDRIVE).map { it.id } } ?: emptyList()

    /** 账号行 id → 云端身份 homeAccountId（cloud_accounts.provider_account_id）。 */
    fun homeAccountIdOf(accountId: String?, context: Context = AppApplication.appContext): String? {
        if (accountId.isNullOrBlank()) return null
        return withStore(context) { store ->
            store.accountById(accountId)?.providerAccountId?.takeIf { it.isNotBlank() }
        }
    }

    private fun defaultAccountId(store: CloudStore): String? =
        store.defaultAccount(CloudProvider.ONEDRIVE)
            ?.takeIf { it.status != CloudAccountStatus.REMOVED }
            ?.id

    private inline fun <T> withStore(context: Context, block: (CloudStore) -> T): T? = runCatching {
        val store = CloudStore(context)
        try {
            block(store)
        } finally {
            runCatching { store.close() }
        }
    }.getOrNull()
}
