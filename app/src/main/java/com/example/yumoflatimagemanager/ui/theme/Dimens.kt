package com.example.yumoflatimagemanager.ui.theme

import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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

/**
 * 控件固有尺寸档位（行高 / 触控目标 / 图标 / 色条）。
 *
 * 与 [Spacing] 分开的理由：Spacing 是"留白"，这些是控件自身的骨架尺寸，
 * 混在一起会让"间距改一档"连带改掉行高。抽屉改版（标签管理）按设计规范
 * 逐档落到这里，业务代码只引用 token，不写字面量。
 */
object Sizes {
    /** 本抽屉所有可点控件的最小边（设计规范 D1 之上，按任务硬约束取 40dp）。 */
    val touchMin = 40.dp

    /** 舒适触控区：关闭按钮、拖拽手柄、滑出删除。 */
    val touchComfort = 48.dp

    val iconXs = 10.dp
    val iconSm = 16.dp
    val iconMd = 18.dp
    val iconLg = 20.dp
    val iconXl = 24.dp

    /** 抽屉标题行。 */
    val rowTitle = 56.dp

    /** 标签组导航行（chips + 右侧图标按钮）。 */
    val rowNav = 44.dp

    /** 组管理区标题行。 */
    val rowGroupManageHeader = 40.dp

    /** 组管理区单组行。 */
    val rowGroup = 56.dp

    /** 标签列表分组标题行。 */
    val rowSection = 36.dp

    /** 标签行 / 未分类行。 */
    val rowTag = 56.dp

    /** 底部搜索条。 */
    val fieldSearch = 48.dp

    /** chip 可见高度（触控区另由 [chipTouch] 撑到 40dp）。 */
    val chipVisual = 32.dp

    /** chip 触控高度：视觉 32dp 之上留 4dp 上下空白。 */
    val chipTouch = 40.dp

    /** 组色条：4×32dp 圆角色条。 */
    val groupSwatchWidth = 4.dp
    val groupSwatchHeight = 32.dp

    /** 标签行右侧计数列宽度（两行数字，右对齐）。 */
    val countsColumn = 48.dp

    /** 标签行最左的拖拽手柄位（手势区，不是可点控件；统一贴左）。 */
    val dragHandleSlot = 40.dp

    /** 标签行最右的选中/排除确认标记位：20dp 圈 + 左右留白，行行对齐。 */
    val selectionSlot = 32.dp

    /** 组管理区列表最大高度（超出后内部滚动，不挤占标签列表）。 */
    val groupManageListMax = 280.dp
}

/** 描边宽度：全仓只取这两档。 */
object Stroke {
    /** 分隔线、chip 描边、输入框描边。 */
    val hairline = 1.dp

    /** 勾选圈未选态描边。 */
    val checkboxRing = 2.dp
}

/** 动效时长（毫秒）：D5 规定 80~150ms，上限 200ms。 */
object MotionMillis {
    const val STATE = 120
    const val EXPAND = 150
}

/**
 * 抽屉排版字号（sp）。
 *
 * 为什么单列：设计规范 E1 的阶梯含 13sp，而 [com.example.yumoflatimagemanager.ui.theme.Typography]
 * 只到 11/12/14/16，缺 13sp 一档；业务代码又不得硬编码字号，故在此补齐。
 */
object FontSizes {
    /** 次级信息：计数、辅助说明。 */
    val meta: TextUnit = 12.sp

    /** 分组标题 / 组管理标题。 */
    val section: TextUnit = 13.sp

    /** 正文：计数主值、chip、搜索框。 */
    val body: TextUnit = 14.sp

    /** 标题：抽屉标题、标签名、组名。 */
    val title: TextUnit = 16.sp
}
