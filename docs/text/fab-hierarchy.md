# 主屏 FAB 主次

> 关注点：主屏同屏两个浮动按钮，主次不分、遮挡内容；收口成一个主操作 + 一个次入口。
> 优先级：P1　｜　依赖：tokens-spacing-radius　｜　触架构：否

## 问题

主屏（相册列表）**同时存在两个 FAB**（`MainActivity.kt`）：

| 位置 | 代码 | 图标 | 动作 | 形状/色 |
|---|---|---|---|---|
| 右下（`Scaffold.floatingActionButton`） | `:602-611` | `Add` | 新建相册 | 圆形 + primary 实心 + elevation 6dp |
| 左下（`Box` 内 `align(BottomStart)`） | `:797-810` | `Menu` | 打开标签抽屉 | 圆角 12dp + surface 0.9 透明 |

问题：
1. **主次不分**：左下「标签抽屉」是高频导航入口（不是次要操作），却用 FAB 呈现；右下「新建相册」是创建动作。两个 FAB 抢焦点。
2. **形状/颜色两套**：一个圆形实心（`CircleShape` + primary）、一个圆角半透明（`RoundedCornerShape(12.dp)` + surface 0.9），视觉语言不一致。
3. **遮挡内容**：左下 FAB 覆盖相册网格底部左列。
4. 第三个 FAB 在 `:1156`，位于 `DebugAlbumGeneratorUi`（**debug 专用**，非主屏），不参与主屏评估。

## 期望（需郁酱选方向）

**方向 A（推荐）**：左下「标签抽屉」不再用 FAB，改为顶栏一个图标入口（并列进 TopAppBar actions），主屏只保留右下「新建相册」一个主 FAB。
**方向 B**：保留双 FAB，但统一形状/尺寸/色，且左下改为小号 `SmallFloatingActionButton` 明确从属地位。
**方向 C**：把「标签管理」收进「更多」菜单，彻底去掉左下 FAB。

## 边界与确认项

- 移动/删除左下 FAB 会改变主屏轮廓 → **需郁酱确认方向**（默认 A）。
- 不改任何入口的实际功能，只改呈现位置/形态。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **主屏 FAB 数量降到 1**（方向 A/C）。主屏两个 FAB 分别在 `MainActivity.kt:602`（右下新建）与 `:797`（左下标签），第三个 `:1156` 是 debug 专用：
   ```bash
   rg -c 'currentScreen is Screen.Albums' $PKG/MainActivity.kt
   ```
   期望：`= 2`（保留两处条件判断）→ 该条件块内 FAB 数降为 **1**：
   > 主屏 FAB 数（排除 `:1156` 的 debug 专用 `DebugAlbumGeneratorUi`）：
   ```bash
   rg -n 'FloatingActionButton\(' $PKG/MainActivity.kt | rg -v '^1156:' | wc -l
   ```
   期望：方向 A/C 下 `= 1`（当前 **2**：`:602` 新建 + `:797` 标签）
2. **若保留双 FAB（方向 B）**：两者形状/尺寸一致：
   ```bash
   rg -c 'RoundedCornerShape\(12\.dp\)|CircleShape' $PKG/MainActivity.kt
   ```
   期望：按方向 B 时两者统一写法（人工核对）
3. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
