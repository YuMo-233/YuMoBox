/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                    https://www.apache.org/licenses/LICENSE-2.0
*/
package com.example.yumoflatimagemanager.feature.tag.model

import androidx.compose.runtime.mutableStateOf

/**
 * 一批打标签产生的辉光（item334）。
 *
 * 旧实现把辉光状态存成两个 `Set<String>`（绿集 / 红集），于是「触发」只取决于颜色——
 * 而颜色只有 null / 绿 / 红三种取值。同一张图连着打两次标签，第二次算出来的颜色与第一次
 * **完全相同**，界面没有任何可观测差异，卡片里的动画自然不会重播，观感就是「这次没闪」。
 *
 * 现在把**批次号**一起下发：[id] 单调自增，每次打标签都换一个新值。卡片不再认颜色，
 * 认批次号：本批包含自己就按 [id] 重播（同色重复也重播），不在本批的格子拿不到 [id]，不闪。
 *
 * @param green 本批新增成功的图片 id（绿闪）
 * @param red 本批已存在/失败的图片 id（红闪）
 * @param id 批次号（单调自增，同一张图同色连打也会拿到新号）
 */
data class TagFlashBatch(
    val id: Long,
    val green: Set<String>,
    val red: Set<String>
)

/**
 * 辉光的批次状态机：item334 两条根因的落点。
 *
 * ## 修的根因①（同色不重播）
 * [apply] 每次下发都 `nextId += 1` 并换一个新实例 —— 即使 [green] 与上一批**内容完全相同**，
 * 拿到的批次号也不同。于是「第二次同色」在状态层就是一次真实的状态变更，
 * 卡片按批次号重播。旧实现的两个 `Set` 用 `equals` 比较内容，两次写入相等 → 无任何通知。
 *
 * ## 修的根因②（清理定时器互相踩）
 * 每批的清理定时器只带自己那个批次号：[clear] 用 [TagFlashBatch.id] 比对，只移除自己那批，
 * 别的批次原样保留。所以重叠的批次各自能播满 10500ms，先到的定时器不会抹掉后一批。
 * （旧实现 `clearTagFlash()` 无参数，谁先到谁把全局状态写成空集。）
 *
 * ## 为什么状态是「多个批次」而不是「最新一个批次」
 * 要求「重叠批次各自播满」。若只保留最新一批，第二批发出去时第一批的图就被顶掉，
 * 它们的辉光立刻断掉 —— 清理侧再正确也救不回来。所以这里保留**所有仍活着的批次**，
 * 各自按自己的批次号到期清除；[markFor] 取最新那批，保证同一张图只显示最新的颜色。
 *
 * 时长常量不动：扫过 500ms、淡出 10000ms、清除点 10700ms 都在 [TagFlashTiming]。
 */
class TagFlashBatchState {

    /** 下一个批次号。单调自增，**不复用**，于是「同色重复」也必然换号。 */
    private var nextId = 0L

    /** 当前所有仍活着的批次（未到期、未被自己的定时器清掉）。 */
    private val _batches = mutableStateOf<List<TagFlashBatch>>(emptyList())
    val batches: List<TagFlashBatch> get() = _batches.value

    /**
     * 下发一批闪烁。返回本批的批次号；两批都是空集时不产生批次、返回 null（不发辉光）。
     *
     * 即使内容与上一批完全相同也会产生**新号**，这是「同色第二批必然重播」的实现点。
     */
    fun apply(green: Set<String>, red: Set<String>): Long? {
        if (green.isEmpty() && red.isEmpty()) return null
        val batch = TagFlashBatch(id = nextId + 1, green = green, red = red)
        nextId = batch.id
        _batches.value = _batches.value + batch
        return batch.id
    }

    /**
     * 到期清理：只清 [batchId] 这一批。
     *
     * 这就是 item334 根因②的落点 —— 定时器带着自己那批的号进来，号对不上（已被更新的批次
     * 接管、或本批已被清过）就什么都不做，绝不会误清别人的辉光。
     */
    fun clear(batchId: Long) {
        _batches.value = _batches.value.filterNot { it.id == batchId }
    }

    /**
     * 这张图当前属于哪一批（取**最新**那批，保证同一张图只显示最新颜色）；不属于任何活着的
     * 批次返回 null（该格不闪）。
     */
    fun markFor(uri: String): TagFlashBatch? =
        _batches.value.lastOrNull { it.green.contains(uri) || it.red.contains(uri) }
}