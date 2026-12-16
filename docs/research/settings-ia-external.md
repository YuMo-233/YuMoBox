# YuMoBox 设置页信息架构重设计 · 外部规范调研

> 范围：只调研外部（大厂/平台）移动端设置页的信息架构与视觉规范，给出 1~2 套可落地方案；不改产品代码。
> 仓库参考：`D:/app/YuMoBox`（只读）。本文档提交于本工作区分支。

## 0. 结论速览

| # | 结论 | 关键证据 | 对本项目的动作 |
|---|---|---|---|
| 1 | 设置项到 15 个左右就该从单页拆成「总览页 + 二级页」，这是 Material 官方唯一给了数量的 IA 规则 | [Material: Settings 模式](https://m1.material.io/patterns/settings.html)（原文：15+ settings → Related settings are best grouped under a subscreen） | 现在 7 块混在一页滚动，已超过「该拆」的形态；改成总览页 + 6 个二级页 |
| 2 | 总览页的每条都应是「标题 + 当前值副标题 + 箭头」，让用户扫一眼知道现在的值 | [Android 设计模式: Settings](https://developer.android.com/design/ui/mobile/guides/patterns/settings)（Provide an overview）；[AOSP 设置设计指南](https://source.android.com/docs/core/settings/settings-guidelines)（glance at settings screens and understand all of the individual settings and their values） | 每条加状态副标题（如「已接入 3 个相册」「保留 7 天」「跟随系统」） |
| 3 | 动态增长的长列表不要内联铺在设置页：走「汇总行 + 查看全部 / 独立二级页」，用渐进披露控制首屏 | [NN/g: Progressive Disclosure](https://www.nngroup.com/articles/progressive-disclosure/)；[Android: Organize your settings](https://developer.android.com/develop/ui/views/components/settings/organize-your-settings)（Split your hierarchy into multiple screens） | 云媒体在总览页只留 1 行汇总，相册列表进独立页 |
| 4 | 危险操作放可见页面的最末组 + 用 error/destructive 色 + 具体化文案 + 明确的二次确认（不是「确定吗？」） | [NN/g: Confirmation Dialogs](https://www.nngroup.com/articles/confirmation-dialog/)；[M3 Color roles](https://m3.material.io/styles/color/roles)；[HIG Alerts](https://developer.apple.com/design/human-interface-guidelines/alerts) | 登出/删除云端备份/重置标签档案集中到各自二级页底部，红色文字按钮 + 写清影响对象与数量 |
| 5 | 行高与触摸目标有硬数值：单行 56dp / 双行 72dp / 三行 88dp；触摸目标 Android 48dp、iOS 44pt | [M3 Lists](https://m3.material.io/components/lists/overview)；[Android 无障碍](https://developer.android.com/guide/topics/ui/accessibility/apps)；[HIG Accessibility](https://developer.apple.com/design/human-interface-guidelines/accessibility) | 所有设置行统一用 ListItem 双行规格（72dp），不用自绘 Column 堆叠 |

## 1. 取证方式与限制（先读这段，决定下面哪些数字可信）

本机网络对以下站点**直连失败**，因此正文不是本地抓的：

| 目标 | 本机 `web_fetch` 结果 | 实际取证方式 |
|---|---|---|
| developer.android.com / source.android.com / support.google.com | 30 秒超时 | 经搜索后端（Exa / Parallel / Firecrawl）的页面提取读取正文，附原始 URL |
| m3.material.io、developer.apple.com | 返回 200 但只有 JS 壳（正文不在 HTML 内） | 同上，取后端提取到的页面正文片段 |
| raw.githubusercontent.com | 被本机解析到 127.0.0.1（SSRF 拦截） | 改读 github.com blob 页面 |
| r.jina.ai（文本代理） | 30 秒超时 | 未使用 |

可直达并本地读全文的：`m1.material.io`（Material 1 静态站）、`nngroup.com`、`notion.com/help`。

**凡是标「查不到」的，就是没拿到正文**，不要当作「没有规范」。引用的英文句子是从页面正文里摘的原句。

## 2. 大厂设置页 IA 模式对比

| 平台 | 单页还是二级页 | 分组标题怎么用 | 危险操作放哪 | 行高 / 分组间距 | 副标题（说明文字）怎么用 | 证据 |
|---|---|---|---|---|---|---|
| **iOS 设置（系统 App）** | 分组列表 + 二级页（每行带 chevron 进子页），并支持顶部搜索 | 用分区（section）承载领域划分，官方描述：设置 App 按 section 组织，每个 section 覆盖 iPhone 的一个领域 | 登出/抹掉等放在对应账户子页最底部 | HIG **不规定具体行高数值**（查不到），只规定控制尺寸：iOS/iPadOS 默认 44×44 pt、最小 28×28 pt；按钮命中区至少 44×44 pt | 行尾显示当前值/状态（如版本号、开/关），说明性长文放子页 | [Apple 支持：在 iPhone 上查找设置](https://support.apple.com/guide/iphone/find-settings-iph079e1fe9d/ios)；[HIG Accessibility](https://developer.apple.com/design/human-interface-guidelines/accessibility)；[HIG Buttons](https://developer.apple.com/design/human-interface-guidelines/buttons)；[HIG Lists and tables](https://developer.apple.com/design/human-interface-guidelines/lists-and-tables) |
| **Android 系统设置（AOSP）** | 总览入口页 + 二级页；Android 8.0 起重做了 IA | 首页是入口聚合（含建议项），域内设置进子页 | Reset options / 恢复出厂在系统子页深处 + 确认 | 平台组件统一（Preference/AOSP 组件），具体行高见 §5 | 每行显示当前值，官方设计原则要求「一眼看到所有设置及其当前值」 | [AOSP: Settings 信息架构](https://source.android.com/docs/core/settings/info-architecture)；[AOSP: Settings 设计指南](https://source.android.com/docs/core/settings/settings-guidelines)；[AOSP: 组件与模式](https://source.android.com/docs/core/settings/patterns-components) |
| **Material / App 级官方建议** | 单页只放少量；条目多就「总览页 + 子页」 | 分组标题要具体，禁止「其他/杂项」这类含糊名；分割线只用于分组之间，不要每条之间加 | 官方没规定位置，但要求把「账号管理」这类从设置里拿出去（材料原文：不要用设置页管理用户账号） | 分组标题（subheader）瓦片 48dp、Roboto Medium 14sp、左内边距 16dp | 副标题只写**当前状态**（例：Sleep / After 10 minutes），不要在副标题里重复解释设置本身；需要长解释的，把长文放二级页 | [M1: Settings 模式](https://m1.material.io/patterns/settings.html)；[M1: Subheaders](https://m1.material.io/components/subheaders.html)；[Android: Organize your settings](https://developer.android.com/develop/ui/views/components/settings/organize-your-settings) |
| **Google 系 App（相册/Gmail/Drive）** | 查不到 | 查不到 | 查不到 | 查不到 | 查不到 | support.google.com 正文直连失败，只取到无障碍一条（48dp），见 §5 |
| **Telegram（Android）** | 单页 Settings 作为入口列表，各分区进二级页（Privacy and Security、Notifications and Sounds、Data and Storage、Devices、Language 等） | 一级页按分区平铺入口，无嵌套折叠 | 登出在 Settings 页最底部 | 查不到（官方未公开像素规范） | 二级页内用说明段落，一级页只列入口 | [Telegram 官方翻译平台：Android/Settings](https://translations.telegram.org/en/android/settings)（列出该屏全部 phrase，可核对分区名） |
| **Notion** | 二级页 + **设置内搜索** | 侧栏 Settings → 各设置页；管理类项按权限隐藏 | 工作区删除等在工作区设置内，且仅管理员可见 | 查不到 | 帮助文档强调「不确定设置在哪就搜」；且说明很多设置「移动端根本不显示」 | [Notion Help: Workspace settings](https://www.notion.com/help/workspace-settings) |
| **Linear** | 多级（Settings › Account › Profile），2024-12 改版新增了设置页 | Account / Workspace 两大类分栏 | 登出在 Account 区末 | 查不到 | 设置页内以「当前值 + 说明一句」呈现 | [Linear Docs: Preferences](https://linear.app/docs/account-preferences)；[Linear Changelog: new settings pages](https://linear.app/changelog/2024-12-18-personalized-sidebar) |
| **Figma** | 账号设置独立页 + 偏好设置分节 | 帮助中心按 Manage your account / Change your preferences 分节 | 账号删除在账号设置页 | 查不到 | 每项一句话说明 + 「Who can use this feature」权限提示 | [Figma: View and manage account settings](https://help.figma.com/hc/en-us/articles/1500006061462-View-and-manage-account-settings)；[Figma: Change your preferences](https://help.figma.com/hc/en-us/sections/4403936364311-Change-your-preferences) |

三条可直接抄的做法（有原文支撑）：

1. **入口名 = 子页标题**。Material 原文：「Use consistent terms: the label of the setting that opens a group should match the subscreen title.」——设「云端同步」入口，子页标题就叫「云端同步」。
2. **别用「其他/杂项」当分组名**。Material 原文：「Section titles should be specific, avoiding ambiguous names like “Other” or “Miscellaneous”.」
3. **别把经常用的动作塞进设置**。Material 原文：「Settings should not: Be frequently accessed (Move these to a toolbar)」；「Contain information about the app…(Move these to a Help screen)」。现在设置页里的「重新随机排序」整行大按钮，正踩这条。

## 3. 长列表 / 动态增长列表的三种处理

| 模式 | 适用条件 | 代价 | 证据 / 说明 |
|---|---|---|---|
| **A. 内联折叠**（分组标题 + 展开/收起） | 条目数少且稳定（≤3），或条目本身是「开关式」配置 | 折叠状态不持久、每次要展开；条目变多后首屏还是会长 | 属于渐进披露的最小形态：[NN/g Progressive Disclosure](https://www.nngroup.com/articles/progressive-disclosure/)（Initially, show users only a few of the most important options） |
| **B. 汇总行 + 「查看全部」** | 中等数量（约 4~10），用户多数时候只关心「有几个/状态如何」 | 多一次点击才能看到全部 | Material：「Less important settings can be grouped and moved to their own screen」 |
| **C. 独立二级页（列表页）** | 数量无上限或持续增长；条目本身还能再进详情 | 层级加深，需要清晰的返回与空状态 | Android 官方：「Split your hierarchy into multiple screens」；AOSP 要求总览页「一眼看到所有设置及其值」 |

**落到「云端相册越加越多」这个具体场景**，建议分三段降级（阈值为本项目自定，不是规范）：

| 相册数量 | 呈现 |
|---|---|
| ≤ 3 | 设置页内该分组直接列 3 行，每行一个相册（带状态：已连接/同步中/失败） |
| 4 ~ 10 | 只留 1 行汇总：「云媒体 · 已接入 N 个相册」→ 点进相册列表页 |
| > 10 | 相册列表页 + 顶部搜索/筛选（对标 iOS 设置与 Notion 设置的搜索兜底：[Apple 支持](https://support.apple.com/guide/iphone/find-settings-iph079e1fe9d/ios)、[Notion](https://www.notion.com/help/workspace-settings)） |

关键点：**汇总行永远只有 1 行**，页面长度不随相册数增长。这是「不爆炸」的唯一硬约束。

## 4. 危险操作 vs 次要操作

| 维度 | 行业做法 | 证据 |
|---|---|---|
| 位置 | 放在与其相关页面/分组的**最末**；跨领域的破坏性操作集中到独立「危险区」 | GitHub 把删除仓库放在仓库 Settings 页最下方（页面存在且流程含确认）：[GitHub Docs: Deleting a repository](https://docs.github.com/en/repositories/creating-and-managing-repositories/deleting-a-repository) |
| 颜色 | 用语义色 error/destructive，不要用主色；不要给破坏性按钮「主按钮」的视觉权重 | [M3 Color roles](https://m3.material.io/styles/color/roles)（26 个角色、六组，含 error）；[HIG Buttons](https://developer.apple.com/design/human-interface-guidelines/buttons)（原文：「Don't assign the primary role to a button that performs a destructive action, even if that action is the most likely choice.」） |
| 二次确认 | 只对「不可撤销/损失大」的动作弹；文案要具体，按钮用动词；不要默认「是」；最危险的动作要求非标准输入（打字确认） | [NN/g: Confirmation Dialogs](https://www.nngroup.com/articles/confirmation-dialog/)（8 条准则：需具体、别对常规操作弹、别用 Yes/No、别给默认 Yes、最危险用打字确认、优先给 undo） |
| 对话框形态 | 确认按钮靠右（trailing）且最贴边；对话框要少用 | [M3 Dialogs guidelines](https://m3.material.io/components/dialogs/guidelines)；[M3 Dialogs accessibility](https://m3.material.io/components/dialogs/accessibility)（Use sparingly … only to provide critical information） |
| 可撤销优先 | 能撤销就优先撤销，而不是弹确认 | [NN/g](https://www.nngroup.com/articles/confirmation-dialog/)（do try your best to offer undo） |

本项目的具体分档建议（按「损失是否可恢复」分，不是按功能模块分）：

| 档位 | 操作 | 处理 |
|---|---|---|
| 危险（不可恢复/难恢复） | 断开微软账户、删除云端备份、清空标签回收站档案、重置全部设置 | error 色文字行，位于所属二级页最末；确认框写清「影响对象 + 数量 + 是否可撤销」；清空类要求长按或输入确认词 |
| 次要（可恢复/低损失） | 切换主题、改随机模式、改阈值、改保留天数 | 直接生效，不弹确认；需要时给 Snackbar + 撤销 |

## 5. 可量化规范数值（带来源）

| 项目 | 数值 | 来源与原文 |
|---|---|---|
| 列表行高（单行 / 双行 / 三行） | **56dp / 72dp / 88dp** | [M3 Lists](https://m3.material.io/components/lists/overview)：The tallest element within a list item determines the list item's height - either 56dp, 72dp, or 88dp |
| 触摸目标（Android） | **≥ 48×48dp** | [Android 无障碍](https://developer.android.com/guide/topics/ui/accessibility/apps)：at least 48dpx48dp. Larger is even better；[Google 无障碍帮助](https://support.google.com/accessibility/android/answer/7101858)：width and height of at least 48dp |
| 触摸目标（iOS） | **44×44pt**（默认控制尺寸；最小 28×28pt） | [HIG Accessibility](https://developer.apple.com/design/human-interface-guidelines/accessibility) 表格：iOS, iPadOS / 44x44 pt / 28x28 pt；[HIG Buttons](https://developer.apple.com/design/human-interface-guidelines/buttons)：hit region of at least 44x44 pt |
| 分组标题（subheader）瓦片高 | **48dp** | [M1 Subheaders](https://m1.material.io/components/subheaders.html)：Subheader tile height: 48dp |
| 分组标题字级 | **Roboto Medium 14sp**；颜色可用次级灰或主色 | 同上：Subheader font: Roboto Medium 14sp |
| 分组标题左内边距 | **16dp** | 同上：Padding: 16dp |
| 正文字级（Material 1 口径） | Subheading **16sp**、Body 1 **14sp** | [M1 Typography](https://m1.material.io/style/typography.html)：Subheading Regular 16sp (device) / Body 1 Regular 14sp (device) |
| M3 字级体系 | display/headline/title/body/label 五角色 × 大中小 = **15 个基础样式**（另有 15 个 emphasized） | [M3 Typography](https://m3.material.io/styles/typography) |
| M3 具体字号（示例） | BodyLarge = **16sp，行高 24sp** | androidx 官方 token 文件：[TypeScaleTokens.kt](https://github.com/androidx/androidx/blob/androidx-main/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/TypeScaleTokens.kt)（`BodyLargeLineHeight = 24.0.sp`、`BodyLargeSize = 16.sp`）；其余角色以同一文件为准 |
| 分割线 | 只用于**分组之间**；不要每条之间加 | [M1 Settings](https://m1.material.io/patterns/settings.html)：Use divider lines to group together several related settings. Avoid using dividers between each individual setting |
| 分组间距 | 查不到统一数值（M3/HIG/AOSP 均未给）；本项目建议：组内行贴紧、组间 8~16dp 视觉分离 + 分组标题本身 48dp 瓦片 | — |
| 图标 | 设置行图标仅作辅助（每行最多 1 个 leading icon）；行尾用 chevron 表示「可进入子页」，用 switch 表示「就地开关」，二者不要混用 | [Apple 支持：查找设置](https://support.apple.com/guide/iphone/find-settings-iph079e1fe9d/ios)（分组列表 + 子页）；[M3 Lists](https://m3.material.io/components/lists/overview)（leading/trailing content 定义） |

补充：**iOS 侧没有官方行高数值**（HIG 只规定可点击尺寸与控件尺寸），所以「iOS 行高 44pt」这种说法不成立，44pt 是**控制尺寸下限**，不是行高。

## 6. 推荐方案

现状（代码事实，见 §7）：一个 `verticalScroll` 里平铺 5 个区块，其中「云媒体」不在此屏（云端接入在别处），页面上没有分组标题、没有状态副标题，只有「随机排序」一段自绘折叠。

### 方案 A（推荐）：总览页 + 6 个二级页，分组 3 组

```
设置（总览，单页滚动，永不随相册数增长）
├─ 账户
│   └─ 微软账户            已连接 name@outlook.com        >
├─ 云与同步
│   ├─ 云媒体              已接入 3 个相册                >   ← 相册列表页（独立）
│   └─ 云端同步            自动同步 · 仅 Wi-Fi           >
├─ 浏览与标签
│   ├─ 随机排序            时间相关性随机 · 24 小时        >
│   ├─ 标签回收站          保留 7 天                      >
│   └─ 像素画兼容          阈值 32 px                     >
├─ 外观
│   └─ 外观主题            当前：深空                       >   ← 主题网格页
└─ 关于（可选：版本、开源许可、调试入口）
```

为什么这套符合直觉（每条都对得上规范）：

| 设计动作 | 对应规范 |
|---|---|
| 总览页只留「领域入口」，每个领域一个二级页 | Material：15+ settings → subscreen；Android：Split your hierarchy into multiple screens |
| 每行标题 + 当前值副标题 | AOSP：一眼看到所有设置及其当前值；Material：副标题只写状态 |
| 入口名与子页标题同名（云媒体→「云媒体」） | Material：label of the setting that opens a group should match the subscreen title |
| 分组名具体（账户 / 云与同步 / 浏览与标签 / 外观），不用「其他」 | Material：avoid ambiguous names like Other or Miscellaneous |
| 相册列表独立成页，总览只 1 行汇总 | §3 模式 C；页面长度不随相册数增长 |
| 危险操作（断开账户、删除云端备份、清空回收站档案）在各自二级页最末，error 色 | §4 表格 |

### 方案 B（保守版）：总览页 + 「全部设置」二级页

```
设置
├─ 常用（2 条直达）：外观主题、随机排序
├─ 云媒体        已接入 3 个相册    >
├─ 全部设置                        >   ← 二级页，内含 4 组：账户 / 云与同步 / 浏览与标签 / 高级
└─ 关于                            >
```

适用：设置项还会继续增加（比如以后加「缓存清理」「日志导出」）。代价是多一跳；收益是总览页永远只有 4~5 行，长度上限锁死。

### 两方案怎么选

| 判据 | A | B |
|---|---|---|
| 首屏信息量 | 7~8 行，一次看全 | 4~5 行，最省 |
| 到具体设置的点按次数 | 1（进二级页）后再选值 | 2 |
| 抗增长 | 好（新增项进对应二级页） | 最好（总览行数不变） |
| 改动成本 | 中（新建 6 个子页 + 导航） | 高（多一层）+ 需要重新分「常用」 |
| 建议 | **先做 A**；等二级页内条目也超过 10 个，再把 A 收敛成 B |

## 7. 与现状的差距（代码事实）

依据：`app/src/main/java/com/example/yumoflatimagemanager/ui/screens/SettingsScreen.kt`（本工作区当前 HEAD）。

| 现状 | 行号/细节 | 与规范冲突点 |
|---|---|---|
| 文件 **758 行**（任务描述里写 1065 行；实测 HEAD 为 758 行，已按实测记录） | — | — |
| 单页 `verticalScroll(rememberScrollState())`，5 个区块顺序平铺 | L80-97 | Material：「15+ settings → 分到子页」；AOSP：「总览页要一眼看清所有设置及其值」 |
| 区块只有 `Column(padding(16.dp))` + `titleMedium/SemiBold` 标题 | 各 Section 开头 | 没有分组标题层（subheader 语义）、没有状态副标题；标题用 titleMedium 而非 subheader 的 14sp Medium 口径 |
| 无分割线（仅顶部一条 `HorizontalDivider`） | L77 附近 | Material：分割线应用于**分组之间**——现在既没有分组，也没有分组间分割 |
| 只有「随机排序」自绘展开/收起（`KeyboardArrowUp/Down`） | L103-228 | 折叠机制只覆盖一块，其余直接铺开，视觉节奏不一致 |
| 「重新随机排序」是 `fillMaxWidth` 主按钮 | 随机排序区块内 | Material：经常使用的动作不该放在设置里（应移到浏览页工具栏） |
| 主题是 3 列 `LazyVerticalGrid` 内嵌在滚动列里、`heightIn(max = 360.dp)` | L363-460 | 嵌套可滚动区域，触摸/滚动冲突风险；主题应独立成页 |
| 说明文字用的是解释性长段落（bodySmall） | 各区块 | Material：副标题应写**当前状态**；长解释应放二级页 |
| 危险操作不存在（没有登出/删除备份/重置入口） | — | 新增危险项时按 §4 处理，不要平铺在总览页 |
| 「云媒体（云端相册列表）」与「云端同步」两块在本 HEAD 的 UI 里**尚不存在**：全仓库 ui 目录只有微软账户区块内的 Drive 配额/头像（`GraphClientManager.getDriveQuota`） | SettingsScreen.kt:467、526 | 方案 A/B 里这两块按「将要新增」设计：先按 §3 的三段降级形态落地，不要做成内联长列表 |

## 8. 查不到 / 未核实清单

| 项 | 状态 |
|---|---|
| Google 系 App（Google 相册 / Gmail / Drive）设置页的 IA 与分组细节 | **查不到**：support.google.com 正文直连 30s 超时，后端也只取到无障碍一条 |
| Apple HIG Lists and tables 全文中关于行高/间距的具体数值 | **部分**：拿到定义句（lists/tables present data in one or more columns of rows…organized in groups or hierarchies）与子页/交互说明；**行高数值 HIG 未规定** |
| HIG「destructive 不设为主角色」原句的官方页逐字核对 | **间接**：官方页为 JS 渲染，原句通过 HIG 内容快照站（appguidelines.com、apple.raintree.technology）与多个二手引用一致；官方 URL 给出但未能逐字直读 |
| M3 分组之间统一的间距数值 | **查不到**：M3 lists/typography/color 页面未给该值 |
| Telegram / Notion / Linear / Figma 的行高、字号、间距 | **查不到**：这些只公开帮助文档，不含像素级规范 |
| GitHub 删除仓库「输入仓库名确认」是否为官方文档原文 | **未逐字确认**：官方页存在且流程在 Settings 页底部；该细节来自第三方教程描述 |

## 9. 参考链接清单

- Material：[Settings 模式](https://m1.material.io/patterns/settings.html) · [Subheaders](https://m1.material.io/components/subheaders.html) · [Typography](https://m1.material.io/style/typography.html) · [M3 Lists](https://m3.material.io/components/lists/overview) · [M3 Typography](https://m3.material.io/styles/typography) · [M3 Color roles](https://m3.material.io/styles/color/roles) · [M3 Dialogs](https://m3.material.io/components/dialogs/guidelines)
- Android：[Settings 信息架构](https://source.android.com/docs/core/settings/info-architecture) · [Settings 设计指南](https://source.android.com/docs/core/settings/settings-guidelines) · [组件与模式](https://source.android.com/docs/core/settings/patterns-components) · [App 设置模式](https://developer.android.com/design/ui/mobile/guides/patterns/settings) · [Organize your settings](https://developer.android.com/develop/ui/views/components/settings/organize-your-settings) · [无障碍：48dp](https://developer.android.com/guide/topics/ui/accessibility/apps)
- Apple：[查找设置](https://support.apple.com/guide/iphone/find-settings-iph079e1fe9d/ios) · [HIG Accessibility](https://developer.apple.com/design/human-interface-guidelines/accessibility) · [HIG Buttons](https://developer.apple.com/design/human-interface-guidelines/buttons) · [HIG Lists and tables](https://developer.apple.com/design/human-interface-guidelines/lists-and-tables) · [HIG Alerts](https://developer.apple.com/design/human-interface-guidelines/alerts)
- 其他：[NN/g 确认框](https://www.nngroup.com/articles/confirmation-dialog/) · [NN/g 渐进披露](https://www.nngroup.com/articles/progressive-disclosure/) · [GitHub 删除仓库](https://docs.github.com/en/repositories/creating-and-managing-repositories/deleting-a-repository) · [Telegram 设置 phrase 清单](https://translations.telegram.org/en/android/settings) · [Notion 工作区设置](https://www.notion.com/help/workspace-settings) · [Linear 偏好](https://linear.app/docs/account-preferences) · [Figma 账号设置](https://help.figma.com/hc/en-us/articles/1500006061462-View-and-manage-account-settings)
