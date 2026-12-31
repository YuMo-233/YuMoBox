# 0032：云媒体 delta 增量同步 + 状态图标

**Status: accepted**

> [ADR 0062](0062-secure-mode-cloud-coordination.md) 对释放和整册删除增加成员校验，收窄删除云端目录的范围。下文记录原有行为，新规则尚待实现。

## 背景

1 万张图 / 2GB+ 的真实环境下，云媒体同步有两个缺口：

1. **每轮全量枚举**：`MediaCloudInventory.refresh` 拉 `{ROOT}/album/` 全树，每页 200 → 1 万张需
   约 50 次串行分页；前台触发器、Worker、手动刷新、reconcile 多路触发，成本翻倍。
2. **状态不可见**：`docs/cloud-media-icon-standard.md` 已定三态 + 传输态口径，但 UI 零实现，
   用户分不清"这张在云上还是本地"；`localCloudState`（PINNED/RELEASED）只存盘、UI 读不到当前值。

## 决策

### 1. delta 增量同步（根级作用域）

OneDrive 对 `{ROOT}/album` 做**一次** delta（不是逐相册）；阿里云盘不支持 delta，每次刷新都分页读取全树并重建清单，不保存 `deltaLink`。OneDrive 的流程：

- 首轮（无 `deltaLink`）：`GET .../album:/delta`，Graph 返回该子树**当前全量**，同时给出
  `@odata.deltaLink`；据此建立缓存基线并落链。
- 后续：带上次的 `deltaLink`，只返回自那以后的**变更项**（新增/更新/删除）。
- `410`/`404`（链过期）：清链、回退首轮全量重建，并落新链——自愈。
- 变更应用是纯函数 `MediaCloudScanner.applyDriveDeltaDetailed(existing, delta, scopeRootId)`：
  用 `CloudDriveItem` 的 id 建/删相册、按父目录 id 归组文件、
  移除标记为已删除的项、**未变更项原样保留**（delta 只给变更，重建会丢未变内容）。

**为什么根级而非逐相册**：相册数会随使用增长（几十个），逐相册各维护链 → 请求数 = 相册数；
根级一次即覆盖全树，稳态通常是 1 次请求。

**关键坑（实测）**：
- Graph 的 **删除项不返回 `folder` facet**（只有 id + deleted）。若以 `folder == null` 判定
  "非目录"，删相册永远无效。改为"id 命中已知相册即整册移除"。
- delta 作用于 `.../album:/delta` 时，**首项就是 album 目录自身**。不排除会在主页多出一个
  0 项的 "album" 相册。识别方式：folder 项中 `parentReference.id` 不在本批 id 集合内的那个
  就是作用域根（它的父在 album 之外）。
- 多路触发会并发跑 delta、互相覆盖链。用 `Mutex` 串行化（实测刷新次数 2→1）。

顺带删除 `$expand=thumbnails`：全仓无任何消费方（缩略图实际走 `downloadThumbnail` 按 id 现拉），
纯属白拉流量。

### 2. 状态图标（全表对齐）

- 单一来源 `ui/components/CloudStatusBadge.kt`：`MediaCloudBadge` 六态
  （CLOUD_ONLY / LOCAL_AVAILABLE / PINNED / SYNCING / ERROR / MIXED）+ 判定纯函数 + 角标 Composable。
  图标复用 Material Extended，不新增 drawable。
- **状态可观察**：`MainViewModel.cloudAlbumStateFlow`（albumDriveId/相册名 → PINNED/RELEASED），
  在固定/释放/取消接入/载入相册后刷新。此前只存盘、UI 只能靠整体刷新才变。
- 接入点：`AlbumCard`（相册级，与"私"角标错位）、`SimplifiedImageCard`（图级，可选参数）。

### 3. 图片级释放空间

相册详情多选底栏新增"释放空间"：选中含"已下载的云关联图"时显示。与相册级释放的区别：
**不写相册级 RELEASED**（那是"整册不回拉"的意图；单张释放只是腾空间，之后应能重新下载）。
只清 `downloadedIds/downloadedLocations`，否则刷新清单会当"本地已有"跳过，图片既不本地也不云。

### 4. 接入云端的反馈与去重（实测缺陷）

真机点"接入云端"无即时反馈 → 用户重复点 4 次 → 并发上传抢同一批文件名 → 大量 409。
修复：`AtomicBoolean` 防重入 + 进度 StateFlow（按钮变灰显示"接入中 N/M"）+ 409 归"已跳过"
+ 接入完成后刷新云端清单（原先只重扫本地，新云相册不出现）。

## Considered Options

- **逐相册 delta**：拒绝。请求数随相册数线性增长；根级一次覆盖全树。
- **只删 `$expand=thumbnails` 不做 delta**：拒绝。这只能省流量，网络轮次仍随图量线性增长。
- **delta 用 `applyDelta` 重建而非增量应用**：拒绝。delta 只返回变更项，重建会丢掉未变更内容。
- **按 `name == "album"` 排除作用域根**：拒绝。用户可能有同名真实相册；按 id 判定更可靠。
- **图片级释放复用相册级 `releaseSpace`**：拒绝。它会写相册级 RELEASED，导致整册被标记"不回拉"。
- **图标状态每次读盘**：拒绝。操作后卡片不实时刷新；改为 StateFlow。
- **接入只加 Toast 不加按钮禁用**：拒绝。真机反馈：按钮不变灰用户仍会继续点。

## 后果

- 1 万张稳态刷新从"约 50 次分页"降到"通常 1 次请求只拿变更"；首次仍需全量建基线。
- 图标让"纯云/本地+云/已固定"在相册卡片与网格可见。
- 新增测试：`MediaCloudScannerDeltaTest`（12 例，覆盖增改删/作用域根/无父引用删除）、
  `CloudSuspectedTest`、`CloudTagLinkerTest`、`CloudStatusBadgeTest`。

## 续：体验修复（第二轮，真机驱动）

### 5. 状态图标口径（最终，用户逐轮对齐）

**去掉外圈圆**，云朵撑满角标；云**自绘**（`CustomIcons.CloudFill`，左重右轻的不对称，比 Material
正圆云更精致），双层叠加实现"描边 + 白云"（外层描边色、内层略小的白，露出即描边）。右下叠小标记：

| 状态 | 描边 | 右下标记 |
|---|---|---|
| 仅联机（纯云，未下载） | **固定蓝**（不随主题） | 无 |
| 本地可用（已下载） | 主题色 | **对钩** |
| 已固定（固定到设备） | 主题色 | **图钉** |

- 描边颜色改**主题色**（原硬编码蓝不随主题）；仅云态保留固定蓝。
- 判定顺序修正：**纯云图永远显示云**（旧实现让 PINNED 抢先，整册未下载云图都显示成固定态）。
- "本地+云"对钩靠**落点表反查**（`downloadedLocations`），因本地图从不带 `remoteId`（旧实现永远拿不到对钩）。

### 6. 相册级动作入口（主页多选浮层）

「固定到设备 / 取消固定 / 释放空间」放**主页相册多选"更多"浮层**，**单行**只放云动作
（其余动作底栏已有，不重复）；浮层比主底栏更窄更扁（紧凑按钮）+ 高阴影，与底栏区分。
详情页顶栏**移除"固定"**（只留"释放空间"，按用户要求）。

### 7. 释放后立即刷新

`releaseImages`/`releaseSpaceForAlbum` 回调补 `MediaCloudRepository.refresh()`（重跑 `applyCached`），
让云占位**当场**回来（原先只 `loadAlbumData`，内存云清单停在过滤后的旧快照，要重启才恢复）。

### 8. 释放时"先反查 remoteId 再删文件"（真机缺陷）

`downloadedIds` 的清理靠 `pathKeyOf` 反查落点表；若**先删文件**，MediaStore 记录消失 → 反查不到路径
→ remoteId 清不掉 → 刷新时被 `downloadedIds` 过滤 → **释放 50 张后相册只剩 1 张云占位**
（真机实测）。修法：**先建"待清 remoteId 集合"，再删文件**。

### 9. 其他体验修复

- **多选退出**：新增 `SelectionManager.exitSelectionMode()`，下载/释放/临时展示/设时间/打标签/分享
  **发起即退出**（顺序：先触发动作再退出，避免选区被清空）。
- **下载反馈**：`MediaCloudDownloader.downloadProgress` StateFlow，按钮显示"下载中 N/M"并禁用 + Toast。
- **云图秒开**：`openCloudImage` 先查**网格档缓存**立即回调（不联网），无缓存且服务商支持缩略图时才拉大档；原图仅 `wantFull` 时拉。
- **按钮裁字**：底栏固定 `height(64.dp)` 把文字底部裁出"切割感" → 改 `heightIn(min = 64.dp)`。

## Considered Options（续）

- **图标用绿星表"固定"**：拒绝。与"已选中"（绿圆白勾）撞色，且 OneDrive 无星星口径。
- **图标用外圈圆 + 内嵌云**：拒绝（用户明确）：云与小圈都显小、层次多显得笨重；改为云撑满 + 右下标记。
- **描边硬编码蓝**：拒绝。不随主题；改主题色（仅云态固定蓝）。
- **释放时按"本地文件名"反推 remoteId**：拒绝。名字不是身份（与 §标签关联原则一致）；用落点表 + 先反查再删。
- **相册级动作只放详情页**：拒绝。入口太深（多选态不渲染），用户找不到；移到主页多选浮层。

## 续：cloudId 槽改零哈希登记（第三轮，真机 ANR 驱动）

### 10. 现象与根因

真机操作：选中一个已在云端的相册 + 一个新相册 → 点"接入云端" → **界面卡死（ANR）**。
`ActivityManager` 报 `Input dispatching timed out … Waited 5144ms for MotionEvent`；
日志每 2-3 秒一条 `ImageHashCache: 计算新哈希：content://…`。

根因：接入时对**每张图**调 `CloudTagLinker.linkLocalToRemote` → **解码整张图算内容哈希（约 2.5 秒/张）**
+ 逐张读全部标签、逐张写盘。50 张 = 100+ 秒密集 IO 挤爆主线程 → ANR。

### 11. 决策：登记零哈希，且只在"必要时刻"

**保留 `cloudId` 槽**——它是"释放空间删掉本地文件后，这张图仍属该标签"的**唯一存活证据**；
remoteId 不可变 + 标签档案跨设备同步 → 一台设备写入、B 设备天然命中。

**登记改为零哈希**：三个登记时机**都直接持有本机权威的 remoteId**，无需解码、无需用云端清单猜配对：

| 时机 | remoteId 来源 | 为何是必要时刻 |
|---|---|---|
| **接入上传成功后** | 上传接口刚返回 | 本机有文件 + 刚得权威 id；连同循环后**批量**写（一次读全部标签、每个被改标签写一次盘） |
| **释放空间删文件前** | `img.remoteId` / `downloadedLocations` 反查 | 本地文件还在（最后时机）；**文件删后算不出哈希、落点表也清空，永远补不上** |
| 过滤前补登 `backfillKnownLocal` | 同一张落点表 | 补下载后登记失败的窗口 |

**配对键 = 磁盘路径**（`pathKeyOf` 归一 `file://` 与 `content://`），天然区分不同相册下的同名文件
——比"相册名+文件名"更直接，无需 size 二次确认。

**下载/固定不登记**：文件落在本地，过滤靠 `path` 槽命中，不需要 cloudId；登记只在"释放"删文件前做。

### Considered Options（第三轮）

- **保留算内容哈希登记**：拒绝。2.5 秒/张解码 → 接入 50 张必 ANR。
- **登记改"按相册名+文件名查云端清单配对 + size 二次确认"**：拒绝。三个登记时机**本就持有权威
  remoteId**（上传返回值 / 落点表反查），用云端清单去"猜配对"是多余间接层，还引入"同名/改名配错"风险。
- **接入时不登记、只留到释放时登记**：拒绝。用户手动删掉本地文件（不走"释放空间"）就无时刻可登；
  接入成功是零成本的补充时机（此时文件与 remoteId 都在手上）。
- **下载/固定也登记**：拒绝。文件在本地靠 path 命中，登了也只在"释放"时才用得上；徒增写盘。
- **把 `pathKeyOf` 的 `content://` 反查去掉（纯字符串）**：拒绝。下载落点是 `file://`、入库后媒体库
  给 `content://`，不归一根本配不上（真机缺陷复现过）。

## 续：相册删除（第四轮，真机驱动）

### 12. 现象与根因

真机实测「删除相册」是**假删除**：卡片消失，但重启 App 或任一媒体重扫后相册**复活**。

根因（代码核实）：`AlbumsScreen` 的删除按钮**无确认框直接调删除**；`AlbumManagerImpl.deleteAlbum`
**只做 `List.filter` 从内存列表移除卡片**，磁盘目录与照片从未被触碰 → 下次 `scanAlbums()` 按文件夹
重新分组，同名 CUSTOM 相册卡复活。同时删除按钮**无条件可点**：主相册（每次重扫必重建）与分类相册
（虚拟聚合、无目录）也能点。

### 13. 决策

- **可删范围**：仅**自定义相册 + 云相册**；主相册、分类相册删除按钮**置灰**（守卫 `canDeleteAlbums` 纯函数）。
- **真实删除**：取该相册本地照片 → 标签回收站建档（复用 `TagRecycleArchiver`）→ `FileOperationManager.deleteFiles`
  （永久删除）→ 已接入则删云端目录（`deleteCloudAlbumAwait`）→ 移内存卡片 → **重扫媒体**（目录已删，
  卡片不复活）。
- **确认框**：新增**独立**状态 `showDeleteAlbumConfirmDialog`（不复用图片删除的，避免文案/回调互相串）；
  文案含相册名 + 张数 + （已接入时）云端提示。
- **删除语义 = 两端都删**（与 CONTEXT 术语一致）。旧实现只删云端、本地保留（那是"取消接入"，不是删除）。

### 14. 诚实文案（回收站真相）

`FileOperationManager.deleteFileToTrash` 方法1 直接 `contentResolver.delete(uri)` —— Android 10+ 对 App
自有文件是**永久删除，不进系统回收站**（方法3"移到回收站目录"只对 Android 9 及以下）。图片级删除
（`DeleteOperations`）一直如此。故确认框**不承诺"可恢复"**，写"删除后不可恢复"。

### Considered Options（第四轮）

- **维持只移内存卡片**：拒绝。这就是真机复现的"假删除、重启复活"。
- **删除相册内照片时弹系统 `createDeleteRequest` 进回收站**：拒绝（本轮）。可恢复但每次多一个系统弹窗、
  批量删除体验差；且图片删除同路径需一并改，超出本轮范围。改文案如实告知更简单。
- **主相册/分类相册也可删**：拒绝。主相册重扫必重建、分类相册无目录，删了只会"复活"或"删无可删"。
- **复用图片删除的确认状态**：拒绝。两者文案与 onConfirm 不同，共用会串。

## 相关

- 扩展 ADR 0031（云媒体阶段二）。图标口径见 `docs/cloud-media-icon-standard.md`。
- 术语：云图、云相册、固定到本机、释放空间、删除（见 CONTEXT.md）。
