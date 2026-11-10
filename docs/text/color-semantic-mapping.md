# 语义色收口（映射不全 + 硬编码色）

> 关注点：让每一处颜色都来自主题系统，使「切换预设 / 切换明暗」时全局颜色一致跟随。
> 优先级：P0　｜　依赖：无　｜　触架构：否

## 问题

主题系统是自研的「5 套马卡龙预设 × 明暗」（`data/ThemeConfig.kt`，每套 14 色），但**接入 M3 语义槽的只有 7 色**，其余槽位走 M3 默认色 → 用到默认槽位的地方颜色不随主题变。同时有硬编码色直接绕开主题。

### 证据 1：M3 语义槽映射不全

`ui/theme/Theme.kt:27-63` 只映射了 `primary / secondary / tertiary / background / surface / onPrimary / onSecondary / onTertiary / onBackground / onSurface / surfaceVariant / onSurfaceVariant / outline / primaryContainer / onPrimaryContainer`，其余槽位未映射。

实测走默认色（不随主题）的调用点：

```
colorScheme.error            × 15   ← 全部是 M3 默认红
colorScheme.surfaceContainer × 1
colorScheme.secondaryContainer × 1
colorScheme.inverseSurface   × 1
```

### 证据 2：硬编码色泄漏

- `ui/` 全部硬编码色 `Color(0x...)`：**52 处**；其中 `ui/theme/` 之外 **38 处**。
- 重灾区：`TagMigrationStatusIndicator.kt`(8) / `CloudStatusBadge.kt`(6) / `TagSelectionScreen.kt`(4) / `AlbumDetailGrid.kt`(4) / `TagItemComponents.kt`(4) / `PhotoViewerActivity.kt`(3) / `UntaggedTagItem.kt`(2)。

### 证据 3：`ui/theme/Color.kt` 是半死的固定色

`ui/theme/Color.kt` 定义了 14 个「薰衣草梦」固定色常量（`MacaronLight*` / `MacaronDark*`），与 `data/ThemeConfig.kt` 的 lavenderDream 重复。实测仅 `CreateAlbumCard.kt:14,40` 一处仍在引用 `MacaronLightAccent` —— 它拿的是**写死的薰衣草紫**，切换预设/明暗时不会变（典型的硬编码泄漏实例）。

## 期望

1. **补全 M3 语义槽映射**：在 `Theme.kt` 把 `error` / `errorContainer` / `secondaryContainer` / `surfaceContainer` / `inverseSurface` / `scrim` / `outlineVariant` 等也接到 `ActiveTheme` 的 14 色上。
   - `error` 一系应来自预设（马卡龙体系里没有独立 error 色 → 建议由 `secondaryStrokeColor` 或 `accentColor` 派生，**需先确认取哪个色，不得引入新色值**）。
2. **消灭硬编码色**：逐处替换为 `MaterialTheme.colorScheme.*` 或 `ActiveTheme`。
   - 替换后颜色会**跟随主题变化**（这正是目标）；但若某处是**品牌色**（如 `CloudStatusBadge.kt` 的 Google 云品牌色），**保留并注释说明**，不做替换。
3. **清理 `ui/theme/Color.kt`**：确认无引用后删除，或标注其用途；禁止与 `data/ThemeConfig.kt` 双份色值。

## 边界与确认项（勿擅动）

- **不改任何色值**：`data/ThemeConfig.kt` 的 14 色必须逐字节不变。
- `CloudStatusBadge.kt` 的 6 处疑为云端品牌色 → 逐处确认「品牌色保留 / 主题色替换」。
- `error` 色来源未定 → 需郁酱拍板（选项：`secondaryStrokeColor` / `accentColor` / 新增），**先确认再改**。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **色值未变**（最硬的约束）：
   - `rg -o 'Color\(0xFF' $PKG/data/ThemeConfig.kt | wc -l` → **`= 70`**（与基线一致，一个都不许少）
2. **主题外硬编码色清零**（品牌色保留项除外，需在文档中列出豁免清单）：
   - `rg -o 'Color\(0x' $PKG/ui --glob '!**/theme/**' | wc -l` → 最终 `= 豁免数`（当前基线 38 → 目标 = 豁免清单条数）
3. **语义槽全部映射**（`Theme.kt` 中出现的 M3 参数名覆盖约定集合）：
   - `rg -c 'error\s*=' $PKG/ui/theme/Theme.kt` → `≥ 1`
   - `rg -c 'errorContainer\s*=' $PKG/ui/theme/Theme.kt` → `≥ 1`
   - `rg -c 'surfaceContainer\s*=' $PKG/ui/theme/Theme.kt` → `≥ 1`
4. **Color.kt 双重色值消除**：
   - `rg -o 'Color\(0xFF' $PKG/ui/theme/Color.kt | wc -l` → `= 0`（文件已删或已清空）
5. **不破功能**：
   - `CI=1 ./run-tests.bat` → 退出码 0

> 豁免清单：待确认后写入本节（如 `CloudStatusBadge.kt` 的 N 处品牌色），验收 2 的期望值 = 豁免条数。
