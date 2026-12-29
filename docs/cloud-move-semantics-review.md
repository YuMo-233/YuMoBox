# 云图移动语义与下载失败复盘（Item 335）

> 结论先行：**`master` 上 A（移动时云图下载失败）的主因已由 `d8cfd9f`（Item 333）修掉，B（移动到非云相册后云端源图还在）的主因已由 `be1c323` 修掉。** 当前仍存在 4 个残余缺口，其中「本地部分成功却整批删云端」直接违反红线，必须优先修。本次只交付分析文档，不改产品代码。

## 0. 一句话结论

- **A 下载失败**：旧 `ensureLocal` 把「相册名」当路径去列云端目录，再按 `remoteId` 反查；列目录出任何偏差就整批丢项，表现为「云图下载失败，已取消移动」。`master` 已改成 `CloudDownloadPlan`：`remoteId` 直接当下载句柄，不列目录。**`dv6` 分支还没有这个修复。**
- **B 云端源图还在**：`master` 已实现真移动——非云目标先搬本地、成功后删云端源。残余问题在「删云端的健壮性」：删失败只提示不重试；本地部分成功时会把没搬成功的那几张云端也一起删（危险）；`remoteId` 缺失时会按文件名猜着删。
- **验证路径**：`D:/app/YuMoBox`（`dv6`）里 `git merge-base --is-ancestor d8cfd9f dv6` = 否、`be1c323 dv6` = 是；`master` 两个都包含。用户现象与「未含这两个修复的构建」一致。

## 1. 现象与判定表（目标是否云相册）

| 场景 | 本地侧 | 云端侧 | 目标是否云相册 | master 实际行为 | 代码指针 |
|---|---|---|---|---|---|
| 移动 | 纯云占位（无本地文件） | 有 | 是（纯云相册） | 只做云端 move：源云目录→目标云目录，不下载 | `CopyMoveOperations.kt:278-284`、`CloudMediaMover.kt:45` |
| 移动 | 纯云占位 | 有 | 是（已接云的本地相册） | 纯云项直接云端 move，不落本地 | `CopyMoveOperations.kt:287-317` |
| 移动 | 已下载到本机（`remoteId` 保留） | 有 | 是（已接云本地相册） | 本地文件搬到目标相册 + 云端 move 到目标云目录 | `CopyMoveOperations.kt:318-369` |
| 移动 | 已下载到本机 | 有 | **否（普通本地相册）** | 本地搬成功后**删除源云端文件**（真移动） | `CopyMoveOperations.kt:318-369`、`CloudMediaMover.kt:109-116` |
| 移动 | 纯云占位 | 有 | 否 | 先按 `remoteId` 下载到本机→本地搬→删源云端；下载失败则整单项不动 | `CopyMoveOperations.kt:331`、`MediaCloudDownloader.kt:182` |
| 移动 | 本地上传图（可能无 `remoteId`） | 有/无 | 否 | 只搬本地；云端按 remoteId→落点表→同相册同名回查（当前含猜删风险，见 3.2-3） | `CloudMediaMover.kt:177-190` |
| 复制 | 任意 | 有 | 任意 | 只下载/复制本地，**不碰云端** | `CopyMoveOperations.kt:438-468` |
| 删除（对照） | 任意 | 有 | — | 纯云→延迟真删云端+可撤回；本地图→本地删+云端删 | `DeleteOperations.kt` |

**判定速记**：移动＝源位置消失（本地源文件挪走，云端源删/挪）；复制＝源保留、目标多一份。非云目标时，云图必须先落本地、本地搬成功后，才允许动云端。

## 2. 现有语义（master）

1. **分流**：目标为纯云相册 → `moveToPureCloudAlbum`；目标为已接云本地相册 → 纯云项云端直移、已落本地的项走本地搬+云端 move；目标为普通本地相册 → 全部先本地化，再搬文件，最后删云端源。
2. **云端句柄**：`remoteId` 是唯一权威标识。只有 `remoteId`（图自带或落点表精确命中）才允许删/移云端；按文件名回查只是兜底，不能作为删除依据。
3. **私密相册的 `.` 前缀**：本地目录是 `.<相册名>`（并写 `.nomedia`），云端目录始终是 `album/<相册名>`（无点）。`ImageItem.albumId`、`CachedCloudAlbum.name`、`sourceAlbumNames` 都是**不带点**的相册名，所以云端删除/移动不需要也不应该拼 `album/.名`；`.` 只影响本地落点目录（`CloudMediaDownloadCore.albumDir`）。
4. **纯函数路由**：`MoveRouting.kt:30` 的 `routeMoveItem` 目前只有单测在用，生产走 `splitMoveSnapshot` + 分支；改语义时别只改路由函数。
5. **失败语义**：`applyCloudSideAfterMove` 返回 `Outcome(moved, deleted, failed)`，不做回滚、不重试；移动/复制完成后只提示结果。删除侧另有「延迟真删 + 撤回窗口」机制（`DeleteOperationsCloudUndoTest`），**移动的云端删除没有接入**。

## 3. 根因

### 3.1 A：移动时云图下载失败

**旧根因（`dv6` 仍在）**：`MediaCloudDownloader.ensureLocal` 旧实现调用 `GraphClientManager.listChildrenExpanded`，用 `albumId` 拼 `{ROOT}/album/<相册名>` 列目录，再在子项里按 `remoteId` 找 dto。以下任一偏差都会整批丢项：
- 云端改名后本地缓存未同步，列出的目录名对不上；
- 相册名含 URL 保留字符（`#` 被截断、非法 `%` 解析异常）；
- 相册不在 `album/` 顶层、分页/节流导致整册列举失败；
- 列目录与下载之间文件被移动/删除。
纯云选择时 `ensureLocal` 返回空 → `downloadCloudItems` 返回空 → 弹「云图下载失败，已取消移动」。

**master 修复（`d8cfd9f`）**：`CloudDownloadPlan`（`CloudDownloadPlan.kt`）是纯数据计划：`index(albums)` 建 `remoteId → (相册名, 缓存条目)`，`of(item, remoteId, cached)` 只取文件名/相册名/时间线索，随后 `CloudMediaDownloadCore.downloadOne(remoteId=…)` 直接按 id 下载，**不再列目录**。`downloadSelected` 与 `ensureLocal` 两处都已替换（`MediaCloudDownloader.kt:101`、`:199`）。

**仍会失败的边界（与列目录无关）**：
- 无登录态：`ensureLocal` 在 `token == null` 时返回 `orderedItems.filterNot { it.isCloudOnly }`，纯云选择直接变空 → 仍提示「云图下载失败」，实际应提示「请先登录」；
- 单张 404/节流/磁盘满/0 字节：只把该项变 `null`，其余继续；若混合了本地项，移动照常进行；
- 缓存索引缺失：`CloudDownloadPlan.of` 退回 `item.albumId`/`item.name`，下载仍按 `remoteId`，只是落点目录/文件名可能用旧名；
- 数量提示失真：移动完成提示固定用 `snapshotImages.size`（`CopyMoveOperations.kt:384`），被 `ensureLocal` 丢掉的项没有扣减。

### 3.2 B：移动到非云相册后云端源图还在

**已修主因（`be1c323`，`dv6` 已含）**：`executeMoveOperation` 在 `result.success` 后调用 `cloudMoveSideAfterLocal`，内部按 `targetCloudLinked = isCloudLinkedProvider(target) == true || target.type == CLOUD` 分流；非云目标走 `CloudMediaMover.applyCloudSideAfterMove(targetCloudLinked=false)` → `GraphClientManager.deleteItem(token, remoteId)`（404 也算成功），成功后清落点表并刷新清单。

生产路径由 `CloudDriveMoveGateway` 按账号路由到 `CloudDriveClient`：非云目标调用 `delete`，云目标调用 `move`。

**残余缺口（master 仍有，按优先级）**：

1. **【红线】本地部分成功会整批删云端**。`moveFilesToAlbum` 的成败判据是 `successCount > 0`（`FileOperationManager.kt:654`），`executeMoveOperation` 只在 `result.success` 时调用一次 `cloudMoveSideAfterLocal(snapshot = imagesToMoveLocally, …)`（`CopyMoveOperations.kt:360-369`），而这里传的是**整批** `imagesToMoveLocally`，不是成功的子集。只要有一张搬成功，没搬成功那张的云端源也会被删（本地没成功、云端又删了 = 丢图），直接违反「本地写入成功后才删云端」。
2. **删云端 best-effort、无重试无撤回**。`applyCloudSideAfterMove` 删除失败只 `Log.w` + `failed++`，返回 `Outcome`；调用方只追加一句「云端处理失败，源相册云端可能仍保留」。因为没有写「待删/延迟真删」表，失败的项仍留在云端清单里，后续 reconcile/按需拉取可能把它当云端独有项再拉回源相册（是否自动拉回取决于相册同步设置），表现为「移走了又回来」。
3. **按文件名猜删**。`resolveCloudItems`（`CloudMediaMover.kt:177-190`）解析顺序是 `img.remoteId` → 落点表按路径精确命中 → 源相册云端清单按文件名回查。第三级在 `remoteId` 缺失时命中同名文件就会删/移，违反「remoteId 缺失绝不猜着删」；同名文件（`remoteByName` 用 `toMap()`，重名会被覆盖成一个）还会误删错图。
4. **本地搬失败时不动云端（行为不一致）**。`successCount == 0` 时 `result.success=false`，云端清理被跳过，源相册云端仍在、本地文件也没挪走——用户看到的仍是「云图还在」。这不算数据损坏，但会让「移动」看起来没生效，提示也不说明原因。
5. **提示数量**：移动完成提示（`CopyMoveOperations.kt:384`）用 `snapshotImages.size`，不是 `result.successCount`；有失败项时数量偏大。

**说明**：用户报的「云图还在」优先对应「构建未含 `be1c323`」或上面第 2/4 条；「云图被误删」对应第 1/3 条。两种方向都要在修复时用同一套「按项精确、成功才删」的规则收口。

## 4. 修复方案（下一轮实施；本轮不动产品代码）

### P0（红线，先做）

1. **按项判成败，只删成功项**：`moveFilesToAlbum` 已经返回 `OperationResult.finalNames`（成功项的 `image.id → finalName`）和 `successCount`。`executeMoveOperation` 改为 `val movedIds = result.finalNames.keys`，调用 `cloudMoveSideAfterLocal(snapshot = imagesToMoveLocally.filter { it.id in movedIds }, …)`。本地失败/未移动的项一律不碰云端。
2. **移动的云端删除接入「延迟真删/可撤回」**（对齐 `DeleteOperations.splitForDelete` 与 `DeleteOperationsCloudUndoTest`）：本地成功后不立刻 `deleteItem`，而是写待删记录（remoteId + 源相册 + 时间 + 批次 id），在撤回窗口内可从云端恢复；窗口到期再真删。窗口期失败要能重试。至少要做到：删除失败的 remoteId 进入指数退避重试队列，并在下一次 reconcile 前不被当「云端独有」重新拉回。
3. **禁止猜删**：`applyCloudSideAfterMove` 中 `targetCloudLinked == false` 的删除分支只用 `img.remoteId` 或落点表精确命中；**删掉 `remoteByName` 这一级**（云 move 分支可保留但需强调同名唯一性，或同样收紧）。解析不到就跳过并计入 `unresolved`，提示「N 张未找到云端对应项，未删源」。

### P1（体验/一致性）

4. **失败可重试 + 幂等**：`Outcome` 增加 `failedIds`/`unresolvedIds`；失败提示带「重试」动作（`AppMessageBus.showAction`），重试复用同一 remoteId 列表；重复删除 404 视为成功。
5. **失败项不复活**：在 `applyCloudSideAfterMove` 删除失败时，把 remoteId 记入本地待删/已移出集合（或立即从 `MediaCloudInventory` 摘除），避免 reconcile 把源相册云端项重新拉回；refresh 只在删除成功后进行。
6. **提示按真实成功数**：移动完成提示改用 `result.successCount`；有下载失败/云端失败时拼接明确原因（登录失效、网络、权限、404 等），不要笼统「已移动 N 张」。
7. **无登录态单独提示**：`ensureLocal` 在 `token == null` 时返回结果需带原因（或抛类型化错误），移动入口提示「请先登录云账号」，不再误报「云图下载失败」。

### P2（可观测/回归）

8. **补回归测试**（随修复一起提，不单独提失败测试）：
   - 移动成功后 mock 云端 delete 被调用，且参数是 `remoteId`；复制不调用任何云端删除；
   - 本地部分成功（`finalNames` 只含部分 id）时，只对成功子集调用云端删除；
   - `remoteId == null` 且同名云端项存在时，不删除任何云端项；
   - 云端删除失败后：本地不回滚、云端项未清、Outcome.failed 记录该 id，下一次重试能成功；
   - 私密相册（本地 `.名` 目录）移动后，云端删除/移动使用不带点的相册名。

## 5. 影响面与风险

- **影响面**：`CopyMoveOperations`（移动/复制入口）、`CloudMediaMover.applyCloudSideAfterMove`/`resolveCloudItems`、`FileOperationManager.moveFilesToAlbum` 的返回契约（`finalNames`）、`MediaCloudDownloader.ensureLocal` 的错误语义；删除撤回机制若复用 `DeleteOperations`，需检查待删表与现有删除撤回的键是否冲突。
- **风险**：
  - 若把删除改成「延迟真删」，必须保证窗口内源相册不再显示该图（本地已挪走），且撤回能真正把云端项留下而非重下；
  - `remoteByName` 收紧后，历史上「无 remoteId 但云端有同名」的上传图不会被删云端，需要提示用户，避免静默残留；
  - `finalNames` 目前只在 `moveFilesToAlbum` 成功分支填充，需确认失败项确实不在里面（已读代码：只有 `success` 时才 `finalNames[image.id] = finalName`，可用）；
  - 并发/排队：`executeMoveOperation` 会取消上一个 `currentOperationJob`，延迟删除任务必须与当前批次解耦，避免被取消后丢失。

## 6. 验收判据（可判定）

1. **移动已下载云图 → 普通本地相册（全部成功）**：本地源相册不再出现；目标相册只出现一份；云端源相册清单刷新后该 remoteId 消失；再次 reconcile 不会重新下载到源相册。
2. **移动 → 普通本地相册（部分本地失败）**：成功项云端源删除；失败项云端源保留、本地原文件仍在源相册；完成提示分别给出成功/失败数量；失败项可重试。
3. **移动 → 复制对照**：复制后云端源仍在、本地源仍在、目标多一份；复制路径不发起任何云端删除请求。
4. **`remoteId` 缺失**：不发起云端删除/移动；只搬本地；提示「未定位到云端项，未删云端」。
5. **纯云 → 纯云 / 混合云相册**：云端 move 到目标目录，目标照片不丢；本地不产生下载文件。`restoreTimesAfterMove` 在有可用时间值时经网关请求回写：OneDrive 支持回写，阿里云盘返回不可重试错误；回写失败记日志，不影响已成功的移动。
6. **私密相册**：本地落点是 `.相册名` 目录且含 `.nomedia`；云端删除/移动按 `album/相册名` 操作，不出现 `album/.相册名`。
7. **云端删除失败**：本地移动不回滚；提示失败并可重试；不把该图重新下载回源相册。
8. **云端 CI**：`assembleDebug` + `testDebugUnitTest` 绿（本机不跑 JVM）。

## 7. 错误处理约定

- 云端删除 404：按成功处理（源已不存在）。
- 网络/节流/401：记录 remoteId，进入重试队列；401 提示重新登录；重试有上限并保留记录，不静默吞掉。
- 本地写入失败：绝不删云端、绝不删本地源文件；按项记录失败原因。
- 解析不到 remoteId：跳过 + 计数 + 提示，绝不按文件名猜着删（私密相册同样按不带点的相册名匹配）。
- 批次取消：已完成的本地移动不回滚；未执行的云端删除不落库；延迟删除记录要在批次取消后仍可继续。

## 8. 本次交付说明

- 本轮只新增本分析文档，**不改产品代码、不动 `D:/app/YuMoBox` 的 4 个未提交改动**；
- 由于 `master` 已包含 A/B 主修复，若新增断言「应删云端」的测试对当前代码是通过的（回归锁定），而针对 P0 第 1 条（部分成功不得整批删云端）的测试当前会失败——会把云端 CI 判红，与「CI 绿」冲突，故不在本轮提交失败测试，留待修复轮与实现一起落地；
- 分支：`item335-move-cloud-semantics`，基于 `YuMoBox/master`（`2a479d3`），不自行合并。
