package com.example.yumoflatimagemanager.data.cloud

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController
import com.example.yumoflatimagemanager.auth.CapturedAliyunTokens
import com.example.yumoflatimagemanager.ui.cloud.AliyunLoginFlow
import kotlinx.coroutines.runBlocking
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 阿里云盘网页登录 ↔ cloud_accounts 联动（Item 388 第 4 步）：首次写入、重复登录幂等、
 * 已登出恢复 ACTIVE，以及「拿到 refresh_token 后写账号行」的串接。内存库，不碰真设备文件。
 */
@RunWith(RobolectricTestRunner::class)
class AliyunAccountLinkerTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var store: CloudStore

    @Before
    fun setUp() {
        store = CloudStore(context, null)
    }

    @After
    fun tearDown() {
        store.close()
    }

    @Test
    fun `首次登录写入一行 ACTIVE 阿里云盘账号`() {
        val id = AliyunAccountLinker.onSignedIn(store, now = 1234L)
        assertThat(id).isNotNull()
        val row = store.accountById(id!!)
        assertThat(row).isNotNull()
        assertThat(row!!.provider).isEqualTo(CloudProvider.ALIYUN)
        assertThat(row.providerAccountId).isEqualTo(AliyunAccountLinker.PROVIDER_ACCOUNT_ID)
        assertThat(row.displayName).isEqualTo(AliyunAccountLinker.DISPLAY_NAME)
        assertThat(row.authRef).isEqualTo(AliyunAccountLinker.AUTH_REF)
        assertThat(row.status).isEqualTo(CloudAccountStatus.ACTIVE)
        assertThat(row.createdAt).isEqualTo(1234L)
        assertThat(store.accounts()).hasSize(1)
    }

    @Test
    fun `重复登录幂等只刷新同一行`() {
        val first = AliyunAccountLinker.onSignedIn(store, now = 1000L)
        val second = AliyunAccountLinker.onSignedIn(store, now = 2000L)
        assertThat(second).isEqualTo(first)
        assertThat(store.accounts()).hasSize(1)
    }

    @Test
    fun `已登出的账号再次登录恢复 ACTIVE`() {
        val id = AliyunAccountLinker.onSignedIn(store)!!
        store.updateAccountStatus(id, CloudAccountStatus.REMOVED)
        val again = AliyunAccountLinker.onSignedIn(store)
        assertThat(again).isEqualTo(id)
        assertThat(store.accountById(id)?.status).isEqualTo(CloudAccountStatus.ACTIVE)
        assertThat(store.accounts()).hasSize(1)
    }

    @Test
    fun `系统浏览器回跳拿到 refresh_token 后写账号行`() = runBlocking {
        val states = mutableListOf<AliyunWebLoginController.LoginState>()
        val linked = mutableListOf<String>()
        val flow = AliyunLoginFlow(
            persistAccount = { AliyunAccountLinker.onSignedIn(store) },
            onStateChanged = { states += it },
            onAccountLinked = { linked += it },
            codeExchange = { _, _ ->
                CapturedAliyunTokens(
                    refreshToken = "rt_code",
                    accessToken = "at_code",
                    expiresInSeconds = 7200L,
                )
            },
        )
        flow.confirmRisk { }

        flow.onRedirect("aliyunlogin://oauth/callback?code=code_from_browser")

        val row = store.accountByProvider(CloudProvider.ALIYUN, AliyunAccountLinker.PROVIDER_ACCOUNT_ID)
        assertThat(row).isNotNull()
        assertThat(row!!.status).isEqualTo(CloudAccountStatus.ACTIVE)
        assertThat(linked).containsExactly(row.id)
        assertThat(states.last()).isEqualTo(AliyunWebLoginController.LoginState.TokenCaptured)
    }
}
