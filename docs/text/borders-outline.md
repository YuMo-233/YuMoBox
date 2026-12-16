# 边框统一（宽度 / 色源）

> 关注点：边框宽度与颜色来源统一，消除硬编码色与三套宽度。
> 优先级：P2　｜　依赖：color-semantic-mapping　｜　触架构：否

## 问题

`Modifier.border(...)` 全仓仅 5 处，但**宽度 3 种、颜色来源 3 种**：

| 位置 | 宽度 | 颜色来源 |
|---|---|---|
| `ui/components/AlbumCard.kt:75` | 2.dp | 主题 `secondary`（= primaryStrokeColor） |
| `ui/screens/AlbumEditScreen.kt:190` | 2.dp | 主题 `baseStrokeColor` |
| `ui/components/CreateAlbumCard.kt:23` | 1.5.dp | `colorScheme.outline.copy(alpha=0.4f)` |
| `ui/components/DragScrollThumb.kt:398` | 1.5.dp | `colorScheme.primary` |
| `ui/components/SimplifiedImageCard.kt:239` | 3.dp | `flashBorderColor`（动效闪烁） |

- 宽度 1.5 / 2 / 3dp 三种，1.5dp 不在 4px 网格。
- 颜色来源：主题描边色、`outline`、`primary`、动效色 —— 三套语义。
- 另有 `MainActivity.kt:1114` 一处硬编码 `Color.Red.copy(alpha=0.9f)`（debug 定位框），需确认是否保留。

## 期望

1. **定 2 档边框宽度**（建议 `Border.Thin=1.dp` / `Border.Thick=2.dp`），1.5→1 或 2、3dp 仅限动效闪烁且注明。
2. **统一色源**：静态边框统一用 `colorScheme.outline`（或预设 `primaryStrokeColor`，选定一个），不再 primary/secondary 混用。
3. 硬编码红框：若为 debug 专用，包进 `BuildConfig.DEBUG` 判断或移出正式视觉。

## 边界与确认项

- 「卡片描边用 primaryStroke 还是 outline」需选定**唯一**语义色，这是现有马卡龙风格的一部分，**只统一不换色**。
- 3dp 闪烁边框是动效（`SimplifiedImageCard` 选中闪烁），属特例，保留但注释。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **边框宽度只取 {1,2}**（3dp 动效特例在白名单）：
   ```bash
   rg -U --no-filename -o '\.border\([^)]*?width\s*=\s*([0-9.]+)\.dp' -r '$1' $PKG/ui \
     | rg -v '^(1|2|3)$' | wc -l
   ```
   期望：`= 0`（当前 1.5dp 2 处 → 0）
   > 注：`AlbumCard` / `AlbumEditScreen` / `CreateAlbumCard` / `DragScrollThumb` 用多行 `width = N.dp` 写法，故需 `-U` 多行模式。
2. **静态边框不再混用 primary/secondary**（确认唯一色源后）：
   ```bash
   rg -c '\.border\([^)]*colorScheme\.primary' $PKG/ui | wc -l
   ```
   期望：最终 `= 0`（改为统一色源）
3. **debug 硬编码红已隔离或移除**：
   ```bash
   rg -n 'Color\.Red\.copy' $PKG/MainActivity.kt | wc -l
   ```
   期望：`= 0`，或确认其被 `BuildConfig.DEBUG` 包裹（`rg -B3 'Color.Red.copy' $PKG/MainActivity.kt | rg -c 'DEBUG'` → `≥ 1`）
4. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
