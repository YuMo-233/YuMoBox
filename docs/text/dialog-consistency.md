# 对话框一致性

> 关注点：所有对话框共用一套圆角、宽度、按钮顺序、遮罩，视觉语汇统一。
> 优先级：P2　｜　依赖：tokens-spacing-radius, color-semantic-mapping　｜　触架构：否

## 问题

**无统一封装**：`AlertDialog(` 命中 30+ 处，全部各自为政，无 `AppDialog`/`BaseDialog`。四类不一致：

### 1. 圆角四套
- 默认 Card 圆角（12dp）：`CreateAlbumDialog`、`MoveDialog`、多数 AlertDialog
- 显式 16dp：`TagMigrationStatusIndicator.kt:298`、`MoveCopyDialog.kt:48`、`OperationProgressDialog.kt:41`、`AddTagReferenceDialog.kt:64`
- `shapes.medium`(12)：`GridColumnSizeDialog.kt`
- `shapes.large`(16)：`ReferenceTagSortDialog.kt`

### 2. 宽度五种
默认 / `fillMaxWidth` / `widthIn(max=320)`（`RenameAlbumDialog.kt:30`）/ 固定 `width(300)`+`usePlatformDefaultWidth=false`（`GridColumnSizeDialog.kt:75,81`）/ `requiredWidth(350)`（`AddTagReferenceDialog.kt:62`）。

### 3. 按钮顺序基本「取消左、确认右」，但：
- `TagSelectionDialog.kt:276` 把「移除+取消+确定」全塞进 `confirmButton`。
- `CreateAlbumDialog`/`MoveDialog` 用实心 `Button` 当取消，其余用 `TextButton`/`OutlinedButton`。

### 4. 遮罩 / 点外关闭
- **全项目零自定义 `scrimColor`**，对话框用平台默认；而抽屉自绘 scrim 0.5/0.3（见 `drawer-overlay-consistency.md`），两套遮罩观感不同。
- 仅 `OperationProgressDialog` 禁用点外关闭（`:31-35`），其余可关。

另有重复实现：`ui/drawer/components/TagDialogsContainer.kt:69/94/118` 三个「重置确认」几乎逐字重复；网格列数有 3 套实现（`GridColumnSizeDialog` 滚轮 / `AppBarMenuHelper:417` Slider steps=5 / `TagVirtualAlbumScreen:378` Slider steps=6）。

## 期望

1. **抽 `AppDialog` 封装**：固定 `圆角 16dp`、`widthIn(max=400)`、取消左确认右、统一 TextButton 字重、统一 scrim。
2. **合并重复**：`TagDialogsContainer` 三个重置框抽成一个 `ConfirmResetDialog`；网格列数统一一套。
3. **scrim 与抽屉统一**（见 drawer 议题）。

## 边界与确认项

- 统一圆角/宽度会改变部分弹窗尺寸，属预期；需 Roborazzi 确认无内容溢出。
- 不改任何对话框的业务逻辑与文案。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **统一封装存在**：
   ```bash
   rg -l 'fun AppDialog' $PKG/ui | wc -l
   ```
   期望：`= 1`
2. **重复重置框已合并**（`ui/drawer/components/TagDialogsContainer.kt` 中重复确认块减少）：
   ```bash
   rg -c 'AlertDialog\(' $PKG/ui/drawer/components/TagDialogsContainer.kt
   ```
   期望：`≤ 1`（当前 3 段重复）
3. **网格列数实现只剩一套**：
   ```bash
   rg -l 'GridColumnSize|网格列数' $PKG/ui | wc -l
   ```
   期望：确认后下降（当前多套）
4. **对话框容器圆角统一**（只看 `shape = RoundedCornerShape(...)` 的容器圆角，不含内部 clip）：
   ```bash
   rg -o 'shape\s*=\s*RoundedCornerShape\([0-9]+\.dp\)' $PKG/ui/components/*Dialog*.kt | rg -v '16\.dp' | wc -l
   ```
   期望：最终 `= 0`（当前容器圆角有 12dp：`MoveCopyDialog.kt:122` 等）
5. **不破功能 + 视觉不回退**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
