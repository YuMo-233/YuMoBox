package com.example.yumoflatimagemanager.data.cloud

import android.content.Context
import com.example.yumoflatimagemanager.auth.AliyunPanAuthSource
import java.security.MessageDigest

/**
 * 应用内阿里云盘网页登录 ↔ `cloud_accounts` 的联动（Item 388 第 4 步）。
 *
 * 阿里云盘网页登录只返回 refresh_token（存在 [com.example.yumoflatimagemanager.auth.AliyunTokenVault] 加密库），
 * 拿不到稳定的云端用户 id；应用内固定一个阿里云盘登录槽位，provider_account_id = [PROVIDER_ACCOUNT_ID]。
 * 幂等：同一槽位重复登录只刷新同一行，不新增；登出后再登录会把该行恢复成 ACTIVE。
 */
object AliyunAccountLinker {

    /** authRef：凭据在应用内阿里云盘令牌加密库，不存令牌本身。 */
    const val AUTH_REF = AliyunPanAuthSource.SOURCE_ID

    /** 应用内阿里云盘登录的固定云端身份（单槽位）。 */
    const val PROVIDER_ACCOUNT_ID = "aliyun_web"

    /** 账号展示名（拿不到邮箱/昵称时用服务商名）。 */
    const val DISPLAY_NAME = "阿里云盘"

    /** 登录成功：写 / 刷新一行 ACTIVE 的阿里云盘账号，返回行 id（写库失败返回 null）。 */
    fun onSignedIn(store: CloudStore, now: Long = System.currentTimeMillis()): String? {
        val existing = store.accountByProvider(CloudProvider.ALIYUN, PROVIDER_ACCOUNT_ID)
        if (existing != null) {
            store.updateAccountProfile(existing.id, DISPLAY_NAME, null)
            if (existing.status != CloudAccountStatus.ACTIVE) {
                store.updateAccountStatus(existing.id, CloudAccountStatus.ACTIVE)
            }
            return existing.id
        }
        val id = "al_" + shortHash(PROVIDER_ACCOUNT_ID)
        val inserted = store.insertAccount(
            CloudAccount(
                id = id,
                provider = CloudProvider.ALIYUN,
                providerAccountId = PROVIDER_ACCOUNT_ID,
                displayName = DISPLAY_NAME,
                authRef = AUTH_REF,
                status = CloudAccountStatus.ACTIVE,
                createdAt = now
            )
        )
        // 并发/残留情况下 insert 被忽略时回读已有行，别把成功登录报成失败。
        return if (inserted) id else store.accountByProvider(CloudProvider.ALIYUN, PROVIDER_ACCOUNT_ID)?.id
    }

    /** Android 侧薄封装：事件级开一个 [CloudStore] 并关闭。 */
    fun linkSignedIn(context: Context, now: Long = System.currentTimeMillis()): String? =
        withStore(context) { store -> onSignedIn(store, now) }

    private inline fun <T> withStore(context: Context, block: (CloudStore) -> T): T? =
        runCatching {
            val store = CloudStore(context)
            try {
                block(store)
            } finally {
                store.close()
            }
        }.onFailure { android.util.Log.w("AliyunAccountLinker", "账号联动写库失败: ${it.message}") }.getOrNull()

    private fun shortHash(text: String, length: Int = 12): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(length)
    }
}
