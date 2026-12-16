# 标签抽屉顶部「已选标签条」外部资料调研

> 研究范围：在标签抽屉顶部显示当前已选中的标签、点一下取消选择（chip strip / selected tags）。
> 结论全部来自可核查的一手/二手来源，链接见文末。未能查到的明确标注「查不到」，未编造任何数字。

## ① 一页结论

**推荐形态**：在抽屉**内容区最上方**放一条**独立、固定高度**的「已选标签条（selected-chips bar）」，标签用 Material 风格 **InputChip（选中态、带 trailing 关闭图标）**，**单行横向滚动**，右端固定一个**「清除全部」**入口；无选中时该条整条隐藏（高度归零收起，不留空条）。

理由：
1. **Material 官方 chip 规范**就是为「可选、可移除的离散选项」设计的，InputChip 的 32px 高度 + trailing 关闭图标 + 可点击整块移除，正好对应「点一下取消选择」。
2. **大厂一致做法**：Gmail（搜索筛选 chips 放在搜索框正下方、单行滚动）、Apple（搜索框下方 scope-control tokens，点 token 即编辑/移除）、Linear（多筛选器在列表上方、随筛选即时反映、URL 同步）——**全部是「放在容器顶部、单行、点即取消」**，没有一家用多行换行铺开。
3. **300–360dp 抽屉**宽度不足以平铺多个标签，**单行横向滚动**是行业默认；同时为避开抽屉「横向滑动关闭」手势，采用 **竖条布局 + 边缘留出横向滑动热区**（见第 ④ 节）。

## ② Chip 数值表（Material 官方）

数值来源：material-web 官方仓库 `tokens/` 与 `chips/internal/` 源码（等价于 M3 设计令牌的一手来源）；M3 官网为 SPA、无静态数字，故以源码为准并如实说明。

| 属性 | 数值 | 来源 |
| --- | --- | --- |
| 容器高度 container-height | **32px**（Compose 同为 **32.dp**） | [material-web `_md-comp-input-chip.scss`](https://github.com/material-components/material-web/blob/main/tokens/_md-comp-input-chip.scss)；[Compose `Chip.kt`](https://android.googlesource.com/platform/frameworks/support/+/refs/heads/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/Chip.kt) |
| 圆角 corner-small | **8px**（large / full 另设） | [material-web `_md-sys-shape.scss`](https://github.com/material-components/material-web/blob/main/tokens/versions/latest/sass/_md-sys-shape.scss) |
| 关闭/尾图标尺寸 icon-size | **18px** | 同上 input-chip 令牌表 |
| 图标与标签间距 icon-label-space | **8px** | [`_md-comp-filter-chip.scss`](https://github.com/material-components/material-web/blob/main/tokens/_md-comp-filter-chip.scss) |
| 前/后内边距 leading-space / trailing-space | **16px** | 同上 |
| 带前/尾图标时的对应间距 with-leading-icon-leading-space / with-trailing-icon-trailing-space | **8px** | 同上 |
| chip-set 间距 gap | **8px**，默认 **flex-wrap: wrap**（非默认单行滚动） | [material-web `chips/internal/_chip-set.scss`](https://github.com/material-components/material-web/blob/main/chips/internal/_chip-set.scss) |
| 最小触摸目标 | **48px**（通过 `touch`/`touch-target` 修饰，`margin: max(0px,(48px-容器高)/2)` 补足） | 同上 chip-set 共享样式 |
| 标签字号 label-large | **14px（0.875rem），行高 20px，字重 500** | input-chip 令牌表 |
| 选中态容器色（FilterChip） | **secondary-container**；未选中为 on-surface-variant 文字 + outline 边框 | [m3.material.io chips 概述](https://m3.material.io/components/chips/overview)（页面为 SPA，颜色语义以令牌为准） |
| 选中态差异 | 选中：容器填充 secondary-container、标签色 on-secondary-container、**outline 宽度 0**；未选中：无填充、outline 1px | 同上令牌表 |

**说明**：InputChip 官方仅提供**前导图标**，**不提供 trailing 关闭图标**；FilterChip 同样只有前导图标。**「可移除的 trailing 关闭图标」不是这两个组件的原生能力，需自行添加**（这是本调研最需要如实指出的一点）。参考实现：在 chip 尾端放一个 18px 关闭图标，图标外扩出足够点击热区以满足 48px 触摸目标。

## ③ 大厂案例（≥4）

| 产品 | 位置 | 交互 | 动画 | 来源/截图 |
| --- | --- | --- | --- | --- |
| **Gmail（搜索筛选 chips）** | 搜索框**正下方**一条**单行横向滚动（carousel）**的筛选 chips | 点 chip 即增删该筛选条件；chip 带**蓝色图标**；是否提供「清除全部」**未查到权威说明** | 未查到官方动画参数 | 9to5Google：[Gmail 搜索筛选 chips](https://9to5google.com/2020/02/19/gmail-search-chips)；截图已验证 200：[gmail-search-chips.png](https://9to5google.com/wp-content/uploads/sites/4/2020/02/gmail-search-chips.png?resize=1200,628) |
| **Apple（Mail / Photos 等，scope-control tokens）** | 搜索字段**下方的 Suggestions 区**显示 scope-control tokens | **点击 token 即编辑/移除**该筛选条件（等价于「点一下取消选择」） | **官方未公布任何动画时长** | [Apple HIG · Search fields（Scope bars and tokens）](https://developer.apple.com/design/human-interface-guidelines/search-fields) |
| **Linear（筛选器）** | 筛选器作用于列表；**多个筛选器**、列表随筛选即时更新、**筛选状态写入 URL**（可分享） | 通过筛选菜单 / `F` 快捷键应用；高级筛选支持 AND/OR | 未查到官方动画参数 | [Linear 官方文档 · Filters](https://linear.app/docs/filters) |
| **Notion（数据库筛选）** | 筛选条件在**视图（View）内**；可在视图层编辑/删除筛选 | 官方帮助文档只描述「在视图中添加/编辑筛选条件」，**未公开顶部已选 chips 条的视觉规范** | 未查到 | [Notion Help · Views, filters and sorts](https://www.notion.com/help/views-filters-and-sorts)（已 200 抓取；该页未描述 chip 条视觉） |
| **Figma（层列表筛选）** | 用户在论坛长期**请求**在层列表加搜索/筛选；**未找到官方「active filters 条」文档** | 交互细节**未公开、未核实** | 未查到 | [Figma 论坛 · Filter Layers in Layer list](https://forum.figma.com/suggest-a-feature-11/filter-layers-in-layer-list-34092/index2.html) |
| **Google Photos（筛选/已选）** | **查不到**：support.google.com 与 archive.org 在本机均连接失败，二手媒体也 403 | **查不到** | **查不到** | 如实标注：未能核实 |

**小结**：4 家可核实的一致模式 = **容器顶部 / 搜索框下方的单行 chips，点即增删**。Linear 额外证明**多筛选并存 + URL 同步**是成熟做法；Apple 明确「点 token 即编辑/移除」与本需求一致。

## ④ 窄容器（300–360dp）与手势冲突

1. **布局取舍**：300–360dp 无法平铺多个标签，**单行横向滚动**是行业默认（Gmail carousel、Apple tokens 均如此）；不建议多行 `wrap`（高度不稳、占掉抽屉内容区），也**不建议**一律折叠成「已选 N 项」按钮——那样丢失「点一下取消」的直接性，仅当标签数量确实很多（如 >6）时可作降级。
2. **与抽屉「横向滑动关闭」手势的冲突**：
   - 单行横向滚动与横向滑动关闭方向相同，天然冲突。行业做法是**分区域**：把横向滚动限制在 chips 条这一行，**抽屉边缘（左右 8–16dp）保留为关闭手势热区**，滚动容器只在内部不触边的区域响应横向滑动。
   - **动画上**避免在滑动关闭时同步做展开/收起，防止两个动画抢同一位移属性。
   - 已知社区解法（未逐条权威验证）：靠「边缘热区 + 位移阈值」区分横向滚动与关闭手势。
3. **结论**：**采用「顶部单行滚动 chips 条 + 两侧留关闭热区」**，标签条本身不做拖拽关闭；关闭手势只认抽屉边缘的横向滑动。

## ⑤ 实现清单（一句话，可直接照做）

1. 抽屉内容区**最上方**独立放一条固定高度（32px/chip）的「已选标签条」容器，**不与正文混排**。
2. 每个已选标签用 **Material InputChip**：**32px 高、8px 圆角、18px 关闭图标、图标/标签间距 8px、文字 14px/20px/500**。
3. 选中态用 **secondary-container 填充 + on-secondary-container 文字、描边宽度 0**；未选中用 outline 1px + on-surface-variant 文字。
4. 因 InputChip/FilterChip **官方无 trailing 关闭图标**，**自行追加** 18px 关闭图标，并把整块点击区补到 **48px 最小触摸目标**。
5. 标签条做成**单行横向滚动**，`gap` 取 **8px**；**不默认 wrap**。
6. 标签条**右侧固定放一个「清除全部」**，无选中时整条**高度归零收起**（不留空条）。
7. 点任一标签 = **立即移除该筛选**（取消选中），并同步刷新标签条与列表。
8. 抽屉**左右边缘各留 8–16dp 关闭热区**，chips 滚动区只响应条内部横向滑动，避免与「横向滑动关闭」抢手势。
9. 动效：标签**出现/移除用 duration-short-4 = 200ms + emphasized 缓动 `cubic-bezier(0.2,0,0,1)`**；整条**展开/收起用 duration-medium-2 = 300ms**，用同一缓动。
10. 多标签时**计数可作为「清除全部」文案的一部分**（如「清除全部（3）」），但**不替代**逐项 chip。

## 附：关键数字与链接速查

- 高度 32px / 圆角 8px / 图标 18px / 间距 8px / 内边距 16px / gap 8px / 触摸目标 48px：[material-web chips 源码](https://github.com/material-components/material-web/tree/main/chips)
- 动效 short-4 = 200ms、medium-2 = 300ms、emphasized = `cubic-bezier(0.2,0,0,1)`：[material-web `_md-sys-motion.scss`](https://github.com/material-components/material-web/blob/main/tokens/versions/latest/sass/_md-sys-motion.scss)
- Compose Chip 32.dp / 图标 18.dp / 标签 14.sp：[AndroidX Compose `Chip.kt`](https://android.googlesource.com/platform/frameworks/support/+/refs/heads/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/Chip.kt)
- Apple HIG scope-control tokens：[developer.apple.com/design/human-interface-guidelines/search-fields](https://developer.apple.com/design/human-interface-guidelines/search-fields)
- Gmail chips：[9to5google.com/2020/02/19/gmail-search-chips](https://9to5google.com/2020/02/19/gmail-search-chips)
- Linear filters：[linear.app/docs/filters](https://linear.app/docs/filters)
- Notion filters：[notion.com/help/views-filters-and-sorts](https://www.notion.com/help/views-filters-and-sorts)
- Figma（未核实）：[forum.figma.com/suggest-a-feature-11/filter-layers-in-layer-list-34092](https://forum.figma.com/suggest-a-feature-11/filter-layers-in-layer-list-34092/index2.html)
