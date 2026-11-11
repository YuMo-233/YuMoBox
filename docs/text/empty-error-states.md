# 空态与错误态

> 关注点：没有数据、加载失败、无权限时，给出统一、有引导的界面，而不是白屏或各写各的文本。
> 优先级：P2　｜　依赖：loading-placeholder　｜　触架构：否

## 问题

### 1. 空态：各写各的，无可复用组件

全是一处一写的 `Text`/`Column`，文案样式互不相干：

| 场景 | 位置 | 呈现 |
|---|---|---|
| 相册内无照片 | `AlbumDetailGrid.kt:183-204` | `"这里空荡荡的"` + kaomoji，无按钮 |
| 标签过滤为空 | `AlbumDetailGrid.kt:206-227` + `FilterEmptyHintItem` | 渐变风格 + 清除过滤动作（**唯一抽出的组件，仅此一处用**） |
| 全部媒体为空 | `AllMediaScreen.kt:29-93` | **完全没空态** → 纯白屏 |
| 相册列表为空 | `AlbumsScreen.kt` | **完全没空态** |
| 标签为空 | `TagSelectionScreen.kt:259`、`TagSelectionDialog.kt:155`、`TagListContent.kt:77/302` | 四份几乎相同文案，各写各的 |
| 子标签为空 | `TagSelectionGridScreen.kt:143`、`SubTagAlbumScreen.kt:326` | 两处独立实现 |
| 引用标签为空 | `ReferenceTagSortDialog.kt:164`、`AddTagReferenceDialog.kt:141` | 文案不一 |

### 2. 错误态：无统一呈现

- `OperationResultDialog.kt:27-103`（成功/失败图标 + message + 失败文件列表）**全文 0 调用**（`MainActivity.kt:119` 只 import）→ **死代码，从未显示**。
- 权限拒绝 → Toast（`MainActivity.kt:153/171/1344`）。
- 加载失败 → Toast（`AlbumDetailLayout.kt:104`）、内联红字（`SettingsScreen.kt:790-803`，**唯一带重试的错误 UI**）。
- 删除失败 → Toast（`DeleteOperations.kt:142/158`）。

## 期望

1. **抽 `EmptyState` 组件**（图标 + 标题 + 副文案 + 可选按钮），替换所有内联空态；补 `AllMediaScreen`/`AlbumsScreen` 缺失的空态。
2. **抽 `ErrorState` 组件**（图标 + message + 重试按钮），统一加载失败/权限/删除失败；把 `OperationResultDialog` 要么接入、要么删除。
3. 空态/错误态颜色接主题（`onSurfaceVariant` 等）。

## 边界与确认项

- 补空态会新增界面元素，但属「填写空白」非「改设计」。
- `OperationResultDialog` 是接入还是删除需确认（推荐：接入失败场景后删死代码）。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **统一空态组件存在**：
   ```bash
   rg -l 'fun EmptyState' $PKG/ui | wc -l
   ```
   期望：`= 1`
2. **两个白屏场景已补空态**：
   ```bash
   rg -c 'EmptyState' $PKG/ui/screens/AllMediaScreen.kt $PKG/ui/screens/AlbumsScreen.kt
   ```
   期望：每个文件 `≥ 1`
3. **统一错误态组件存在**：
   ```bash
   rg -l 'fun ErrorState' $PKG/ui | wc -l
   ```
   期望：`= 1`
4. **死代码已处理**（`OperationResultDialog` 当前 0 个真实调用点，仅 `MainActivity.kt:119` import）：
   ```bash
   rg -n 'OperationResultDialog\(' $PKG --glob '*.kt' -g '!**/OperationResultDialog.kt' | wc -l
   ```
   期望：接入后 `≥ 1`（当前 **0**）；若决定删除，则 `rg -l 'class OperationResultDialog|fun OperationResultDialog' $PKG | wc -l` → `= 0`
5. **不破功能 + 视觉不回退**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
