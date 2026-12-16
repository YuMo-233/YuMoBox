package com.example.yumoflatimagemanager.ui.screens.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.data.local.TagWithChildren

/** 已选标签条中的一个 chip：id 用于取消选择，name 为展示名（可能来自异步补名或兜底）。 */
data class SelectedTagChip(
    val id: Long,
    val name: String
)

/**
 * 已选标签条数据组装（纯函数）。
 * - 先按传入 [tags] 的顺序输出根标签与 children 中被选中的项；
 * - 再输出 [tags] 树中找不到的已选 id，按 id 升序排在后面；
 * - 找不到名字的 id 优先用 [resolvedNames]（异步补名结果），仍没有则用「标签#id」兜底。
 */
fun buildSelectedChips(
    tags: List<TagWithChildren>,
    selectedIds: Set<Long>,
    resolvedNames: Map<Long, String> = emptyMap()
): List<SelectedTagChip> {
    if (selectedIds.isEmpty()) return emptyList()
    val result = ArrayList<SelectedTagChip>(selectedIds.size)
    val seen = HashSet<Long>(selectedIds.size)
    for (twc in tags) {
        if (twc.tag.id in selectedIds && seen.add(twc.tag.id)) {
            result.add(SelectedTagChip(twc.tag.id, twc.tag.name))
        }
        for (child in twc.children) {
            if (child.id in selectedIds && seen.add(child.id)) {
                result.add(SelectedTagChip(child.id, child.name))
            }
        }
    }
    selectedIds.asSequence()
        .filter { it !in seen }
        .sorted()
        .forEach { id ->
            result.add(SelectedTagChip(id, resolvedNames[id] ?: "标签#$id"))
        }
    return result
}

/** 已选 id 中不在 [tags] 树（根 + children）里的部分，按 id 升序，供异步补名使用。 */
fun missingSelectedTagIds(
    tags: List<TagWithChildren>,
    selectedIds: Set<Long>
): List<Long> {
    if (selectedIds.isEmpty()) return emptyList()
    val known = HashSet<Long>()
    for (twc in tags) {
        known.add(twc.tag.id)
        for (child in twc.children) {
            known.add(child.id)
        }
    }
    return selectedIds.asSequence().filter { it !in known }.sorted().toList()
}

/**
 * 搜索行下方、标签列表上方的已选标签条（方案 A）。
 * 固定 48dp 单行横向滚动；0 个已选时整条隐藏；整块点击 chip 即取消该标签选择。
 *
 * 同一组件两处复用：标签选择页（只传激活集合）与标签抽屉（激活 + 排除都传）。
 * 排除项与激活项的差别只有样式（删除线 + 文字降灰 + 错误红 ×、不填充）与点击回调
 * （[onRemoveExcluded] 而不是 [onRemove]），两者的触摸目标都不小于 48dp。
 *
 * @param chips 已选 id 与展示名，顺序即渲染顺序（见 [buildSelectedChips]）
 * @param onRemove 点激活 chip 时回调（取消激活）
 * @param excludedIds 处于「排除」状态的 id；命中者按排除样式渲染、点击走 [onRemoveExcluded]
 * @param onRemoveExcluded 点排除 chip 时回调（取消排除），默认跟随 [onRemove]
 * @param contentPadding chip 行左右内边距；调用方已自带 16dp 时传 0 或 8dp，避免双重缩进
 */
@Composable
fun SelectedTagBar(
    chips: List<SelectedTagChip>,
    onRemove: (Long) -> Unit,
    modifier: Modifier = Modifier,
    excludedIds: Set<Long> = emptySet(),
    onRemoveExcluded: (Long) -> Unit = onRemove,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp)
) {
    AnimatedVisibility(
        visible = chips.isNotEmpty(),
        modifier = modifier,
        enter = expandVertically(animationSpec = tween(SelectedTagBarAnimationMillis, easing = SelectedTagBarEasing)) +
            fadeIn(animationSpec = tween(SelectedTagBarAnimationMillis, easing = SelectedTagBarEasing)),
        exit = shrinkVertically(animationSpec = tween(SelectedTagBarAnimationMillis, easing = SelectedTagBarEasing)) +
            fadeOut(animationSpec = tween(SelectedTagBarAnimationMillis, easing = SelectedTagBarEasing))
    ) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("selected_tag_bar"),
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(chips, key = { it.id }) { chip ->
                val excluded = chip.id in excludedIds
                InputChip(
                    // 排除项不填充：靠「无 secondaryContainer 底色」与激活项区分
                    selected = !excluded,
                    onClick = { if (excluded) onRemoveExcluded(chip.id) else onRemove(chip.id) },
                    label = {
                        Text(
                            text = chip.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textDecoration = if (excluded) TextDecoration.LineThrough else null,
                            color = if (excluded) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.widthIn(max = 160.dp)
                        )
                    },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = if (excluded) "取消排除" else "取消选中",
                            tint = if (excluded) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    // 不写 heightIn：M3 InputChip 自带 32dp 视觉高度 + 48dp 最小触摸目标
                    modifier = Modifier
                        .animateItem(
                            fadeInSpec = tween(ChipAnimationMillis),
                            placementSpec = tween(ChipAnimationMillis),
                            fadeOutSpec = tween(ChipAnimationMillis)
                        )
                        .testTag(
                            if (excluded) {
                                "selected_tag_chip_excluded_${chip.id}"
                            } else {
                                "selected_tag_chip_${chip.id}"
                            }
                        )
                )
            }
        }
    }
}

/** 整条展开/收起曲线：Material 标准减速曲线（CubicBezierEasing(0.2, 0, 0, 1)）。 */
private val SelectedTagBarEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** 整条展开/收起时长（毫秒）。 */
private const val SelectedTagBarAnimationMillis = 300

/** 单个 chip 增删动画时长（毫秒）。 */
private const val ChipAnimationMillis = 200
