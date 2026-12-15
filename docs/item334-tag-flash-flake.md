# item334 · 打标签后辉光偶发不出现：根因与修复方案

> 结论先行。辉光（0~500ms 的整格染色 + 中心软边圆扩开）只由 `flashColor` 这个**三值信号**（null / 绿 / 红）触发；而「再打一次标签」**经常产生同一个 `flashColor` 值**，`LaunchedEffect(flashColor)` 的 key 不变 → 动画不重播 → 第二次一定没有扫过。叠加清理定时器**每批各排一个、互不让位**（第一批的定时器在 10.7s 处抹掉之后所有批次的状态），就是「偶发不出现」的全部来源。网格复用**不是**原因（反而是多播）。

---

## 1. 动画是怎么被驱动的（逐行）

### 1.1 状态写入 —— `MainViewModel.kt:376-385`

```kotlin
private var _tagFlashGreen by mutableStateOf<Set<String>>(emptySet())
private var _tagFlashRed   by mutableStateOf<Set<String>>(emptySet())
val tagFlashGreen: Set<String> get() = _tagFlashGreen
val tagFlashRed:   Set<String> get() = _tagFlashRed

private fun applyTagFlashState(green: Set<String>, red: Set<String>) {
    _tagFlashGreen = green
    _tagFlashRed = red
}
```

`mutableStateOf` 默认 `structuralEqualityPolicy`：**赋一个 `equals` 相等的新 `Set` 不会通知重组**。这是后面所有「第二次不播」的地基。

### 1.2 每格算出颜色 —— `AlbumDetailGrid.kt:316-320`（多选网格）与 `:402-406`（普通网格）

```kotlin
flashColor = when {
    tagFlashGreen.contains(image.uri.toString()) -> StatusColors.Success
    tagFlashRed.contains(image.uri.toString())   -> StatusColors.Danger
    else -> null
}
```

`flashColor` 的取值域只有 **3 个**：`null` / `Success` / `Danger`。

### 1.3 卡片里的动画 —— `SimplifiedImageCard.kt:291-305`

```kotlin
val flashClock = remember { Animatable(0f) }
LaunchedEffect(flashColor) {          // ← 唯一的重播判据：flashColor 的值变了
    if (flashColor != null) {
        flashClock.snapTo(0f)         // 归零 = 整格重新铺满染色
        flashClock.animateTo(FLASH_TOTAL_MILLIS.toFloat(), tween(10500, LinearEasing))
    } else {
        flashClock.snapTo(0f)
    }
}
val flashElapsed = flashClock.value.toLong()
val flashSweep   = TagFlashOverlay.sweepFraction(flashElapsed)
val flashBorderColor = flashColor?.copy(alpha = TagFlashOverlay.borderAlpha(flashElapsed))
```

`FLASH_TOTAL_MILLIS = SWEEP_MILLIS(500) + DISPLAY_MILLIS(10000) = 10500`（`SimplifiedImageCard.kt:93`）。

### 1.4 谁画什么

- `SimplifiedImageCard.kt:350`：`if (flashColor != null && flashSweep < 1f)` → 画整格径向染色层。
  **`flashSweep` 一旦到 1（t ≥ 500ms），这层就不再画** —— 「辉光」的全部可见内容只活在 **0~500ms**。
- 边框：`flashBorderColor = flashColor.copy(alpha = borderAlpha(t))`；`borderAlpha` 在 500ms 后从 1 线性淡到 10500ms 的 0（`TagFlashOverlay.kt:93-98`）。10500ms 之后边框 alpha 已经是 0，等于看不见。

### 1.5 谁清状态 —— `TagActionsImpl.kt:78-105`（批量添加标签）

```kotlin
scope.launch {
    val result = tagVm.addTagsToSelectedImagesBatch(tagIds, targets)   // :79
    withContext(Dispatchers.Main) {
        setTagFlash(result.greenUris, result.redUris)                  // :81  写状态
        ... AppMessageBus.show(message)
    }
    tagVm.clearTagSelection(); tagVm.hideTagSelectionDialog()
    onExitMultiSelect()
    launch {                                                           // :101 每批各排一个
        delay(TagFlashTiming.CLEAR_AFTER_MILLIS)                        //      = 10700ms
        clearTagFlash()                                                // :103 → (∅, ∅)
    }
}
```

`CLEAR_AFTER_MILLIS = 500 + 10000 + 200 = 10700`（`TagFlashTiming.kt:35`）。

---

## 2. 状态生命周期：清除时机对不对

**单批对得上**：`10700 > 10500`，留 200ms 余量，动画跑完才清。

**多批对不上，而且错得很确定**：

| 事实 | 后果 |
|---|---|
| 每批 `:101` 各自 `launch { delay(10700); clear() }` | N 个定时器并存，**先到期的那个清掉全部** |
| 清理调的是 `clearTagFlash()` = 写 `(∅,∅)` | 无代次判断，不知道「我是不是最后一批」 |

所以**第 k 批的可见寿命 = `10700 - (t_k - t_1)`**，与它自己的动画时长无关；`t_k - t_1 → 10700` 时寿命 → 0。

### 2.1 同一张图连打两次：`LaunchedEffect(flashColor)` 的 key 没变（主因）

给出确定的操作序列，不是「可能是 race」：

- **序列 A（绿→绿）**：选图 → 打标签「风景」（`greenUris = {uri}`，`flashColor = Success`）→ **10.7s 内**再选同一张 → 打标签「旅行」（同样 `greenUris = {uri}`）。
  1. `_tagFlashGreen = {uri}` 与上次 `equals` 相等 → **根本不通知重组**；
  2. 即使重组，`flashColor` 仍是 `Success` → `LaunchedEffect` **key 不变 → 协程不重启**；
  3. 时钟早已 ≥ 500ms（第一次的扫过跑完了）→ `flashSweep == 1f` → **染色层不画**；
  4. 边框 alpha = `1-(t-500)/10000`，落点 9000ms 时只有 0.15，落点 >10500ms 时是 **0**。
  **观感：第二笔什么都没发生**（只剩第一笔那条快看不见的边框尾巴）。
- **序列 B（红→红）**：给一张**已有该标签**的图再打同一个标签 → `redUris = {uri}`，第二次也是 `{uri}` → 同上，第二笔完全无红闪。
- **序列 C（部分图不闪）**：第一批 `{A}`，第二批 `{A, B}` → A 的 `flashColor` 仍是 `Success`（不重播），B 是 `null→Success`（重播）。**观感：这一批里 B 闪了、A 没闪** —— 「偶发」最典型的样子。

> 反过来：只要两次结果**颜色不同**（绿→红），key 就变，会重播。所以「先绿后红」本身不是 bug；真正漏的是「同色重复」。

### 2.2 先绿后红、0ms 间隔

- 两批在**同一帧**内写入：第二次 `setTagFlash` 直接覆盖第一次，**第一次的绿色从未被渲染**（同一帧合并，只提交最终快照）。观感：只看到红的那几张闪，绿的那几张「没闪」。
- 相隔 1 帧以上：绿→红 key 变 → 都会播；但**绿的那批会被第一批的 10700ms 定时器提前抹掉**（见 2.3）。

### 2.3 后一批会不会把前一批的协程取消掉

`LaunchedEffect(flashColor)` 里 key 变化时 Compose **会 cancel 旧协程、起新的** —— 这是正常的重播机制，不是 bug。
真正的 bug 是**反向**的：key 不变时**不会** cancel 也不会重启，旧协程继续跑（或已跑完），新的那次就「没有动画」。

### 2.4 `flashColor` 会不会在动画启动前就被清掉

会，但只在一个很窄的窗口，而且它是 2.3 的子情形，不是独立的 race：

- `LaunchedEffect` 的协程在**组合提交之后**才第一次执行（`AndroidUiDispatcher.Main`）；
- 若 `clearTagFlash()` 恰好落在「状态已写、`snapTo(0f)` 还没跑」的这一帧内，`flashColor` 变 `null` → key 变 → 旧协程被 cancel（`snapTo`/`animateTo` 都可能没跑）→ 走 `else { snapTo(0f) }` → **完全无辉光**；
- 这要求 `t_{k+1} - t_k ∈ [10684, 10700]`（差 < 1 帧），是 2.3 的极端子集。**不是主因，但确实存在。**

---

## 3. 格子复用：会不会漏跑

**不会，而且反过来会多播。** 写清楚，免得下一轮又去查这里：

- `AlbumDetailGrid.kt` 的 `itemsIndexed(key = { _, image -> image.uri.toString() })`：**key 是 URI，跨图不会复用同一份 Composition**。
- 同一张图滑出视口 → Composition 被 dispose（`LaunchedEffect` 结束）；滑回 → **重新组合、`LaunchedEffect` 重新 launch**。
  - 此时 `flashColor` 仍非 null → 从 0 重播 → **多闪一次**（反向问题，也是观感 bug）；
  - 已是 null → 走 `else { snapTo(0f) }`，无副作用。
- `null → null` 之间没有变化：新组合的 `LaunchedEffect` 首帧照样执行（首帧不看 key 变不变），只是分支是 `else`，无害。
- **唯一「key 相同不重启」的场景只在同一份活着的 Composition 内发生** → 就是 2.1 的状态层问题。

> 「网格复用导致漏播」这条**不成立**；`contentType` 只影响复用桶，不影响 key。

---

## 4. 触发条件清单（可判定，附真机观感）

| # | 确定的触发路径 | 真机长什么样 |
|---|---|---|
| T1 | 同一张图在**上一次闪烁开始后 500ms ~ 10700ms** 内再次得到**同一种颜色**（重复添加同标签 / 同图打不同标签 / 批次是上一批的超集） | 第二笔**没有整格染色、没有圆形扩开**；只剩一条快看不见的边框；落点 >10500ms 时**彻底看不见** |
| T2 | 两批操作间隔落在 **≈10.7s**（10.5s~10.9s） | 第二批**一张都不闪**（状态刚写就被上一批的定时器清掉，寿命 ≈0） |
| T3 | 两批间隔 **0 < Δ < 10.7s** | 第二批**闪了但提前消失**（扫过跑完后边框被硬切；Δ 越大切得越早） |
| T4 | 两批在**同一帧**内完成（极快连点） | 只看到**最后一批**的颜色；前一批的图「没闪」 |
| T5 | 一批里既有「上次已闪过的图」又有「新图」（T1 的 C 形态） | **有的闪有的不闪**，落在同一屏 |
| T6 | `t_{k+1}-t_k ∈ [10684,10700]`（1 帧窗口） | 第二批**完全无辉光**（效果协程在首帧前被 cancel） |
| — | 网格滚动复用 | **不是触发条件**；反而会多播一次（见 §3） |

---

## 5. 修复方案（从根上修，不是加白名单）

### 根因归纳

1. **触发信号有损**：用「颜色」当重播判据，而一次「再打一次标签」往往**不改变颜色**。任何只比较颜色的实现都必然漏播。
2. **清理责任错配**：清理挂在「每次操作」上（`TagActionsImpl` 里 fire-and-forget 的 `launch`），而状态归 `MainViewModel` 所有。N 个清理者互相踩。

### 改法（已实施）

**(1) 新增批次状态机 `feature/tag/model/TagFlashBatch.kt`**

```kotlin
data class TagFlashBatch(val id: Long, val green: Set<String>, val red: Set<String>)

class TagFlashBatchState {
    private var nextId = 0L                       // 单调自增、不复用
    private val _batches = mutableStateOf<List<TagFlashBatch>>(emptyList())
    val batches: List<TagFlashBatch> get() = _batches.value

    fun apply(green: Set<String>, red: Set<String>): Long? {
        if (green.isEmpty() && red.isEmpty()) return null    // 空批不发辉光
        val batch = TagFlashBatch(id = nextId + 1, green = green, red = red)   // 同色也换新号
        nextId = batch.id
        _batches.value = _batches.value + batch              // 保留所有活着的批次
        return batch.id
    }

    fun clear(batchId: Long) {
        _batches.value = _batches.value.filterNot { it.id == batchId }   // 只清自己那批
    }

    fun markFor(uri: String): TagFlashBatch? =
        _batches.value.lastOrNull { it.green.contains(uri) || it.red.contains(uri) }
}
```

**(2) `MainViewModel.kt`：两个 `Set` 换成一个 `TagFlashBatchState`**

```kotlin
private val tagFlashState = TagFlashBatchState()
val tagFlashBatches: List<TagFlashBatch> get() = tagFlashState.batches

private fun applyTagFlashState(green: Set<String>, red: Set<String>): Long? =
    tagFlashState.apply(green, red)

private fun clearTagFlashBatch(batchId: Long) = tagFlashState.clear(batchId)
```

`TagActions.kt` 同步改接口：`setTagFlash(...): Long?`（返回批次号）、`clearTagFlash(batchId: Long)`。

**(3) `TagActionsImpl.kt`：定时器带自己那批的号，在 `scope.launch` 内启动**

```kotlin
val batchId = withContext(Dispatchers.Main) { setTagFlash(result.greenUris, result.redUris) }
if (batchId != null) {
    launch {                                     // 协程在 operation scope 里，不抢主线程
        delay(TagFlashTiming.CLEAR_AFTER_MILLIS)  // 10700ms，常量不动
        clearTagFlash(batchId)                   // 带号：只清自己那批
    }
}
```

`batchId` 是局部变量，定时器只认这个号 → 先到的定时器绝不可能清掉后一批。

**(4) `SimplifiedImageCard.kt`：卡片认批次号，不认颜色**

```kotlin
LaunchedEffect(flashBatchId) {   // 重播的钥匙从颜色换成批次号
    if (flashColor != null) { snapTo(0f); animateTo(FLASH_TOTAL_MILLIS, tween(10500, LinearEasing)) }
    else { snapTo(0f) }
}
```

**(5) `AlbumDetailGrid.kt`（多选网格 `:316` 与普通网格 `:404` 两处）**

```kotlin
val flashBatch = flashBatchFor(tagFlashBatches, image.uri.toString())
val flashColor = when {
    flashBatch?.green?.contains(image.uri.toString()) == true -> StatusColors.Success
    flashBatch?.red?.contains(image.uri.toString())    == true -> StatusColors.Danger
    else -> null
}
// 传 flashBatchId = flashBatch?.id；不在本批的格子 = null → 不闪
```

`AlbumDetailScreen.kt:338` 传 `tagFlashBatches = viewModel.tagFlashBatches`，整条链通。

**(6) 观感参数一律不动**：`TagFlashOverlay` 的几何 / alpha / 缓动，`SWEEP_MILLIS=500`、`DISPLAY_MILLIS=10000`、`CLEAR_AFTER_MILLIS=10700` 都照旧。修的是「信号有损 + 清理踩踏」，不是外观。

**为什么保留「多个批次」而不是「只保留最新一批」**：要求是「重叠批次各自播满」。若只留最新一批，第二批发出去时第一批的图立刻被顶掉，辉光当场断，清理侧再正确也救不回来。所以保留所有活着的批次，各自按号到期清除；`markFor` 取最新那批，保证同一张图只显示最新颜色。

### 为什么不能只加 `delay(100)`

T1 的漏播是「key 根本不变」，等多久都不会触发重播；T2/T3 是「定时器没有代次」，等多久也会被更早的定时器清掉。**加 sleep 只能掩盖时序，改不动这两条。**

---

## 6. 验收判据（确定性，不靠等时间）

### 6.1 修复后的验收测试（`TagFlashClearGuardTest.kt`，5 条，全部真断言、零 `@Ignore`）

虚拟时钟（`StandardTestDispatcher` + `runTest`）驱动，零真实等待；`TagFlashBatchState` 是**生产代码**，挂在 `TagActionsImpl` 的两个回调上，于是「下发 → 排定时器 → 到期按号清」整条链路真实跑到：

| 用例 | 断言口径（虚拟时间） | 守的是哪条根因 |
|---|---|---|
| `单批闪烁在自己到期后清除` | t=10600 仍 `markFor("uri-a") != null`；t=10700 清空、`batches` 归零 | 守住现状（清除点 ≥ 动画总长） |
| `下一批的闪烁不得被上一批的定时器抹掉`（原 `@Ignore`，现已转真断言） | op1@t=0、op2@t=1000；t=10699 时 `uri-b` 仍在、t=10700 时 `uri-a` 清掉而 `uri-b` 的 `id` 仍为 2、t=11700 才清空 | **根因②** |
| `同色第二批必然重播` | 同一张图、同一颜色连打两次，两次批次号不同（1 与 2）、`batches.size==2`、绿色集合与上一批相同 | **根因①** |
| `重叠批次各自播满` | batch1@t=0={uri-a,uri-b}、batch2@t=1000={uri-c}；t=10699 三张都在，t=10700 时 a/b 清掉而 c 的 `id` 仍为 2，t=11700 才清空 | **根因②** |
| `不同批次的图互不误闪` | batch2 不含 `uri-a`；`markFor("uri-a").id` 仍是 1、`markFor("uri-b").id` 是 2、从未出现的 `uri-zzz` 恒为 `null` | 批次互不串色/串号 |

> 前一轮「同色第二批」在旧 API 下写不出来（两次写入 `equals` 相等、无可观测差异）；引入批次号后，那条堵点已解除。

### 6.1.1 修复前红证实测（历史证据，已在 CI 上跑过，不是推断）

摘掉 `@Ignore` 的旧用例推上 PR #22，CI（run `49639154312`）结果：

```
tests=3 skipped=0 failures=1 errors=0
java.lang.AssertionError: expected:<[uri-b]> but was:<[]>
```

且 `test-results/` 里**全仓只有本类一条失败** —— 断言点正是 t=10700 时第二批的 green 已被第一批的清理定时器抹成空集。恢复 `@Ignore` 后 CI 转绿（run `49640891628`，`tests=3 skipped=1 failures=0`）。修复后该用例去掉 `@Ignore` 并扩成 5 条，见上表。

### 6.2 变异测试（`scripts/mutation_test.py`，只新增、不改既有判据）

既有 `tag_flash` 目标（`TagFlashOverlay.kt`，10 个变异体，覆盖扫过半径 / 软边 / 缓动 / 时长）原样保留，观感判据一条没动。

新增目标 `tag_flash_batch`（`feature/tag/model/TagFlashBatch.kt`，`--tests *TagFlashClearGuardTest*`）7 个变异体：

```
1. 空批守卫 && → ||        → 只红 / 只绿的批次整批不发辉光（红-only 第二批抓住）
2. id = nextId + 1 → nextId → 批次号不自增，同色不重播
3. + batch → listOf(batch)  → 只留最新一批，重叠批次里先到的图立刻断闪
4. filterNot → emptyList()   → 定时器退回「谁先到谁清空全局」（根因② 回归）
5. filterNot → filter        → 清理条件反了：该清的没清、没到期的反被删
6. lastOrNull → firstOrNull  → 同一张图连两批时取到旧批次（旧号/旧色）
7. green||red → 只 green     → 红闪判定被摘掉，已存在图不闪
```

全部应被 `TagFlashClearGuardTest` 抓住（killed）。

---

## 7. 真机复现步骤

1. 选一张图 → 打标签「A」→ 看到绿闪；
2. **10 秒内**再选同一张 → 打标签「B」；
3. 第二次**没有任何整格染色 / 圆形扩张**（T1）；若两次间隔取 ~10.7s，第二次**一张都不闪**（T2）。
4. 换一批：第一次选 {1,2} 打标签，10s 内第二次选 {1,2,3} → 只有 3 闪，1、2 不闪（T5）。

---

## 8. 涉及文件索引

| 文件 | 相关行 | 作用 |
|---|---|---|
| `feature/tag/model/TagFlashBatch.kt` | 全文（新增） | 批次状态机：`apply` 换新号、`clear` 按号清、`markFor` 取最新批 |
| `MainViewModel.kt` | flash 状态段 | 持有 `TagFlashBatchState`；`applyTagFlashState` / `clearTagFlashBatch` |
| `TagActions.kt` | 接口 | `setTagFlash(...): Long?`、`clearTagFlash(batchId: Long)` |
| `TagActionsImpl.kt` | 批量添加标签处 | 写状态拿到批次号，在 `scope.launch` 内排带号清理定时器 |
| `SimplifiedImageCard.kt` | 动画驱动处 | `LaunchedEffect(flashBatchId)`：重播认批次号不认颜色 |
| `AlbumDetailGrid.kt` | 87-88, 316, 404 附近 | 逐格算 flashColor + 传 `flashBatchId` |
| `AlbumDetailScreen.kt` | 338 附近 | 把 `tagFlashBatches` 透传给网格 |
| `TagFlashOverlay.kt` | 58-98 | 时间轴纯函数（观感，未改） |
| `TagFlashTiming.kt` | 20-35 | 500 / 10000 / 10700（未改） |
| `TagViewModelNew.kt` | 460-486 | 批次结果（green/red 的产出，未改） |
| `feature/tag/manager/TagFlashClearGuardTest.kt` | 全文 | 5 条验收测试（虚拟时钟，真实状态机） |
| `scripts/mutation_test.py` | `tag_flash` / `tag_flash_batch` 目标 | 观感 10 变异体保留 + 新增 7 个批次变异体 |