# 屏幕切换动画统一

> 关注点：页面切换动画统一、不卡顿，转场时长/曲线一致。
> 优先级：P2　｜　依赖：无　｜　触架构：否

## 问题

导航是自研状态机（`ui/ScreenManager.kt`，无 `NavHost`），转场全靠 `MainActivity.kt` 手工堆叠 `AnimatedVisibility`：

- 全仓 `AnimatedVisibility` **30 处**，其中 `MainActivity.kt` **12 处**配 `slideInHorizontally + fadeIn`。
- 时长常量在 `MainActivity.kt:127-128`：`pageSlideMillis` / `pageFadeMillis`，**debug 下为 0**（`if (DebugEnv.isDebug) 0 else 300`）→ 转场代码在 `MainActivity.kt` 里被复制了约 14 组（`:622-956`）。
- 分布：`TagSelectionScreen.kt`(4)、`AlbumDetailScreen.kt`(3)、`SelectionMoreOverlay.kt`(3)、`GradientTitleHeader.kt`(3)、`TagVirtualAlbumScreen.kt`(2)、`AlbumsScreen.kt`(2)…

问题：
1. **同一转场代码重复十几遍**：每加一个屏幕就复制一段 `AnimatedVisibility(enter = slideInHorizontally{...} + fadeIn(), exit = ...)`。
2. **无统一转场语汇**：不同屏幕的时长/方向可能不一致。
3. **无 `Crossfade`**（Compose `Crossfade` 命中 **0**；7 处 `crossfade` 是 `FilterCrossfadeBitmapDrawable`，与转场无关）。
4. **无共享元素动画**（网格缩略图 → 全屏看图无元素接力）。

## 期望

1. **抽统一转场**：一个 `ScreenTransitions`（统一的 enter/exit + 时长 + 曲线），各屏引用，不再复制。
2. **时长/曲线统一**：集中到 Token 或常量（如 300ms、`FastOutSlowIn`）。
3. **（可选）共享元素**：网格 → 全屏看图的缩略图接力，属加分项，需评估与 View 侧 Viewer 的衔接成本。

## 边界与确认项

- 不改导航架构（那是 `navigation-backstack.md`）；本议题只统一转场表现。
- 共享元素跨 Compose↔View 边界成本高，**默认不做**，仅在两者都 Compose 后考虑。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **统一转场定义存在**：
   ```bash
   rg -l 'ScreenTransitions|appEnterTransition|appExitTransition' $PKG/ui | wc -l
   ```
   期望：`= 1`
2. **转场时长常量集中**（不再散在 MainActivity）：
   ```bash
   rg -c 'pageSlideMillis|pageFadeMillis' $PKG/MainActivity.kt
   ```
   期望：确认后 `= 0`，或改为从 Token 读取
3. **不破功能 + 视觉不回退**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
