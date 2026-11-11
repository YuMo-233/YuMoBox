package com.example.yumoflatimagemanager.ui.theme

import androidx.compose.ui.unit.dp

/**
 * 间距档位：4dp 网格。
 *
 * 只用于 `padding(...)` / `spacedBy(...)` / `PaddingValues(...)`。
 * **不要**用于组件固有尺寸（如 `.size(320.dp)` 抽屉宽、`.height(120.dp)`），
 * 那些属个别组件的固有尺寸，不在 Token 体系内。
 */
object Spacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
    val xxxl = 32.dp
}

/**
 * 圆角档位。
 *
 * `full` 仅用于胶囊语义占位；实际胶囊优先用 `CircleShape` 或
 * `RoundedCornerShape(percent = 50)`，普通卡片不要用 `full`。
 */
object Radius {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val full = 999.dp
}

/** 阴影层级：全仓 elevation 只取这三档。 */
object Elevation {
    val Flat = 0.dp
    val Raised = 2.dp
    val Overlay = 8.dp
}
