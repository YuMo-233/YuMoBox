package com.example.yumoflatimagemanager.auth

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * OpenListRelayTokenEndpoint 测试：中继 URL 拼装与响应解析（成功 / 空令牌 / 错误文案 / 无 expires_in）。
 * 全部硬编码字面量，不联网。
 *
 * 用 Robolectric 是因为 [OpenListRelayTokenEndpoint.parseRelayResponse] 用到 org.json.JSONObject，
 * 默认 mockable android.jar 未实现，直接跑会抛 not-mocked RuntimeException。
 */
@RunWith(RobolectricTestRunner::class)
class OpenListRelayTokenEndpointTest {

    @Test
    fun buildRelayUrl_containsRefreshUiAndRelayParams() {
        val endpoint = OpenListRelayTokenEndpoint()
        val url = endpoint.buildRelayUrl("https://api.oplist.org/alicloud/renewapi", "rt_abc")

        assertThat(url).contains("refresh_ui=rt_abc")
        assertThat(url).contains("server_use=true")
        assertThat(url).contains("driver_txt=alicloud_qr")
    }

    @Test
    fun buildRelayUrl_urlEncodesRefreshToken() {
        val endpoint = OpenListRelayTokenEndpoint()
        val url = endpoint.buildRelayUrl("https://relay.example/renewapi", "a b+c")

        assertThat(url).contains("refresh_ui=a+b%2Bc")
    }

    @Test
    fun parseRelayResponse_success_returnsRotatedTokens() {
        val endpoint = OpenListRelayTokenEndpoint()
        val result = endpoint.parseRelayResponse(
            """{"refresh_token":"rt_new","access_token":"at_new","text":""}"""
        )

        assertThat(result).isInstanceOf(AliyunTokenEndpointResult.Success::class.java)
        val success = result as AliyunTokenEndpointResult.Success
        assertThat(success.accessToken).isEqualTo("at_new")
        assertThat(success.refreshToken).isEqualTo("rt_new")
        assertThat(success.expiresInSeconds).isEqualTo(2L * 60 * 60)
    }

    @Test
    fun parseRelayResponse_emptyAccessToken_isTransientFailure() {
        val endpoint = OpenListRelayTokenEndpoint()
        val result = endpoint.parseRelayResponse("""{"refresh_token":"rt_new","access_token":""}""")

        assertThat(result).isInstanceOf(AliyunTokenEndpointResult.TransientFailure::class.java)
        assertThat((result as AliyunTokenEndpointResult.TransientFailure).reason).contains("empty_token")
    }

    @Test
    fun parseRelayResponse_errorText_isTransientFailureWithReason() {
        val endpoint = OpenListRelayTokenEndpoint()
        val result = endpoint.parseRelayResponse(
            """{"refresh_token":"","access_token":"","text":"refresh token is invalid"}"""
        )

        assertThat(result).isInstanceOf(AliyunTokenEndpointResult.TransientFailure::class.java)
        assertThat((result as AliyunTokenEndpointResult.TransientFailure).reason)
            .contains("refresh token is invalid")
    }

    @Test
    fun parseRelayResponse_withExpiresIn_usesIt() {
        val endpoint = OpenListRelayTokenEndpoint()
        val result = endpoint.parseRelayResponse(
            """{"refresh_token":"rt","access_token":"at","expires_in":7200}"""
        )

        assertThat(result).isInstanceOf(AliyunTokenEndpointResult.Success::class.java)
        assertThat((result as AliyunTokenEndpointResult.Success).expiresInSeconds).isEqualTo(7200L)
    }
}
