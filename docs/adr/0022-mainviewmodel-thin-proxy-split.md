# 0022 — MainViewModel 薄代理拆分：逻辑下沉 feature/<域>/manager/

## Context

`MainViewModel.kt` 已膨胀至 4639 行、301 个类内成员，成为全项目的"公共杂物间"。段落注释严重漂移（标注"水印功能"的段装着三段式筛选；标注"过滤管理"的段装着标签排序；"水印功能"段落注释出现两次），已无法靠阅读注释定位任何功能。

行区间尸检（2026-10-21 勘查）：

| 行区间 | 约行数 | 实际内容 |
|---|---|---|
| 97-172 | ~75 | 标签代理（委托 `TagViewModelNew`，健康） |
| 173-968 | ~795 | 三段式筛选（ADR 0015）+ 标签批量操作 + 媒体操作队列 |
| 969-1018 | ~50 | 标签统计薄层（ADR 0014，健康） |
| 1019-3363 | ~2345 | 相册加载/网格/导航/选择/权限/返回键等杂物间 |
| 3364-4085 | ~720 | 标签排序/分组重排（与 `TagSortManager` 平行双胞胎实现） |
| 4086-4310 | ~225 | 复制/移动媒体操作 |
| 4311-4639 | ~330 | 水印预设管理（真身） |

配套事实：20+ 个 UI 文件直接引用 MainViewModel；项目测试近乎为零（仅 3 个 utils 单测）；项目已有成熟先例——`WatermarkOperations`、`TagViewModelNew` + `feature/tag/manager/*` 的委托模式。

## Decision

1. **薄代理模式，而非多 ViewModel**。全部逻辑下沉到 `feature/<域>/manager/` 下的 Manager 类，MainViewModel 保留全部公共方法签名做一行委托。UI 层一行不改。多 ViewModel（各界面注入各自 VM）作为远期方向，不在本次范围。
2. **迁移顺序按独立性从高到低**：① 水印段 → ② 复制/移动文件操作 → ③ 标签排序/分组 → ④ 三段式筛选+操作队列 → ⑤ 相册加载/导航/选择杂物间。前易后难，每批独立验证。
3. **混合验证策略**：纯逻辑模块（③④）JUnit 测试先行锁定行为再搬迁；UI 粘合模块（①②⑤）编译 + debug 冒烟该模块功能。全部完成后跑一次 release + 老档案总冒烟。
4. **迁移期间 API 严格冻结**：只动实现、不动 MainViewModel 公共签名，迁移与清理两种 diff 彻底分离。死代码（含双胞胎实现）只记录清单不删不并，收敛留迁移完成后的独立清理批次。
5. **新文件一律落位 `feature/<域>/manager/`**，`XxxManager` 命名；`WatermarkOperations` 从包根搬入 `feature/watermark/`（纯移动）。
6. **排序双胞胎不合并**：MainViewModel 版排序代码（720 行）与 `TagSortManager`（活路径：`TagViewModelNew` 引用）函数名相同却互不引用，迁移时行为等价搬运至新文件，先侦查 UI 实际调用路径再定去留。
7. **git 提交粒度**：每完成一个模块即提交（含该模块测试），提交信息 ≤10 字；ADR/文档单独收尾 commit。

## Considered Options

- **多 ViewModel 拆分**：拒绝（本次）。需同时改 20+ UI 文件的注入面，回归风险与迁移收益不成比例；且与项目既有的"MainViewModel 只有薄转发"约定（ADR 0014）方向相悖。
- **迁移时顺手清理死代码/合并双胞胎**：拒绝。迁移必须可独立回滚归因；行为变更混进"纯搬运"commit 会让等价性无从验证。
- **③④ 也靠冒烟不写测试**：拒绝。排序重分配与三段式筛选是"算错一行就静默错图"的高危纯逻辑，测试是迁移安全网；而水印/文件操作重度依赖 Context 与 MediaStore，单测性价比低。
- **一次大爆炸式拆完**：拒绝。五批独立迁移、每批一个可回滚 commit，才符合"逐个模块迁移测试避免功能大量回归"的目标。

## Consequences

- MainViewModel 的目标形态是"一行委托的目录页"，体积随迁移批次递减；新功能一律直接写进对应 `feature/<域>/manager/`，禁止再往 MainViewModel 堆代码。
- 迁移产出的死代码清单（含排序双胞胎的调用路径侦查结论）在收尾批次统一处置。
- ⑤ 杂物间（~2345 行）迁移前需二次侦查细分，届时按本 ADR 的原则补充执行方案。
- 段落注释漂移随所在模块迁移自然消失，不单独修复。

## 执行记录（2026-10-21）

已完成四批，MainViewModel 4639 → 3188 行：

| 批次 | 产出 | 验证 | commit |
|---|---|---|---|
| ① 水印 | `feature/watermark/WatermarkOperations.kt`（含从包根迁入） | 模拟器：预设弹窗/列表/分享 .yumowm/预览渲染 ©2025 | `3f02410` |
| ② 复制移动 | `feature/mediaops/manager/CopyMoveOperations.kt`（含操作队列 + 退出动画枚举） | 模拟器：相册选择→移动/复制对话框→实际复制落盘 | `87d9351` |
| ③ 标签排序 | `feature/tag/manager/TagSortOperations.kt` + 15 条单测 | 单测全绿 + 抽屉渲染冒烟 | `8e1bac3` |
| ④ 三段式筛选 | `feature/filter/manager/FilterEngine.kt` + 15 条单测 | 单测全绿 + 真机筛选执行（大小预筛 W 级日志来自新引擎） | `2ac0afb` |

**⑤ 二次侦查结论**（2345 行，"标签结构缓存"段名下实为八个子域）：标签相册/封面、相册加载与网格滚动、选择/导航、相册 CRUD 与列数、删除/私密确认、权限。建议按 ⑤a 标签相册与封面 → ⑤b 相册加载与网格 → ⑤c 相册 CRUD → ⑤d 选择/导航/权限 四小批推进，每批独立提交。

**关键发现**：MainViewModel 的标签排序实现与 `TagSortManager` 确实是两套**都活着**的平行实现（抽屉 `TagListContent` / `ReferenceTagSortDialog` 走前者，`TagViewModelNew` 走后者），收敛需专门批次。


### ⑤ 执行记录：六片切分（2026-10-21 续）

二次侦查推翻了原四片方案：⑤a「标签相册与封面」**在迁移前就已被并行重构完成**（`tagCoverManager` / `tagStructureCache` 委托就位），而私密相册那段 224 行自成一体。故重切为六片，每片独立 commit。

| 批次 | 产出 | 验证 | commit |
|---|---|---|---|
| ⑤1 启动编排 | `startup/StartupCoordinator.kt`（`init` 100 行 → 宿主接口收口） | 冷启动日志序列完整、相册计数全对 | `2e37593` |
| ⑤2 相册加载 | `feature/album/manager/AlbumLoadManager.kt` + 5 条排序单测 | 单测全绿；相册列表/进相册/分类相册三路径冒烟 | `1bf493e` |
| ⑤3a 相册元数据 | `feature/album/manager/AlbumMetadataManager.kt` | 排序配置落盘生效、真实文件夹改名 789→1789→789 并复原 | `7212072` |
| ⑤3b 删除操作 | `feature/mediaops/manager/DeleteOperations.kt` + `feature/tag/manager/TagRecycleArchiver.kt` + 6 条单测 | 自造测试图走「取消」与「确认删除」两分支 | `e19d73e` |
| ⑤3b 死代码 | `moveSelectedImages`（113 行）+ `showMoveDialog()` | 全仓零引用核实后删除；该 commit 独立可编译 | `b822d71` |

**MainViewModel：4639 → 1992 行（-57%）。**

### ⑤3b 的三个事实

1. **`moveSelectedImages` 是死代码**：全仓（含 test/androidTest）仅剩其自身定义，① 之前已被"相册选择屏 + CopyMoveOperations"取代。按"迁移与清理分离"的例外处理——零引用删除对 UI 零感知，比把死代码搬进新家更诚实，故单独一个 commit 便于回滚。
2. **`cacheDeletedImages` 属标签域而非媒体域**：它不改媒体文件，只写 `tags_recycle` 档案（TTL + 内容身份）。搬到 `feature/tag/manager/TagRecycleArchiver.kt` 后，其"三种地址形态命中预筛"变成可测纯函数，补 6 条单测——这是"删一张无标签图不该白解码整图"的性能不变量（ADR 0005）。
3. **`showDeleteConfirmDialog` / `hideDeleteConfirmDialog` 本就在 `MediaOperationStateManager` 里有一份**：迁移只是把重复实现换成一行委托，文案由 `showDeleteConfirm(selectedCount)` 统一生成。

### 已知偏差（不在本次范围，记录待办）

删除确认框文案声称「删除的文件将移动到回收站，可以在系统相册的"最近删除"中恢复」，但 `FileOperationManager.deleteFiles` 实际首选 `contentResolver.delete(uri)`（`deleteFileToTrash` 方法1），**不是** `MediaStore.createTrashRequest`。即文案承诺了可恢复，实现可能是物理删除。后果：任何依赖"删了还能从最近删除找回"的用户预期都不成立；破坏性冒烟也因此不能拿真实图片赌可恢复。修文案还是修实现，需单独决策。

### 工程教训

**按行号区间做手术会误伤邻座**：删除 `moveSelectedImages` 时，区间末尾一并吞掉了紧随其后的 `showPrivateAlbumConfirmDialog` / `hidePrivateAlbumConfirmDialog`（它们在原始布局里正好夹在删除方法与 `showMoveDialog()` 之间）。编译立刻报 `Unresolved reference`，已原样恢复。结论：**区间手术的边界断言要断言"切除后下一个锚点是什么"，而不是只断言区间首尾**；或者在每次 splice 后立即编译。

### ⑤4 执行记录：选择/导航（2026-10-21 续）

二次侦查结论推翻了"⑤4 有 300 行要搬"的预估：**选择与导航半边早已被 `SelectionManager` / `ScreenManager` 收编**，`onImageClick`/`onAlbumLongClick`/`selectAllImages`/`navigateTo*` 全是 1–4 行转发，搬走只会制造没有逻辑的空壳。故只迁有实质的 96 行。

| 批次 | 产出 | 验证 | commit |
|---|---|---|---|
| ⑤4a 标签相册 | `feature/tag/manager/TagAlbumProvider.kt`（`openTagAsAlbum` / `loadTagAlbumImages` / `getTagAlbumImages`） | 自造测试图打标签 → 虚拟相册正确显示该图 | `ddd29ed` |
| ⑤4b 返回键 | `feature/nav/NavigationCoordinator.kt`（四级链 → 三级链，宿主接口收口） | 选中态返回 → 留在相册；再返回 → 回列表 | `1ef639e` |

**MainViewModel：1992 → 1926 行。**

**保留不搬的判断**：`onImageClick`、`onAlbumSelect`、`isAlbumSelected`、`navigateToAlbums` 等一行转发留在 ViewModel。理由：拆分的目的是"逻辑待在正确的模块"，而不是"行数越少越好"；三行转发既不乱也不难读，硬搬只会让调用方多跳一层。

**死代码清理（Q4=A）**：`showMoveDialog` 属性 + `handleBackPress` 里的移动对话框分支一并删除。`b822d71` 删掉唯一写入口后该分支永不可达，保留会让读者误以为移动对话框仍存在。

**新发现的死代码（未删，留收尾批次）**：`openTagAsAlbum` 全仓零调用（`TagVirtualAlbumScreen` 走的是 `DrawerController.openSubTagAlbum` → `openVirtualAlbum`，与它无关）。而 `loadTagAlbumImages` 仅被 `AlbumLoadManager.loadAlbumImages` 的 `tag_` 前缀分支调用，该分支的入参只可能来自 `openTagAsAlbum`。也就是说这条链是**互为依据的死回路**——但删除需要同时改 ⑤2 的回调（`onLoadTagAlbumImages`），跨片改动，故只登记不执行。

### ⑤4 冒烟中最值钱的一课

模拟器上的标签档案来自真机，**档案里的图片在模拟器根本不存在**——点开任意子标签虚拟相册都是"暂无图片"。第一次做差分验证时（网格筛选同一标签也输出 0 条）才排除"是我改坏了"：`getTagAlbumImages` 与网格筛选走同一套三段式，两边同为 0 即证明是数据缺口而非代码回归。

真正的验证只能自造数据：推一张 1×1 JPEG → 媒体扫描 → 在 App 里给它打上 `drone` 标签 → 打开 drone 虚拟相册，图片出现、抽屉计数 158→159，父标签 `胶胶` 449→450、引用标签 `Xp` 573→574 同步传播。收尾时把标签关联（`tag_12.json` 的 4 个映射）与删除产生的 `tags_recycle/tag_12_recycle.json` 一并清除，计数精确回到 158/449/573、档案仍 173。

**教训**：用真机档案在模拟器上做功能验证，先确认"数据是否存在"，否则会把"没图"误判成"迁移坏了"；反之，看到 0 结果时最省时的动作是**换另一条同源路径做差分**，而不是回滚代码。

### ⑤5 / ⑤6 执行记录：私密权限、分享与时间（2026-10-21 收尾）

| 批次 | 产出 | 验证 | commit |
|---|---|---|---|
| ⑤5 私密权限 | `feature/secure/manager/AlbumPrivacyManager.kt`（224 行 → 四段具名步骤） | 自造相册 `SmokePriv`：设私密 → 目录变 `.SmokePriv` + 私密清单入册；取消 → 目录复原 + 清单移除 | `36ece02` |
| ⑤6a 时间更新 | `feature/mediaops/manager/MediaTimeManager.kt` | 自造图「设为当前时间」：mtime 03:35:22 → 04:16:18 | `347b935` |
| ⑤6b 分享/临时展示 | `feature/share/manager/ShareActions.kt` | 临时展示落盘 `YuMoBox/temporary/`；分享拉起系统选择器（标题「分享图片」+ 缩略图） | `cfddf8e` |

**MainViewModel：1926 → 1492 行（累计 4639 → 1492，-68%）。**

#### ⑤5 的领域不变量

**私密 = 文件夹加 `.` 前缀 + 登记进 `security.json` 的 `privateAlbumIds`**，两者必须同步：只改前缀不登记 → 安全模式下相册凭空消失；只登记不改前缀 → 文件仍对其它应用可见。冒烟时两边都核对了（`ls -d .SmokePriv` 与 `privateAlbumIds` 同时命中/同时复原）。

两条分支的**策略不对称**是刻意的：设为私密时失败要计入失败数（下次可重试）；取消私密时无论文件夹已删、路径找不到、还是改名失败，都**照样清理私密清单**——否则相册会永远卡在"配置说它私密、磁盘上没有它"的状态。

#### ⑤5 修复的行为变更（Q2=B）

原实现在"设为私密且无子文件夹"路径上会**收尾两次**：内层 1478–1488 一次，外层 `if (allPrivate || albumsWithSubfolders.isEmpty())` 再判真一次 → 两次 `loadAllMedia` + 两次 Toast。迁移后 `finishAndRefresh` 在每个分支只调用一次。

**验证方式与结论**：日志中确实仍有两条 `loadAlbumData完成`，但两者相隔 2 秒、中间夹着 `MediaContentObserver: 触发媒体内容更新`——第二条是 `suspendReload` 释放后观察者补刷，不是重复收尾。代码路径上 `finishAndRefresh` 只可能被调用一次（allPrivate / 无待确认 / 确认回调 三条互斥路径）。

#### ⑤6 的两个保留决定

1. **`GlobalScope` 保留**（换成 viewModelScope 会在 VM 销毁时取消 30 秒后的缓存清理，反而让 `cache/share/` 永久残留）；只删除了 `temporaryExposeSelectedImages` 里算完从未使用的死变量 `uris`。
2. **私密图分享必须先复制**：私密文件是 `file://` 且路径带 `.` 前缀，其它应用无权读取，所以走 `cache/share/` + FileProvider；非私密走 `content://` 原样分享。冒烟里测到的是后者（`ShareActions: 分享 1 个文件`）。

#### ⑤6 冒烟路线（含一个操作坑）

「设为当前时间」不是一步到位：点浮层后会弹「更新图片时间」确认框，必须再点确定才会执行——第一次只点浮层，`mtime` 纹丝不动，差点误判为迁移坏了。**这类"两步确认"的动作用文件系统时间戳验证时，务必先确认第二步是否真的触发**。

---

后续：本 ADR 的五批迁移完成后，第二阶段（接口委托 + 组合根外提 + 500~800 行判据）见 **ADR 0023**（`docs/adr/0023-mainviewmodel-contract-split.md`）。MainViewModel 终态 623 行。
