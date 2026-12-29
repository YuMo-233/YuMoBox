# 已选标签条落位调研（仓库适配 · Item 344 分线 B）

- 基线：`YuMoBox/master` @ `410203488cfb607496b83c13e71d5eec4442d8ee`（4102034 升版本号到 1.1.7 / versionCode 59）
- 范围：只读代码 + 文档，不含实现。行号均以该提交为准。
- 包路径前缀：`com.example.yumoflatimagemanager`
- 目标：让主页标签抽屉与标签虚拟相册页标签抽屉都能显示「已选标签」条，不遮挡、不占过多空间、动画流畅、点 chip 取消对应标签。

## 1. 两个抽屉的布局与空间

两个抽屉**共用同一个组件**：`ui/drawer/TagManagerDrawer.kt`。主页侧由 `MainActivity.kt:802` 调起，虚拟页侧由 `ui/screens/TagVirtualAlbumScreen.kt:396` → `TagDrawerHost`（`ui/drawer/TagDrawerHost.kt:75`）调起（`showSubTagAlbumButton = false`，`showFab` 受选择模式控制）。所以**一个落点方案即覆盖两个抽屉**。

### 1.1 抽屉结构与关键行号（`ui/drawer/TagManagerDrawer.kt`）

| 块 | 行号 | 说明 |
| --- | --- | --- |
| 抽屉外层 Surface | L173–176 | `fillMaxHeight()` + `.width(320.dp)`，`.offset(x = offsetX.dp)` 推拉 |
| 抽屉修饰 | L179–185 附近 | `statusBarsPadding` + `navigationBarsPadding` + `imePadding`（键盘弹起时抽屉整体收缩） |
| `TagManagerContent` 的 Column | L299–302 | `.fillMaxSize()` + `.padding(16.dp)` |
| 横滑关闭手势 | L304–310 | `detectHorizontalDragGestures(...)`，把 `dragAmount` 喂给 `dragChannel` |
| `dragChannel` 收集 | L128 / L133 | 累计 `dragAmount > 100f` 即 `onClose()` |
| `TagManagerHeader` | L330 | 标题栏，内含重置按钮 |
| `TagGroupNavigationBar` | L351 | 标签组导航条（内部是 LazyRow） |
| 分隔 spacer | L353 | `Spacer(16.dp)` |
| `UntaggedTagItem` | L356 | 未分类项 |
| 分隔线 | L362 | `HorizontalDivider(vertical 8.dp)` |
| `TagListContent` | L365 | `.weight(1f)`，列表占剩余高度 |
| 底部 spacer | L388 | `Spacer(16.dp)` |
| 搜索行 | L391–396 起 | `OutlinedTextField`（高 56dp）+ `IconButton`（40dp） |

### 1.2 尺寸与高度预算（360×800dp，按代码估算）

- 抽屉宽：`320.dp`（L176）；两侧 `padding(16.dp)`（L302）→ 内容宽 **288dp**。
- 竖向可用高度（800dp 屏）：扣除状态栏（约 24dp）与导航栏（约 24–48dp），再扣 `statusBarsPadding`/`navigationBarsPadding` 与 Column 上下 `padding(16.dp)`，**正文约 720dp 上下**。
- 各固定块估算高度（依据：`TagManagerHeader` 内 `IconButton` 默认 48dp；`TagGroupNavigationBar` 的 LazyRow `contentPadding` 上下各 8dp + chip 约 32–36dp；`UntaggedTagItem` Row `padding vertical Spacing.sm`(8dp) + `bodyLarge`(16sp/line 24sp)；`HorizontalDivider` 1dp + 上下 8dp；搜索行 `OutlinedTextField` 56dp）：

| 固定块 | 估算高 |
| --- | --- |
| TagManagerHeader | ≈ 48dp |
| TagGroupNavigationBar（未展开） | ≈ 48dp |
| spacer | 16dp |
| UntaggedTagItem | ≈ 40dp |
| HorizontalDivider（含 padding） | ≈ 17dp |
| 底部 spacer | 16dp |
| 搜索行 | ≈ 56dp |
| **固定块合计** | **≈ 237dp** |

- **列表可用高度 ≈ 720 − 237 ≈ 483dp**。
- **插入 48dp 已选条后列表 ≈ 483 − 48 ≈ 435dp**（每行约 44–48dp，约 9 行）；插入 40dp 时 ≈ 443dp。**结论：列表仍留有约 430dp，不挤到不可用。**

> 估算口径：本机按项目规则不跑 JVM/渲染，未做真机像素测量；以上为按布局参数推导的估值，落地后需以一次实测渲染确认（可用 Roborazzi/真机截图核对）。

## 2. 数据来源与点击回调

### 2.1 主页抽屉

- 已选集合：`viewModel.tagViewModel.activeTagFilterIds`（`Set<Long>`）。来源链：`TagViewModelNew.kt:120` → `TagState.activeTagFilterIds`（`feature/tag/state/TagState.kt:17`）。
- 排除集合：`viewModel.tagViewModel.excludedTagIds`（`TagViewModelNew.kt:121` → `TagState.kt:21`）。
- **点 chip 取消**：调 `viewModel.toggleTagFilter(tagId)`。语义见 `TagFilterManager.toggleTagFilter`（`feature/tag/manager/TagFilterManager.kt:20–35`）：若该 id 在 `excludedTagIds` 中，先移除排除并 `return`；否则对 `activeTagFilterIds` 做「有则删、无则增」。**对已选 chip 而言就是删除，语义正确。**
- 另需注意：标题栏「重置」按钮（L330–345）在**无 scope** 时读的是同一份 `activeTagFilterIds/excludedTagIds`，与本条一致，不会互相打架。

### 2.2 虚拟相册页抽屉

- 已选集合：`LocalVirtualAlbumTagFilterScope` 注入的 `activeTagIds`（`ui/drawer/components/TagItemComponents.kt:52`）。范围在 `TagVirtualAlbumScreen.kt:386–392` 构造：`activeTagIds = virtualAlbumActive`、`excludedTagIds = virtualAlbumExcluded`，其数据源是 `TagViewModelNew.kt:123` 的 `virtualAlbumActiveTagFilterIds`。
- **点 chip 取消**：调 scope 的 `onToggleActive`，实现是 `viewModel.toggleVirtualAlbumTagFilter(id)`（`TagViewModelNew.kt:235`，见 `TagState.kt:54`）。**不要用** `onToggleExclusion`（那是排除语义）。
- **架构关键**：抽屉组件被两页共用，回调一律**先读 `LocalVirtualAlbumTagFilterScope.current`，非空走 scope，为空回退 `viewModel`**（与 L331–349 的重置按钮、`TagItemComponents.kt:52` 的列表项读法一致）。已选条必须沿用同一分支逻辑，才能两页都对。

### 2.3 会不会误触「双击排除」语义

- 现有排除语义来自**双击**：`SwipeableTagItem`/标签项的双击判 `excludedTagIds` 用 `toggleTagExclusion`（`TagFilterManager.kt:40`）。
- 已选条的 chip 点的是 `onClick`，走 **`toggleTagFilter`（单次点击即切换）**，与双击排除是两套入口、互不触发。**结论：不会误触。** 需保证条内只绑「取消该标签筛选」这一种回调，不要把排除回调混进来。

## 3. 手势冲突

- 抽屉关闭手势是**整条 Column** 上的 `detectHorizontalDragGestures`（L304），命中即累计 `dragAmount`，>100px 关闭（L128/L133）。
- **Compose 手势派发顺序：子组件先拿事件，slop 消费后父检测器见 `consumed` 即取消。** 抽屉内已有横滑组件——`TagGroupNavigationBar` 内的 LazyRow（L351）与 `SwipeToDeleteTagItem` 的 `detectHorizontalDragGestures`（`SwipeableTagItem.kt:60`）——它们能横滑，说明**子组件横滑会赢过抽屉横滑关闭**，这是既成事实。
- 因此**复用 `SelectedTagBar` 的 LazyRow（48dp 单行横滑）不会引入新的手势问题**：手指落在已选条上横滑，滚动的是 chip，不是关抽屉；从已选条以外区域横滑，才关抽屉。这与现有标签组导航条行为一致。

### 可执行结论

1. **推荐「最多 N 个 + 溢出计数」而非整条横滑**（首选）：单行固定 48dp，超出显示 `+N`，点 `+N` 展开临时层列出其余。**零手势竞争、高度恒定、点取消语义明确**。
2. 若要保留整条横滑：**不需要改抽屉手势、不需要嵌套滚动改造**，直接复用 LazyRow 即可；缺点是横滑 chip 时无法用该区域横滑关抽屉，且需处理与 `SwipeToDeleteTagItem` 同层横向滚动区域的观感。
3. `nestedScroll` + 自定义 `pointerInput` 区分起点的方案**成本高且收益低**，本场景不推荐。

## 4. 可复用件与改造清单

### 4.1 现成件：`ui/screens/components/SelectedTagBar.kt`（Item 340，`e7173b3`）

- 结构：48dp 高、`InputChip`（`selected = true` + 尾部 Close）、`LazyRow`、`contentPadding(horizontal 16.dp)`、`AnimatedVisibility`（空则整条隐藏，`expandVertically` + `fadeIn`）、`buildSelectedChips(tags, selectedIds, resolvedTagNames)`。
- 已用于 `ui/screens/TagSelectionScreen.kt:308`，并有单测 `TagSelectionScreenSelectedBarTest.kt`（`testTag` 为 `selected_tag_bar` / `selected_tag_chip_<id>`）。

### 4.2 复用改造清单（3 项）

1. **横向 padding 参数化**：抽屉 Column 已有 `padding(16.dp)`（L302），复用件自带的 `contentPadding(horizontal 16.dp)` 会造成双重缩进。给 `SelectedTagBar` 增加一个内容 padding 参数（或新增抽屉版包装），在抽屉里传 0/8dp。
2. **横滑策略参数化**：默认 LazyRow 横滑；若按第 3 节选「最多 N 个 + 溢出」，需新增 `maxVisibleChips` 与溢出 chip，或新增一个不横滑的 Row 版。建议抽公共部分（chip 构造 + 取消回调 + 空时隐藏动画）到一处，两个容器共用。
3. **回调走 scope 分支**：`onRemove` 的实现要按第 2 节区分：有 scope 调 `scope.onToggleActive(id)`，无 scope 调 `viewModel.toggleTagFilter(id)`。可把「已选集合 + 取消回调」作为参数传入，由调用点（抽屉）统一给出。

### 4.3 主题 token（注意：实际文件与任务描述不符）

- 任务描述提到 `ui/theme/Radius.kt`、`Spacing.kt`、`Color.kt`；**实际仓库不存在这仨文件**。尺寸 token 集中在 **`ui/theme/Dimens.kt`**：
  - `Spacing`：xs=4、sm=8、md=12、lg=16、xl=20、xxl=24、xxxl=32。
  - `Radius`：xs=4、sm=8、md=12、lg=16、xl=20、full=999。
  - `Elevation`：Flat=0、Raised=2、Overlay=8。
- 配色与排版另有 `ui/theme/Theme.kt`、`ui/theme/StatusColors.kt`、`ui/theme/Type.kt`（`bodyLarge=16sp / line 24sp`，`bodyMedium=14sp / line 20sp`）。
- 落地时 chip 的圆角、间距、padding 一律取 `Dimens.kt` 的 token，不写裸 `dp`。

## 5. 三个候选插入点

三者都在 `TagManagerContent` 的 Column 内，都在 `TagListContent`（`weight 1f`）**之外**，所以**滚动列表时都常驻**，都不随列表滚动。

| 插入点 | 位置（行号） | 高度预算 | 列表剩余 | 滚动时是否常驻 | 与搜索/标题栏是否打架 |
| --- | --- | --- | --- | --- | --- |
| **A 标题栏下方** | L330 `TagManagerHeader` 之后、L351 `TagGroupNavigationBar` 之前 | +48dp（含上下 spacer 约 +56dp） | ≈ 435dp（扣 48） | 常驻 | 距标题栏仅一个 spacer，视觉上像标题栏的一部分，稍挤但可接受 |
| **B 标签组导航条与未分类项之间** | L351 `TagGroupNavigationBar` 之后、L356 `UntaggedTagItem` 之前（L353 spacer 位置并入） | +48dp | ≈ 435dp | 常驻 | 与「标签组→未分类」语义分组自然，不碰搜索行 |
| **C 搜索行上方（抽屉底部）** | L388 `Spacer` 之后、L391 搜索行之前 | +48dp | ≈ 435dp | 常驻（但键盘弹起时 `imePadding` 把搜索行和已选条一起往上顶） | 与搜索框紧邻，视觉连续但当键盘打开时整体上移，列表进一步被压 |

### 推荐：**B（标签组导航条与未分类项之间）**

理由（按本任务的「不遮挡、不占太多地方、动画流畅」排序）：

1. **不与键盘抢空间**：搜索行在抽屉最底部，键盘弹起时 `imePadding` 收缩的是底部；放在 B 时已选条在键盘上方**不受影响**，而放 C 会把已选条一起顶走、列表额外被压。这是 B 相对 C 的关键优势。
2. **语义分组最顺**：B 位于「标签组导航 → 未分类」这条筛选引导链的中段，已选条正好承接「我当前选了哪些」，读起来自然；A 会夹在标题栏与标签组之间，像标题栏的续行。
3. **动画与遮挡**：三者高度相同，动画 `expandVertically` 都只在 Column 内做纵向展开；B 处于中部，展开时列表 `weight(1f)` 自动收缩，**列表不跳、不遮挡任何固定块**。
4. A 的次选理由：若更看重「打开抽屉第一眼看到已选」，可选 A；但 A 会把标签组导航条往下推，视觉上顶部更拥挤。

**落地落笔**：在 `TagManagerDrawer.kt` 的 `TagManagerContent` 内，于 `TagGroupNavigationBar`（L351）与 `Spacer`（L353）/`UntaggedTagItem`（L356）之间插入已选条；已选集合与取消回调按第 2 节的 scope 优先 / viewModel 回退给出。

## 附：报告要点

- 分支：`docs/selected-chips-repo-fit`（本工作区 `C:\Users\Administrator\orca\workspaces\YuMoBox\tuna`）
- 文件：`docs/research/selected-chips-repo-fit.md`
- 三插入点行号：A=`TagManagerDrawer.kt` L330 之后；B=L351 与 L356 之间（并入 L353 spacer）；C=L388 之后、L391 之前。
- 推荐插入点：**B**。
- 手势冲突结论：子组件横滑优先，复用 LazyRow 不新增冲突；首推「最多 N 个 + 溢出计数」，整条横滑也可行且无需改手势。
- 复用 `SelectedTagBar` 改造清单：横向 padding 参数化、横滑策略参数化、回调走 scope 优先 / viewModel 回退。
- 基线哈希：`410203488cfb607496b83c13e71d5eec4442d8ee`。