package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.example.yumoflatimagemanager.ui.theme.FontSizes
import com.example.yumoflatimagemanager.ui.theme.Radius
import com.example.yumoflatimagemanager.ui.theme.Sizes
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.Stroke

/**
 * 标签抽屉的原子控件。
 *
 * 三条硬约束在这里一次性落地，业务组件不再各写各的：
 * 1. **可点控件最小边 [Sizes.touchMin]（40dp）**：一律用本文件的 [DrawerIconButton] / [DrawerTextButton]，
 *    不用 Material3 的 `IconButton`（它的 48dp 最小触控扩展会撑出可视边界，导致相邻控件矩形相交）；
 * 2. **可点控件之间绝不嵌套**：图标按钮永远是行内兄弟节点，不做"整行可点 + 行内按钮"的嵌套，
 *    这样任意两个可点矩形天然不相交（单测逐对断言）；
 * 3. **状态不只靠颜色**：选中是实心圆 + 勾的形状，排除是圆 + 横杠 + 名称删除线，二者形状不同。
 */

/**
 * 圆形图标按钮：**触控区 = [size]（默认 40dp），可见圆 = [visualSize]（默认同触控区）**。
 *
 * 为什么允许两者不同：设计规范要求"可见 40dp、触控 48dp"这类组合。触控区做成外层
 * 可点 Box、可见圆做成内层不点的 Box，语义节点只有外层一个——可点节点不会嵌套，
 * 也不会因为 Material3 IconButton 的最小触控扩展把矩形撑到相邻控件上。
 */
@Composable
fun DrawerIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = Sizes.touchMin,
    visualSize: Dp? = null,
    iconSize: Dp = Sizes.iconXl,
    containerColor: Color = Color.Transparent,
    contentColor: Color = drawerColors().secondary,
    shape: Shape = RoundedCornerShape(Radius.md),
) {
    val visible = visualSize ?: size
    Box(
        modifier = modifier
            .size(size)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(visible)
                .clip(shape)
                .background(containerColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = contentColor,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

/** 文字按钮：高 40dp、左右 12dp 内边距，最小宽 40dp（圆角 8dp，与搜索框同一套圆角阶梯）。 */
@Composable
fun DrawerTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    contentColor: Color = drawerColors().accentText,
) {
    Row(
        modifier = modifier
            .height(Sizes.touchMin)
            .defaultMinSize(minWidth = Sizes.touchMin)
            .clip(RoundedCornerShape(Radius.sm))
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(Sizes.iconSm),
            )
            Spacer(modifier = Modifier.width(Spacing.xs))
        }
        Text(
            text = text,
            fontSize = FontSizes.body,
            fontWeight = FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
        )
    }
}

/**
 * 分组标题行：36dp，左标题 13sp/600，右数量 12sp 次级色，下方 1px 分隔线。
 *
 * 不做成可点控件（分组标题没有动作），因此不参与"可点矩形不相交"的断言。
 */
@Composable
fun DrawerSectionHeader(
    title: String,
    count: Int? = null,
    modifier: Modifier = Modifier,
) {
    val colors = drawerColors()
    androidx.compose.foundation.layout.Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(Sizes.rowSection)
                .padding(horizontal = Spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                fontSize = FontSizes.section,
                fontWeight = FontWeight.SemiBold,
                color = colors.body,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (count != null) {
                Text(
                    text = "$count",
                    fontSize = FontSizes.meta,
                    color = colors.secondary,
                    maxLines = 1,
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(Stroke.hairline)
                .background(colors.divider),
        )
    }
}

/**
 * 行首勾选圈（20dp）。
 *
 * - 未选：2dp 中性描边空心（非文本对比 ≥3:1）；
 * - 已选：品牌色实心 + 10dp 勾（勾色按对比度自动取白/取墨，深色主题下白勾只有 2.65:1）；
 * - 排除：危险色描边 + 横杠（形状与"选中"不同，不靠颜色单独区分）。
 *
 * 圈本身**不是**可点控件：整行左半区就是点击区，避免 20dp 控件违反 40dp 下限、也避免嵌套可点。
 */
@Composable
fun DrawerSelectionMark(
    active: Boolean,
    excluded: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = drawerColors()
    // 圆角方形（4dp 圆角）而非正圆：20dp 的圆点看起来像单选框，和整抽屉的圆角矩形语言也不搭。
    val markShape = RoundedCornerShape(Radius.xs)
    val ring = when {
        excluded -> Modifier.border(Stroke.checkboxRing, colors.danger, markShape)
        active -> Modifier
        else -> Modifier.border(Stroke.checkboxRing, colors.neutralRing, markShape)
    }
    Box(
        modifier = modifier
            .size(Sizes.iconLg)
            .clip(markShape)
            .background(if (active) colors.accentFill else Color.Transparent)
            .then(ring)
            .semantics {
                stateDescription = when {
                    excluded -> "已排除"
                    active -> "已选中"
                    else -> "未选中"
                }
            },
        contentAlignment = Alignment.Center
    ) {
        when {
            active -> Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = colors.onAccent,
                modifier = Modifier.size(Sizes.iconXs),
            )
            excluded -> Box(
                modifier = Modifier
                    .width(Sizes.iconXs)
                    .height(Stroke.checkboxRing)
                    .background(colors.danger),
            )
        }
    }
}

/** 计数列：主值（已引用数，14sp 品牌色）+ 次值（总数，12sp 次级色），两行右对齐。 */
@Composable
fun DrawerCountsColumn(
    primary: Int,
    total: Int,
    modifier: Modifier = Modifier,
) {
    val colors = drawerColors()
    androidx.compose.foundation.layout.Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "$primary",
            fontSize = FontSizes.body,
            fontWeight = FontWeight.SemiBold,
            color = colors.accentText,
            maxLines = 1,
        )
        // 次值只在有内容时出现：0 是个噪音，不是信息
        if (total > 0) {
            Text(
                text = "$total",
                fontSize = FontSizes.meta,
                color = colors.secondary,
                maxLines = 1,
            )
        }
    }
}

/**
 * 搜索框（48dp 高、圆角 12dp）：18dp 放大镜 + 14sp 输入 + 有内容时行尾 40dp 清除按钮。
 *
 * 清除按钮是这一行的**兄弟节点**而不是叠在输入框上的 trailingIcon：
 * 叠上去会让两个可点矩形相交，也让输入区被裁短；兄弟布局则天然互不相交、各自 ≥40dp。
 */
@Composable
fun DrawerSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "搜索标签…",
) {
    val colors = drawerColors()
    val shape = RoundedCornerShape(Radius.md)
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .height(Sizes.fieldSearch)
            .clip(shape)
            .background(colors.surface)
            .border(Stroke.hairline, if (focused) colors.accentText else colors.hairline, shape)
            .padding(start = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = colors.secondary,
            modifier = Modifier.size(Sizes.iconMd),
        )
        Spacer(modifier = Modifier.width(Spacing.sm))
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    fontSize = FontSizes.body,
                    color = colors.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(fontSize = FontSizes.body, color = colors.body),
                cursorBrush = SolidColor(colors.accentText),
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .onFocusChanged { focused = it.isFocused },
                decorationBox = { innerTextField ->
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.CenterStart,
                    ) { innerTextField() }
                },
            )
        }
        if (query.isNotEmpty()) {
            DrawerIconButton(
                icon = Icons.Filled.Close,
                contentDescription = "清除搜索",
                onClick = { onQueryChange("") },
                size = Sizes.touchMin,
                iconSize = Sizes.iconMd,
                contentColor = colors.secondary,
            )
            Spacer(modifier = Modifier.width(Spacing.xs))
        } else {
            Spacer(modifier = Modifier.width(Spacing.md))
        }
    }
}
