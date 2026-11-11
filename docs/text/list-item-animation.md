# 列表增删动画

> 关注点：网格/列表项在增删与重排时有动画，不出现突变。
> 优先级：P2　｜　依赖：无　｜　触架构：否

## 问题

`animateItem()`（Compose 列表增删/重排动画）全仓仅 **5 处**：

| 位置 | 用在哪 |
|---|---|
| `ui/screens/AlbumDetailGrid.kt:281,360` | 相册详情两个网格 |
| `ui/screens/AlbumGridScreen.kt:238` | 相册网格 |
| `ui/screens/SubTagAlbumScreen.kt:349` | 子标签相册 |
| `ui/screens/TagSelectionGridScreen.kt:180` | 标签选择网格 |

而使用 `LazyVerticalGrid`/`LazyColumn` 的文件有 **19 处**（`AlbumsScreen`、`AlbumEditScreen`、`SettingsScreen`、`AllMediaScreen`、`ImagePickerActivity`、`TagGroupNavigationBar`…）。→ **大多数列表删除/移动某项时直接跳变，无动画**。

## 期望

1. **补齐 `animateItem()`**：所有承载「可增删/可重排」内容的 `Lazy*` 项加 `.animateItem()`。重点：
   - `AlbumsScreen`（相册增删/重命名排序）
   - 标签列表（`TagListContent`、`TagGroupNavigationBar`）
   - `AllMediaScreen`
2. **选择模式下批量删除**走动画，避免整屏闪变。

## 边界与确认项

- `animateItem()` 在超长列表（1000+）有性能成本，需配合 `list-performance.md` 的 `contentType`；**只在可视长列表加**，超长网格按需。
- debug 模式转场已为 0ms（`pageSlideMillis`），但 `animateItem` 独立于该常量，截图测试需注意动画抖动 → 可考虑 debug 下同样关闭。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **主要网格都已加 animateItem**（相册列表是重点）：
   ```bash
   rg -c 'animateItem' $PKG/ui/screens/AlbumsScreen.kt
   ```
   期望：`≥ 1`（当前 0）
2. **animateItem 覆盖数上升**：
   ```bash
   rg -o 'animateItem' $PKG/ui | wc -l
   ```
   期望：`≥ 8`（当前 5）
3. **不破功能 + 视觉不回退**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
