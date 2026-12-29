package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.ui.cloud.CloudAccountUi
import com.example.yumoflatimagemanager.ui.theme.Radius
import com.example.yumoflatimagemanager.ui.theme.Spacing

/**
 * 云盘中心账号卡（ADR 0057 方案 A · 阶段 3）：
 * 头像 + 账号名 + 服务商 + 剩余空间进度条 + 状态 + 三个操作。
 *
 * - 进度条按 ui-design-system H：8dp 圆头，track = lerp(surface, onSurface, 10%)，fill = primary；
 * - 操作：重新授权（REMOVED 时文案为「重新登录」）/ 登出（清登录态、保留相册落点）/ 删除登录（危险色，二次确认由调用方弹）。
 */
@Composable
fun CloudAccountCard(
    account: CloudAccountUi,
    onReauth: () -> Unit,
    onSignOut: () -> Unit,
    onDeleteLogin: () -> Unit,
    onSetPrimary: () -> Unit = {},
    modifier: Modifier = Modifier,
    testTagPrefix: String = "cloudcenter_account",
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTagPrefix + "_" + account.id),
        shape = RoundedCornerShape(Radius.lg),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(Spacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CloudAccountAvatar(name = account.displayName)
                Spacer(modifier = Modifier.width(Spacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = account.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = account.providerLabel + " · " + account.accountLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(Spacing.sm))
                if (account.isPrimary) {
                    // ADR 0060 D3：醒目的「主账号」角标——用户一眼认出哪个账号在管配置同步。
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.primary)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .testTag(testTagPrefix + "_primary_badge_" + account.id),
                    ) {
                        Text(
                            text = "主账号",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onPrimary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(modifier = Modifier.width(Spacing.sm))
                }
                CloudAccountStatusText(account.status)
            }
            Spacer(modifier = Modifier.height(Spacing.md))
            CloudSpaceBar(fraction = account.usedFraction)
            Spacer(modifier = Modifier.height(Spacing.xs))
            Text(
                text = account.remainingLabel,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(Spacing.xs))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (account.provider == CloudProvider.ONEDRIVE &&
                    account.status != CloudAccountStatus.REMOVED &&
                    !account.isPrimary
                ) {
                    // ADR 0060 D3：切换主账号——配置同步立即改绑到新账号，旧账号降为普通落点。
                    TextButton(
                        onClick = onSetPrimary,
                        modifier = Modifier.testTag(testTagPrefix + "_setprimary_" + account.id),
                    ) { Text("设为主账号") }
                }
                if (account.provider == CloudProvider.ONEDRIVE) {
                    TextButton(
                        onClick = onReauth,
                        modifier = Modifier.testTag(testTagPrefix + "_reauth_" + account.id),
                    ) {
                        Text(if (account.status == CloudAccountStatus.REMOVED) "重新登录" else "重新授权")
                    }
                }
                if (account.status != CloudAccountStatus.REMOVED) {
                    TextButton(
                        onClick = onSignOut,
                        modifier = Modifier.testTag(testTagPrefix + "_signout_" + account.id),
                    ) { Text("登出") }
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = onDeleteLogin,
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                    modifier = Modifier.testTag(testTagPrefix + "_delete_" + account.id),
                ) { Text("删除登录") }
            }
        }
    }
}

/** 状态文字：已连接 / 需重新授权 / 已登出。 */
@Composable
fun CloudAccountStatusText(status: CloudAccountStatus, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val (label, color) = when (status) {
        CloudAccountStatus.ACTIVE -> "已连接" to colors.primary
        CloudAccountStatus.NEEDS_REAUTH -> "需重新授权" to colors.error
        CloudAccountStatus.REMOVED -> "已登出" to colors.onSurfaceVariant
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = color,
        fontWeight = FontWeight.Medium,
        modifier = modifier,
    )
}

/** 剩余空间进度条（ui-design-system H）：8dp 圆头，track = lerp(surface, onSurface, 10%)，fill = primary。 */
@Composable
fun CloudSpaceBar(fraction: Float, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val track = lerp(scheme.surface, scheme.onSurface, 0.10f)
    val clamped = fraction.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(track),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(clamped)
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(scheme.primary),
        )
    }
}

/** 头像：无头像图时用账号名首字母圆底（不联网取图，Roborazzi 基线因此稳定）。 */
@Composable
fun CloudAccountAvatar(name: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = name.trim().take(1).uppercase().ifBlank { "?" },
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            fontWeight = FontWeight.Medium,
        )
    }
}
