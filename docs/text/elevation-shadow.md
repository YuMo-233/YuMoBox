# 高度/阴影统一

> 关注点：把散乱的 elevation 值收口成固定层级，并明确「选中态用边框还是用 elevation」。
> 优先级：P1　｜　依赖：tokens-spacing-radius　｜　触架构：否

## 问题

标签抽屉和标签组管理卡片用 `Modifier.shadow(...)` 绘制投影。以下是归一化前的 elevation 盘点：

| elevation 值 | 次数 | 用途 |
|---|---|---|
| 0.dp | 7 | 卡片默认（AlbumCard / CreateAlbumCard / AlbumEditScreen…） |
| 2.dp | 3 | 设置项 / 选择项 |
| 4.dp | 1 | 选中态（TagGroupNavigationBar 条件值） |
| 8.dp | 4 | 弹层 / 抽屉 |

不统一点：

1. **中间档零散**：1/2/4/6dp 混在 0 与 8 之间，没有明确 scale。
2. **选中态混用 elevation**：`TagGroupNavigationBar.kt` 的管理卡片用边框表达选中，只有拖拽时投影才从 `Elevation.Raised` 升到 `Elevation.Overlay`；`TagSelectionDialog.kt` 则用 `if(isSelected) 2 else 0` 表达选中（见 `borders-outline.md`）。
3. 抽屉用 `tonalElevation = 8.dp` 叠色，并用 `Modifier.shadow` 绘制 8dp 投影（`TagManagerDrawer.kt`）；弹层用 `shadowElevation`/`elevation 8`。

## 期望

1. **定 3 档 elevation Token**（建议 `Elevation.Flat=0 / Raised=2 / Overlay=8`），全部 elevation 只能取这三档。4/6dp 归并到 2 或 8。
2. **明确选中态语言**：选中用**边框**（`borders-outline.md` 统一）或**背景色**表达，**不再用 elevation 变化**表达选中；把现有 `if(isSelected) 4 else 0` 类改动移除。
3. 弹层/抽屉统一用 `Overlay=8`；卡片统一 `Flat=0` 或 `Raised=2`。

## 边界与确认项

- **`if(isSelected) 升高` 是现有语言**：统一前需确认「选中态到底用什么表达」。若郁酱希望保留「选中浮起」观感，则本议题改为「固定选中=2dp」而非移除。
- 不改任何组件的实际视觉层级关系（卡片仍最平、弹层仍最浮），只把中间散值归并。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **elevation 只取 {0,2,8}**：
   ```bash
   rg --no-filename -o '(elevation|shadowElevation|tonalElevation)\s*=\s*([0-9]+)\.dp' -r '$2' $PKG/ui \
     | rg -v '^(0|2|8)$' | wc -l
   ```
   期望：`= 0`（当前 4/6 等散值 → 0）
2. **选中态不再用 elevation 三元**：
   ```bash
   rg -n 'if\s*\(isSelected\)\s*[0-9]+(\.[0-9]+)?\.dp\s*else' $PKG/ui | wc -l
   ```
   期望：`= 0`（`TagGroupNavigationBar` 的投影高度取决于拖拽状态，不计作选中态升高）
3. **Elevation Token 存在**：
   ```bash
   rg -c 'object Elevation|val Flat|val Raised|val Overlay' $PKG/ui/theme/*.kt
   ```
   期望：`≥ 3`
4. **不破功能 + 视觉不回退**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
