# 0023 — MainViewModel 第二阶段收敛：接口委托 + 组合根外提 + 500~800 行判据

## Context

ADR 0022 的五批迁移完成后，`MainViewModel.kt` 仍有 1992 行。逐域下沉虽然把真逻辑搬走了，但文件里沉淀了大量 1~4 行的「薄转发」（点击分发、选择开关、导航跳转……），加上 16 个域管理器的构造代码全部堆在类体内，单文件依旧超过 1000 行。用户明确表示不适感的来源是「找不到东西 + 多人并行编辑容易撞车」，并给出健康判据：**单文件 500~800 行**。

第二阶段要解决的不是「逻辑在哪」（0022 已解决），而是「装配与转发在哪」。

## Decision

### 1. 机制选型（M1 / M2 / M3 对比）

| 方案 | 内容 | 结论 |
|---|---|---|
| M1 | 延续手写薄代理：剩余转发逐个改成一行委托，不引入接口 | 拒绝——行数降不下来，样板代码净增 |
| **M2** | **三个高频动作域收敛为契约接口 + Kotlin `by` 接口委托；其余域保持一行转发；16 个管理器构造外提为组合根** | **采纳** |
| M3 | 多 ViewModel 拆分，各界面注入各自 VM | 拒绝（远期方向），需同时改 20+ UI 文件注入面，与本次目标不成比例 |

M2 的三个契约（接口在域根、实现在 `manager/` 子包）：

- `feature/tag/TagActions.kt` + `manager/TagActionsImpl.kt`（22 方法）
- `feature/media/MediaActions.kt` + `manager/MediaActionsImpl.kt`（14 公开 + 5 internal）
- `feature/selection/SelectionActions.kt` + `manager/SelectionActionsImpl.kt`（16 方法）

`by` 委托要求委托对象出现在主构造参数里，因此三个 Impl 由 `companion operator fun invoke` 装配——对外 `MainViewModel(context, isColdStart)` 签名不变。

### 2. 构造期自引用技巧（VmSelfRef）

`by` 委托带来「Impl 需要宿主、宿主需要 Impl」的构造循环。解法是 `VmSelfRef` 持有者 + provider lambda：

```kotlin
private class VmSelfRef { lateinit var vm: MainViewModel }

operator fun invoke(context: Context, isColdStart: Boolean): MainViewModel {
    val ref = VmSelfRef()
    val tagActions = TagActionsImpl(
        contextProvider = { ref.vm.context },   // 只捕获引用，不在构造期求值
        tagViewModelProvider = { ref.vm.tagViewModel },
        ...
    )
    ref.vm = MainViewModel(context, isColdStart, tagActions, mediaActions, selectionActions)
    return ref.vm
}
```

两条铁律（违反即 `UninitializedPropertyAccessException`，曾致冷启动连崩 3 次）：

1. **所有 provider 必须是 lambda**，禁止 `{ ref.vm.xxx }` 写成裸解引用 `ref.vm.xxx`。
2. **启动初始化必须在 `start()` 里、由宿主构造后显式调用**，不能放回 `init{}`——`initialize()` 会同步回调委托方法，构造未返回时实例引用未赋值。

### 3. ⑤4 决定反转（有意为之，记录在案）

⑤4 曾决定「一行转发不搬，转发即正确形态」。第二阶段反转为：选择/点击分发等薄转发**收编进 `SelectionActions` 契约**，VM 变成纯适配器。理由：在 500~800 行目标下，散转发本身成为主要体积来源；收编后转发由编译器生成，一行样板都不剩。这是目标驱动的反转，不是对 ⑤4 的否定——当时的目标是行为等价搬运，现在是体积收敛。

### 4. 组合根外提（`composition/MainComponents.kt`）

16 个域管理器构造（~190 行）从类体迁至 `composition/MainComponents.kt`，MainViewModel 以 `by lazy` 持有：

```kotlin
internal val components by lazy { MainComponents(this, mediaActions, isColdStart) }
private val tagSortOps get() = components.tagSortOps   // 各域保留私有转发 getter
```

- **lazy 保证装配发生在宿主构造完成之后**，构造期回调递归不可能发生；
- MainComponents 内声明顺序即构造顺序，被依赖者在前（`filterEngine` ← `tagAlbumProvider`/`albumMetaManager`；`tagRecycleArchiver` ← `deleteOps`；`watermarkOps`/`albumLoadManager` ← `startupCoordinator`）；
- 代价是 VM 若干 `private` 成员放宽为 `internal`（context/db/tagRepo/albumManager/screenManager/uiStateManager/refreshManager、`images` 等 4 个 mutableStateOf 的 setter、`_filteredImagesFlow`/`_isFiltering`/`_pendingOperationImageIds`、3 个函数）。同模块内可见，可接受。

### 5. 500~800 行判据

- 单文件超过 800 行即触发拆分评估；上限 1000 行是硬顶（本次触发线）。
- 判据的依据：几百行内一屏可导航、git 合并冲突概率低；超过后「找不到东西 + 并行撞车」双重恶化。
- MainViewModel 终态 **623 行**（4639 → 1992 → 623）。

### 6. 顺带清理的死代码

`refreshKey`（零引用 getter）、`secureModeManager`（零引用字段）、`availableThemePresets`（零引用）、7 个 `PREF_*` 纯别名常量、~36 个失效 import。

## Considered Options

- **M1 继续手写薄代理**：拒绝。转发样板是行数主体，手写只会越写越多。
- **把 16 个构造留在类体、只删转发**：拒绝。装配代码占 ~190 行且与业务逻辑无关，混在一起正是「找不到东西」的来源之一。
- **MainComponents 直接持有 vm 完成装配、不用 lazy**：拒绝。构造期求值会重蹈 provider 裸解引用的崩溃（见第 2 条）。
- **把 internal 放宽换成巨型 Host 接口**：拒绝。40+ 成员的 Host 接口比 15 个 internal 成员更难维护。

## Consequences

- MainViewModel 从 4639 行降至 623 行；类体只剩：基础设施字段、`components` 转发 getter、统计薄层、水印 UI 状态转发、`companion invoke`。
- 新功能一律写进对应 `feature/<域>/manager/`；**禁止**往 MainViewModel 增加新方法（转发 getter 除外）。
- 新增域管理器时：构造加进 `MainComponents`（注意声明顺序），VM 加一行私有转发 getter。
- `start()` 必须由宿主在构造后立即调用——新入口（如多进程/备份恢复）接入时同样遵守。
- 遗留未处置（登记在案）：`openTagAsAlbum → loadTagAlbumImages` 死回路（互为依据，删除需跨 ⑤2 回调，待独立批次）；删除文案与 `contentResolver.delete` 实现不符（是否接系统回收站 API 待决策）。
- 注记（ADR 0038）：云媒体编排已外提为 `feature/cloud/manager/CloudMediaOrchestrator`，MainViewModel 行数以本次实测为准——**约 714 行**（含云编排一行转发层）；上文「623 行」为 0038 之前的旧值。
