# 大图查看器滑动手感问题 调研报告

基线：YuMoBox/master（e394c54）。本报告只读代码与公开资料，不改产品代码。所有行号对应 e394c54 基线。

## 结论先行（大白话）

- 任务里怀疑的两件事，「PhotoView 持续吃横向拖拽」和「没有 edge-handoff / 没有手势排除区」——**在当前基线上都不成立**。仓库已经有 `EdgeSwipeFrameLayout`（自研接管层）做了「放大贴边后把横滑升级为翻页」，也用 `systemGestureExclusionRects` 登记了返回手势排除区。第 0 节给证据。
- 真正的病根只剩两个，都能定位到行号：
  1. **翻页提交完全没有阈值/速度判定**：`EdgeSwipeFrameLayout.finishDrag()` 在 fakeDrag 成功分支直接 `endFakeDrag()`，把「翻不翻」交给 ViewPager2 内部吸附；而到达这一步前，手指行程已被「先把图平移到边」吃掉大半，剩余位移不够吸附阈值 → **每次都在临界点回弹**，这就是「便秘」「用力划也过不去」。
  2. **1x（未放大）时横滑翻页是默认全区域行为**，没有「返回区」让位策略；系统返回手势内边距因设备而异（常见约 20dp，部分 OEM 更大），同一根手指从距边缘 10~30dp 起滑会随机变成「返回」或「翻页」——这就是「想返回结果翻页」。而放大贴边时登记的 24dp 排除区是**硬编码**、没按 `WindowInsets.getSystemGestureInsets()` 实测，在 inset 偏大的机型上会留死区。

---

## 0. 前提更正：任务描述与基线代码不符（有证据）

任务原文说「PhotoView 在缩放态持续消费横向拖拽、没有做 edge-handoff」「是否配置了手势排除区」。实测：

- 图片加载库确认是 **com.github.chrisbanes.photoview 2.0.0**（`gradle/libs.versions.toml:25 photoView = 2.0.0`，`:63 photo-view`）。**不是** subsampling-scale-image-view。
- 已存在自研接管层 `EdgeSwipeFrameLayout.kt`，`item_photo_view.xml` 用它当根容器，`PhotoViewerActivity.kt:1511` 把 pager 注入进去（`(holder.itemView as? EdgeSwipeFrameLayout)?.pager = viewPager`）。该类在 `dispatchTouchEvent` 里统一裁决「缩放平移 vs 翻页」，贴边后用 `ViewPager2.beginFakeDrag()/fakeDragBy()/endFakeDrag()` 跟手翻页，并注册系统手势排除区。
- 所以诊断对象是：**这套已有接管层里哪些地方仍然导致痛点**，而不是「从零实现 edge-handoff」。

---

## 1. 代码层诊断（行号级）

### 1.1 手势链与 PhotoView 2.0.0 的行为（先给库的事实）

PhotoView 2.0.0 的 `PhotoViewAttacher.java`（Baseflow/PhotoView tag 2.0.0，已取字节码核对）：

- `onTouch()` 的 `ACTION_DOWN`（约 L332-345）：**每场手势按下即 `parent.requestDisallowInterceptTouchEvent(true)`**。这就是 `item_photo_view.xml` 注释写「PhotoView 2.0.0 在 ACTION_DOWN 就禁止父级拦截，普通 FrameLayout 收不到手势」的原因，也是接管层必须放 `dispatchTouchEvent` 而不是 `onInterceptTouchEvent` 的原因（`EdgeSwipeFrameLayout.kt` 类注释已说明）。
- `onDrag()`（L272-303）：先 `mSuppMatrix.postTranslate(dx,dy)` 平移，再按 `mScrollEdge` 决定放行还是按住父级：
  ```
  if (mAllowParentInterceptOnEdge && !isScaling() && !mBlockParentIntercept) {
      if (mScrollEdge == EDGE_BOTH
              || (mScrollEdge == EDGE_LEFT && dx >= 1f)
              || (mScrollEdge == EDGE_RIGHT && dx <= -1f)) {
          parent.requestDisallowInterceptTouchEvent(false);
      }
  } else {
      parent.requestDisallowInterceptTouchEvent(true);
  }
  ```
- `mScrollEdge` 在 `checkAndDisplayMatrix()` 里赋值（L693 `EDGE_BOTH`；L701 `EDGE_NONE`；左右边界分支）。**图横向比视口宽且没贴边时是 `EDGE_NONE`** → 进 else 分支 → `requestDisallowInterceptTouchEvent(true)` → 持续消费横向拖拽。
- `setAllowParentInterceptOnEdge(true)` 默认本就 true（L61），仓库在 `PhotoViewerActivity.kt:1623` 显式再写只是防回归。

**核实任务怀疑点：「PhotoView 在缩放态持续消费横向拖拽」属实，但它不是最终拦路者。** 在 `EDGE_NONE`（图比视口宽、没到边）它确实一直按住父级；但 `EdgeSwipeFrameLayout.dispatchTouchEvent` 在 PhotoView 上层，不受该标志影响，会逐帧重算接管条件并主动 `beginFakeDrag`。所以真正决定「翻不翻」的是接管层判据 + `endFakeDrag` 之后的吸附语义（见 1.3）。

### 1.2 问题一：系统返回手势 vs 横滑翻页

涉及：`PhotoViewerActivity.kt`、`EdgeSwipeFrameLayout.kt`、`AndroidManifest.xml`。

事实：

- `AndroidManifest.xml:84` 应用级开了 `android:enableOnBackInvokedCallback="true"`，但 `PhotoViewerActivity` **没有注册任何 `OnBackInvokedCallback`**（全仓 grep 0 处）。退出依赖系统默认，与横滑没有协同。
- `PhotoViewerActivity.kt` 全仓 **0 处调用 `viewPager.isUserInputEnabled`**（grep 0），即 1x 状态 ViewPager2 用户输入全开。
- `EdgeSwipeFrameLayout.refreshSystemGestureExclusion()`（L325-363）只在「`scale > MIN_TRACK_SCALE(1.01)`（L367）且已贴到对应侧边且邻页可翻」时登记排除区，其余情况**清空**排除区（L337-340）。登记宽度 `GESTURE_EDGE_DP = 24f`（L371）**硬编码，未读 `WindowInsets.getSystemGestureInsets()`**。
- `exclusionSidesFor()`（L396-417）是纯函数，两侧独立判断；类注释自认「未放大/两侧都能平移时清空 → 保持系统默认『边缘侧滑=返回』」。

确切成因（1x 状态）：

1. 图适合视口宽时 PhotoView `mScrollEdge = EDGE_BOTH`（L693），`onDrag` 里任意 `dx>=1f`/`dx<=-1f` 都放行父级（L290-296）→ 接管层 `isHorizontallyPannable` 为 false（`EdgeSwipeFrameLayout.kt:292-295`，`rect.width() > viewWidth + 1px` 不成立）→ 事件直达 ViewPager2。
2. 于是 **1x 时横滑翻页是默认全区域行为，包括距屏幕边缘几像素的位置**。系统只吃掉真正落在「返回手势内」的一小条（内边距因 OEM 而异，常见约 20dp，部分机型更大）。手指从距边缘约 10~30dp 起滑：落在内 → 系统返回；落在内之外 → 翻页。同一动作两种结果 → 体感「想返回结果翻页」+「想翻页结果退出」的随机切换。
3. 这是「无手势优先级策略」：应用没有声明任何返回区让位规则。

确切成因（放大贴边状态）：

4. 接管层登记 24dp 排除条（L371、L325-363），在 Android「每边最多 200dp」预算内合法；但 24dp 硬编码 < 部分设备实测 inset：inset 之内、24dp 之外的条带既不被系统返回（在 inset 内）、又没被应用排除区覆盖（排除区比 inset 窄）→ **死区**（`exclusionSidesFor` 注释也自认）；inset 恰为 24dp 的设备上则相反，该窄条**完全屏蔽系统返回**，用户想返回必须换边或换操作。
5. 排除区刷新时机：`onDetachedFromWindow`（L88-93）只注销 pageChangeCallback，**不清除已登记的排除区**。页面回收/重绑后若 `refreshSystemGestureExclusion` 未及时覆盖，残留条会挂到下一次手势上。

### 1.3 问题二：稍微放大横滑翻不到下一张（核心）

涉及 `EdgeSwipeFrameLayout.kt` 的 `dispatchTouchEvent`（L117-227）、`resolveEdgeTarget`（L272）、`isHorizontallyPannable`（L292）、`finishDrag`（L237-249）。

确切成因：

1. **两段式手感（先平移、后翻页）**：接管条件在 `ACTION_MOVE`（L155-195）逐帧重算，`resolveEdgeTarget`（L272-290）要求 `isHorizontallyPannable`（`rect.width() > viewWidth + 1px`）且已贴边（`atLeftEdge/atRightEdge`）。「稍微放大」时 `rect.width()-viewWidth` 常只有几十到一两百 px；手指必须先平移掉这些像素、把图顶到边，**之后剩余行程才轮到翻页**。
2. **翻页提交无速度/位移阈值**：`finishDrag`（L237-249）的 fakeDragging 分支直接 `pager.endFakeDrag()`，把「翻不翻」完全交给 ViewPager2 内部（RecyclerView + PagerSnapHelper 最近页吸附）。第 1 点已耗掉大部分手指行程，真正用于翻页的位移所剩无几；`endFakeDrag` 后的小位移被吸附回原页 → **每次都在临界点回弹**。
3. **`beginFakeDrag` 失败即哑火**：`beginFakeDrag()` 在 pager 正在滚动/未布局/滚动未结束时返回 false。失败时 `finishDrag` 只剩 `COMMIT_FRACTION = 0.15f` 屏宽（L369）位移兜底；**快速小幅划（速度快、位移不足 15% 屏）在 fakeDrag 失败时不会翻**——「用力划也过不去」的另一半解释。
4. **二次压制原生放行**：`passToChild`（L229-235）每次子 View 处理完之后**重新** `requestDisallowInterceptTouchEvent(true)`（tracking && !abandoned 时），刻意压掉 PhotoView 在 `onDrag` 里对父级的 `requestDisallowInterceptTouchEvent(false)`（PhotoViewAttacher L290-296），保证「谁翻页」统一由接管层决定。副作用：临界区 1px 级抖动（`edgeEps = 1f`，L137）会把接管在边界附近反复触发/撤销，手感发「顿」。
5. PhotoView 自身在 `EDGE_NONE` 区持续 `requestDisallowInterceptTouchEvent(true)`（L300 else 分支），这是「缩放态持续消费横向拖拽」的库层事实；接管层存在的目的就是绕过它，但绕过之后仍受第 2、3 点制约，问题没有消失。

### 1.4 纵向 dragToDismiss 的旁路是否误判横向/斜向手势

`PhotoViewerActivity.setupDragToDismiss()`（L380-434，L323 调用）用 `pagerView.setOnTouchListener` 在 ViewPager2 上做 touch 旁路：仅 `dy > touchSlop && dy > dx` 时进入下滑关闭，`return false` 不消费。

**缺陷：这个旁路在图片页基本失效，且会在横向被拦截后误判斜向手势。**

- ViewPager2 是 ViewGroup，`setOnTouchListener` 只在事件到达 pager 自身 `onTouchEvent` 时才触发；而 PhotoView 消费所有手势（`PhotoViewAttacher.onTouch` 返回 true 且每场 DOWN 就 `requestDisallowInterceptTouchEvent(true)`）→ 纵向手势不经过 pager 的 `onTouchEvent` → **listener 的 MOVE/UP 收不到，`dragTracking` 永远不置位，下滑关闭对图片实际不生效**（只有横向被 pager 拦截后才偶发回调）。
- 偶发回调时：pager 拦截了横向、listener 拿到 MOVE，若手势斜向（`dy > touchSlop && dy > dx` 成立）→ 误判为下滑关闭，UP 时 `dragDy > 20% 屏高` 就 `finish()`（L414），同时让 pager 的 alpha 抖动（L405-407 改的是 `pagerView.alpha`）。斜向快滑可能意外退出查看器。

---

## 2. 大厂做法（真实可查链接）

### 2.1 Android 官方：手势冲突与排除区

- Chris Banes（PhotoView 作者、Android 开发者关系）《如何处理手势冲突 | 手势导航连载 (三)》（掘金转载官方原文）：https://juejin.cn/post/6844904021367472142
  核实到的要点：官方明确把 **ViewPager** 列为与系统手势冲突的典型场景；排除 API 为 `View.setSystemGestureExclusionRects()` 与 `Window.setSystemGestureExclusionRects()`；限制是**屏幕每条边最多被应用切除 200dp**；官方态度是「最后一招」，只在没有其他方案时采用；官方问答把「照片应用」点名为主 UI 靠近交互区域、需要回答「是」的类型。
- 官方文档《确保与手势导航兼容》：https://developer.android.com/develop/ui/views/touch-and-input/gestures/gesturenav
  （**该 URL 存在，但本环境抓取超时，正文未核到**；正文内容以掘金转载的官方文章为准。）

### 2.2 PhotoView 生态现状

- PhotoView 2.0.0 在 ViewPager2 下的边缘移交是历史遗留痛点：issue #708「Bad works with viewpager2」长期 open。https://github.com/chrisbanes/PhotoView/issues/708
  社区共识：要么换库，要么自己写接管层。本仓库的 `EdgeSwipeFrameLayout` 正是后者，方向与大厂/社区一致。
- 反面教训：`setAllowParentInterceptOnEdge(true)` 只覆盖 `EDGE_BOTH`（≈1x）和「已贴边」两种子场景；`EDGE_NONE`（放大未到边）必须靠上层接管。本仓库注释（`PhotoViewerActivity.kt:1619-1622`）已写明。

### 2.3 Telegram（开源可核）

- `DrKLO/Telegram` 的 `TMessagesProj/src/main/java/org/telegram/ui/PhotoViewer.java`（约 24269 行）：https://github.com/DrKLO/Telegram/blob/master/TMessagesProj/src/main/java/org/telegram/ui/PhotoViewer.java
  已核实：Telegram 的缩放/平移是**自己用 Matrix + currentScale 手算**（grep 命中 `currentScale` 于 L19766、`currentScale <= 1.0001f` 于 L19855 等），不依赖 PhotoView 的 `allowParentInterceptOnEdge`；手势裁决也在自己体系内。
  **标注：当前 master 里「缩放态横滑翻页」的精确判定行未能定位（其版本结构与旧版不同），不作编造。**

### 2.4 未能核实（按要求标注，不编造）

- **Google Photos / Apple Photos / Instagram / 三星相册**：均为闭源，无一手代码或官方技术文档可查。它们「放大后边缘横滑先平移、贴边后翻页；回落 1x 后恢复整屏翻页」的行为只能转述自公开的产品评测与用户讨论，**本报告不将其作为已核实证据**。
- 手感阈值（可核的 Android 平台默认值）：`ViewConfiguration` 默认 `touchSlop = 8dp`、`minimumFlingVelocity = 50dp/s`；PagerSnapHelper 按最近页吸附；ViewPager2 的 fakeDrag 系列 API 见 https://developer.android.com/reference/androidx/viewpager2/widget/ViewPager2 （`beginFakeDrag`/`fakeDragBy`/`endFakeDrag` 均已加，具体语义按文档实现，未逐行核对其源码）。

---

## 3. 推荐修复方案

手势优先级（两个方案共用，定死）：

```
多指（捏合）           → 放弃接管，PhotoView 独占缩放平移（已实现）
单指 && scale > 1.01   → 先平移；平移到边且朝有页一侧 → 接管翻页
单指 && scale <= 1.01  → 若落在「返回区」→ 交给系统返回（吞掉、不翻页）；否则 → ViewPager2 翻页
纵向为主 && scale ≈ 1  → 下滑关闭（判定收进接管层，不在 pager 上做旁路）
```

### 方案 A：低风险增量改（优先，不动架构）

改 `EdgeSwipeFrameLayout.kt` 与 `PhotoViewerActivity.kt`，不换库不改结构。

1. **翻页提交加「速度优先、位移兜底」**（治「便秘」）——位置 `finishDrag()`（L237-249）：
   - 在 `dispatchTouchEvent` 的 `ACTION_DOWN`（L132-136，`resetGesture()` 处）记录 `downTime = SystemClock.uptimeMillis()`；
   - fakeDragging 分支不再裸 `endFakeDrag()`：估算平均速度 `v = |ev.x - downX| / (now - downTime)`，若 `v >= ViewConfiguration.get(context).scaledMinimumFlingVelocity() * 1.5f`（约 75dp/s；1080p 约 225px/s）则先 `endFakeDrag()` 再 `setCurrentItem(stealTarget, true)` 强制翻页，绕过吸附回弹；慢速分支维持 `endFakeDrag()` 由 PagerSnapHelper 吸附；
   - 兜底分支（`!fakeDragging`，L246-248）阈值由固定 0.15f 屏宽改为：`|v| >= minFlingVelocity * 1.5` **或** `|stolenDx| > width * 0.15f`，满足其一即翻（修复 1.3 第 2、3 点）。
2. **1x 时显式声明「返回区」**（治「想返回结果翻页」）——位置 `EdgeSwipeFrameLayout.dispatchTouchEvent` 的 `ACTION_DOWN`（L132-146）：当 `scale <= MIN_TRACK_SCALE` 且 DOWN 落在 `WindowInsetsCompat.toWindowInsetsCompat(windowInsets).getSystemGestureInsets().left + touchSlop`（或右侧）内且判断为横滑时 `return true` 吞掉（不翻页、不放行），把该位置让给系统返回；其余照旧。inset 在 `onApplyWindowInsets` 里缓存。参数：返回区 = 系统实测 inset + touchSlop ≈ 28dp。
3. **排除区宽度改用实测 inset** —— 位置 `refreshSystemGestureExclusion()`（L349-356）：`strip = max(systemGestureInsets.left/right, GESTURE_EDGE_DP)`（当前只用 24dp，L371）。
4. **detach 时清排除区** —— 位置 `onDetachedFromWindow`（L88-93）加 `setSystemGestureExclusionRects(emptyList())`。
5. **dragToDismiss 挪进接管层**（修 1.4）—— 把 `setupDragToDismiss` 的纵向判定整体移进 `EdgeSwipeFrameLayout.dispatchTouchEvent`（与横滑接管同一裁决点），`PhotoViewerActivity` 删掉 pager 的 `setOnTouchListener`（L384-434）。

**方案 A 取舍**：改动小、不动翻页架构；但「两段式手感（先平移再翻页）」仍在——用户必须「贴着边滑」，只是不再「翻不动」。返回区在 inset 异常大的 OEM 机型上可能吃掉较多边缘横滑，需要真机验证。

### 方案 B：结构性统一（彻底，工作量大）

1. `viewPager.isUserInputEnabled = false`（当前 0 处调用）：翻页完全由 `EdgeSwipeFrameLayout` 的 fakeDrag 驱动，缩放平移完全由 PhotoView 驱动，二者单一裁决点（本仓库已是这个结构，只差补速度阈值）。
2. 手势优先级按上面「共用顺序」定死；翻页提交一律走 `setCurrentItem(target, true)` + `endFakeDrag()`（不裸 `endFakeDrag`），速度阈值同方案 A。
3. 排除区、返回区、dragToDismiss 全部收进 `EdgeSwipeFrameLayout`，`PhotoViewerActivity` 只负责注入 pager 与暴露 `refreshSystemGestureExclusion` 刷新时机。

**方案 B 取舍**：手感统一、无手势竞争；但要处理 fakeDrag 与 `PhotoPageTransformer`（`PhotoViewerActivity.kt:1042` 已挂）的兼容、`offscreenPageLimit = 1`（L1035）下邻页复用带来的排除区刷新时机、以及 fakeDrag 与 ViewPager2 内部状态机冲突的边角，测试面明显变大。

---

## 4. 已验证 / 未验证

已验证（取到原文或字节码）：

- 库是 PhotoView 2.0.0（不是 subsampling）；`PhotoViewAttacher` 的 `onTouch`/`onDrag`/`mScrollEdge` 行为（Baseflow/PhotoView tag 2.0.0，L61/L272-303/L332-345/L693/L701）。
- `EdgeSwipeFrameLayout` 已实现 edge-handoff + `systemGestureExclusionRects`（`PhotoViewerActivity.kt:1511` 注入、`item_photo_view.xml` 根容器、L367-371 常量）。
- 全仓 `isUserInputEnabled` 0 处；activity 无 `OnBackInvokedCallback` 注册；manifest 仅全局开了 `enableOnBackInvokedCallback`（L84）。
- `setupDragToDismiss` 的 listener 在图片页收不到事件（PhotoView 消费所有手势）。
- 官方 200dp 排除区上限、ViewPager 是官方点名冲突场景（掘金转载 Chris Banes 官方文章）。
- PhotoView/ViewPager2 历史痛点 issue #708 存在且 open。

未验证（报告中已标注）：

- developer.android.com 手势导航文档正文（抓取超时，仅有 URL）。
- Google Photos / Apple Photos / Instagram / 三星相册 的一手实现（闭源）。
- Telegram `PhotoViewer.java` 当前 master 的精确翻页判定行（只核到自研 Matrix/currentScale 手算，L19766/L19855）。
- 所有方案的具体数值（1.5× fling、28dp 返回区、0.15→0.08 兜底等）需真机回归；本报告未做真机验证。
- 我所在工作区 HEAD（4bdbf55，分支 YuMo-233/chromis）落后于基线 e394c54；`EdgeSwipeFrameLayout.kt` 与两个 checkout 逐字一致，`PhotoViewerActivity.kt` 差异不影响上述行号诊断（已按 e394c54 基线取行号）。
