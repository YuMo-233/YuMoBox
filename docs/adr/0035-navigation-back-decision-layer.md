# 0035：导航返回栈采用「自研轻量决策层」

**Status: accepted**

## 背景

导航状态分散在三处并行系统，无统一返回栈：

1. **屏幕状态机**：`ui/screens/Screen.kt`（5 屏 sealed class）+ `ui/ScreenManager.kt`
   （`mutableStateOf(Screen.Albums)` + `when`）。
2. **覆盖层布尔**：`ui/drawer/DrawerController.kt` 的 `isTagManagerOpen` / `isSubTagAlbumOpen` /
   `isVirtualAlbumOpen`。
3. **对话框标志**：`MainViewModel` 里多个 `show*`。

返回逻辑硬编码在 `MainActivity.setupBackPressHandler` 的 if 链里，优先级：
虚拟相册 → 子标签相册 → 标签抽屉 → 屏幕返回 → 退后台。

影响：每加一个叠加层就要改返回优先级硬编码；无法统一「返回上一级」；预测性返回未接入。

## 决策

**方案 B：自研轻量决策层**（`ui/NavStack.kt` 的 `resolveBackAction` 纯函数）。

给定各层是否打开 + 是否在根屏，返回一个 `BackAction` 枚举；`MainActivity` 的返回回调改为
先调它、再按结果分派。

**为什么是「决策器」而不是「可变栈」**：现有渲染是 `AnimatedVisibility` 叠放 + 布尔开关。
改成真正的可变栈需要重排 MainActivity 全部渲染代码与所有 open/close 调用点，
风险远大于收益。抽决策器只替换「优先级判断」这一处，行为与原来 if 链完全一致，
但变成可单测的纯函数。

**DrawerController 的 3 个布尔保留**：它们是渲染层直接读取的状态源，本轮不重写；
决策层只是把它们作为输入。

## 备选方案

1. **A：引入 Navigation Compose**：需要重排全部渲染、改造所有导航调用、增加依赖，
   且当前叠加层语义（抽屉/覆盖层叠放）与 NavHost 的栈模型不完全对应。成本高。
2. **C：维持现状只统一优先级**：即不做任何抽象，if 链继续硬编码。放弃了可测性与替换点。
3. **B（采纳）**：抽出纯函数决策层，行为不变、可单测、替换点单一。

## 后果

- 返回优先级变为可单测纯函数（`NavStackTest`，变异测试 3/3 杀死）。
- 未来接入预测性返回（`predictiveBackHandler`）或换真栈时，改动点集中在 `resolveBackAction`。
- DrawerController 仍是 3 个布尔；若要彻底收敛为栈，需单独议题并评估渲染层改造。
- 对话框标志仍由 MainViewModel 管理，未纳入决策层（它们不参与返回优先级）。

> 注记（ADR 0037）：上述「对话框标志不纳入返回优先级」已由 ADR 0037 改写——创建相册对话框与
> 选择态现已纳入 `resolveBackAction`，优先级计算收口到单一决策函数，协调器只负责取状态与分派。
> 其余结论（决策器而非可变栈、抽屉三布尔保留）不变。
