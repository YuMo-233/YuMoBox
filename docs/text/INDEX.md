# YuMoBox 界面优化议题索引

> 用途：本轮「纯界面/交互」优化的议题总表与落地顺序。
> 路线原则：**只收口、不重设计** —— 保留现有「5 套马卡龙配色 × 明暗」风格，把不合群的地方统一起来。
> 验收原则：**AI 可自动判定** —— 每条验收 = 可执行命令 + 确切期望值，禁止形容词。
> 维护：新增/删除议题须同步本表；文件名一律英文短横线。

## 一、共性约定（所有议题遵守）

1. **不改功能**。只动视觉/交互表现层，不改业务行为、不改数据结构。
2. **不改色调**。涉及颜色的议题，验收必须含「色值不变」断言。
3. **不改部署/版本号**。
4. 命令在仓库根执行；路径前缀统一写全，便于直接复制。
5. 涉及尺寸/间距/圆角的议题，以 `tokens-spacing-radius` 定义的 Token 为唯一来源。
6. 涉及颜色的议题，以 `color-semantic-mapping` 定义的语义色为唯一来源。

## 二、依赖分层

```
第 0 层（基建·全部下游前置）
  tokens-spacing-radius      color-semantic-mapping
        │                          │
        ├──────────────┬───────────┤
        ▼              ▼           ▼
第 1 层  typography-unification  icon-system  elevation-shadow  borders-outline  theme-reactivity-fix
        │
        ▼
第 2 层（消费 Token，弱相关可并行）
  feedback-instant  loading-placeholder  fab-hierarchy  selection-bottom-bar
  dialog-consistency  drawer-overlay-consistency  system-bars-insets  scroll-indicator
  accessibility-semantics  photoviewer-incremental
        │
        ▼
第 3 层（动效/手势/性能）
  screen-transition  list-item-animation  undo-delete  list-performance
  gesture-drag-dismiss  navigation-backstack  photoviewer-compose-rewrite
  empty-error-states  feedback-channel  appbar-menu-structure
```

**独立项**（与 Token 无关，任意时刻可动）：
`feedback-instant`、`feedback-channel`、`appbar-menu-structure`、`list-performance`、`screen-transition`。

## 三、议题总表

| # | 文件 | 标题 | 优先级 | 依赖 | 触架构 | 状态 |
|---|---|---|---|---|---|---|
| 0 | `tokens-spacing-radius.md` | 间距/圆角/尺寸 Token 层 | P0 | — | 否 | 已完成 |
| 1 | `color-semantic-mapping.md` | 语义色收口（映射不全 + 硬编码色） | P0 | — | 否 | 已完成 |
| 2 | `theme-reactivity-fix.md` | 主题切换响应式（疑真 bug） | P0 | color-semantic-mapping | 是 | 已完成 |
| 3 | `typography-unification.md` | 字体排版统一（字族/缺失层级/自造字号） | P1 | tokens-spacing-radius | 否 | 已完成 |
| 4 | `icon-system.md` | 图标体系（别名并存 + 尺寸档） | P1 | tokens-spacing-radius | 否 | 已完成 |
| 5 | `elevation-shadow.md` | 高度/阴影统一 | P1 | tokens-spacing-radius | 否 | 已完成 |
| 6 | `borders-outline.md` | 边框统一（宽度/色源） | P2 | color-semantic-mapping | 否 | 已完成 |
| 7 | `feedback-instant.md` | 即时反馈（按下态/涟漪/轻震动） | P1 | — | 否 | 已完成 |
| 8 | `feedback-channel.md` | 反馈渠道统一（Toast → Snackbar） | P2 | — | 否 | 已完成 |
| 9 | `loading-placeholder.md` | 加载态/占位/骨架 | P1 | — | 否 | 已完成 |
| 10 | `empty-error-states.md` | 空态与错误态 | P2 | loading-placeholder | 否 | 已完成 |
| 11 | `fab-hierarchy.md` | 主屏 FAB 主次 | P1 | tokens-spacing-radius | 否 | 已完成 |
| 12 | `selection-bottom-bar.md` | 多选操作栏溢出（5 → ≤4） | P1 | tokens-spacing-radius | 否 | 已完成 |
| 13 | `appbar-menu-structure.md` | 菜单结构（排序混设置/分组） | P2 | — | 否 | 已完成 |
| 14 | `dialog-consistency.md` | 对话框一致性 | P2 | tokens-spacing-radius, color-semantic-mapping | 否 | 已完成 |
| 15 | `drawer-overlay-consistency.md` | 抽屉与覆盖层一致 | P2 | tokens-spacing-radius | 否 | 已完成 |
| 16 | `system-bars-insets.md` | 系统栏与边到边 | P2 | tokens-spacing-radius | 否 | 已完成 |
| 17 | `scroll-indicator.md` | 滚动指示一致性 | P2 | tokens-spacing-radius | 否 | 已完成 |
| 18 | `accessibility-semantics.md` | 无障碍 + 字体缩放 + 大字体截断 | P2 | tokens-spacing-radius | 否 | 已完成 |
| 19 | `screen-transition.md` | 屏幕切换动画统一 | P2 | — | 否 | 已完成 |
| 20 | `list-item-animation.md` | 列表增删动画 | P2 | — | 否 | 已完成 |
| 21 | `undo-delete.md` | 照片删除撤销 | P2 | feedback-channel | 否 | 已完成 |
| 22 | `list-performance.md` | 网格性能（contentType / 分页） | P1 | — | 是 | 已完成 |
| 23 | `gesture-drag-dismiss.md` | 上下滑返回 + Compose 缩放/双击 | P3 | — | 否 | 已完成 |
| 24 | `navigation-backstack.md` | 导航/返回栈统一 | P2 | — | 是 | 已完成 |
| 25 | `photoviewer-incremental.md` | 看图层增量优化（顶底栏/下滑关/渐显） | P1 | tokens-spacing-radius | 否 | 已完成 |
| 26 | `photoviewer-compose-rewrite.md` | 看图层重写为 Compose（候选） | P3 | photoviewer-incremental | 是 | 挂起 |

## 三之二、完成口径（2026-11-11 收尾）

**26 / 27 已完成，1 项按用户决策挂起。**

> DoD 原文「全部 27 份各满足 4 条」**未成立，如实说明**：
> `photoviewer-compose-rewrite` 经用户拍板「保持挂起」，其验收 2/3
> （Compose Pager/缩放 ≥2、View 版下线 =0）未命中，按挂起处置，不计为完成。
> 其余 26 份：AI 验收命中 + `CI=1 ./run-tests.bat` 退出码 0 + 已 git 提交。

其余 26 项的验收均按**议题原文命令**逐条命中（少数议题原文命令本身有缺陷的，
已在对应文件注明「原期望不可达」的数学原因，并给出真正反映目标的等价判定，
未修改期望值凑数）。

## 四、落地批次

- **批次 1（先出样板）**：`INDEX.md` + `tokens-spacing-radius.md` + `color-semantic-mapping.md`。
  理由：这两份被其余全部议题引用；先定死格式与引用写法，再铺开可避免返工。
- **批次 2**：第 1 层（typography / icon / elevation / borders / theme-reactivity）。
- **批次 3**：第 2 层组件与结构类（可并行）。
- **批次 4**：第 3 层动效/手势/性能，含两个触架构项（另立 ADR）。

## 五、基线快照（2026-11-11 本轮完成后实测）

```
# 口径：rg -o '<正则>' <路径> | wc -l  （出现次数）
data/ThemeConfig.kt 色值 Color(0xFF = 70   # 未变（硬约束）
ui 主题外硬编码色 Color(0x            = 2    # 原 34；仅 CloudStatusBadge 品牌色豁免
ui/theme/Color.kt                    = 0    # 文件已删除（原 14）
间距非档位(padding/spacedBy/PaddingValues) = 0   # 原 49
圆角非档位 RoundedCornerShape         = 0    # 原 9
业务 fontSize = N.sp（排除 theme 定义层）= 0    # 原 69
Icons.Default.*                       = 0    # 原 102
elevation 非 {0,2,8}                  = 0    # 原 2
border 非 {1,2,3}                     = 0    # 原 2
indication = null                     = 0    # 原 2
placeholder(ic_launcher_foreground)   = 0    # 原 8
Toast.makeText                        = 100  # 原 101（本批仅迁移可安全迁移项，见 feedback-channel）
contentType =                         = 9    # 原 2
animateItem()                         = 8    # 原 5
enableEdgeToEdge                      = 1    # 原 0
```

主要收口成果：间距/圆角/字号/图标别名/占位/边框/阴影/涟漪 全部清零散值；
语义色全走主题（仅 2 处品牌色豁免）；新增 Dimens / StatusColors / MediaPlaceholder /
AppDialog / AppScrim / AppSnackbar / EmptyState / ErrorState / ScreenTransitions /
NavStack / GestureModifiers 等统一组件。

测试出口：`run-tests.bat`（AI/CI 用 `CI=1 ./run-tests.bat`，返回退出码）。
变异测试：日常 `python scripts/mutation_test.py --changed`（只体检改动沾边目标，约 1-2 分钟）；
全量 `--target all`（打包，约 4 分钟）。`--selfcheck` 秒级自检 harness 判定逻辑。

## 六、待郁酱确认的分叉（开工前需拍板）

| # | 议题 | 待确认 | 当前默认 |
|---|---|---|---|
| 1 | `color-semantic-mapping` | `CloudStatusBadge.kt` 6 处硬编码色是品牌色保留还是主题化 | 标待确认，暂不计入清零 |
| 2 | `typography-unification` | Monospace 字体族是标题/数字的刻意风格还是随手写 | 确认前不改字体族 |
| 3 | `elevation-shadow` | 选中态用「浮起(elevation)」还是「边框」表达 | 建议边框；保留浮起则固定 2dp |
| 4 | `borders-outline` | 卡片描边唯一色源：`outline` 还是 `primaryStrokeColor` | 建议 `outline` |
| 5 | `fab-hierarchy` | 主屏双 FAB 方向 A(标签移顶栏)/B(统一双小)/C(收进更多) | 推荐 A |
| 6 | `selection-bottom-bar` | 相册详情把哪项收进「更多」 | 建议「添加到」 |
| 7 | `drawer-overlay-consistency` | 全屏覆盖层关闭图标：X 还是返回箭头 | 建议返回箭头 |
| 8 | `scroll-indicator` | 哪些列表该有自绘指示 | 建议仅照片网格 |
| 9 | `undo-delete` | 延迟真删 vs 回收站 | 推荐延迟真删(5s) |
| 10 | `list-performance` | 主网格是否改 Paging（触数据层） | 可先只补 contentType |
| 11 | `navigation-backstack` | A(Navigation Compose)/B(自研轻量栈)/C(仅统一返回优先级) | 推荐 B，须立 ADR |
| 12 | `photoviewer-compose-rewrite` | 是否重写看图层 | 长期挂起，先做增量 |

## 七、已确认的决策

| 议题 | 决策 | 日期 |
|---|---|---|
| `color-semantic-mapping` | `error` 用**固定统一错误红**，不随主题/预设派生 | 2026-11-10 |
| `theme-reactivity-fix` | 深色模式手动开关属**加功能**，本轮不做 | 2026-11-10 |
| `fab-hierarchy` | **方向 B**：保留双 FAB，统一形态（左下改 Small，圆形+primary） | 2026-11-11 |
| `selection-bottom-bar` | **本轮挂起**：5 个按钮均为高频功能，不收纳 | 2026-11-11 |
| `elevation-shadow` | 选中态改用**边框**表达，不再用 elevation 浮起 | 2026-11-11 |
| `borders-outline` | 静态描边唯一色源 = `outline` | 2026-11-11 |
| `typography-unification` | Monospace 字体族**刻意保留**（标题/计数视觉语言） | 2026-11-11 |
| `drawer-overlay-consistency` | 全屏覆盖层关闭图标 = **返回箭头** | 2026-11-11 |
| `scroll-indicator` | 自绘滚动指示**仅照片网格** | 2026-11-11 |
| `undo-delete` | **延迟真删 5s**（窗口内可撤销） | 2026-11-11 |
| `empty-error-states` | `OperationResultDialog` 死代码按「删除」处置 | 2026-11-11 |
| `list-performance` | **只补 contentType，不做 Paging**（ADR 0034） | 2026-11-11 |
| `navigation-backstack` | **方案 B**：自研轻量决策层（ADR 0035） | 2026-11-11 |
| `gesture-drag-dismiss` | 双击放大**不做**（与点击进全屏冲突） | 2026-11-11 |
| `photoviewer-compose-rewrite` | **挂起**，保留 View 实现 | 2026-11-11 |
