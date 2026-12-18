package com.example.yumoflatimagemanager.visual

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_PRIVACY_HINT
import com.example.yumoflatimagemanager.ui.cloud.buildCloudPickItems
import com.example.yumoflatimagemanager.ui.cloud.cloudAccountUi
import com.example.yumoflatimagemanager.ui.components.CloudAttachNoAccountDialog
import com.example.yumoflatimagemanager.ui.components.CloudAttachPickerDialog
import com.example.yumoflatimagemanager.ui.components.CloudAttachRiskConfirmDialog
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 接入云盘弹层视觉基线（Item 405）：>=2 账号的选择器、0 账号提示、私密+阿里云盘风险确认。
 * 纯输入、无网络/时间因素。录制：
 * `ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests '*CloudAttachDialogScreenshotTest*'`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class CloudAttachDialogScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private fun account(
        id: String,
        provider: CloudProvider,
        name: String,
        email: String,
    ) = cloudAccountUi(
        CloudAccount(
            id = id,
            provider = provider,
            providerAccountId = "pa-" + id,
            displayName = name,
            emailOrPhone = email,
            quotaBytes = 1024L * 1024L * 1024L,
            usedBytes = 100L * 1024L * 1024L,
        )
    )

    @Test
    fun `接入云盘选择器弹层基线`() {
        RoborazziMode
        val accounts = listOf(
            account("acc-3", CloudProvider.ALIYUN, "阿里云盘备份", "138****0000"),
            account("acc-1", CloudProvider.ONEDRIVE, "小明的 OneDrive", "ming@outlook.com"),
        )
        compose.setContent {
            MaterialTheme {
                CloudAttachPickerDialog(
                    items = buildCloudPickItems(accounts, privateAlbum = true),
                    hint = CLOUD_PRIVACY_HINT,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("cloud_attach_picker_dialog.png"))
    }

    @Test
    fun `接入云盘无账号提示弹层基线`() {
        RoborazziMode
        compose.setContent {
            MaterialTheme {
                CloudAttachNoAccountDialog(onGoCloudCenter = {}, onDismiss = {})
            }
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("cloud_attach_no_account_dialog.png"))
    }

    @Test
    fun `接入云盘私密风险确认弹层基线`() {
        RoborazziMode
        compose.setContent {
            MaterialTheme {
                CloudAttachRiskConfirmDialog(
                    hint = CLOUD_PRIVACY_HINT,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("cloud_attach_risk_confirm_dialog.png"))
    }
}
