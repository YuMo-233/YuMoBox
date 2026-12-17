package com.example.yumoflatimagemanager.auth

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 静默刷新失败的分类（Item 377 阶段 2a）。
 * 只有「必须重新交互授权」的错误码才把账号标成 NEEDS_REAUTH；网络/服务端临时故障不能把用户踢成要重新登录。
 */
class MsalTokenFailureClassifyTest {

    @Test
    fun `凭据失效类错误码判为需重新授权`() {
        assertThat(MsalAuthManager.isReauthRequired("invalid_grant")).isTrue()
        assertThat(MsalAuthManager.isReauthRequired("interaction_required")).isTrue()
        assertThat(MsalAuthManager.isReauthRequired("consent_required")).isTrue()
        assertThat(MsalAuthManager.isReauthRequired("login_required")).isTrue()
        assertThat(MsalAuthManager.isReauthRequired("no_account_found")).isTrue()
        assertThat(MsalAuthManager.isReauthRequired("no_tokens_found")).isTrue()
    }

    @Test
    fun `临时故障不判为需重新授权`() {
        assertThat(MsalAuthManager.isReauthRequired("temporarily_unavailable")).isFalse()
        assertThat(MsalAuthManager.isReauthRequired("network_error")).isFalse()
        assertThat(MsalAuthManager.isReauthRequired("service_not_available")).isFalse()
        assertThat(MsalAuthManager.isReauthRequired("timeout")).isFalse()
        assertThat(MsalAuthManager.isReauthRequired(null)).isFalse()
        assertThat(MsalAuthManager.isReauthRequired("  ")).isFalse()
    }

    @Test
    fun `错误码大小写与空白不影响判定`() {
        assertThat(MsalAuthManager.isReauthRequired("  INVALID_GRANT ")).isTrue()
        assertThat(MsalAuthManager.isReauthRequired("Interaction_Required")).isTrue()
    }
}
