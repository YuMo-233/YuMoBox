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

### 改法

**(1) 状态改成「带代次的事件」—— `MainViewModel.kt:376-385`**

```kotlin
data class TagFlashEvent(val id: Long, val green: Set<String>, val red: Set<String>)

private var _tagFlashEvent by mutableStateOf<TagFlashEvent?>(null)
val tagFlashEvent: TagFlashEvent? get() = _tagFlashEvent
private var flashSeq = 0L

private fun applyTagFlashState(green: Set<String>, red: Set<String>) {
    // 内容相同也要产生新 id：这样「再打一次标签」对 UI 一定是可区分的
    _tagFlashEvent = if (green.isEmpty() && red.isEmpty()) null
                     else TagFlashEvent(++flashSeq, green, red)
}
```

**(2) 卡片按「事件 id」重播 —— `SimplifiedImageCard.kt:139 / :291`**

```kotlin
// 入参：flashEvent: TagFlashEvent?  （替代 flashColor: Color?）
val flashColor = flashEvent?.let { e ->
    when {
        e.green.contains(image.uri.toString()) -> StatusColors.Success
        e.red.contains(image.uri.toString())   -> StatusColors.Danger
        else -> null
    }
}
val flashToken = if (flashColor != null) flashEvent.id else null
LaunchedEffect(flashToken) { ... }   // 同色重复也换 id → 必重播；不在本批的格子 token=null → 不重播
```

`AlbumDetailGrid.kt:316-320` / `:402-406` 改成传 `flashEvent = viewModel.tagFlashEvent`（`AlbumDetailScreen.kt:338-339` 这条链）。

**(3) 清理只留一个 owner、天然去抖 —— 从 `TagActionsImpl.kt:101-104` 删掉 `launch{delay;clearTagFlash()}`，改在 `MainViewModel` 里：**

```kotlin
private var clearJob: Job? = null
private fun applyTagFlashState(green: Set<String>, red: Set<String>) {
    clearJob?.cancel()                       // 后一批让前一批的定时器失效
    _tagFlashEvent = if (green.isEmpty() && red.isEmpty()) null
                     else TagFlashEvent(++flashSeq, green, red)
    if (_tagFlashEvent != null) {
        clearJob = viewModelScope.launch {
            delay(TagFlashTiming.CLEAR_AFTER_MILLIS)
            _tagFlashEvent = null
        }
    }
}
```

这样「第 k 批的寿命」恒为 10700ms，与它是不是最后一批无关；任何**未来新增的打标签入口**自动正确（不用再记得加守卫）。

**(4) 顺带（次要）**：`CLEAR_AFTER_MILLIS - FLASH_TOTAL_MILLIS = 200ms` 余量偏薄，掉帧时 `delay` 先到会把边框硬切。建议余量 ≥ 500ms，或让清理由动画完成驱动。不是根因，可单独排。

### 为什么不能只加 `delay(100)`

T1 的漏播是「key 根本不变」，等多久都不会触发重播；T2/T3 是「定时器没有代次」，等多久也会被更早的定时器清掉。**加 sleep 只能掩盖时序，改不动这两条。**

---

## 6. 验收判据（确定性，不靠等时间）

### 6.1 已提交的失败测试（当前必红，已 `@Ignore` 保 CI 绿）

`app/src/test/java/com/example/yumoflatimagemanager/feature/tag/manager/TagFlashClearGuardTest.kt`
用 `StandardTestDispatcher` 的**虚拟时钟**驱动，零真实等待：

1. `单批闪烁在自己到期后清除` —— 绿（守住现状）；
2. `特征化_上一批的定时器会抹掉下一批` —— 绿，**把 bug 钉成可执行事实**；
3. `@Ignore 下一批的闪烁不得被上一批的定时器抹掉` —— **当前必红**；修复后去掉 `@Ignore` 即转绿，同时删掉第 2 条。

断言口径（虚拟时间）：op1@t=0、op2@t=1000（不同 URI，保证两次颜色都变），推进到 **t=10700** → 状态必须仍含 op2 的 green（现状：已被清空）；推进到 **t=11700** → 才允许清空。

#
### 6.1.1 红证实测（已在 CI 上跑过，不是推断）

把第 3 条的 `@Ignore` 摘掉推上去，PR #22 的 CI（run `49639154312`）结果：

```
tests=3 skipped=0 failures=1 errors=0
java.lang.AssertionError: expected:<[uri-b]> but was:<[]>
```

且 `test-results/` 里**全仓只有本类一条失败** —— 断言点正是 t=10700 时第二批的 green 已被第一批的清理定时器抹成空集。
恢复 `@Ignore` 后 CI 转绿（run `49635928757`，`tests=3 skipped=1 failures=0`）。
## 6.2 修复后必须补的测试（当前 API 下写不出来）

`同一张图连续两次同色打标签，第二次必须重播`：当前状态只有 `Set<String>`，两次写入 `equals` 相等，**UI 侧无任何可观测差异** —— 这条测试写不出来这件事本身，就是「触发信号有损」的证明。修复（引入 `TagFlashEvent.id`）后按下面写：

```kotlin
// 可控时钟：createComposeRule() + mainClock.autoAdvance = false
// 1) flashEvent = Event(id=1, green={uri}, red={})  → 断言 flashSweep 从 0 开始
// 2) mainClock.advanceTimeBy(600)                    → 断言 flashSweep == 1f
// 3) flashEvent = Event(id=2, green={uri}, red={})   → 断言 flashSweep 回到 0f（重播）
```

纯函数层的时间轴已由 `TagFlashOverlayTest` 覆盖，不动。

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
| `MainViewModel.kt` | 376-385 | flash 状态持有与写入 |
| `AlbumDetailScreen.kt` | 338-339 | 把状态透传给网格 |
| `AlbumDetailGrid.kt` | 87-88, 316-320, 402-406 | 逐格算 flashColor |
| `SimplifiedImageCard.kt` | 93, 139, 291-305, 350 | 动画驱动与染色层 |
| `TagFlashOverlay.kt` | 58-98 | 时间轴纯函数 |
| `TagFlashTiming.kt` | 20-35 | 500 / 10000 / 10700 |
| `TagActionsImpl.kt` | 78-105, 354-360 | 写状态 + 清理定时器 |
| `TagViewModelNew.kt` | 460-486 | 批次结果（green/red 的产出） |