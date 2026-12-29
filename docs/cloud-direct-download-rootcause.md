# 云相册「直接点下载」下载不了 —— 根因分析（item333）

> 适用版本：v1.1.5（versionCode 57，master `2a479d3`）。上一轮 ADR 0055（提交 `d8cfd9f`）已随 1.1.5 发布，本问题在其之后**仍然存在**，本文件说明它为什么没被修好。
> 本文件做根因分析并给出方案；配套一个可执行复现用例（见第九节），随**方向 A** 修复落地后**已转绿**，作为回归护栏。

## 零、结论先行

**文件其实下载成功了，落进了 `Pictures/<相册名>`。用户看不到、以为「下载不了」，是因为下载成功后用户当前所在的云相册详情页被清空，而新文件只存在于「同名本地相册」里。**

这是两个独立缺陷的叠加，任一成立都足以让用户「眼前一空」：

- **缺陷 A（结构性错配，永不复原）**：云相册详情页按**云相册卡 id** `cloud_<driveId>` 取图；而下载落盘的本地文件 `albumId` 是**相册名**（如 `旅行`）。两者永不相等，所以详情页**永远不会**把刚下载的本地文件显示出来。
  - 取图链：`MediaCloudScanner.albumIdOf`（`sync/media/MediaCloudScanner.kt:34`，返回 `cloud_<driveId>`）→ `AlbumLoadManager.loadAlbumImages` 用 `album.id` 调 `getImagesByAlbumId`（`feature/album/manager/AlbumLoadManager.kt:329`）→ `MediaContentManager.getImagesByAlbumId`（`media/MediaContentManager.kt:611`）→ `filterForAlbum` 的 else 分支按 `it.albumId == albumId` 匹配本地项（`media/MediaContentManager.kt:661`）。
  - 本地项来源：`MediaCloudScanner.toImageItem` 明确 `albumId = albumName`（`sync/media/MediaCloudScanner.kt:103`）。
- **缺陷 B（时序，立刻清空）**：下载成功后每张图立刻 `removeCloudImage` 抹掉云占位（`sync/media/MediaCloudDownloader.kt:138-142`），紧接着的收尾 `onDone` **只**做 `refreshMedia()` + 退出多选（`feature/cloud/manager/CloudMediaOrchestrator.kt:118-123`），**不像「固定」那样**再调 `refreshCloudAlbumState()` + `loadAlbumData()`（`feature/cloud/manager/CloudMediaOrchestrator.kt:286-292`）。`loadAlbumData` 尾段会用 `selectedAlbum` 重载详情网格（`feature/album/manager/AlbumLoadManager.kt:275-277`），于是用**空列表**覆盖 `viewModel.images`，`AlbumDetailLayout.kt:51` 判定为空相册、显示空态。

**为什么「首页面对相册点固定」能下载：** 固定是从**首页相册卡**发起的，此刻 `selectedAlbum = null`，`loadAlbumData` 只重建卡列表而不重载某个详情网格；`MediaContentManager.scanAlbums` 的同名合并逻辑（`media/MediaContentManager.kt:584`：`cloudAlbums.filterNot { it.name in localAlbumNames }`）会让**同名本地相册卡**直接顶上来吸收云图，用户在首页就看得见结果——不触发缺陷 B；而固定根本不需要经过详情页，也就不撞缺陷 A。

## 一、现象与复现路径

1. 进云相册（云卡，id = `cloud_<driveId>`），详情网格显示若干「纯云」占位图（`yumocloud://` uri）。
2. 多选若干张 → 点二级底栏「下载」（`ui/components/SelectionSecondaryBottomBar.kt:74`）。
3. 底部先弹「正在下载 N 张云图…」，随后弹「已下载 N 张云图」（**纯成功时该结果提示可能被吞，见第四节 P6**）。
4. 文件确实落进 `Pictures/<相册名>/`（可用文件管理器核对）。但**当前详情页被清空**，回到「相册为空」的空态。
5. 必须退回首页 → 发现多了一张**同名本地相册卡**（或原本地卡里多了这些图）→ 再点进去才看到。用户视角：第 2 步的「下载」等于没下。

## 二、两条路径的逐行差异

| 维度 | 直接点下载 `downloadSelected` | 首页固定 `pinAlbum` |
|---|---|---|
| 入口 | 多选底栏「下载」→ `CloudMediaOrchestrator.downloadSelectedCloudImages:118` | 相册卡「固定到本机」→ `CloudMediaOrchestrator.pinAlbumToDevice:286` |
| 选择粒度 | **图片级**，先 `filter { it.isCloudOnly && remoteId != null }`（`MediaCloudDownloader.kt:56`） | **相册级**，整册下载，不看 `isCloudOnly` |
| 发起时 `selectedAlbum` | 云相册详情（id = `cloud_<driveId>`） | 首页，`null` |
| 下载目标解析 | `CloudDownloadPlan.of(item, remoteId, cachedById[remoteId])`（`MediaCloudDownloader.kt:101`） | 直接取 `state.albums[cloudDriveId]` 的 `CachedCloudImage`（`MediaCloudActions.kt` 固定路径） |
| 落点目录 | `plan.albumName`（缓存真名 / 退回 `item.albumId`） | `albumDir(context, cached.name)`（`MediaCloudActions.kt` 固定路径） |
| 命名策略 | `UNIQUE_NAME`（重名加序号、**绝不覆盖**，`MediaCloudDownloader.kt:110`） | `SKIP_IF_EXISTS`（重名跳过，`MediaCloudActions.kt:441`） |
| 时间 hint | `CloudDownloadPlan.hint` → `hintOf(cached)` / `hintOf(item)` | 同口径内联 `CloudTimeHint`（字段一致） |
| 落点记账 | `CloudTagLinker.rememberDownloadLocations`（`MediaCloudDownloader.kt:134`） | 同（`MediaCloudActions.kt:462`） |
| 移除云占位 | 每张 Ok → 主线程 `removeCloudImage`（`MediaCloudDownloader.kt:138-142`） | 同（`MediaCloudActions.kt:471`） |
| **完成收尾** | **`refreshMedia(); selectionManager.exitSelectionMode()`**（`CloudMediaOrchestrator.kt:118-123`） | **`refreshCloudAlbumState(); refreshMedia(); loadAlbumData()`**（`CloudMediaOrchestrator.kt:286-292`） |
| 完成后的当前视图 | `selectedAlbum` = 云相册 → `loadAlbumImages(云相册)` → `filterForAlbum(cloud_<id>)` → **空**（撞缺陷 A） | `selectedAlbum` = null → 只重建卡列表 → 同名本地卡出现（不撞 A） |
| 结果提示 | 先 `show("正在下载…", opToken)`（`MediaCloudDownloader.kt:71`），结果 `show(msg, opToken = if (fail==0) opToken else null)`（`:153`）→ **纯成功可能被抑制** | 只有结果 `show("已固定到本机…", opToken)`（`MediaCloudActions.kt:477`），无同 token 进行中提示 → **必现** |

**两条路径唯一「引擎级」共用的是 `CloudMediaDownloadCore.downloadOne`**（取 token、`GraphClientManager.downloadFile`、写 EXIF/mtime、`resolveSink`）。也就是说：下载本身没有分叉，分叉全在**「下到哪个目录」之后如何向用户呈现**以及**完成收尾刷新了什么**。

## 三、根因链（四个可判定环节）

### 环节 1：详情页用卡 id 取图，不用相册名
`MediaCloudScanner.albumIdOf(cloudDriveId) = "cloud_" + cloudDriveId`（`MediaCloudScanner.kt:34`）；`CloudMediaRepository.prepareCachedForProbe` 也按此 id 建 `Album(id = albumIdOf(cloudDriveId), name = cached.name, ...)`（`sync/media/MediaCloudRepository.kt`）。详情页 `album.id` 就是 `cloud_<driveId>`。

### 环节 2：本地文件的 albumId 是相册名，永不等于卡 id
`MediaCloudScanner.toImageItem(cached, albumName)` 里 `albumId = albumName`（`MediaCloudScanner.kt:103`）；MediaStore 扫描出来的本地项 `albumId` 是**媒体桶名**（即 `Pictures/<相册名>` 的目录名 = 相册名）。`filterForAlbum` 的 else 分支（`MediaContentManager.kt:655-670`）只做 `allMediaItems.filter { it.albumId == albumId }` 与 `privateImages.filter { it.albumId == albumId }`——传进来的是 `cloud_F1`，本地项是 `旅行`，**恒不相等**。

> 注意 `filterForAlbum` 对**云图**是「cardId 或 相册名」两种键都试的（`cloudByAlbum[albumId] ?: cloudByName[albumId]`，`MediaContentManager.kt:668-670`，注释明确「详情页按卡 id 取」与「按名配对」两条路）；但对**本地图**只试 `albumId`。这个**不对称**就是缺陷 A 的最干净表述：云图按名能配对，本地图按名不配对。

### 环节 3：下载成功立刻抹掉云占位
`MediaCloudDownloader.kt:138-142`：`removedIds` 收集后主线程串行 `mediaContentManager.removeCloudImage(id)`。`removeCloudImage`（`MediaContentManager.kt:215-241`）把该 remoteId 从 `cloudImagesByAlbum` / `cloudImagesByName` 里剔除并重算计数。**注意它不带任何「本地文件是否已确认入库」的前置判断**——只要 `downloadOne` 返回 Ok 就删。而 MediaStore 入库是异步的（`TimeMetadataUpdater.rescan` 调 `MediaScannerConnection.scanFile`，`media/TimeMetadataUpdater.kt:319-327`）。

### 环节 4：完成收尾没有重载详情网格，也没有刷云状态
`CloudMediaOrchestrator.downloadSelectedCloudImages`（`:118-123`）传入的 `onDone = { refreshMedia(); selectionManager.exitSelectionMode() }`。对比 `pinAlbumToDevice`（`:286-292`）的 `{ refreshCloudAlbumState(); refreshMedia(); loadAlbumData() }`：
- 下载缺 `refreshCloudAlbumState()`：云角标/云相册计数不立即更新；
- 下载缺 `loadAlbumData()`：**不会**触发 `loadAlbumImages(selectedAlbum)`，因此详情网格停在旧数据或（`refreshMedia` 触发的 `loadAllMedia`→`scanAlbums` 之后）被空集覆盖。
`refreshMedia` 走的是 `loadAllMedia` → `scanAlbums`（`MediaContentManager.kt:479`，注释确认「不重建 cloud×local 关联、不重算 cloudImagesByAlbum」），它只刷新卡级数据，**不重载详情 `images`**。于是 `viewModel.images` 要么保留旧的云占位快照、要么在下一次 `loadAlbumData` 时被 `filterForAlbum(cloud_<id>)` 算成空集 → `AlbumDetailLayout.kt:51` 空态。

## 四、可判定失败点清单（按用户/日志可见形态）

| # | 触发点 | 代码位置 | 可见形态 | 是否当前必现 |
|---|---|---|---|---|
| P1 | 详情页按 `cloud_<id>` 取图，本地项按相册名归属 | `MediaContentManager.kt:661` / `MediaCloudScanner.kt:103` | 下载完详情网格为空（文件在、列表空） | **是** |
| P2 | 下载成功即 `removeCloudImage`，无本地确认前置 | `MediaCloudDownloader.kt:138-142` + `MediaContentManager.kt:215-241` | 云占位立即消失，`yumocloud://` 缩略图全部变空 | **是** |
| P3 | `onDone` 缺 `refreshCloudAlbumState()` + `loadAlbumData()` | `CloudMediaOrchestrator.kt:118-123` | 云角标/相册计数不更新；详情不重载 | **是** |
| P4 | `MediaScanner` 异步，`refreshMedia` 早于入库 | `TimeMetadataUpdater.kt:319-327` | 首页同名本地卡可能晚一拍才出现（短暂「找不到」） | 是（时序相关） |
| P5 | `Skipped` 分支未登记 `removedIds` | `MediaCloudDownloader.kt:126-131` | `Skipped` 时云占位不删（当前 `UNIQUE_NAME` 下不可达；若改回 `SKIP_IF_EXISTS` 立刻触发残留） | 否（死代码） |
| P6 | 纯成功结果提示复用 `opToken`，用户点掉进行中提示后结果被抑制 | `MediaCloudDownloader.kt:71` + `:153` | 「已下载 N 张」不出现，用户完全无反馈 | 是（取决于用户是否点掉 toast） |
| P7 | `Failed` 分支无任何本层日志 | `MediaCloudDownloader.kt:132`（`failCount++`） | 失败只留 `CloudMediaDownloadCore` 的 `Log.w`（`CloudMediaDownloadCore.kt:133`），本层无失败明细，排障要翻别处 | 是（观测缺陷） |
| P8 | catch 兜底提示不带 `opToken` | `MediaCloudDownloader.kt:156-159` | 异常时「下载失败：xxx」必弹（这点反而是对的，仅记录） | — |

> 现场抓证据的关键日志/提示串：`正在下载 N 张云图…`、`下载进度：d/t`（`MediaCloudDownloader.kt` 的 `Log.i`）、`已下载 N 张云图`、`下载完成 ok，失败 fail`、`下载失败 N 张`、`下载失败 <remoteId>: <code> <msg>`（`CloudMediaDownloadCore.kt:133`）、`下载异常`（`MediaCloudDownloader.kt:157`）、`没有可下载的云图`、`所选云图已在下载中`、`请先登录 Microsoft 账户`、`固定到本机：相册=… 下载=N`。**如果 `已下载 N 张云图` 出现、文件已在磁盘、但网格为空，就 100% 命中 P1+P2+P3。**

## 五、为什么上一轮修复（ADR 0055 / `d8cfd9f`）没修好

ADR 0055 修的是**「怎么把 remoteId 变成可下载目标」**：把「按相册名拼 `{ROOT}/album/<名>` 重列云端目录再按 remoteId 反查」换成「远程 id 直接作句柄 + 本地缓存清单取相册名/文件名/时间」。它消除的是**下载前的失败**（列目录失败 / 云端找不到 → `failCount++` → `下载失败 N 张`）。

但用户这次的体感「下载不了」其实**不是下载失败，而是下载成功后看不见**。ADR 0055 全篇只谈「解析与下载」，没有触碰**下载完成后的视图刷新**与**本地项与云卡 id 的归属错配**——即本文件的缺陷 A、B。所以 1.1.5 里文件能下下来了，但「眼前一空」照旧。

一句话：**上一轮修的是「下不来」，这一轮的问题是「下下来了但看不到」。** 两者在同一入口上前后衔接，容易被误当成同一个 bug。

## 六、修复方案

### 方向 A（推荐，两步）
1. **让详情页按相册名对称匹配本地项**：`MediaContentManager.filterForAlbum` 的 else 分支，本地项匹配条件从 `it.albumId == albumId` 扩为 `it.albumId == albumId || it.albumId == 相册名(albumId)`（相册名由 `cloudByName` 反查或调用方传入）。这样即使云占位被删，同名本地文件也会被同一条详情页捞到（对应缺陷 A，彻底、可单测）。
2. **对齐完成收尾**：`CloudMediaOrchestrator.downloadSelectedCloudImages` 的 `onDone` 补齐 `refreshCloudAlbumState()` + `loadAlbumData()`，与 `pinAlbumToDevice` 完全一致（对应缺陷 B/P3）。最好把「下载/固定」的完成收尾抽成**同一个私有函数**，杜绝再次分叉。

### 方向 B（保守：下载后不删云占位，直到本地确认）
`removeCloudImage` 从「`downloadOne` 返回 Ok 就删」改为「等 MediaStore 确认真实存在该文件（按落点 path 或 `DownloadLedgerCache.liveDownloaded` 命中）再删」，与 `MediaCloudRepository.prepareCachedForProbe` 的 `liveDownloaded` 过滤口径一致（`sync/media/MediaCloudRepository.kt:108-133`）。治本但涉及异步确认，改动面比 A 大。

### 方向 C（体验兜底：下载后跳转到同名本地相册）
下载完成且 `ok > 0` 时，若相册名对应的本地相册卡存在，主动 `switchToAlbum(本地卡)`/导航过去并 `loadAlbumImages`。用户直接落到「有图」的地方。可与 A 组合。

### 附：一并修掉的小缺陷
- P5：`Skipped` 分支补 `removedIds.add(remoteId)`（与 `Ok` 对齐），否则将来改回 `SKIP_IF_EXISTS` 会残留云占位。
- P6：下载结果提示改为**必弹**（去掉 `opToken` 复用，或成功也传 `null`），保证「已下载 N 张」一定可见。
- P7：`Failed` 分支补 `Log.w` 汇总失败 remoteId 列表，便于现场取证。

## 七、影响面

- 受影响：**云相册详情页内多选「下载」**（主诉）；同理所有走 `downloadSelected` 的图片级云下载。
- 不受影响：**首页相册卡「固定到本机」**（`pinAlbum`）、周期 reconcile 下载（`MediaSyncReconciler`）、分享/复制前的 `ensureLocal`（其落盘引擎与本次相同，差别只在「下载后谁负责刷新哪个视图」）。
- 风险点：方向 A 第 1 步改 `filterForAlbum` 会影响**所有**相册详情取图，需回归「本地相册 / 云相册 / 私密相册 / 聚合『所有』」四类，以及「下载中暂态去重」（`localNames` 那条按文件名隐藏云占位的既有逻辑，`MediaContentManager.kt:667-670`）不被破坏。

## 八、验收判据

1. 云相册详情内多选下载 → 下载完成后**当前详情页仍显示这几张图**（不再变空），无需退回首页。
2. 退回首页再进同名本地相册 → 图片同样在（与固定路径一致）。
3. 「已下载 N 张云图」提示**必定出现**（不被进行中提示吞掉）。
4. 下载后云角标/相册计数即时更新（`refreshCloudAlbumState` 生效）。
5. 「下载中暂态去重」不回归：下载过程中同一张不重复出现两项。
6. 单测：本文件第九节的复现用例修复后**转绿**；`CloudDownloadPlanTest`、`CloudAlbumMergeTest`、云忙态单测全绿。

## 九、回归测试：云相册下载后详情契约（方向 A 落地）

- 文件：`app/src/test/java/com/example/yumoflatimagemanager/media/CloudDirectDownloadDetailContractTest.kt`。
- 内容：在纯 Robolectric 里用 `MediaContentManager` 复现「下载完成后当前云相册详情被清空」：先 `setCloudContent` 让详情有 1 张云图 → 模拟文件已落盘被扫成一条本地记录（用 `addImages` 注入一条已落盘的本地记录，`albumId = 旅行`）→ `removeCloudImage` 抹云占位 → 断言 `getImagesByAlbumId("cloud_F1")` 仍为 1。修复前返回 0、用例真失败（缺陷 A+B 的直接证据）；**方向 A 落地后已转绿**，转为正式回归护栏。
- 本用例只断言「用户可见契约（该相册详情不得静默清空）」，不断言具体实现路径，避免把实现细节写死。
- 除核心契约外，另补四类非回归：本地相册、云相册、私密相册、聚合「所有」的详情取图，以及「下载中暂态去重」（本地已有同名文件时云占位仍隐藏）、固定到本机的本地卡详情（本地项 + 云图）。
- 附带口径更新：BadgeCountsTest 的「混合相册本地与云图计数正确」原先硬编码云卡角标为 0 到 2（体现修复前的不对称）；方向 A 后云卡 id 会按相册名匹配本地项，角标与网格同源，改为 1 到 2。

## 九·补 修复落地记录（方向 A）

1. **对称匹配本地项**：`MediaContentManager.filterForAlbum` 的 else 分支新增 `albumNameForCardId(albumId)`——当 `albumId` 是云卡 id（`cloud_<driveId>`）时，本地/私密项除了 `it.albumId == albumId`，还按该云卡的**相册名**匹配（`MediaContentManager.kt`）。相册名只从已有映射取：优先 `cloudDriveIdByName`（name→driveId，`removeCloudImage` 只清云图缓存、**不动**该映射，故下载完仍可反查），兜底当前缓存云图条目的 `albumId`。不猜、不查云端。
2. **对齐完成收尾**：`CloudMediaOrchestrator` 抽出私有 `reloadAfterCloudBatch()` = `refreshCloudAlbumState()` + `refreshMedia()` + `loadAlbumData()`；`downloadSelectedCloudImages` 与 `pinAlbumToDevice` 的完成回调共用，杜绝再次分叉（缺陷 B/P3）。
3. **一并修小缺陷**：P5 `Skipped` 分支补 `removedIds.add(remoteId)`；P6 下载结果提示改为**必弹**（`opToken = null`，不再被同 token 抑制吞掉）；P7 `Failed` 分支补汇总失败 remoteId 的 `Log.w`（`MediaCloudDownloader.kt`）。

## 十、证据索引（文件:行）

| 事实 | 位置 |
|---|---|
| 云卡 id = `cloud_<driveId>` | `sync/media/MediaCloudScanner.kt:34` |
| 云图条目 `albumId = albumName` | `sync/media/MediaCloudScanner.kt:103` |
| 详情页用 `album.id` 取图 | `feature/album/manager/AlbumLoadManager.kt:329` |
| 详情网格数据入口 | `media/MediaContentManager.kt:611`（`getImagesByAlbumId`） |
| 本地项只按 `albumId` 匹配（不对称） | `media/MediaContentManager.kt:661-670` |
| 云图按 cardId 或相册名两条键 | `media/MediaContentManager.kt:668-670` |
| 下载成功即删云占位 | `sync/media/MediaCloudDownloader.kt:138-142` |
| `removeCloudImage` 无本地确认前置 | `media/MediaContentManager.kt:215-241` |
| 下载完成收尾只 refreshMedia+退出多选 | `feature/cloud/manager/CloudMediaOrchestrator.kt:118-123` |
| 固定完成收尾含 refreshCloudAlbumState+loadAlbumData | `feature/cloud/manager/CloudMediaOrchestrator.kt:286-292` |
| `loadAlbumData` 尾段重载详情网格 | `feature/album/manager/AlbumLoadManager.kt:275-277` |
| `scanAlbums` 同名云卡被本地卡吸收 | `media/MediaContentManager.kt:584` |
| `scanAlbums` 不重建 cloud×local 关联 | `media/MediaContentManager.kt:479` |
| MediaScanner 异步重扫 | `media/TimeMetadataUpdater.kt:319-327` |
| `liveDownloaded` 才是「文件此刻在」的账本 | `sync/media/MediaCloudRepository.kt:108-134` |
| 下载进度/结果/失败日志串 | `sync/media/MediaCloudDownloader.kt:71,74,132,153,157` |
| 引擎层失败日志 | `sync/media/CloudMediaDownloadCore.kt:133` |
| 详情空态判定 | `ui/components/AlbumDetailLayout.kt:51` |