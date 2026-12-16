package com.example.yumoflatimagemanager.ui.screens.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
 */
@Composable
fun SelectedTagBar(
    chips: List<SelectedTagChip>,
    onRemove: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = chips.isNotEmpty(),
        modifier = modifier,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut()
    ) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("selected_tag_bar"),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(chips, key = { it.id }) { chip ->
                InputChip(
                    selected = true,
                    onClick = { onRemove(chip.id) },
                    label = {
                        Text(
                            text = chip.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 160.dp)
                        )
                    },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "取消选中",
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    modifier = Modifier
                        .heightIn(max = 32.dp)
                        .testTag("selected_tag_chip_${chip.id}")
                )
            }
        }
    }
}
