# 导航/返回栈统一

> 关注点：页面前进/后退状态集中管理，返回键行为一致可预期。
> 优先级：P2　｜　依赖：无　｜　触架构：**是**（动三套并行导航状态）

## 问题

导航状态**分散在三处并行系统**，无统一 back stack：

1. **屏幕状态机**：`ui/Screen.kt`（`sealed class Screen`，5 屏：Albums/AlbumDetail/Settings/About/AlbumEdit）+ `ui/ScreenManager.kt`（`mutableStateOf(Screen.Albums)` + `when`）。
2. **覆盖层布尔**：`ui/drawer/DrawerController.kt` 用 3 个布尔绕开状态机——`isTagManagerOpen`（标签抽屉）、`isSubTagAlbumOpen`（子标签相册）、`isVirtualAlbumOpen`（虚拟相册）。
3. **对话框标志**：`MainViewModel` 里多个 `show*` 状态。

**全仓无 `NavHost`**（0 命中），无统一返回栈。

返回逻辑走 Activity 级 `OnBackPressedCallback`（`MainActivity.kt:311 setupBackPressHandler` / `:366`），优先级硬编码：虚拟相册 → 子标签 → 抽屉（`MainActivity.kt:319-334`）。另有 `feature/nav/NavigationCoordinator.kt:31`（选中态→创建对话框→屏幕返回）分担一部分。

影响：
- 每加一个叠加层就要改返回优先级硬编码。
- 无法用统一「返回上一级」语义。
- 预测性返回手势（Android 14+）无接入。

## 期望

1. **收敛为单一返回栈**：三层状态（屏 / 覆盖层 / 对话框）纳入一个有序栈，返回键统一 `pop()`。
2. **最短路径**：理想是引入 `Navigation Compose` 统一路由；**成本高**，也可先做「轻量栈封装」把 `DrawerController` 布尔 + `ScreenManager` 合并成 `List<NavEntry>`。
3. 接入预测性返回（`predictiveBackHandler`）。

## 边界与确认项

- **这是架构级改动**，非纯 UI → **必须另立 ADR**（`docs/adr/`）。
- 三种方案：A) 引入 Navigation Compose；B) 自研轻量栈；C) 维持现状只统一返回优先级。**需郁酱选**（推荐 B，改动可控、不引依赖）。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **导航状态收敛**（`DrawerController` 的裸布尔减少，或被栈封装）：
   ```bash
   rg -c 'var is[A-Z][A-Za-z]*Open' $PKG/ui/drawer/DrawerController.kt
   ```
   期望：确认方案后下降（当前 3 个独立布尔）
2. **返回栈单一入口存在**：
   ```bash
   rg -l 'NavStack|BackStack|NavEntry' $PKG/ui | wc -l
   ```
   期望：若不引 Navigation 则 `≥ 1`（自研栈）
3. **ADR 已立**（若采纳 B/A 方案）：
   ```bash
   rg -l '导航|返回栈|back stack' docs/adr/ | wc -l
   ```
   期望：`≥ 1`
4. **不破功能 + 返回路径回归**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
