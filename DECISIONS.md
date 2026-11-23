# 实现拍板记录

一行一条，记规格没写死、由实现侧自行决定的地方。

- 自动滚动只在拖拽会话存续期间运行，指针离开触发带或已滚到内容尽头时按 `SCROLL_SLICE_WAIT_WHEN_BLOCKED_MS` 空转，会话结束即随 `LaunchedEffect` 取消；不做「滚到尽头就退出循环」，避免循环提前死掉后手指回到带内不再滚。
- 每个滚动切片结束后立刻以当前指针位置重算落点（`applyDropAtPointer`），因为手指可能静止而视口在移动；只在 `onDrag` 里算会导致贴边滚过半屏后顺序停在滚动前的位置。
- 内部滚动切片时长取 16ms（一帧），而非规格上限 100ms；100ms 只是上限，取一帧让滚动更平滑。速度换算仍走 `scrollSlicePixels(multiplier, sliceDurationMs)`，与切片时长线性成正比。
- `MOVE_LAYOUT_INFO_UPDATE_TIMEOUT`（1000ms）未实现为独立常量：本实现的落点判定是每帧按几何实时计算的纯函数，不存在「等布局信息更新」的异步路径，故该超时无对应代码。
- `MenuDragLogic.directionOf` / `isFartherInDirection` / `yieldShift` 三个导出函数当前生产代码未调用（仅单测覆盖），保留作为纯函数工具，不删。
- 切片时长上限（≤100ms）未追加显式断言测试：上限由 `SCROLL_SLICE_MAX_DURATION_MS` 常量与调用点传值共同保证，编译期可见，暂不加用例。
- 编辑态网格与抽屉面板的列数都固定为 4，行高 64dp，格子间距取 `Spacing.sm`，与既有相册网格视觉对齐。
- 编辑态以 `BoxWithConstraints` 纯算几何替代 `LazyVerticalGrid`，因为要让位动画与拖拽抬升共享同一套坐标，懒加载容器的复用会让绝对定位失效。
- 拖拽会话中读取最新条目列表与回调一律经 `rememberUpdatedState`，避免长生命周期的手势 lambda 捕获陈旧快照。
- 【单容器改造】菜单改为单容器：底行=外层项+「更多」，展开后抽屉项每行 `Row(SpaceEvenly)` 各自躺满、行间不竖列对齐（用户 A 方案）；旧两态版（底栏+浮层抽屉+整理浮层）作废。
- 【单容器改造】底行高度 `BOTTOM_ROW_MIN_HEIGHT_DP=56dp`（含外 12dp padding 后约 68~72dp），抽屉行 52dp、行距 `ROW_SPACING_DP=4dp`；比旧版（64dp 底栏 + 8dp 间距）更紧凑，目的是减小展开时的纵向占位。
- 【单容器改造】底行沿用非 compact 档（与旧底栏逐像素等价），抽屉段用 compact 档（20dp 图标 + labelSmall）；「更多」可点性由 `moreEnabled` 控制（false 时置灰，不再像两态版那样整块隐藏）。
- 【阶段3 拖拽】每格矩形全部用 `onGloballyPositioned` + `boundsInWindow()` 实测（窗口坐标），落点判定交给 `MenuDragLogic.resolveDropTarget`，不手推 `SpaceEvenly` 几何——真实行宽随条目内容变，手算必然漂移。
- 【阶段3 拖拽】变换（跟手位移 + 放大）只加在内层 `graphicsLayer`，外层 Box 保持未变换的布局位置；若把 `graphicsLayer` 与 `onGloballyPositioned` 放在同一个节点上，`boundsInWindow` 会读到被自身偏移污染的矩形，形成自激抖动。
- 【阶段3 拖拽】长按即 `onExpandedChange(true)` + `menuOrder.startEdit()`：一次手势内完成「展开 + 拖进/拖出抽屉」，不再要求先点「更多」再长按（P2「二次长按」随结构消解）。
- 【阶段3 拖拽】**手势不挂在格子上，统一挂在最外层容器**（一个不随顺序变化重建的稳定 `pointerInput`）：条目在抽屉↔底行之间换行时组合实例会重建，挂在格子上的手势会被系统取消，拖到一半即断。长按时用容器的 `gridCoords.localToWindow(local)` 把**手指落点**换算到窗口坐标，再按实测矩形命中判定（不用格子中心，避免落手偏移时起手跳一下）。
- 【阶段3 拖拽】落点候选 `dropCells()` 会剔除「更多」哨兵，故它永远既不可拖也换不走；换位后立刻 `clampSentinel` 保证其左侧不超过 `MAX_OUTER`。
- 【阶段3 拖拽】隐藏项（visible=false）不产生矩形也不进候选集，但仍在扁平顺序里占位；拖拽只动可见格，隐藏项的相对位置不会被挤乱。
- 【阶段3 拖拽】松手/取消都走 `menuOrder.finishEdit(fromFlattened(flat))`，最终落盘仍由 `MenuOrderRepository.save` 内部 `putStringSync`（commit）保证。
- 【阶段4 摘线】`SelectionBottomBar` 函数本体已不是任何页面的渲染入口，仅其 `SelectionActionButton` / `MoreToggleButton` 被新容器复用；容器本体待提交时随三个浮层文件一并删除。
- 【内容让位】`AlbumsScreen` 网格 `contentPadding.bottom` 由固定 `outerBottomInset` 改为 `outerBottomInset.coerceAtLeast(paddingValues.calculateBottomPadding())`：多选菜单是单容器可折叠的，展开时 bottomBar 变高必须同步让位；非多选态内层 padding 为 0，取较大值保持导航栏让位等价。
- 【单容器改造·手势生命周期】`pointerInput(Unit)` 里的长生命周期 lambda **不能直接读普通局部变量**（`expanded` / `menuOrder` / `byId` / `haptic`）：它们会被冻结在首次组合的值上。全部改经 `rememberUpdatedState` 间接读取；扁平顺序 `flatState` 用固定实例的 `mutableStateOf`（不是 `remember(menuOrder.layout)`，否则布局一变就换新 State 实例，手势写入落到被丢弃的旧实例上），再配 `LaunchedEffect(menuOrder.layout)` 在落盘回流时重新铺设。
- 【单容器改造·落点候选】`dropCells()` 必须剔除三类不应成为落点的格子：`MORE_SENTINEL`（锁位）、`visible=false` 的隐藏项（未渲染、顺序位保留）、以及**抽屉收起时的整个抽屉段**（不在组合里，`cellRects` 里是上一轮的过期矩形，不剔会在收起态把项错误拖进看不见的抽屉）。
- 【单容器改造·容器坐标】容器 `LayoutCoordinates` 用 `AtomicReference` 持有，不用 `mutableStateOf`：`onGloballyPositioned` 在布局阶段回调，写 State 会触发重组→再布局→再回调的自激循环。
- 【单容器改造·自动滚动未接线】`MenuDragLogic.autoScrollMultiplier` / `scrollSlicePixels` 在本容器内暂时没有调用方：单容器不是滚动视口（最多 4 外层 + 1 更多 = 底行，抽屉 6 项 = 2 行，合计最多 3 行，恒定在屏内），无需程序化滚动。函数与其 22 项单测保留，将来若抽屉项变多再接线。
- 【单容器改造·震动】长按震动只在 `rememberMenuOrderState.startEdit()` 里发一次（它是「进入整理态」的唯一语义入口），手势 `onDragStart` 不再额外震动；否则一次长按震两下（强震模式下尤其明显）。
- 【死代码待删】`SelectionPageType` / `PrivacyButtonState`（SelectionBottomBar.kt:35/:42）当前全仓零使用；因工作区未提交、删了难找回，保留待提交时统一清理。`MenuOrderState.editing` 目前也无 UI 消费方，保留待将来「整理中」提示使用。
- 【第5轮·长按阈值】长按进入整理态由 `detectDragGesturesAfterLongPress`（系统默认约 400~500ms）改为自实现 `awaitEachGesture` + `withTimeoutOrNull(600ms)` 等「手指抬起」，超时才算长按；起手位移另设 `DRAG_START_THRESHOLD_DP=8dp`，超过才真正换位。理由是抽屉格里有「取消接入」这类高频精密按钮，阈值太短会把正常点按误判成整理态。
- 【第5轮·「更多」不可拖反馈】「更多」被 `clampSentinel` 永远夹在最右、且不进 `dropCells()` 候选集，故拖它必然无效；命中矩形落在「更多」上时给一次 `HapticFeedbackType.LongPress` 微震（Compose 1.7.1 的 HapticFeedbackType 只有 LongPress/TextHandleMove，无 Reject），不弹字，避免打断操作流。
- 【第5轮·溢出提示】`applyDropAtPointer` 改返回布尔「本次落位是否把外层挤溢出」（判据：`moveMutable` 成功后 `MORE_SENTINEL` 的下标 > `MAX_OUTER`）；溢出且本次会话未提示过时 `AppMessageBus.show("已移入更多")` 一次，`hasShownOverflowHint` 由 `remember` 持有（不跨页面重建持久化，用户明确只要求会话内去重）。
- 【第5轮·抽屉文案截断】compact 档由 labelSmall/单行改为 **10sp + lineHeight 12sp + maxLines=2 + textAlign Center + widthIn(min=64dp, max=76dp)**：抽屉一行最多 4 格，360dp 屏可用宽度约 78dp，「下载中 12/345」在 11sp 单行下必被省略号截断；上限 76dp 保证 4 格排下来不溢出，下限 64dp 保证「分享」这类短词不被挤成竖排。非 compact 档（底行）保持 labelMedium/单行不变，与旧底栏逐像素等价。
- 【第5轮·展开后起手】抽屉收起时长按选 **A 方案**：先 `onExpandedChange(true)` 展开、等 `EXPAND_SETTLE_MS=320ms`（250ms 动画 + 余量）再进入拖拽会话，而不是 B（拖到顶部才展开）。理由是 B 里抽屉段在起手瞬间不可见，用户看不到可拖目标、也没有「目的地」的心理模型；A 只多等 ~0.3s，手指全程按住不动，观感是"按住等面板展开"而不是"面板乱跳"。等待期间必须监视抬起（`releasedEarly`），否则提前松手会让 `draggingId` 永久挂住。
- 【第5轮·手势事件抢占】长按成立后的整个拖拽会话在 `PointerEventPass.Initial` 阶段读事件并 `consume()`（含抬起事件）：否则同一根手指的 up 会被子按钮的 `combinedClickable` 当成一次点击，表现为「长按进整理态」同时又触发了那个按钮。
- 【第5轮·C1 两屏内容让位核实结论】`AlbumDetailScreen.kt:299` / `AlbumGridScreen.kt:250` 用 `Modifier.padding(paddingValues)` 整体让位，Scaffold 的 bottomBar 高度本就计入 `paddingValues`，展开「更多」时自动跟随，**无需**照抄 `AlbumsScreen.kt:719` 的 `coerceAtLeast` 写法（那条是为网格 `contentPadding` 这种不经过 Scaffold padding 的场景准备的）。不改。
- 【第5轮·C3 拖拽中锁「更多」】`MoreToggleButton` 的 `onClick` 改为 `{ if (draggingId == null) onToggleMore() }`：拖拽中收起会让被拖格的落点参照系瞬间消失，被拖格会飞到屏幕外。
- 【第5轮·C4 空抽屉强制收起】`LaunchedEffect(drawerVisible.isEmpty())` 在抽屉变空且当前展开时 `onExpandedChange(false)`：此前「更多」会置灰但空抽屉段仍挂着，视觉上是空面板。
- 【第5轮·C5 释放空间二次确认】两入口（主页相册多选 `AlbumsScreen.kt` releaseEntry、详情页 `AlbumDetailTopAppBar.kt` 的「释放空间」菜单项）统一改为先弹 **`ui/components/AppDialog.kt` 的 `ConfirmActionDialog`** 再执行，不自造 AlertDialog；主页文案「将删除 N 个相册的本地照片，云端备份保留。」其中 N 只数选中项里**已接入云端**的（未接入的无云端备份、不在删除范围内），详情页文案「将删除「相册名」的本地照片，云端备份保留。」。确认按钮文案「释放」。理由是本地文件删掉后必须重新下载才能回来、不可撤销；两点一致性要求：两入口文案措辞与按钮语义保持同款，避免用户在两处看到不同承诺。
- 【backlog·隐藏项占位致可见项位移】`visible=false` 的按钮不渲染，但仍占 `MenuLayout` 里的扁平顺序位（见第22条）。未接云端时「置顶」「释放空间」隐形占位，用户拖完松手会看到后面几个可见按钮位置莫名前移一格。**修法需在持久化层按可见性重编号**，会改动已存用户的顺序数据，牵涉迁移，单开一轮做，本轮不修。用户可感知，属已知缺陷而非设计。
- 【backlog·热区需真机验证】底行高度 56dp、行距 4dp、抽屉 compact 图标 20dp（见第15、35条）在小屏（≤360dp）与暗色主题下，点击热区是否达到 48dp 可触最小尺寸、误触率是否可接受，静态读码判不了，需真机实测。若不合格再调 `BOTTOM_ROW_MIN_HEIGHT_DP` / `ROW_SPACING_DP` / 图标尺寸，调之前先问用户（涉及视觉变化）。
- 【拖拽·落点滞回】落点变更必须满足「指针离开上次接受位置 > 25% 格宽（`HOVER_DEAD_ZONE_FRACTION`）」才生效，不是每次越界就翻面。理由是两格共用一条中线，指针停在线上微抖 1~2dp 时无死区会让预演每帧左右翻、所有格跟着抖（Bug「非被拖项快速闪烁」的直接来源之一）。注意这是**带**不是**点**：死区判定用欧氏距离而非单轴，`activationDistance ≤ 0` 时退化为无条件接受（防御分支，生产恒传正值）。
- 【拖拽·视觉槽位】让位预演必须按「视觉槽位」（分区 + 区内第几个可见项，`MenuOrderLogic.visualSlot` / `occupantAtVisualSlot`）比较，不能按扁平下标。理由是外层插入一项会让整段抽屉项的扁平下标整体 +1，但屏幕上那些格一格都没动；按扁平下标比会误判成「需要右移一格」，把格叠到右邻居身上。判据：任何「下标变了但视觉没变」的移位，都必须用视觉槽位抹平。**（已收敛）**`visualSlot` / `occupantAtVisualSlot` 的语义保留、单测与变异目标仍依赖它们，但让位预演已不再使用——改由落位后几何直接求解（见下条）。它们在落点候选、隐藏项占位等其它用途上依然正确。
- 【拖拽·跨分区落点】底行（外层）拖空后只剩锁死的「更多」哨兵，它不进 `dropCells()` 候选集，`resolveDropTarget` 会退化到欧氏最近 → 永远命中上方抽屉格，表现为「拖进去就出不来」。故外层落点改由 `outerDropTarget` 按「插入前空隙」直接给，不依赖任何可拖格命中；外层已满 4 时占最后槽位并把原最后一项顺移进抽屉，避免被 `clampSentinel` 挤回造成白拖。
- 【拖拽·抬层】zIndex 必须三级同时给（抽屉段 / 抽屉行 / 底行），只在格子上加 `zIndex` 无效。理由是 Compose 的 `zIndex` 只在**同一父节点**的兄弟间生效，格子分属不同 `Row` 时跨节点不生效，后绘制的行会把被拖卡片压住（双影）。被拖卡片另需不透明底色 + 投影，否则两档按钮都是纯图标无底色，透明叠加就是图标压图标。
- 【拖拽·让位按落位后几何求解】（替代旧 backlog「跨区预移无插值」）让位目标不再拿「目标视觉槽位在当前布局里的占位格」当目标，改为：先用 `MenuOrderLogic.reorderOnDrop` 试算落位后的顺序（与松手落位**同口径**），再按落位后的行成员重做一次 SpaceEvenly 均分，得每格目标中心。行盒（左右边界）与行中心线从**实测矩形**反推（相邻间距取中位数当两端留白外扩），不硬编码格宽/行宽/行中心——真实行宽随文案变，手算必漂移。两类必然重叠因此消失：①占位格不存在（新开一行 / 隐藏项空位 / 行尾空槽）时旧法本格原地不动而邻居已占它的坑 → 两格压一起；②各格宽度不等时中心互换仍首尾相交。实现见 `MenuDragLogic.yieldTranslations`，抽屉行数变化时行高/行距同样取实测中位数、以抽屉最下沿为锚自底向上推（面板贴底、抽屉向上长）。
- 【拖拽·让位动画单一全局进度】让位位移从「Draw 阶段直接赋值（单帧瞬移，最长实测 161px）」改为动画插值，但**不是**每格各自 `animateTo`——那样快速掠过落点时会出现「有的已到位、有的半路」而重叠。改为**单一全局进度** `Animatable(0→1)` + `tween(160ms, FastOutSlowInEasing)`，每格位置是两端位置的**凸组合**：两端排列各自不相交 ⇒ 任意帧不相交（这条不变量由 `MenuDragLogicTest` 的「两两不相交 + 目标槽位唯一」断言钉死）。另两点：①动画起点取**当前屏幕实际位置**（先 `offsets()` 冻当前值再改 from/to），指针快速连续掠过落点时是连续加速、无整行跳变；②换批到新批之间有一帧空档，用 `running` 屏蔽，否则会按「旧进度 × 新目标」算出屏幕看不到的位置（表现为整行先跳再回）。**仍不逐帧改 `flatState`**：落位保持松手一次 `reorderOnDrop`，动画只改 `graphicsLayer` 的 translation。

