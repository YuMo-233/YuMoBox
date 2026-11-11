# 照片删除撤销

> 关注点：删除照片/视频后能撤销（与标签删除已有的撤销体验对齐）。
> 优先级：P2　｜　依赖：feedback-channel　｜　触架构：否（但涉及删除流程）

## 问题

**照片/视频删除没有撤销**：

- `feature/.../DeleteOperations.kt:107-165`：后台删除后仅 `Toast "已删除N张图片"`（`:130`），**无回调、无回收站**。
- 而**标签删除有完整撤销**：
  - 逻辑 `TagCrudManager.kt:209-300`（缓存全关联数据，`:295-299` 5 秒后丢弃缓存；`undoDeleteTag :305-`）。
  - UI `MainActivity.kt:1020-1051` → 自绘 `UndoSnackbar`（`:1208`，含进度条）。
  - 标签还有持久回收站 `TagRecycleManager`（`TagCrudManager.kt:236/262`）。
- 标签组删除也有撤销（`TagViewModelNew.kt:652-707 / 709-737`）。

→ 用户删除照片（最常用、最易误操作的动作）**反而没有后悔药**，而删除标签有。体验倒挂。

## 期望

1. **照片删除加撤销**：删除后弹 Snackbar「已删除 N 张 · 撤销」，5 秒内可恢复。
2. **复用现有机制**：与标签删除一致的「先缓存、后真删」模式（`TagCrudManager` 已有范式），或接入 `MainActivity` 现有 `UndoSnackbar` 宿主。
3. 与 `feedback-channel.md` 统一渠道（Snackbar 而非 Toast）。

## 边界与确认项

- **动删除流程**：需确认「延迟真删 vs 回收站」两种模式选哪种。**推荐「延迟真删」**（5 秒窗口，与标签一致），符合郁酱「让危险动作从流程消失」的偏好——撤销窗口内不落盘真删。
- 不改删除确认弹窗（`DeleteConfirmDialog` 保留）。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **照片删除有撤销入口**：
   ```bash
   rg -n 'undoDelete|onUndo' $PKG/feature --glob '*Delete*' | wc -l
   ```
   期望：`≥ 1`（当前 0）
2. **删除后走 Snackbar 而非仅 Toast**：
   ```bash
   rg -n 'DeleteOperations.kt' -l $PKG; rg -c 'showSnackbar|Snackbar|undo' $PKG/feature/*/DeleteOperations.kt 2>/dev/null | head
   ```
   期望：删除结果有 Snackbar/undo 通道（人工核对新增）
3. **不破功能 + 删除回归**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
