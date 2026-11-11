# 0032：云媒体 delta 增量同步 + 状态图标

**Status: accepted**

## 背景

1 万张图 / 2GB+ 的真实环境下，云媒体同步有两个缺口：

1. **每轮全量枚举**：`MediaCloudInventory.refresh` 拉 `{ROOT}/album/` 全树，每页 200 → 1 万张需
   约 50 次串行分页；前台触发器、Worker、手动刷新、reconcile 多路触发，成本翻倍。
2. **状态不可见**：`docs/cloud-media-icon-standard.md` 已定三态 + 传输态口径，但 UI 零实现，
   用户分不清"这张在云上还是本地"；`localCloudState`（PINNED/RELEASED）只存盘、UI 读不到当前值。

## 决策

### 1. delta 增量同步（根级作用域）

对 `{ROOT}/album` 做**一次** delta（不是逐相册）：

- 首轮（无 `deltaLink`）：`GET .../album:/delta`，Graph 返回该子树**当前全量**，同时给出
  `@odata.deltaLink`；据此建立缓存基线并落链。
- 后续：带上次的 `deltaLink`，只返回自那以后的**变更项**（新增/更新/删除）。
- `410`/`404`（链过期）：清链、回退首轮全量重建，并落新链——自愈。
- 变更应用是纯函数 `MediaCloudScanner.applyDelta(existing, delta, scopeRootId)`：
  目录项建/删相册（以 driveItem id 为身份）、文件项按 `parentReference.id` 归组、
  删除项 `deleted != null` 移除、**未变更项原样保留**（delta 只给变更，重建会丢未变内容）。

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
- **云图秒开**：`openCloudImage` 先查**网格档缓存**立即回调（不联网），无缓存才拉大档；原图仅 `wantFull` 时拉。
- **按钮裁字**：底栏固定 `height(64.dp)` 把文字底部裁出"切割感" → 改 `heightIn(min = 64.dp)`。

## Considered Options（续）

- **图标用绿星表"固定"**：拒绝。与"已选中"（绿圆白勾）撞色，且 OneDrive 无星星口径。
- **图标用外圈圆 + 内嵌云**：拒绝（用户明确）：云与小圈都显小、层次多显得笨重；改为云撑满 + 右下标记。
- **描边硬编码蓝**：拒绝。不随主题；改主题色（仅云态固定蓝）。
- **释放时按"本地文件名"反推 remoteId**：拒绝。名字不是身份（与 §标签关联原则一致）；用落点表 + 先反查再删。
- **相册级动作只放详情页**：拒绝。入口太深（多选态不渲染），用户找不到；移到主页多选浮层。

## 相关

- 扩展 ADR 0031（云媒体阶段二）。图标口径见 `docs/cloud-media-icon-standard.md`。
- 术语：云图、云相册、固定到本机、释放空间（见 CONTEXT.md）。
