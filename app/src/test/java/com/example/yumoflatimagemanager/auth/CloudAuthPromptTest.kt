package com.example.yumoflatimagemanager.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 不静默失效：任何失败/全源不可用都必须显式提示，并给出三种处置。 */
class CloudAuthPromptTest {

    @Test
    fun successIsAuthorized() {
        assertEquals(CloudAuthPrompt.Authorized, buildCloudAuthPrompt(AuthTokenOutcome.Success("t", 0L), false))
    }

    @Test
    fun needsReauthPromptsRescanAndWait() {
        val prompt = buildCloudAuthPrompt(AuthTokenOutcome.NeedsReauth, false)
        assertTrue(prompt is CloudAuthPrompt.NeedsAction)
        val p = prompt as CloudAuthPrompt.NeedsAction
        assertEquals(listOf(AuthPromptAction.RESCAN, AuthPromptAction.WAIT_RETRY), p.actions)
        assertTrue(p.message.contains("重新扫码"))
    }

    @Test
    fun notAuthorizedIsNeverSilent() {
        val prompt = buildCloudAuthPrompt(AuthTokenOutcome.NotAuthorized, false)
        assertFalse(prompt is CloudAuthPrompt.Silent)
        assertTrue(prompt is CloudAuthPrompt.NeedsAction)
    }

    @Test
    fun transientFailureGivesThreeActionsAndAutoRetryMessage() {
        val prompt = buildCloudAuthPrompt(AuthTokenOutcome.TransientFailure("401"), false) as CloudAuthPrompt.NeedsAction
        assertEquals(
            listOf(AuthPromptAction.AUTO_REFRESH, AuthPromptAction.MANUAL_REFRESH, AuthPromptAction.WAIT_RETRY),
            prompt.actions
        )
        assertTrue(prompt.message.contains("自动重试"))
    }

    @Test
    fun transientFailureWithAllSourcesUnavailableSaysExplicitly() {
        val prompt = buildCloudAuthPrompt(AuthTokenOutcome.TransientFailure("down"), true) as CloudAuthPrompt.NeedsAction
        assertTrue(prompt.message.contains("全部授权源"))
        assertTrue(prompt.message.contains("重新扫码"))
    }
}
