package com.example.yumoflatimagemanager.visual

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.ui.components.CloudAlbumBadge
import com.example.yumoflatimagemanager.ui.cloud.CloudAccountUi
import com.example.yumoflatimagemanager.ui.cloud.buildCloudPickItems
import com.example.yumoflatimagemanager.ui.cloud.cloudAccountUi
import com.example.yumoflatimagemanager.ui.cloud.cloudPickHint
import com.example.yumoflatimagemanager.ui.cloud.cloudProviderGroups
import com.example.yumoflatimagemanager.ui.components.CloudAccountSelectionList
import com.example.yumoflatimagemanager.ui.components.CloudAlbumAccountBadge
import com.example.yumoflatimagemanager.ui.screens.CloudCenterContent
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 云盘中心视觉基线（ADR 0057 阶段 3 · 方案 A）：云盘账号页三态 + 云盘选择列表四态 + 主页角标混排。
 *
 * 一律给确定性的纯输入（写死的账号 / 配额 / 状态），不含网络与时间因素。
 * 录制：`ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests '*CloudCenterScreenshotTest'`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class CloudCenterScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private val gb = 1024L * 1024L * 1024L

    private fun account(
        id: String,
        provider: CloudProvider,
        name: String,
        email: String,
        quotaGb: Long?,
        usedGb: Long?,
        status: CloudAccountStatus = CloudAccountStatus.ACTIVE,
        isPrimary: Boolean = false,
    ): CloudAccountUi = cloudAccountUi(
        CloudAccount(
            id = id,
            provider = provider,
            providerAccountId = "pa-" + id,
            displayName = name,
            emailOrPhone = email,
            quotaBytes = quotaGb?.times(gb),
            usedBytes = usedGb?.times(gb),
            status = status,
            isPrimary = isPrimary,
        )
    )

    private fun host(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            ) { content() }
        }
    }

    @Test
    fun `云盘中心空态基线`() {
        RoborazziMode
        host {
            CloudCenterContent(
                groups = cloudProviderGroups(emptyList()),
                onReauth = {},
                onSignOut = {},
                onDeleteLogin = {},
                onAddOneDrive = {},
                onAddAliyun = {},
                onOpenCloudMedia = {},
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("cloud_center_empty.png"))
    }

    @Test
    fun `云盘中心单 OneDrive 账号基线`() {
        RoborazziMode
        val accounts = listOf(
            account("acc-1", CloudProvider.ONEDRIVE, "小明的 OneDrive", "ming@outlook.com", 1024L, 300L, isPrimary = true),
        )
        host {
            CloudCenterContent(
                groups = cloudProviderGroups(accounts),
                onReauth = {},
                onSignOut = {},
                onDeleteLogin = {},
                onAddOneDrive = {},
                onAddAliyun = {},
                onOpenCloudMedia = {},
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("cloud_center_one_onedrive.png"))
    }

    @Test
    fun `云盘中心多账号基线`() {
        RoborazziMode
        val accounts = listOf(
            account("acc-1", CloudProvider.ONEDRIVE, "小明的 OneDrive", "ming@outlook.com", 1024L, 300L, isPrimary = true),
            account("acc-2", CloudProvider.ONEDRIVE, "工作账号", "work@contoso.com", 100L, 96L, CloudAccountStatus.NEEDS_REAUTH),
            account("acc-3", CloudProvider.ALIYUN, "阿里云盘备份", "138****0000", null, null, CloudAccountStatus.REMOVED),
        )
        host {
            CloudCenterContent(
                groups = cloudProviderGroups(accounts),
                onReauth = {},
                onSignOut = {},
                onDeleteLogin = {},
                onAddOneDrive = {},
                onAddAliyun = {},
                onOpenCloudMedia = {},
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("cloud_center_multi_account.png"))
    }

    @Test
    fun `云盘选择列表单账号基线`() {
        RoborazziMode
        val items = buildCloudPickItems(
            accounts = listOf(
                account("acc-1", CloudProvider.ONEDRIVE, "小明的 OneDrive", "ming@outlook.com", 1024L, 300L),
            ),
            privateAlbum = false,
        )
        host {
            CloudAccountSelectionList(
                items = items,
                selectedId = "acc-1",
                onSelect = {},
                hint = cloudPickHint(false),
                modifier = Modifier.padding(16.dp),
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("cloud_attach_single.png"))
    }

    @Test
    fun `云盘选择列表双账号基线`() {
        RoborazziMode
        val items = buildCloudPickItems(
            accounts = listOf(
                account("acc-1", CloudProvider.ONEDRIVE, "小明的 OneDrive", "ming@outlook.com", 1024L, 300L),
                account("acc-2", CloudProvider.ONEDRIVE, "工作账号", "work@contoso.com", 100L, 20L),
            ),
            privateAlbum = false,
        )
        host {
            CloudAccountSelectionList(
                items = items,
                selectedId = null,
                onSelect = {},
                hint = cloudPickHint(false),
                modifier = Modifier.padding(16.dp),
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("cloud_attach_dual.png"))
    }

    @Test
    fun `云盘选择列表私密相册推荐基线`() {
        RoborazziMode
        val items = buildCloudPickItems(
            accounts = listOf(
                account("acc-3", CloudProvider.ALIYUN, "阿里云盘备份", "138****0000", 500L, 100L),
                account("acc-1", CloudProvider.ONEDRIVE, "小明的 OneDrive", "ming@outlook.com", 1024L, 300L),
            ),
            privateAlbum = true,
        )
        host {
            CloudAccountSelectionList(
                items = items,
                selectedId = "acc-1",
                onSelect = {},
                hint = cloudPickHint(true),
                modifier = Modifier.padding(16.dp),
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("cloud_attach_private_recommend.png"))
    }

    @Test
    fun `云盘选择列表剩余空间不足基线`() {
        RoborazziMode
        val items = buildCloudPickItems(
            accounts = listOf(
                account("acc-1", CloudProvider.ONEDRIVE, "小明的 OneDrive", "ming@outlook.com", 100L, 99L),
                account("acc-2", CloudProvider.ONEDRIVE, "工作账号", "work@contoso.com", 1024L, 300L),
                account("acc-3", CloudProvider.ONEDRIVE, "旧账号", "old@outlook.com", 1024L, 300L, CloudAccountStatus.NEEDS_REAUTH),
            ),
            privateAlbum = false,
            requiredBytes = 10L * gb,
        )
        host {
            CloudAccountSelectionList(
                items = items,
                selectedId = null,
                onSelect = {},
                hint = cloudPickHint(false),
                modifier = Modifier.padding(16.dp),
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("cloud_attach_insufficient_space.png"))
    }

    @Test
    fun `主页相册云盘角标混排基线`() {
        RoborazziMode
        host {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HomeAlbumStub(label = "本地相册") {
                    Text(
                        text = "本地",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HomeAlbumStub(label = "云相册") {
                    CloudAlbumAccountBadge(
                        badge = CloudAlbumBadge(
                            providerLabel = "OneDrive",
                            accountLabel = "ming@outlook.com",
                        ),
                    )
                }
                HomeAlbumStub(label = "重复相册") {
                    CloudAlbumAccountBadge(
                        badge = CloudAlbumBadge(
                            providerLabel = "OneDrive",
                            accountLabel = "ming@outlook.com",
                            duplicateCopies = true,
                        ),
                    )
                }
            }
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("home_album_mixed_badges.png"))
    }

    /** 主页相册卡的轻量替身（140×140 圆角底 + 左下角标槽）：只用于角标可读性对照。 */
    @androidx.compose.runtime.Composable
    private fun HomeAlbumStub(label: String, badge: @androidx.compose.runtime.Composable () -> Unit) {
        Column {
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
            Box(
                modifier = Modifier
                    .width(220.dp)
                    .height(150.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                ) { badge() }
            }
        }
    }
}
