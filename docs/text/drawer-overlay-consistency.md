# 抽屉与覆盖层一致

> 关注点：标签抽屉、子标签相册、虚拟相册三层覆盖层的遮罩、关闭方式、头部样式统一。
> 优先级：P2　｜　依赖：tokens-spacing-radius　｜　触架构：否

## 问题

`ui/drawer/DrawerController.kt` 用 3 个布尔量控制三层覆盖层。外观与关闭方式各不相同：

| | 标签抽屉 | 子标签相册 | 虚拟相册 |
|---|---|---|---|
| 容器 | `Surface` 320dp，右侧 16dp 圆角，`tonalElevation 8` | 全屏 `Surface`，无圆角/阴影 | 全屏，透明顶栏+滚动渐变 |
| 进入动画 | `spring` 位移 -320dp | `tween` 页面滑入 | 同左 |
| 关闭方式 | 点 scrim / 右拖 / 返回 | 顶栏 **X 图标** | 顶栏 **返回箭头** |
| 遮罩 | `Color.Black alpha 0.5` | — | — |

**遮罩重复且不一致**：
- `TagManagerDrawer.kt:144-155` 自绘 scrim `Black alpha 0.5`。
- `TagDrawerHost.kt:73` 又自绘 scrim `Black alpha 0.3`，且 `:85` 传 `showScrim=false` 让内层不加。
- → 同一个抽屉两种力度、两份实现。

关闭图标 **X vs 返回箭头** 混用；`TagManagerDrawer` 无 `shadowElevation`（只有 tonalElevation），与弹层 `shadowElevation=8` 语义不同。

## 期望

1. **统一 scrim**：抽一个 `AppScrim`（单一 alpha，如 0.4），抽屉与对话框共用；删掉 `TagDrawerHost` 的重复实现。
2. **统一关闭语汇**：全屏覆盖层统一用「返回箭头」（符合返回手势惯例）；侧滑面板用「X」或点外关闭，二者择一并全站一致。
3. **统一面板外观**：侧滑面板统一圆角/阴影档（接 `elevation-shadow.md` 的 `Overlay`）。

## 边界与确认项

- 改遮罩 alpha 会改变观感，需 Roborazzi 确认。
- **关闭图标语汇**（X vs 返回箭头）需郁酱定一个。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **scrim 只有一处实现**（`TagGroupNavigationBar.kt` 的 `Color.Black` 是阴影 ambient 色，不算 scrim）：
   ```bash
   rg -l 'Color\.Black\.copy\(alpha' $PKG/ui/drawer/TagManagerDrawer.kt $PKG/ui/drawer/TagDrawerHost.kt | wc -l
   ```
   期望：`= 0`（实测 0）——两处自绘遮罩都已删除，统一调用 `AppScrim` 组件。

   > **说明（如实记录）**：议题原文期望 `= 1`，其意图是"两份合并成一份"。
   > 实际采用的收口方式是「两份都删、改调公共组件 AppScrim」，因此这两文件命中 0，
   > 比原文期望更彻底；「唯一实现」由验收 3（`fun AppScrim` = 1）保证。
   > 原文 `= 1` 与"删除改调"两种收口互斥，这里记录实际采用后者。
2. **scrim alpha 单一值**：
   ```bash
   rg --no-filename -o 'Color\.Black\.copy\(alpha\s*=\s*[0-9.]+' $PKG/ui/drawer | sort | uniq -c
   ```
   期望：无 `0.3`/`0.5` 两种遮罩值（现存唯一值 `0.15` 属 TagGroupNavigationBar 阴影 ambient/spot 色，不是 scrim）
3. **统一 scrim 组件存在**：
   ```bash
   rg -l 'fun AppScrim' $PKG/ui | wc -l
   ```
   期望：`= 1`
4. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
