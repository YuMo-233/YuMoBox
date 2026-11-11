# 上下滑返回 + Compose 缩放/双击

> 关注点：补齐主流相册的手势——全屏页上下滑关闭、网格缩放、双击放大。
> 优先级：P3　｜　依赖：无　｜　触架构：否

## 问题

Compose 层手势能力几乎空白：

| 手势 | 现状 |
|---|---|
| 左右滑切图 | 仅 View 侧 `ViewPager2`（`PhotoViewerActivity.kt:808`）；**Compose 层无 `HorizontalPager`**（0） |
| 双指捏合缩放 | 仅 View 侧 PhotoView；**Compose 层无 `transformable`/`detectTransformGestures`**（0） |
| 双击放大 | 仅 View 侧（`PhotoViewerActivity.kt:1288`）；Compose 层无 |
| 上下滑返回（drag-to-dismiss） | **完全无**（全仓 0） |
| 长按多选 | 有（`SimplifiedImageCard.kt:156` 手写 pointerInput + 400ms） |
| 滑动多选 | 有（`SlideSelectionHandler` / `PictureSelectorStyleDragHandler`） |

`pointerInput` 19 处、`detectTapGestures` 7 处、`detectDragGestures` 4 处 —— 都是零散手写，无统一手势封装。

## 期望

1. **全屏看图加「下滑关闭」**：优先在 View 侧 `PhotoViewerActivity` 做（见 `photoviewer-incremental.md`）；若未来 Compose 化再迁。
2. **网格双击放大（可选）**：主流相册有，但当前架构网格→全屏是切 Activity，双击放大语义需先定（放大后仍进全屏？）。
3. **统一手势封装**：把零散 pointerInput 收口成可复用 Modifier（如 `Modifier.longPressToSelect()`），避免每处手写。

## 边界与确认项

- 该议题与 `photoviewer-incremental.md` 的「下滑关闭」有重叠 → **以看图层那份为准**，本议题只保留「Compose 网格层缩放/双击 + 手势封装」。
- 双击放大在「点击即进全屏」的现有交互下有歧义 → **需郁酱确认是否要**。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **手势封装存在**（若做统一封装）：
   ```bash
   rg -l 'fun Modifier\.(longPressToSelect|pressFeedback)' $PKG/ui | wc -l
   ```
   期望：`≥ 1`（若不做封装则记为「不做」）
2. **下滑关闭在看图层已实现**（与 photoviewer 议题交叉验收）：
   ```bash
   rg -n 'dragToDismiss|onDragClose|ViewDragHelper' $PKG/ui/components/PhotoViewerActivity.kt | wc -l
   ```
   期望：`≥ 1`
3. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
