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
| 0 | `tokens-spacing-radius.md` | 间距/圆角/尺寸 Token 层 | P0 | — | 否 | 待办 |
| 1 | `color-semantic-mapping.md` | 语义色收口（映射不全 + 硬编码色） | P0 | — | 否 | 待办 |
| 2 | `theme-reactivity-fix.md` | 主题切换响应式（疑真 bug） | P0 | color-semantic-mapping | 是 | 待办 |
| 3 | `typography-unification.md` | 字体排版统一（字族/缺失层级/自造字号） | P1 | tokens-spacing-radius | 否 | 待办 |
| 4 | `icon-system.md` | 图标体系（别名并存 + 尺寸档） | P1 | tokens-spacing-radius | 否 | 待办 |
| 5 | `elevation-shadow.md` | 高度/阴影统一 | P1 | tokens-spacing-radius | 否 | 待办 |
| 6 | `borders-outline.md` | 边框统一（宽度/色源） | P2 | color-semantic-mapping | 否 | 待办 |
| 7 | `feedback-instant.md` | 即时反馈（按下态/涟漪/轻震动） | P1 | — | 否 | 待办 |
| 8 | `feedback-channel.md` | 反馈渠道统一（Toast → Snackbar） | P2 | — | 否 | 待办 |
| 9 | `loading-placeholder.md` | 加载态/占位/骨架 | P1 | — | 否 | 待办 |
| 10 | `empty-error-states.md` | 空态与错误态 | P2 | loading-placeholder | 否 | 待办 |
| 11 | `fab-hierarchy.md` | 主屏 FAB 主次 | P1 | tokens-spacing-radius | 否 | 待办 |
| 12 | `selection-bottom-bar.md` | 多选操作栏溢出（5 → ≤4） | P1 | tokens-spacing-radius | 否 | 待办 |
| 13 | `appbar-menu-structure.md` | 菜单结构（排序混设置/分组） | P2 | — | 否 | 待办 |
| 14 | `dialog-consistency.md` | 对话框一致性 | P2 | tokens-spacing-radius, color-semantic-mapping | 否 | 待办 |
| 15 | `drawer-overlay-consistency.md` | 抽屉与覆盖层一致 | P2 | tokens-spacing-radius | 否 | 待办 |
| 16 | `system-bars-insets.md` | 系统栏与边到边 | P2 | tokens-spacing-radius | 否 | 待办 |
| 17 | `scroll-indicator.md` | 滚动指示一致性 | P2 | tokens-spacing-radius | 否 | 待办 |
| 18 | `accessibility-semantics.md` | 无障碍 + 字体缩放 + 大字体截断 | P2 | tokens-spacing-radius | 否 | 待办 |
| 19 | `screen-transition.md` | 屏幕切换动画统一 | P2 | — | 否 | 待办 |
| 20 | `list-item-animation.md` | 列表增删动画 | P2 | — | 否 | 待办 |
| 21 | `undo-delete.md` | 照片删除撤销 | P2 | feedback-channel | 否 | 待办 |
| 22 | `list-performance.md` | 网格性能（contentType / 分页） | P1 | — | 是 | 待办 |
| 23 | `gesture-drag-dismiss.md` | 上下滑返回 + Compose 缩放/双击 | P3 | — | 否 | 待办 |
| 24 | `navigation-backstack.md` | 导航/返回栈统一 | P2 | — | 是 | 待办 |
| 25 | `photoviewer-incremental.md` | 看图层增量优化（顶底栏/下滑关/渐显） | P1 | tokens-spacing-radius | 否 | 待办 |
| 26 | `photoviewer-compose-rewrite.md` | 看图层重写为 Compose（候选） | P3 | photoviewer-incremental | 是 | 待定 |

## 四、落地批次

- **批次 1（先出样板）**：`INDEX.md` + `tokens-spacing-radius.md` + `color-semantic-mapping.md`。
  理由：这两份被其余全部议题引用；先定死格式与引用写法，再铺开可避免返工。
- **批次 2**：第 1 层（typography / icon / elevation / borders / theme-reactivity）。
- **批次 3**：第 2 层组件与结构类（可并行）。
- **批次 4**：第 3 层动效/手势/性能，含两个触架构项（另立 ADR）。

## 五、基线快照（2026-11-10 实测，供验收对比）

```
# 口径：rg -o '<正则>' <路径> | wc -l  （出现次数）
ui 全部硬编码色 Color(0x            = 52
ui 主题外硬编码色（排除 ui/theme）   = 38
ui 圆角 RoundedCornerShape(         = 59
ui 字号 fontSize = N.sp             = 82
ui 间距字面量 N.dp                  = 769
data/ThemeConfig.kt 色值 Color(0xFF = 70   # 必须保持不变
```

主要分布（前几名）：

| 维度 | 高频值 | 混入的「不合群」值 |
|---|---|---|
| dp | 8(160) 16(153) 4(77) 12(64) 20(55) 24(32) | 6(35) 2(34) 18(15) 3(12) 14(12) 10(10) |
| 圆角 | 4(11) 8(9) 20(9) 16(9) 12(7) | 6(3) 14(3) 10(2) |
| fontSize | 14(27) 12(26) | 18(7) 13(5) —— **根本不在 Type.kt 体系内** |

测试出口：`run-tests.bat`（AI/CI 用 `CI=1 ./run-tests.bat`，返回退出码）。
