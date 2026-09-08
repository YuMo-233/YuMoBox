# Design Contract — YuMoBox 标签选择（虚拟相册式）原型

> 单一设计源。所有页面必须只使用本契约中的 token 与共享组件，禁止自造样式。

## 1. Style Tier & Aesthetic Direction

- style: **minimal-light**（Material3 风味的安卓工具应用）
- aesthetic: 克制工具感 / 高信息密度 / 像素画氛围点缀
- tone keywords: calm、层次分明、系统化留白
- 参考真实 App：TagSelectionScreen（树形列表）、SubTagAlbumScreen（3 列卡片网格）、TagVirtualAlbumScreen（虚拟相册图片详情）

## 2. Design Tokens

| token | value |
|---|---|
| color.primary | `#00696B`（深青绿，避免 AI 紫） |
| color.primary-hover | `#005255` |
| color.primaryContainer | `#C9E8E6` |
| color.onPrimaryContainer | `#063B3C` |
| color.bg | `#F2F4F3` |
| color.surface | `#FFFFFF` |
| color.surfaceVariant | `#E6EBEA` |
| color.text | `#1C2322` |
| color.text-sub | `#5B6362` |
| color.outline | `#7A8281` |
| color.accent（直接计数，App 惯例金黄色括号） | `#FFC107` |
| color.danger | `#B3261E` |
| font.body/display | `"Noto Sans CJK SC","PingFang SC","Microsoft YaHei",system-ui,sans-serif`（标题 600~700，正文 400~500，靠字重与字号建层级） |
| font.mono | `"Cascadia Mono","SF Mono",Consolas,monospace`（数字统计 tabular-nums） |
| font.scale | 11 / 12 / 13 / 14 / 16 / 18 / 24 (px) |
| radius | sm8 / md12 / lg16 / xl20（标签卡片 20，对齐 SubTagAlbumCard） |
| shadow.sm | `0 1px 2px rgba(16,24,23,.06)` |
| shadow.md | `0 4px 14px rgba(16,24,23,.09)` |
| shadow.lg | `0 8px 28px rgba(16,24,23,.14)` |
| spacing | 4px 基（4/8/12/16/20/24/32） |
| icon.lib | Lucide，内联 SVG，stroke 1.8，size 16/18/20/24，currentColor |
| motion | 屏间滑入 320ms cubic-bezier(.32,.72,.24,1)；卡片 stagger（delay i*40ms，translateY 12px+fade）；按压 scale .97 |
| bg-texture | 每屏顶部极淡青绿径向光晕（primary 4%），整体克制 |

### 图标清单（全项目统一，只许从这里取）

`x` `arrow-left` `search` `plus` `tag` `layout-grid` `list` `eye` `check` `trash-2` `chevron-right` `arrow-up-down` `more-vertical` `image` `layers` `menu`

## 3. Component Spec

- **button**：`btn text`（文字）与 `btn filled`（凸起，仅底部主操作）；disabled 45% 不透明度；active 压暗 8%
- **input**：搜索框圆角 12、surfaceVariant 填充、聚焦 primary 描边 2px
- **card(tag)**：圆角 20、白底；封面占高 65% + 名称/计数/勾选占 35%；选中态 primaryContainer 覆盖层 + 封面左上角对勾徽标
- **checkbox**：24px 圆形勾选（选中 primary 填充 + 白色对勾）
- **menu**：圆角 12、surface 底、shadow.md、右上角 anchor 弹出
- **modal**：居中对话框圆角 16、scrim `rgba(16,24,23,.5)`
- **toast(snackbar)**：底部浮条圆角 12、深色底 `#1C2322`、浅色字
- **empty-state**：居中 `image`/`search` 图标 + 次级文案

## 4. App Shell + 屏幕堆栈（多屏一致的唯一骨架）

- 结构：`.stage`（手机壳，桌面 400px 居中，≤480 全宽）> `.screen-stack` > `section.screen`（绝对定位 inset-0，flex column）
- 每屏固定三段：`.app-bar`(56px) →（可选）`.search-row` → `.screen-body`(flex:1, overflow-y:auto) → `.bottom-bar`(72px)
- **唯一激活态规则**：`.screen.active`（JS 按 `S.screen` 切换），进入动画 slideIn 320ms
- 共享组件由 JS 渲染（selectionBarHtml / albumHeader），禁止各屏自写

### 页面清单

| 屏 | 职责 | 关键组件 | 导航 |
|---|---|---|---|
| main | 主界面照片网格，演示已选中 3 张 | 照片卡、底部选择条"添加标签" | → tag-grid |
| tag-grid | **新页面**：3 列平铺标签卡片 + 多选 + 进入虚拟相册按钮 | tag-card 网格、搜索、选择底部栏 | → virtual-album / tag-list / main |
| tag-list | 现有树形列表形态（视图切换用） | 分组树行、展开箭头、选择底部栏 | → tag-grid / main |
| virtual-album | 虚拟相册详情：标签名下图片网格 | 相册头（计数/选择/排序/更多）、图片网格、选择模式底部栏、lightbox | → tag-grid |

## 5. Mock Schema（单一数据源，跨页一致）

- `tags: { id, name, directCount(金), totalCount(灰), children:[名称], referencedIds:[id], cover, album[] }`
- 引用示例：`人物` referencedIds=[4(头像)] → 列表视图归入"有引用标签的本体标签"分组
- `mainImages`：12 张像素画（m 前缀 mock id）
- 图片源：trae 文生图端点 `text_to_image`，封面 square_hd、网格 square；相册 6 张由标签名派生提示词，保证跨页一致
- API 分层：`api.js` 桩函数签名与未来后端同形，标注 `// TODO: replace with ...`

## 6. 关键交互（必须可达）

1. main：点照片切换选中 → 底部"添加标签"进入 tag-grid（保留选中）
2. tag-grid：点卡片切换勾选；封面右上"眼睛"按钮进虚拟相册；顶部列表/网格图标切换视图（选择态与搜索词两屏共享）；搜索过滤；空搜索点＋提示；底部 移除/取消/确定
3. tag-list：分组 + 可展开子标签 + 引用标签灰字，选择语义与网格一致
4. virtual-album：返回回 tag-grid（选择保留）；"选择"进入图片多选模式（全选/取消）；排序菜单（名称/时间/方向）；更多→网格列数滑块；普通模式点图看大图 lightbox
5. 确定 → 回 main + toast；移除 → 清空选择并停留 + toast
