# 主题切换响应式（疑真 bug）

> 关注点：确保「切换主题预设」与「明暗」在全应用立即生效，不出现某个页面不跟随。
> 优先级：P0　｜　依赖：color-semantic-mapping　｜　触架构：是（改主题读取路径）

## 问题

`ui/theme/Theme.kt:16-18` 把「读磁盘配置」写成了 Composable 的**默认参数**：

```kotlin
fun YuMoFlatImageManagerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    selectedPresetId: String = ConfigManager.readThemeConfig().selectedPresetId,  // 默认参数读盘
    ...
)
```

默认参数在**首次组合时求值一次**，不是可观察状态。若调用方不显式传值，主题切换不会触发重组。

### 实测：主屏其实是好的，真正的问题在别处

| 调用点 | 是否显式传状态 | 结果 |
|---|---|---|
| `MainActivity.kt:247` | ✅ `selectedPresetId = viewModel!!.selectedThemePresetId`（`MainViewModel.kt:115` 是 `mutableStateOf`） | **切换正常** |
| `ui/components/ImagePickerActivity.kt:49` | ❌ `selectedPresetId = ConfigManager.readThemeConfig().selectedPresetId` | **切换后不跟随**（读盘快照） |

**结论**：不是"全局主题切换失效"，而是——
1. 默认参数读盘是**结构性隐患**：`Theme.kt:17` 的默认值仍在，任何新调用点漏传就中招——`ImagePickerActivity.kt:49` 已经中招（图像选择页永远用启动时的主题快照）。
2. 深色模式只有「跟随系统」：`darkTheme` 默认 `isSystemInDarkTheme()`，全应用无「手动切深色」的 UI（`SettingsScreen` 只有预设选择 `:451-469`，无明暗开关）。`ThemeConfig` 只有 `selectedPresetId` 一个字段。

## 期望

1. **移除默认参数读盘**：`Theme.kt` 的 `selectedPresetId` 不再有「读磁盘」的默认值；改为必传，或由顶层用 `mutableStateOf` 注入。所有调用点都显式传状态。
2. **`ImagePickerActivity` 改为状态驱动**：当前读盘快照 → 与主屏一致，从共享状态取。
3. **（可选，需确认）加深色模式手动开关**：`ThemeConfig` 增 `darkMode: enum{跟随系统/浅色/深色}`，`Theme.kt` 据此决定 `darkTheme`。**这是加功能，不是纯 UI**，需郁酱确认是否纳入。

## 边界与确认项

- 「加深色模式开关」属于**功能新增**，与本轮「纯 UI」边界冲突。**默认不做**；若郁酱要，单独立项。
- 移除默认参数会改动 `Theme.kt` 签名，影响所有调用点 → 需回归主屏与 ImagePicker 两处。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **Theme.kt 默认参数不再读盘**：
   ```bash
   rg -c 'selectedPresetId:\s*String\s*=\s*ConfigManager\.readThemeConfig' $PKG/ui/theme/Theme.kt
   ```
   期望：`= 0`（当前 1）
2. **所有调用点都显式传状态**（不存在读盘调用）：
   ```bash
   rg -n 'YuMoFlatImageManagerTheme\(' $PKG --glob '!**/theme/**' -A2 | rg -c 'readThemeConfig'
   ```
   期望：`= 0`（当前 `ImagePickerActivity.kt:49` 命中 1 → 0）
3. **预设切换后主屏仍响应**（回归）：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
