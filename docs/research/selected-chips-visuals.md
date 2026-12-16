# 标签抽屉「已选标签」条 · 视觉稿与动画参数（Item 344 分线 C）

- 基线：`YuMoBox/master` = `4102034`（升版本号到 1.1.7）。基线里标签选择页已有 `SelectedTagBar`（Item 340），本方案只对**标签抽屉**（主页 + 标签虚拟相册页）新增同一套「已选标签」条做视觉签核。
- 交付：本目录下 `selected-chips-{a,b,c}-*.png`（每套 5 张，单张 360×800dp @3x = 2400×2544px，脚本见 `make-selected-chips-mockups.py`）+ `selected-chips-compare.png`（三方案并排对比，同为「含排除项」状态）。
- 风格：沿用 App 现有「薰衣草梦」浅色，主色 `#9B59B6`、选中容器淡紫、Material 3 圆角，未新造设计系统。取色来源 `ui/theme/Color.kt`：背景 `#FAF5FF`、表面 `#FFFFFF`、主描边 `#C3B1E1`、文字 `#2D3436`、次文字 `#636E72`、主色 `#9B59B6`。

## 一、三套方案与推荐

| 方案 | 条高 | chip 高 | chip 圆角 | chip 底色 | chip 文字 | 关闭 × 颜色 | 描边 |
|---|---|---|---|---|---|---|---|
| **A（推荐）** | 48dp | 32dp | 8dp | `#EFE7F9`（选中容器） | `#2D3436` | `#636E72` | 无 |
| B | 40dp | 30dp | 15dp（胶囊） | `#F3EAFB`（主色 12%） | `#9B59B6` | `#9B59B6` | 1dp `#C3B1E1` |
| C | 44dp | 34dp | 10dp | `#EFE7F9` | `#9B59B6` | `#636E72` | 1dp `#C3B1E1` |

**推荐方案 A**：它与基线里标签选择页的 `SelectedTagBar`（`InputChip` + `LazyRow`，条高 48dp、chip ≤32dp、间距 8dp、左右内边距 16dp）完全一致，用户在两个页面看到的是同一种「已选标签」语言，不学第二套。方案 B 更紧凑、视觉更强调，但和选择页不一致；方案 C 多了描边，信息密度最低，且与抽屉内已有的 `TagGroupNavigationBar` 胶囊观感重复。

## 二、每张 PNG 证明了什么

### 方案 A（推荐）

| 文件 | 证明了什么 |
|---|---|
| `selected-chips-a-1-none.png` | **0 个已选**：条整条消失，抽屉不预留高度（标签分组下直接是标签列表），证明零占位。 |
| `selected-chips-a-2-one.png` | **选中 1 个**：单个 chip 的完整外观——文字、右侧关闭 ×、8dp 圆角、淡紫容器、文字颜色。 |
| `selected-chips-a-3-four.png` | **选中 4 个**：单行横滑，右边露出半个 chip 暗示可继续滑；图旁标注条高 48dp、chip 高 32dp。 |
| `selected-chips-a-4-excluded.png` | **含排除项**：抽屉支持双击排除，排除项用**删除线 + 文字降为 `#636E72` + × 变 `#E4572E`** 三重区分（推荐）。 |
| `selected-chips-a-5-virtual.png` | **虚拟相册抽屉**：同一套样式在标签虚拟相册页抽屉里一致，与主页抽屉不可区分。 |

### 方案 B

| 文件 | 证明了什么 |
|---|---|
| `selected-chips-b-1-none.png` | 0 个已选：条消失、不占位。 |
| `selected-chips-b-2-one.png` | 1 个：胶囊 chip（圆角 15dp）、主色文字 + 主色 ×、1dp 描边。 |
| `selected-chips-b-3-four.png` | 4 个：更紧凑的单行横滑，半 chip 提示滚动；条高 40dp、chip 高 30dp。 |
| `selected-chips-b-4-excluded.png` | 含排除项：与 A 同一套排除区分手法。 |
| `selected-chips-b-5-virtual.png` | 虚拟相册抽屉一致性。 |

### 方案 C

| 文件 | 证明了什么 |
|---|---|
| `selected-chips-c-1-none.png` | 0 个已选：条消失、不占位。 |
| `selected-chips-c-2-one.png` | 1 个：描边方块 chip（圆角 10dp）、主色文字。 |
| `selected-chips-c-3-four.png` | 4 个：单行横滑，条高 44dp、chip 高 34dp。 |
| `selected-chips-c-4-excluded.png` | 含排除项：排除区分手法与 A/B 一致。 |
| `selected-chips-c-5-virtual.png` | 虚拟相册抽屉一致性。 |

### 并排对比

| 文件 | 证明了什么 |
|---|---|
| `selected-chips-compare.png` | 三方案在同一状态（含排除项）下并排，用于签核时一次看清差异，选定一版。 |

## 三、排除项的区分方式（推荐）

抽屉内**双击标签** = 排除该标签（不进入筛选），点 × 或整块 chip = 取消选中（回到未选中，但仍在标签树里）。两者语义不同，选中条里必须能一眼区分：

1. **删除线**：文字正中一条 `#636E72` 1.6dp 横线，最直观。
2. **文字降色**：从 `#2D3436` 降到 `#636E72`，辅助区分。
3. **× 变红**：从 `#636E72` 换成警示红 `#E4572E`，暗示「这条不是普通选中，点了会回到未选中」。

**不推荐**的备选：斜体（中文斜体观感差，且和删除线叠加更乱）；仅改描边颜色（A 方案本身无描边，不够醒目）；加「排除」角标（占地方、与关闭 × 打架）。

## 四、动画参数（可直接照抄）

以下用 Compose 表述。所有时长按「短、可预测、不卡顿」取值，装饰性动画统一 150–250ms，不引入弹簧以免抖动。

### 1. 整条出现 / 消失（0 个 ↔ ≥1 个已选）

| 项 | 值 |
|---|---|
| 起始 | 条高 `48dp → 0dp`，alpha `0f → 1f`（或 1f → 0f） |
| 时长 `durationMillis` | **200** |
| 缓动 | 出现 `FastOutSlowInEasing`；消失 `FastOutSlowInEasing` |
| Compose | `AnimatedVisibility(visible = chips.isNotEmpty(), enter = expandVertically(animationSpec = tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(200)), exit = shrinkVertically(animationSpec = tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(200)))` |
| 要点 | **不预留高度**：`visible = false` 时整条不占位，列表 `weight(1f)` 自动回填，不出现空行。 |

### 2. 单 chip 新增（勾选 / 双击加入）

| 项 | 值 |
|---|---|
| 起始 | 从「标签列表中对应行」的位置 `scale 0f → 1f`，alpha `0f → 1f`，并沿条方向 `offsetX 8dp → 0dp`（新 chip 从行口滑入条内） |
| 时长 `durationMillis` | **180** |
| 缓动 | `FastOutSlowInEasing`（出场快、落位稳） |
| Compose | `AnimatedVisibility(visible = true, enter = scaleIn(tween(180, FastOutSlowInEasing)) + fadeIn(tween(180)) + slideInHorizontally(tween(180, FastOutSlowInEasing)) { -8 })`，包在条内每个 chip 上 |
| 要点 | 只有**新加入**的 chip 动画；已存在的 chip 不动，避免整条闪烁。 |

### 3. 单 chip 移除（点 × 或整块点）

| 项 | 值 |
|---|---|
| 起始 → 结束 | `scale 1f → 0f` + `alpha 1f → 0f`，同时 `offsetX` 沿条方向滑出（点 × 向 × 方向 `-8dp`；整块点向条尾方向 `+8dp`） |
| 时长 `durationMillis` | **160**（比新增略短，点下去要立刻有反馈） |
| 缓动 | `FastOutSlowInEasing` |
| 剩余 chip 重排 | 移除结束后由 `LazyRow` 布局自动补位，**不单独写位移动画**（重排动画容易和 chip 消失动画打架，直接用布局过渡） |
| Compose | 逐 chip：`AnimatedVisibility(visible = false, enter = EmptyTransition, exit = scaleOut(tween(160, FastOutSlowInEasing)) + fadeOut(tween(160)) + slideOutHorizontally(tween(160, FastOutSlowInEasing)) { -8 })` |
| 要点 | 用**直接收缩消失**，不做「先塌缩再被挤走」的位移动画；剩余芯片由行内布局自然补位。 |

### 4. 单行横滑惯性

| 项 | 值 |
|---|---|
| 是否用默认 | **是**。`LazyRow` 默认 `flingBehavior = DefaultFlingBehavior`，惯性衰减与列表一致，不需要自调 |
| 起始 → 结束 | 手指抬起后速度衰减到 0，无程序化位移；`overscrollBehavior = ChainedOverscrollBehavior.Cooperative`（与纵向列表共存时不互相抢） |
| 时长 `durationMillis` | 不写死，由系统 fling 物理决定 |
| 缓动 | 系统物理（不是 tween） |
| 配置 | `LazyRow(modifier = Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 16.dp))` |

### 5. 抽屉开合时已选条的联动

| 项 | 值 |
|---|---|
| 抽屉打开 | 已选条**直接以当前内容出现，不加额外入场动画**（抽屉本身是 `spring(Spring.StiffnessMediumLow)` 平移，条再做动画会叠两层，观感乱） |
| 抽屉关闭 | 条随抽屉一起移出，不做单独淡出 |

## 五、实现落点（仅供实施，不在本次交付内）

- 复用基线已有的 `SelectedTagBar` 组件与 `buildSelectedChips` / `missingSelectedTagIds` 辅助函数，抽屉里调用同一套，保证主页与虚拟相册页一致。
- 放在抽屉内容里 `TagManagerHeader`（标签管理 + 重置）之下、`TagGroupNavigationBar` 之上，0 个已选时高度归零、列表回填。
- 排除语义走 `TagViewModelNew.toggleTagExclusion(tagId)`；选中/取消走现有点选回调，与选择页一致。

## 六、未验证

- 本交付只含**视觉稿与参数**，未跑编译、未跑界面测试（按要求不写产品代码）。落实施时按第四节参数落地后，需在真机上验证横滑手感与动画衔接。