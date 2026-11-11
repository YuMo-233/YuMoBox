# 0033：主题读取改为状态驱动，去掉默认参数读盘

**Status: accepted**

## 背景

`ui/theme/Theme.kt` 的 `YuMoFlatImageManagerTheme` 曾把「读磁盘」写成 Composable 默认参数：

```kotlin
selectedPresetId: String = ConfigManager.readThemeConfig().selectedPresetId
```

默认参数只在**首次组合时求值一次**，不是可观察状态。任何漏传 `selectedPresetId` 的调用点会
拿到启动时的主题快照，之后切换预设不再重组。

实测受影响面：

| 调用点 | 是否显式传状态 | 结果 |
|---|---|---|
| `MainActivity.kt` | 是（`viewModel.selectedThemePresetId` 是 `mutableStateOf`） | 切换正常 |
| `ImagePickerActivity.kt` | 否（直接读盘） | 永远停在打开时的主题快照 |

所以不是「全局主题切换失效」，而是「默认参数读盘这个结构性隐患已经让图像选择页中招，
且任何未来新增调用点都会重蹈覆辙」。

## 决策

**移除 `Theme.kt` 里的默认参数读盘，改为必传；所有调用点显式传状态。**

- `selectedPresetId: String`（无默认值）。未传即编译失败，不再有静默快照。
- `ImagePickerActivity` 用 `remember { mutableStateOf(ConfigManager.readThemeConfig().selectedPresetId) }`
  持有状态，并在 `onResume` 重新同步一次（该页是独立 Activity，切主题发生在主屏，
  回到本页时要能读到最新值）。
- `ConfigManager.readThemeConfig()` 的一次性读取只允许出现在「建立状态」的地方，
  不允许出现在「渲染求值」的地方。

## 备选方案

1. **让 `ConfigManager` 变成可观察（State/Flow）**：改动面大，会影响所有配置读取方，
   且正确答案是「主题状态归 ViewModel / Activity 持有」，不是一个全局可观察文件。
   本次不采用。
2. **在 `Theme.kt` 内部用 `remember` 包住读盘**：仍是快照，只是换了个位置，不解决响应性。
   不采用。
3. **保留默认参数但每次重组都读**（不加 remember）：会造成每次重组都读盘，
   且依然不是状态源。不采用。

## 后果

- 所有调用点编译期强制传主题状态，漏传即报错——隐患从「运行时静默」变为「编译期显式」。
- `ImagePickerActivity` 现在会跟随主屏主题切换。
- 深色模式手动开关**不在本 ADR 范围**（属加功能，本轮不做）；`darkTheme` 仍默认跟随系统。
- 回归面：主屏、设置页主题网格、图像选择页。
