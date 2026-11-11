# 0037：返回键优先级收口到单一决策函数

**Status: accepted**（局部改写 ADR 0035 的接线方式，优先级语义按本 ADR 调整）

## 背景

ADR 0035 建立了 `resolveBackAction` 纯函数 + `BackAction` 枚举，但只把它用在了
`MainActivity.setupBackPressHandler` 的前三段（虚拟相册 / 子标签 / 抽屉）。之后的返回处理
仍分散在三处：

1. `MainActivity`：相册详情早退（`AlbumDetail → navigateToAlbums`）、多选退出、`moveTaskToBack`。
2. `MainViewModel.handleBackPress → NavigationCoordinator`：选择态 → 创建相册对话框 → 屏幕返回。
3. 各屏幕自身的 `BackHandler`。

同一份「谁先谁后」的知识被拆成三套 if 链。ADR 0035 当时明确写「对话框标志不纳入返回优先级」，
这与 `NavigationCoordinator` 里已经在处理对话框的事实互相矛盾。

## 决策

把优先级计算收敛到唯一一处 `resolveBackAction`，并扩展其输入/输出：

- 输入增加 `isCreateAlbumDialogVisible`、`isSelectionMode`。
- `BackAction` 增加 `CLOSE_CREATE_ALBUM_DIALOG`、`EXIT_SELECTION`（原 5 个保留）。
- 优先级：虚拟相册 → 子标签相册 → 标签抽屉 → 创建相册对话框 → 选择态 → 屏幕返回 → 退后台。

接线：

- `NavigationCoordinator.handleBackPress(state: BackLayerState): BackAction`
  = 取状态 → `resolveBackAction` → 分派 **ViewModel 侧**动作（关对话框 / 退选择 / 屏幕返回），
  并返回动作给调用方。
- `MainActivity` 只做两件事：构造 `BackLayerState`（抽屉三布尔 + 是否根屏）、按返回的
  `BackAction` 分派 **UI 侧**动作（关抽屉 / `moveTaskToBack`）。
- 抽屉三布尔留在 Activity：它们是渲染层直接读取的状态源（ADR 0035 的决定不变）。

### 与旧行为的对齐点（提交需列明）

- **相册详情里的多选**：旧行为是「详情页按返回直接回列表，忽略多选」；新行为是「先退多选，
  再按一次才回列表」。这是本 ADR 有意的语义调整（产品选择，非 bug 修复）。
- **相册详情里的创建相册对话框**：旧行为详情页早退忽略对话框；新行为先关对话框。
- **退后台判定**：旧代码在 `handleBackPress` 后比较前后屏幕是否都为 `Albums` 再
  `moveTaskToBack`；新代码由 `EXIT_TO_BACKGROUND` 动作直接驱动，非根屏一律 `SCREEN_BACK`。

## 备选方案

1. **保持 ADR 0035 原样、只补注释**：优先级知识仍分散三处，新增一层就要改三处，且
   "对话框不纳入优先级"与协调器实际处理对话框的矛盾继续存在。
2. **把抽屉三布尔也塞进 ViewModel 宿主**：会让渲染层状态被 ViewModel 感知，破坏局部性。
   抽屉状态属渲染层，留在 Activity 构造输入更合适。
3. **收口到单一决策函数 + 分层分派（采纳）**：优先级只有一个来源，UI 侧与 VM 侧动作按所属层分派。

## 后果

- `resolveBackAction` 成为返回优先级的唯一权威；`NavStackTest` 扩到 9 例锁住新分支。
- 新增 `NavigationCoordinatorTest`，验证「resolve → 分派」的接线（选择态不误触发屏幕返回、
  详情页先刷新选择再返回、覆盖层动作不在协调器内执行）。
- 变异目标 `nav_stack` 扩到 5 条（含抽屉/对话框/选择态三条优先级删除），5/5 杀死。
- ADR 0035 的「对话框标志不纳入返回优先级」一句由本 ADR 取代；其余结论（决策器而非可变栈、
  抽屉三布尔保留）不变。
