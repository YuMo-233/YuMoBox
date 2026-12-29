package com.example.yumoflatimagemanager.auth

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * AliyunWebTokenEndpoint 测试：网页端点请求体拼装与响应解析（成功 / 空令牌 / 错误码 / expires_in）。
 * 全部硬编码字面量，不联网。
 *
 * 用 Robolectric 是因为 [AliyunWebTokenEndpoint.parseResponse] 用到 org.json.JSONObject，
 * 默认 mockable android.jar 未实现，直接跑会抛 not-mocked RuntimeException。
 */
@RunWith(RobolectricTestRunner::class)
class AliyunWebTokenEndpointTest {

    @Test
    fun buildPayload_containsClientIdGrantTypeAndRefreshToken() {
        val endpoint = AliyunWebTokenEndpoint()
        val body = endpoint.buildPayload("rt_abc")

        assertThat(body).contains("\"client_id\":\"25dzX3vbYqktVxyX\"")
        assertThat(body).contains("\"grant_type\":\"refresh_token\"")
        assertThat(body).contains("\"refresh_token\":\"rt_abc\"")
    }

    @Test
    fun parseResponse_success_returnsRotatedTokens() {
        val endpoint = AliyunWebTokenEndpoint()
        val result = endpoint.parseResponse(
            200,
            """{"access_token":"at_new","refresh_token":"rt_new","expires_in":7200}"""
        )

        assertThat(result).isInstanceOf(AliyunTokenEndpointResult.Success::class.java)
        val success = result as AliyunTokenEndpointResult.Success
        assertThat(success.accessToken).isEqualTo("at_new")
        assertThat(success.refreshToken).isEqualTo("rt_new")
        assertThat(success.expiresInSeconds).isEqualTo(7200L)
    }

    @Test
    fun parseResponse_emptyAccessToken_isTransientFailure() {
        val endpoint = AliyunWebTokenEndpoint()
        val result = endpoint.parseResponse(200, """{"access_token":"","refresh_token":"rt_new"}""")

        assertThat(result).isInstanceOf(AliyunTokenEndpointResult.TransientFailure::class.java)
        assertThat((result as AliyunTokenEndpointResult.TransientFailure).reason)
            .contains("empty_access_token")
    }

    @Test
    fun parseResponse_invalidRefreshTokenCode_isNeedsReauth() {
        val endpoint = AliyunWebTokenEndpoint()
        val result = endpoint.parseResponse(
            400,
            """{"code":"InvalidParameter.RefreshToken","message":"bad refresh token"}"""
        )

        assertThat(result).isInstanceOf(AliyunTokenEndpointResult.NeedsReauth::class.java)
        assertThat((result as AliyunTokenEndpointResult.NeedsReauth).reason)
            .isEqualTo("InvalidParameter.RefreshToken")
    }

    @Test
    fun parseResponse_invalidGrant_isNeedsReauth() {
        val endpoint = AliyunWebTokenEndpoint()
        val result = endpoint.parseResponse(401, """{"code":"invalid_grant"}""")

        assertThat(result).isInstanceOf(AliyunTokenEndpointResult.NeedsReauth::class.java)
    }

    @Test
    fun parseResponse_serverError_isTransientFailure() {
        val endpoint = AliyunWebTokenEndpoint()
        val result = endpoint.parseResponse(500, "")

        assertThat(result).isInstanceOf(AliyunTokenEndpointResult.TransientFailure::class.java)
        assertThat((result as AliyunTokenEndpointResult.TransientFailure).reason)
            .contains("http_500")
    }
}
