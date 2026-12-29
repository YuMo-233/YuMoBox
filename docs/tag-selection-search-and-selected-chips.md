# 编辑标签页：搜索框「确定」清空 + 已选标签条 设计方案（阶段一）

> 基线：`YuMoBox/master` @ `f5e7dc8`（1.1.6，versionCode 58）。本文所有行号均以该提交为准。本轮只做调查与方案，不改产品代码；交付 = 本文 + 视觉稿 PNG。

## 0. 结论先行（大白话）
1. 页面没找错：菜单「编辑标签」→ `showTagSelectionDialog()` → `MainActivity` 全屏渲染 `TagSelectionScreen`（标题「选择标签」）。不是 `AddTagReferenceDialog`，也不是 `TagGroupNavigationBar` 的「编辑标签组」。
2. 键盘「确定」现在是空的：搜索框 `singleLine = true` 且没配 `keyboardOptions`/`keyboardActions`，动作键落到默认 `ImeAction.Done`，中文输入法显示成「确定」；因为没绑 `onDone`，按了不清空。改成显式 `ImeAction.Done` + `onDone` 清空 `searchQuery` 即可，不碰任何业务逻辑。
3. 已选标签条推荐【方案 A】：搜索行正下方固定一条单行、可横向滑、用 Material3 `InputChip` 的已选条，0 个时整条消失。它插在 `Column` 流里，列表 `weight(1f)` 自动让出高度，因此不遮挡顶栏/底栏，也不把任何元素挤出屏幕。

## A. 键盘「确定」清空搜索

### A1. 现状：为什么是「确定」、为什么按了没反应
- 搜索框：`TagSelectionScreen.kt:233-249`，只写了 `singleLine = true`（248 行），没有 `keyboardOptions`，也没有 `keyboardActions`。
- 该文件没有 import `KeyboardOptions` / `KeyboardActions` / `ImeAction`（37 行只有 `LocalSoftwareKeyboardController`；另有图标 `KeyboardArrowRight`，与输入法无关）。
- `singleLine = true` 的单行输入框，未指定时的默认 IME 动作是 `ImeAction.Done`；系统中文输入法把 `Done` 渲染为「确定」。
- 没提供 `KeyboardActions.onDone`，所以按「确定」不触发任何应用逻辑，搜索词原样保留——这就是主人看到的现象。

### A2. 准确改法（只改搜索框，不改业务）
位置：`TagSelectionScreen.kt:248`，把 `singleLine = true` 扩展为：

```kotlin
singleLine = true,
keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
keyboardActions = KeyboardActions(
    onDone = {
        if (searchQuery.isNotEmpty()) {
            searchQuery = ""           // 清空搜索 → 列表自动回到当前分组全量
            // 故意不调用 keyboardController?.hide()：保持焦点和键盘，方便直接搜下一个
        } else {
            keyboardController?.hide() // 空搜索时收起键盘，保留一个随手收键盘的入口
        }
    }
)
```

新增 3 个 import（文件顶部）：
```kotlin
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
```

逐条回答任务问题：
- 键是什么：默认 `ImeAction.Done`（中文输入法显示「确定」）。改后仍用 `ImeAction.Done`，键面文字不变，符合主人说的「确定」。若想显示「搜索」可改 `ImeAction.Search` + `onSearch`，但那会改掉键面文字，不推荐。
- 清空后回到哪：`searchQuery = ""` 后，过滤逻辑（`remember(withRefs, withoutRefs, searchQuery, ...)`，302-304 行；`if (searchQuery.isBlank())`，305 行）重新计算，列表回到「当前分组」的分组列表。正是主人要的「清掉当前搜索、回到全部再搜下一个」。
- 是否保留焦点/键盘：保留。`onDone` 里不清空焦点、不调用 `hide()`。Compose 不会因为触发了 IME 动作就自动收键盘，键盘显隐由 `SoftwareKeyboardController`（73 行）控制；不 hide 就保持展开，光标仍在框内，可直接输入下一个词。
- 会不会触发创建标签：不会。`handleCreateTag`（180 行定义）只绑定在加号 `IconButton`（253 行 `onClick = { handleCreateTag() }`），全文件仅此一处调用；`onDone` 与它无关。
- 其他副作用：`onDone` 只写 `searchQuery` 状态，不碰 `selectedTagIds`、不碰 `onConfirm/onRemove/onCancel`，无副作用。

### A3. 边界情况与取舍
- 搜索框空 + 按「确定」：**收起键盘**（`keyboardController?.hide()`）。理由：① 保留一个「不搜了随手收键盘」的入口，符合输入法 Done 的旧习惯；② 避免出现「按了没反应」的死键。备选是「空时什么都不做」，但那会让空状态的「确定」变成无效键，体验更差。→ 选「空时收键盘」。
- 连续搜下一个：非空时按「确定」→ 清空 + 键盘不收 + 焦点保留 → 直接敲下一个词，全程不用把手移到屏幕。
- 中文输入法 composing（拼音候选未上屏）时按「确定」：输入法先把候选上屏（提交 composition），`onValueChange` 收到完整文本写进 `searchQuery`，随后才触发 `onDone`。所以 `onDone` 里的 `searchQuery = ""` 清掉的是「已上屏完整文本 + 候选」，不会残留半截拼音。顺序：上屏 → onValueChange → onDone。
- 第三方输入法：Compose 侧不自动收键盘；若个别输入法在 Done 时自行收起，再补一行 `keyboardController?.show()` 兜底（默认系统/Gboard/搜狗在应用不主动 hide 时保持展开）。

## B. 已选标签展示（设计主体）

### B1. 现状测量（可压缩空间在哪）
布局链（`TagSelectionScreen.kt`，master）：
- `Column(fillMaxSize)`（198）
  - `TopAppBar`（202）默认高 64dp，固定。
  - 搜索 `Row`（226）：`fillMaxWidth().padding(horizontal=16.dp, vertical=8.dp)`（229），`OutlinedTextField(... weight(1f), singleLine=true)`（236/248，M3 最小高 56dp）+ 加号 `IconButton(40.dp)`（约 258）→ 行高 ≈ 56 + 8×2 = **72dp**，固定。
  - 标签列表：`LazyColumn(... .weight(1f))`（320/323，`contentPadding = PaddingValues(horizontal=16.dp, vertical=8.dp)`），**唯一可压缩空间**。
  - `BottomAppBar`（426-431）：`height(72.dp).navigationBarsPadding()`，内含「移除 / 取消 / 确定」（441-460），固定。
- 屏幕按 360×800dp：固定部分 ≈ 状态栏24 + 顶栏64 + 搜索行72 + 底栏72 + 手势条24 = **256dp**；列表可用 ≈ **544dp**。插入 48dp 已选条后列表 ≈ **496dp**，仍约 8–9 个 56dp 行。
- 结论：在 `Column` 流里、搜索行与列表之间插一条固定 48dp 的已选条，只会让列表少 48dp（列表本来可滚动、可缩），**不会遮挡 TopAppBar / BottomAppBar，也不会把任何元素挤到屏幕外**。底部 72dp 已被三个按钮占满，已选条不能贴底去抢这块。

### B2. 三个候选方案 + 对比
- 方案 A（推荐）：搜索行下方固定单行已选条，`LazyRow` + `InputChip`，0 个整条隐藏。
- 方案 B：贴底，`BottomAppBar` 上方固定条。
- 方案 C：列表顶部可折叠「已选 N 个」面板，展开后多行 `FlowRow`。

| 维度 | A 搜索行下固定单行 | B 贴底固定条 | C 可折叠面板 |
|---|---|---|---|
| 遮挡风险 | 无（列内流式，列表 weight 收缩） | 无，但与底部按钮挤在一起 | 展开时多行占高、明显挤压列表 |
| 是否始终可见 | 是 | 是 | 收起时**不可见**，违背「显示已选」 |
| 单手/点击成本 | 最低：紧贴搜索，拇指直达 | 中：要往下够，离搜索/列表远 | 中：先点展开再点击 |
| 大量已选 | 单行横滑，高度不变 | 单行横滑，高度不变 | 换行 FlowRow，越多越高 |
| M3 风格贴合 | 高（`InputChip` 原生） | 低（BottomAppBar 内塞 chips 非规范） | 中 |
| 实现复杂度 | 低 | 中 | 中高 |

**推荐 A**：同时满足三条硬要求——不遮挡（列内流式 + 列表 `weight(1f)` + 0 个隐藏为 0dp）、始终一眼可见、单手点击成本最低；且用 Material3 原生 `InputChip`，和现有 `FilterChip`（`SettingsScreen.kt:261`、`WatermarkEditorDialog.kt:123`）同一套视觉语言。

### B3. 已选条具体规格
- 放哪：搜索 `Row`（226–261）之后、标签列表 `if`（264）之前，作为 `Column` 的一个固定子项。
- 组件：`InputChip`（M3）。整块 `onClick` 即取消；`trailingIcon` 放 `Close` 作视觉提示。

```kotlin
InputChip(
    selected = true,
    onClick = { onToggleTag(id) },
    label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    trailingIcon = { Icon(Icons.Default.Close, contentDescription = "取消选中") },
    modifier = Modifier.heightIn(max = 32.dp)
)
```

- 颜色（沿用现有主题，不另创）：容器 `secondaryContainer`＝`primaryStrokeColor@20%`（薰衣草浅紫），文字 `onSecondaryContainer`＝`#2D3436`，× `onSurfaceVariant`＝`#636E72`；与列表勾选 `Checkbox` 的 `primary`（accent `#9B59B6`）同属紫色系。圆角：M3 `InputChip` 默认 8dp，与现有 `FilterChip` 一致。
- 过长 / 多个：label 单行 `Ellipsis`，chip 内容最大宽约 160dp；多个用 `LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 16.dp))` 单行横向滚动，**不换行**。
- 高度预算：条高 **48dp**（chip ≤32dp + 上下各 8dp padding）；0 个已选时 `AnimatedVisibility(visible = selectedTagIds.isNotEmpty())` 隐藏为 **0dp**，不占位、不遮挡。
- 点一下即取消的数据流：`InputChip.onClick` → `onToggleTag(id)`（`MainActivity.kt:901`）→ `TagViewModelNew.kt:831 toggleTagSelection` → `TagDialogState.kt:176 toggleTagSelectionForOperation`：`selectedTagIdsForOperation = if (contains) -id else +id`，**纯集合增删，无父子联动**。列表项 `isSelected = id in selectedTagIds`（332/363/406 等）随之同步，底部「移除/确定」的 `enabled = selectedTagIds.isNotEmpty()`（443/458）也自动更新。→ 数据流只走 `selectedTagIds` 一个入口，安全。
- 已选标签名从哪取：① 先用 `tags: List<TagWithChildren>` 的 `tag`（根，`TagEntity.name`）+ `children`（子，`TagEntity.name`）建 `id -> name` 映射；② 「被引用子标签」`referencedTags` 只有 `childTagId`、没有 name（`TagEntities.kt` 的 `TagWithChildren`），以及不在当前分组 / 已被删除的 id，用现成的 `viewModel.getTagNameById(id)`（`TagViewModelNew.kt:846`）异步补名——正是树里 776-795、1092-1110 行在用的兜底方式；③ 仍查不到的渲染兜底 chip「标签#id」，**仍可点击取消**，不丢已选项。

### B4. 视觉稿
- 路径：`docs/tag-selection-selected-chips-mockup.png`（脚本 `docs/tag-selection-selected-chips-mockup.py` 生成）。
- 内容：左侧按真实 dp→px（密度 3，360×800dp）画的整页——状态栏 / 标题栏 / 搜索行 / 已选条（4 个已选 chip）/ 分组列表若干项 / 底部栏；右侧编号图例，标出已选条位置、单个 chip 点 × 或整块取消。颜色/圆角取自 `ui/theme`（薰衣草梦·浅色）。

### B5. 实现与测试计划（本轮不写）
- 改哪些文件/段：
  1. `ui/screens/TagSelectionScreen.kt`：搜索框 248 行后加 `keyboardOptions`/`keyboardActions`（A2），顶部加 3 个 import；搜索 `Row` 之后、列表 `if` 之前插入 `SelectedTagBar(...)`，传 `selectedTagIds`、`onToggleTag`、名称表。
  2. 新增 `SelectedTagBar` composable 与 `buildSelectedChips` 纯函数（建议独立文件 `ui/screens/components/SelectedTagBar.kt`，便于单测/复用）。
- 新增纯函数/可单测：`buildSelectedChips(tags, selectedIds, resolvedNames): List<SelectedChip>`（名称、顺序：先根后子按 `tags` 顺序、未知 id 兜底「标签#id」）；`onRemove(id) = onToggleTag(id)`（可测调用次数与参数）。
- 回归测试（Compose UI + 单元，云端 CI 跑）：
  1. 非空搜索按 `ImeAction.Done` → `searchQuery` 变空、列表回到全量、焦点仍在、未调用 `handleCreateTag`、键盘未 hide。
  2. 空搜索按 Done → 收键盘、不崩。
  3. 0 已选 → 已选条不显示；N 已选 → chip 数 == 命中 id 数、名称正确。
  4. 点 chip → `onToggleTag(id)` 调用一次；对应列表 Checkbox 取消勾选；底部「移除/确定」enable 同步。
  5. 未知 id → 「标签#id」且可取消。
  6. 长名 → 单行省略不换行；多个 → 横滑、条高恒 48dp。
  7. 既有功能回归：拼音搜索、移除、取消、确定、子标签网格/虚拟相册覆盖层不受影响。

## C. 行号证据汇总（master `f5e7dc8`）
| 事实 | 位置 |
|---|---|
| 「编辑标签」菜单（详情页） | `AlbumDetailScreen.kt:245-246` |
| 「编辑标签」菜单（网格页） | `AlbumGridScreen.kt:200-201` |
| 全屏页面渲染与数据注入 | `MainActivity.kt:898-908`（`selectedTagIds` 900、`onToggleTag` 901） |
| 页面声明 / 已选集合 / 搜索状态 / 键盘控制器 | `TagSelectionScreen.kt:55 / 57 / 69 / 73` |
| 搜索框（无 keyboardOptions/Actions） | `TagSelectionScreen.kt:233-249`（`singleLine` 248） |
| 创建按钮（唯一 `handleCreateTag` 绑定） | `TagSelectionScreen.kt:251-262`（函数 180） |
| 列表唯一可压缩空间 | `TagSelectionScreen.kt:320-323`（`weight(1f)`） |
| 搜索为空走分组列表分支 | `TagSelectionScreen.kt:303 / 305` |
| 底部栏三按钮 | `TagSelectionScreen.kt:426-431 / 441-460` |
| 已选增删（纯集合，无父子联动） | `TagViewModelNew.kt:831-833` → `TagDialogState.kt:176-182` |
| 已选异步补名 / 兜底「标签#id」 | `TagViewModelNew.kt:846`；`TagSelectionScreen.kt:776-795 / 1092-1110` |
| 主题（默认薰衣草梦浅色） | `ui/theme/Theme.kt`、`ui/theme/Color.kt` |
| 现有 `FilterChip` 风格参照 | `SettingsScreen.kt:261`、`WatermarkEditorDialog.kt:123` |
