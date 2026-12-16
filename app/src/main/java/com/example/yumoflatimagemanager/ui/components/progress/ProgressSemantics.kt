package com.example.yumoflatimagemanager.ui.components.progress

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

/**
 * 进度语义。
 *
 * 为什么要单独抽：TalkBack 只认 `progressBarRangeInfo`，缺了它整条进度条在无障碍里
 * 就是一块"什么都没有"的图形，用户听不到百分比。这里把「确定进度 + 状态」一次装齐：
 * - `progressBarRangeInfo`：让系统念出「42%」；
 * - `stateDescription`：把暂停/失败/完成念出来，不只靠颜色区分（色盲可辨）；
 * - `contentDescription`：调用方给了就用它当整体描述（如"下载封面.jpg"）。
 */
fun Modifier.progressSemantics(
    progress: Float,
    status: ProgressStatus,
    contentDescription: String? = null,
): Modifier = this.semantics(mergeDescendants = true) {
    progressBarRangeInfo = ProgressBarRangeInfo(ProgressMetrics.clampFraction(progress), 0f..1f)
    val state = status.defaultStateDescription()
    if (state != null) stateDescription = state
    val label = contentDescription
    if (label != null) this.contentDescription = label
}

/** 不定长进度的语义：没有百分比可念，只念状态。 */
fun Modifier.indeterminateProgressSemantics(
    contentDescription: String? = null,
): Modifier = this.semantics(mergeDescendants = true) {
    progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
    stateDescription = "进行中"
    val label = contentDescription
    if (label != null) this.contentDescription = label
}

/** 状态的无障碍文案；Active 返回 `null`（进行中不需要额外说明，避免每帧念同一句）。 */
internal fun ProgressStatus.defaultStateDescription(): String? = when (this) {
    ProgressStatus.Active -> null
    ProgressStatus.Paused -> "已暂停"
    ProgressStatus.Failed -> "失败"
    ProgressStatus.Completed -> "已完成"
}

/** 状态图标的无障碍文案，供 [ProgressRow] 的图标使用。 */
internal fun ProgressStatus.iconContentDescription(): String? = when (this) {
    ProgressStatus.Active -> null
    ProgressStatus.Paused -> "已暂停"
    ProgressStatus.Failed -> "失败"
    ProgressStatus.Completed -> "已完成"
}
