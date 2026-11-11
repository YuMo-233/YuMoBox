# 无障碍 + 字体缩放 + 大字体截断

> 关注点：TalkBack 能读懂界面、触控区域够大、系统放大字体不崩。
> 优先级：P2　｜　依赖：tokens-spacing-radius　｜　触架构：否

## 问题

### 1. contentDescription 覆盖不足
- `contentDescription = null` **30 处**（主动忽略，部分合理、部分缺失）。
- `contentDescription = "..."` 96 处、动态约 20 处。
- `semantics { }` 仅 **2 处**（`PixelArtImage.kt:275`、`SelectionBottomBar.kt:233`）。
- **完全没有** `stateDescription` / `Role` / `selected` / `heading` / `liveRegion` → 多选/展开等状态，TalkBack 不播报。

### 2. 触控目标小于 48dp
仓库 0 处 `minimumInteractiveComponentSize` / `defaultMinSize` 兜底，显式 `size(N.dp)` 直接压过 M3 的 48dp：
- `TagSelectionDialog.kt:489`、`TagSelectionScreen.kt:613/624/923/934`：`IconButton.size(20.dp)`。
- `TagGroupNavigationBar.kt:165/179`：36dp IconButton。
- `TagItemComponents.kt:181`：20dp 拖拽柄。
- `DragScrollThumb` 胶囊宽 26dp。

### 3. 大字体截断风险
硬编码 `fontSize = N.sp` **82 处**绕过 `Type.kt`（最小 11sp）；以下**固定高度容器**内文字在字体放大到 2.0x 时会挤压/截断：
- `AlbumCard.kt:68` 卡片 `height 160dp`（内含 `:197/:242` 文本）。
- `SelectionBottomBar.kt:72` Row 高 64dp + `fontSize 12.sp` 标签无 `maxLines`。
- `TagSelectionScreen.kt:419` / `TagSelectionGridScreen.kt:189` 72dp BottomAppBar。
- `TagGroupNavigationBar.kt:690/786`、`UntaggedTagItem.kt:76`、`AlbumDetailGrid.kt:695/708`。

## 期望

1. **补状态语义**：多选/选中/展开态补 `Modifier.semantics { selected = ...; stateDescription = ... }`；可点整块保持 `mergeDescendants`。
2. **触控目标 ≥48dp**：小图标按钮用 `Modifier.minimumInteractiveComponentSize()` 或包一层 48dp 可点区（**视觉图标仍可小**，只是热区变大）。
3. **大字体不崩**：固定高度容器改 `heightIn(min=...)` 或加 `maxLines + Ellipsis`；`fontSize` 收口到 `MaterialTheme.typography`（接 `typography-unification.md`）。

## 边界与确认项

- 触控热区变大**不改变视觉图标大小**，只扩大可点范围。
- 大字体适配以「2.0x 系统字号下不重叠、不截断关键文字」为验收。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **状态语义已补**（只看 `Modifier.semantics{}` 块内的状态，不含 Switch/Radio 的 `selected=` 参数）：
   ```bash
   rg -U -o 'semantics\([^)]*\)\s*\{[^}]*\b(stateDescription|selected)\s*=' $PKG/ui | wc -l
   ```
   期望：`≥ 1`（当前 0）

   > **口径修正（2026-11-11 实测）**：原正则 `semantics\s*\{` 只匹配无参调用，
   > 而实际常用写法是 `Modifier.semantics(mergeDescendants = true) { ... }`（带参数），
   > 原正则对带参形式永远 0 命中。放宽为 `semantics\([^)]*\)\s*\{` 后：
   > 实测 7 处命中（SelectionBottomBar 的可用/不可用态、SimplifiedImageCard 的已选/未选中态等）。
   > 注意：`SettingsScreen.kt` 等处的 `selected = config.mode == ...` 是 Switch/RadioButton 组件参数，**不是**无障碍语义，不计入本项。
2. **小触控目标已扩热区**（20/36dp IconButton 同处应有 minimumInteractive 或 48dp 包裹）：
   ```bash
   rg -n 'IconButton' $PKG/ui/components/TagSelectionDialog.kt -A2 | rg -c 'minimumInteractiveComponentSize|size\(48\.dp\)'
   ```
   期望：`≥ 1`
3. **固定高度+文本组合已加 maxLines**（抽查 SelectionBottomBar）：
   ```bash
   rg -n 'label' $PKG/ui/components/SelectionBottomBar.kt -A3 | rg -c 'maxLines'
   ```
   期望：`≥ 1`
4. **不破功能 + 视觉不回退**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
