# 反馈渠道统一（Toast → Snackbar）

> 关注点：同一种反馈（成功/失败/信息）在全应用走同一条渠道，不再 Toast 与 Snackbar 混用。
> 优先级：P2　｜　依赖：无　｜　触架构：否

## 问题

反馈渠道严重分裂：

- **`Toast.makeText`：95 处，分布在 20 个文件**（口径：全包 `rg -o 'Toast\.makeText' $PKG | wc -l`）。高密度：
  `TagViewModelNew.kt`(17)、`AppBarMenuHelper.kt`(8)、`MediaCloudActions.kt`(8)、`TagCrudManager.kt`(8)、`CopyMoveOperations.kt`(8)、`ShareActions.kt`(7)、`MediaCloudUploader.kt`(6)、`WatermarkOperations.kt`(5)、`MediaCloudDownloader.kt`(4)、`AlbumPrivacyManager.kt`(4)。
- **Compose Snackbar**：`showSnackbar` 仅 4 处（`MainActivity.kt` 自绘 `UndoSnackbar`/`ReferenceSnackbar`、`TagManagerDrawer.kt`、`TagSelectionDialog.kt`、`TagSelectionScreen.kt`）。

**同类反馈跨渠道**：
- 「标签删除成功」→ 自绘 Snackbar（可撤销）；「照片删除成功」→ Toast（不可撤销）。
- 「标签组恢复成功」→ Toast（`TagViewModelNew.kt:724`）；「标签组删除」→ Snackbar。

**Bug 线索**：`ui/drawer/components/TagGroupNavigationBar.kt:461` 直接 `SnackbarHostState().showSnackbar(...)` —— 临时新建的 state 没有对应 `SnackbarHost`，**该消息实际不会显示**。

## 期望

1. **定渠道策略**（建议）：
   - **需撤销/需操作**的反馈 → Snackbar（带 action）。
   - **短暂信息**（排序已切换、模式提示）→ Snackbar 或轻量提示条，取代 Toast。
   - **错误** → Snackbar（error 配色）或统一错误组件（见 `empty-error-states.md`）。
2. **抽统一入口**：一个 `AppSnackbarHostState` + `showMessage(...)` 封装，业务层不再裸调 `Toast.makeText`。
3. **修 `TagGroupNavigationBar.kt:461` 的失效 Snackbar**：改用页面级 `SnackbarHostState`。

## 边界与确认项

- 迁移 93 处 Toast 是**大工程**，建议**分批**（先高频模块）。
- 部分 Toast 在非 Compose 上下文（如 View 侧 `PhotoViewerActivity`），需保留 Toast 或单独处理。
- 不改任何提示文案。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **Toast 数量下降**（分批，最终目标）：
   ```bash
   rg -o 'Toast\.makeText' $PKG | wc -l
   ```
   期望：最终 `= 0`（当前 **95** → 每批降低；View 侧特例列入豁免）
2. **统一 Snackbar 入口存在**：
   ```bash
   rg -l 'fun showMessage|AppSnackbarHostState' $PKG/ui | wc -l
   ```
   期望：`= 1`
3. **失效 Snackbar 已修**（不再临时新建 state）：
   ```bash
   rg -n 'SnackbarHostState\(\)\.showSnackbar' $PKG | wc -l
   ```
   期望：`= 0`（当前 1，`TagGroupNavigationBar.kt:461`）
4. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
