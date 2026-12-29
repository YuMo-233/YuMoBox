package com.example.yumoflatimagemanager.ui.components.progress

/**
 * 进度组件族的四种业务状态。
 *
 * 状态与「数值」正交：同一个 `progress` 值在不同状态下观感不同，
 * 但**进度数据来源一律不动**（本组件只负责表达，不负责采集）。
 *
 * - [Active]：正常运行中。填充用品牌主色。
 * - [Paused]：用户主动暂停。填充降为中性色，百分比照常显示（暂停不等于失败）。
 * - [Failed]：失败。填充换错误色，并且**必须配重试图标**——只变色不够（色盲不可辨）。
 * - [Completed]：完成。跑满 100% 后再淡出，不允许停在 99% 抖动。
 */
enum class ProgressStatus {
    Active,
    Paused,
    Failed,
    Completed,
}

/** 百分比文案的放置方式。 */
enum class ProgressLabelPlacement {
    /** 不显示百分比；进度纯靠图形表达（微信式：细线 + 轻底 + 无数字）。 */
    None,

    /** 贴在进度条右侧，固定宽度 + tabular 数字，位数变化时不推动布局。 */
    Trailing,
}
