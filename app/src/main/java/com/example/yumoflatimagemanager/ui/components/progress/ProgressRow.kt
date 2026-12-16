package com.example.yumoflatimagemanager.ui.components.progress

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.theme.Radius

/**
 * 进度条目：一条完整的「标题 + 细线进度 + 百分比 + 右侧操作」。
 *
 * 这是**下载与云图统一复用的那一层**（Item 357 的更新页下载进度也接这个，不要再自己拼一套）。
 *
 * 布局契约：
 * - 首行：状态图标（失败/暂停/完成才出现，正常态不占位效果上仍留同级宽度）→ 标题（1 行省略）→ 百分比（tabular，固定宽）→ 操作；
 * - 次行：细线进度（[ProgressHeight.Thin]，3dp），失败态换红并保留轨道，让用户看得到"卡在哪"；
 * - 末行可选 [detail]（如 `12 / 48 · 3.2MB/s`）。
 *
 * 状态表达（不只靠颜色）：
 * - [ProgressStatus.Failed]：红色 + [Icons.Filled.Error] 图标 + 操作按钮变「重试」并带 [Icons.Filled.Refresh]；
 * - [ProgressStatus.Paused]：中性色 + [Icons.Filled.Pause]；
 * - [ProgressStatus.Completed]：绿色 + [Icons.Filled.CheckCircle]，进度条跑满后按 [ProgressMetrics] 的时长淡出。
 *
 * @param progress `null` 表示不定长（此时百分比位显示省略号、进度条走 indeterminate）。
 * @param onAction 右侧操作回调；给了 [actionLabel] 但没给 `onAction` 时不渲染按钮。
 */
@Composable
fun ProgressRow(
    title: String,
    progress: Float?,
    modifier: Modifier = Modifier,
    status: ProgressStatus = ProgressStatus.Active,
    detail: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    showPercent: Boolean = true,
    height: ProgressHeight = ProgressHeight.Thin,
) {
    val colors = progressColorsFor(status)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            statusIcon(status, colors)?.let { icon ->
                Icon(
                    imageVector = icon.first,
                    contentDescription = status.iconContentDescription(),
                    tint = icon.second,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (showPercent) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = progress?.let { ProgressMetrics.percentText(it) } ?: "…",
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    color = percentColor(status, colors),
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = 40.dp),
                )
            }
            if (actionLabel != null && onAction != null) {
                Spacer(modifier = Modifier.width(4.dp))
                RowAction(label = actionLabel, showRetryIcon = status == ProgressStatus.Failed, onAction = onAction)
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        if (progress == null) {
            LinearProgressIndeterminate(height = height, colors = colors)
        } else {
            LinearProgress(
                progress = progress,
                height = height,
                status = status,
                colors = colors,
                labelPlacement = ProgressLabelPlacement.None,
                fadeOutOnComplete = status == ProgressStatus.Completed,
                contentDescription = title,
            )
        }
        if (detail != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 状态图标：正常态返回 null（不占位，让标题吃满宽度）。 */
private fun statusIcon(status: ProgressStatus, colors: ProgressColors): Pair<ImageVector, androidx.compose.ui.graphics.Color>? =
    when (status) {
        ProgressStatus.Active -> null
        ProgressStatus.Paused -> Icons.Filled.Pause to colors.paused
        ProgressStatus.Failed -> Icons.Filled.Error to colors.failed
        ProgressStatus.Completed -> Icons.Filled.CheckCircle to colors.completed
    }

/** 右侧操作：文字 + 可选重试图标；点击目标 ≥ 28dp（可操作性底线 ≥24dp）。 */
@Composable
private fun RowScope.RowAction(label: String, showRetryIcon: Boolean, onAction: () -> Unit) {
    Row(
        modifier = Modifier
            .heightIn(min = 28.dp)
            .clip(RoundedCornerShape(Radius.sm))
            .clickable(onClick = onAction)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showRetryIcon) {
            Icon(
                imageVector = Icons.Filled.Refresh,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}
