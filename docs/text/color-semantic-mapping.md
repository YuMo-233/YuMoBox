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
- 重灾区：`TagMigrationStatusIndicator.kt`(8) / `CloudStatusBadge.kt`(6) / `TagSelectionScreen.kt`(4) / `AlbumDetailGrid.kt`(4) / `PhotoViewerActivity.kt`(3)。
- 标签抽屉还有不计入 `Color(0x...)` 的固定色：`TagGroupNavigationBar.kt` 用十六进制色对作为标签组配色；`TagItemComponents.kt` 和 `UntaggedTagItem.kt` 通过 `StatusColors` 读取固定状态色。

### 证据 3：`ui/theme/Color.kt` 是半死的固定色

`ui/theme/Color.kt` 定义了 14 个「薰衣草梦」固定色常量（`MacaronLight*` / `MacaronDark*`），与 `data/ThemeConfig.kt` 的 lavenderDream 重复。实测仅 `CreateAlbumCard.kt:14,40` 一处仍在引用 `MacaronLightAccent` —— 它拿的是**写死的薰衣草紫**，切换预设/明暗时不会变（典型的硬编码泄漏实例）。

## 期望

1. **补全 M3 语义槽映射**：在 `Theme.kt` 把 `error` / `errorContainer` / `secondaryContainer` / `surfaceContainer` / `inverseSurface` / `scrim` / `outlineVariant` 等也接入。
   - **`error` 一系用固定统一错误红**（已确认）：不随主题/预设变化，固定一个统一的错误色（如 M3 标准红），保证「错误」语义在所有主题下都一眼可辨。这 15 处 `colorScheme.error` 保持默认红即可，本议题不替换它，只需在 `Theme.kt` 显式声明一次以免被未来改动误伤。
2. **消灭硬编码色**：逐处替换为 `MaterialTheme.colorScheme.*` 或 `ActiveTheme`。
   - 替换后颜色会**跟随主题变化**（这正是目标）。
3. **清理 `ui/theme/Color.kt`**：确认无引用后删除，或标注其用途；禁止与 `data/ThemeConfig.kt` 双份色值。

## 边界与确认项

- **不改任何色值**：`data/ThemeConfig.kt` 的 14 色必须逐字节不变。
- **`CloudStatusBadge.kt` 的 6 处硬编码色：待确认**（疑为 Google 云品牌色）。开工时逐个判定「品牌色保留 + 注释」还是「换主题色」，并把最终豁免清单写回本节。在这之前，`CloudStatusBadge.kt` 不计入「硬编码色清零」验收。
- `error` 色：已定「固定统一错误红」，**不派生自预设**。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **色值未变**（最硬的约束）：
   ```bash
   rg -o 'Color\(0xFF' $PKG/data/ThemeConfig.kt | wc -l
   ```
   期望：`= 70`（与基线一致，一个都不许少）
2. **error 固定统一红，不被主题化**：
   ```bash
   rg -c 'error\s*=' $PKG/ui/theme/Theme.kt
   ```
   期望：`≥ 1`（`Theme.kt` 显式声明一次 error，值固定不随主题）
3. **主题外硬编码色清零**（品牌色豁免项除外）：
   ```bash
   rg -o 'Color\(0x' $PKG/ui --glob '!**/theme/**' | wc -l
   ```
   期望：最终 `= 豁免数`（当前基线 38 → 目标 = 豁免清单条数）
4. **语义槽全部映射**（`Theme.kt` 中 M3 参数名覆盖约定集合）：
   ```bash
   rg -c 'errorContainer\s*=' $PKG/ui/theme/Theme.kt; rg -c 'surfaceContainer\s*=' $PKG/ui/theme/Theme.kt
   ```
   期望：各 `≥ 1`
5. **Color.kt 双重色值消除**：
   ```bash
   rg -o 'Color\(0xFF' $PKG/ui/theme/Color.kt | wc -l
   ```
   期望：`= 0`（文件已删或已清空；当前 14）
6. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`

> 豁免清单：待确认后写入本节（如 `CloudStatusBadge.kt` 的 6 处品牌色），验收 3 的期望值 = 豁免条数。
