# 滚动指示一致性

> 关注点：哪些列表有滚动指示、哪些没有；有的话外观是否统一。
> 优先级：P2　｜　依赖：tokens-spacing-radius　｜　触架构：否

## 问题

项目有**两套自绘滚动指示**，外观不同、覆盖不一致：

1. **`ScrollProgressBar.kt`**：横向、高 3dp、**直角**、primary 前景 + surfaceVariant 底、左右各 16dp 内缩、固定在 AppBar 之下。进度源是 `visibleItems/2` 近似（`AlbumDetailScreen.kt:135`、`AlbumGridScreen.kt:92`），**非真实滚动比例**。
2. **`DragScrollThumb.kt`**：右侧竖向胶囊 26×60dp、圆角 13dp、surface 底 + 1.5dp primary 描边、贴右 4dp、静止 2500ms 淡出、**无点击语义**。

覆盖：

| 有指示 | 完全没有 |
|---|---|
| `AlbumGridScreen`（进度条+胶囊）、`AlbumDetailScreen`（进度条+胶囊）、`AllMediaScreen`（仅胶囊） | `AlbumsScreen`、`SettingsScreen`、`TagSelectionScreen`、`TagSelectionGridScreen`、`SubTagAlbumScreen`、`TagListContent`、`TagGroupNavigationBar`、`AlbumSelectionScreen`、`AlbumEditScreen`、`ImagePickerActivity`、`TagSelectionDialog` |

全仓**无原生 scrollbar**（无 `rememberScrollbarAdapter`）。同类列表有的有、有的没有，观感割裂。

## 期望

1. **明确策略**：照片网格类（数量大、需定位）统一用「胶囊拖拽条 + 顶部进度条」；普通设置/标签列表**不加**自绘指示（依赖系统滚动惯性即可），或统一都加。
2. **统一外观**：进度条与胶囊的颜色/圆角/宽度接 Token（`tokens-spacing-radius.md`）。
3. **进度条语义修正**：若保留，改为真实滚动比例，而非 `visibleItems/2` 近似。

## 边界与确认项

- 「哪些列表该有指示」需郁酱定策略（推荐：仅照片网格有）。
- 进度条改真实比例会改变数值观感，属修正非倒退。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **两套指示共用 Token 圆角/宽度**（无硬编码 13dp / 3dp 散值）：
   ```bash
   rg -n 'RoundedCornerShape|\.height\(' $PKG/ui/components/ScrollProgressBar.kt $PKG/ui/components/DragScrollThumb.kt \
     | rg -o '[0-9]+\.dp' | rg -v '^(4|8|12|16|20|24|32)$' | wc -l
   ```
   期望：最终 `= 0`（或这些值改由 Token 提供）
2. **策略执行**：确认后，非网格列表不再各自实现指示；网格列表覆盖完整：
   ```bash
   rg -l 'DragScrollThumb|ScrollProgressBar' $PKG/ui/screens | wc -l
   ```
   期望：= 策略规定的文件数（人工对照清单）
3. **进度条真实比例**（若修正）：
   ```bash
   rg -n 'visibleItems\s*/\s*2|visibleItems/2' $PKG/ui | wc -l
   ```
   期望：`= 0`
4. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
