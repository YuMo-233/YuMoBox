package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.cloud.CloudPickItem
import com.example.yumoflatimagemanager.ui.theme.Radius
import com.example.yumoflatimagemanager.ui.theme.Spacing

/**
 * 云盘选择列表（ADR 0057 P3：接入 / 迁移 / 管理页共用）。
 *
 * 每卡显示服务商、账号名、剩余空间；空间不足或不可选的卡置灰并写明原因；
 * 私密相册场景把 OneDrive 卡排最前并标「推荐」，隐私提示（[hint]）放列表顶部。
 */
@Composable
fun CloudAccountSelectionList(
    items: List<CloudPickItem>,
    selectedId: String?,
    onSelect: (CloudPickItem) -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    testTagPrefix: String = "cloudattach",
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (hint != null) {
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(testTagPrefix + "_privacy_hint"),
            )
            Spacer(modifier = Modifier.height(Spacing.sm))
        }
        items.forEach { item ->
            CloudPickRow(
                item = item,
                selected = item.accountId == selectedId,
                onSelect = { onSelect(item) },
                testTagPrefix = testTagPrefix,
            )
            Spacer(modifier = Modifier.height(Spacing.sm))
        }
    }
}

@Composable
private fun CloudPickRow(
    item: CloudPickItem,
    selected: Boolean,
    onSelect: () -> Unit,
    testTagPrefix: String,
) {
    val colors = MaterialTheme.colorScheme
    val borderColor = if (selected) colors.primary else colors.outlineVariant
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTagPrefix + "_card_" + item.accountId)
            .clickable(enabled = item.enabled, onClick = onSelect),
        shape = RoundedCornerShape(Radius.lg),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        border = BorderStroke(if (selected) 2.dp else 1.dp, borderColor),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.lg)
                .alpha(if (item.enabled) 1f else 0.45f),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.providerLabel + " · " + item.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = item.accountLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = item.remainingLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (item.disabledReason != null) {
                    Text(
                        text = item.disabledReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                        modifier = Modifier.testTag(testTagPrefix + "_reason_" + item.accountId),
                    )
                }
            }
            if (item.recommended) {
                Text(
                    text = "推荐",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag(testTagPrefix + "_recommended_" + item.accountId),
                )
            }
        }
    }
}
