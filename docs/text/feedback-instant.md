# 即时反馈（按下态 / 涟漪 / 轻震动）

> 关注点：每个可点元素在触摸瞬间都有视觉反馈；关键动作有轻微触觉反馈。
> 优先级：P1　｜　依赖：无　｜　触架构：否

## 问题

1. **主动关闭涟漪**：`ui/screens/AlbumSelectionScreen.kt:189`、`ui/components/SelectionMoreOverlay.kt:72` 显式 `indication = null` → 点击无任何视觉反馈。
2. **裸 pointerInput 无按下态**：`ui/components/SimplifiedImageCard.kt` 用 `pointerInput` 手写长按/点击（`awaitPointerEventScope`），没有 `indication`，按下时无涟漪、无缩放/变暗反馈。
3. **触觉反馈极少且渠道不统一**：
   - 仅 `AlbumCard.kt:63` 用 Compose `LocalHapticFeedback.performHapticFeedback(LongPress)`。
   - `SlideSelectionHandler.kt:84,129` 和 `SimplifiedImageCard` 走自研 `utils/VibrationHelper`（原生 Vibrator），与 Compose Haptic 两套渠道。
   - 绝大多数按钮、网格点击**无震动**。

## 期望

1. **恢复可点元素视觉反馈**：移除 `indication = null`；裸 pointerInput 的自绘卡片补按下态（透明度/缩放变化，用 `animateFloatAsState`）。
2. **统一触觉渠道**：逐步统一到 Compose `LocalHapticFeedback`（`HapticFeedbackType`）；`VibrationHelper` 若有 Compose 无法覆盖的场景（如精确时长）则保留并注释，避免两套并存无说明。
3. **关键动作加轻震**：长按进入多选、拖动多选手势、删除确认——补 `LongPress`/`TextHandleMove` 级轻震。

## 边界与确认项

- 补涟漪会改变部分界面观感（如选择网格出现涟漪），需 Roborazzi 确认。
- 震动**只在关键动作**加，不要每个点击都震（会烦人）。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **不再主动关闭涟漪**：
   ```bash
   rg -n 'indication\s*=\s*null' $PKG/ui | wc -l
   ```
   期望：`= 0`（当前 2）
2. **裸 pointerInput 卡片已补按下态**（`SimplifiedImageCard` 中应出现按压反馈修饰）：
   ```bash
   rg -c 'indication|interactionSource|animateFloatAsState' $PKG/ui/components/SimplifiedImageCard.kt
   ```
   期望：`≥ 1`
3. **触觉渠道统一**：`VibrationHelper` 的使用点应都有注释说明为何不用 Compose Haptic，或已迁走：
   ```bash
   rg -l 'VibrationHelper' $PKG/ui | wc -l
   ```
   期望：确认后 `≤ 1`（当前 2 文件）；或每处均有注释（人工核对）
4. **不破功能 + 视觉不回退**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
