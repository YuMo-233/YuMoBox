# 云同步 × 既有系统 兼容性审查报告

> **性质**：只读静态审查，**不改任何源码**。基线 commit `020eebd`（分支 dv5）。
> **方法**：先把用户真实可达路径按 **5 维度 × 16 场景组**枚举，再逐组核对代码。
> 每条结论附 `文件:行` 证据；代码无法断言的标「需实测」。隐私项按项目决定**记为设计项**。

---

## 一、审查范围与基线

云同步分两套引擎并存：

| 引擎 | 范围 | 决策文档 | 入口 |
|---|---|---|---|
| 配置同步 | tags / tag_groups / tags_recycle / watermarks / config 白名单 | ADR 0030 | `sync/engine/`（`SyncEngine`/`SyncPlanner`） |
| 媒体同步（同步盘） | 照片/视频接入 OneDrive `{ROOT}/album/<相册名>/` | ADR 0031 / 0032 | `sync/media/*` |

本报告审查**媒体同步**与既有系统的兼容性。核心新增状态：
**纯云端图片** `ImageItem.isCloudOnly == true`（本地无文件，`uri = yumocloud://<remoteId>`，`remoteId` = Graph `driveItem.id`）。
这个状态被塞进一个**默认「图片必有本地文件」**的系统里，是绝大多数缺陷的共同根因。

涉及模块：`sync/engine`、`sync/media`、`feature/cloud`、`feature/selection`、`feature/mediaops`、`feature/share`、
`feature/tag`、`feature/secure`、`media/`、`ui/components/PhotoViewerActivity`、`ui/screens/*`。

### 云图三态（报告矩阵的行）

| 态 | 含义 | 本地文件 |
|---|---|---|
| 纯云 `CLOUD_ONLY` | 只在云端，未下载 | 无（uri `yumocloud://`） |
| 已下载 | 云端有 + 本地有文件 | 有 |
| 已释放 `RELEASED` | 曾下载，本地已删、云端保留 | 无（有缩略图缓存） |

---

## 二、兼容性矩阵

行 = 场景组，列 = 云图三态。`✔` 正常 / `△` 降级或行为不一致 / `✘` 失效或数据不一致 / `—` 不涉及。

| 场景组 | 纯云 | 已下载 | 已释放 |
|---|---|---|---|
| S2 删除 | ✘ 剔除不删（P0-4） | ✘ 本地删云端留+复活（P0-4） | ✘ 同已下载 |
| S3 外部改动 | ✔ 可见 | ✘ 网页删→重传（P0-5） | ✘ 网页删→重传 |
| S4 改名 | — | ✘ PATCH 失败静默断链（P0-10） | ✘ 同已下载 |
| S5 多设备 | △ 默认不拉（可取） | ✘ 并发覆盖丢数据（P0-8） | ✔ 每设备独立（符合预期） |
| S6 移动/复制 | △ 先下载/CloudGuard 剔除 | △ 本地移动不同步云端（P1-12） | △ 同已下载 |
| S7 分享 | ✘ 查看器分享低清图（P1-6） | ✔ 网格先下载再分享 | △ 需先下载 |
| S8 标签 | △ 打标签隐式下载（P1-5） | ✔ path 命中 | △ 命中依赖释放前登记 |
| S9 释放/固定 | — | ✘ 释放后被回拉（P0-3） | ✘ 同已下载 |
| S10 排序/查看 | ✔ 同比较器稳定排序 | ✔ | ✔（缩略图档） |
| S12 账号 | ✘ 切账号串号（P0-9） | ✘ 同纯云 | ✘ 同纯云 |
| S13 网络/配额 | △ 配额满永远重试（P1-11） | △ 同纯云 | △ 同纯云 |
| S14 特殊文件 | △ 大小写敏感重复（P1-10） | △ 同纯云 | △ 同纯云 |
| S16 UI 口径 | △ 所有页漏同步中角标 | △ 判据多处不一致 | △ 同纯云 |

（S1/S11 安全模式与 S15 启动 见 §5 专项。）

---

## 三、缺陷清单（按严重度）

### P0 严重

#### P0-1 隐私泄漏：reconcile 把私密相册的云图下载到非私密目录
- **现象**：相册被设为私密（目录 `.名`）且已接入云端后，云端新增图被自动同步**下载到 `Pictures/名`**——该目录**无 `.nomedia`**，会被系统图库索引 → 私密内容外泄到公开相册。
- **证据**：`sync/media/MediaSyncReconciler.kt:174` 写死 `getAlbumPhysicalPath(context, albumName, false)`（`isPrivate=false`）；`albumName` 来自云端缓存（`cached.name`，**无点**，见 P0-2）；`media/FileOperationManager.kt:573-580` 在 `isPrivate=false` 时**跳过** `.名` 查找，兜底 `$baseDir/Pictures/名`。
- **触发条件**：reconcile 遍历 `state.albums`（已接入云相册），私密相册的云目录正在其中 → 必然被处理。叠加 `MediaSyncPlanner.kt:60` 的 `pinned || autoDownloadCloudOnly`。
- **根因**：下载落点判定只认「相册名」，不认「该相册是否私密」。
- **需实测**：Android ≤9 的 legacy 分支持 `isPrivate=false` 归 `Pictures/名`，落点行为需真机确认。

#### P0-2 云相册与隐私相册不合并 → 同一相册两个条目、云图重复
- **现象**：相册「名」被设为私密（目录 `.名`）并已接入云端后，主页同时出现**私密卡**（`name=id=名`，`isPrivate=true`）与**云卡**（`name=名`，`type=CLOUD`），同一批照片两处显示、云图重复。
- **证据**：
  - `feature/album/manager/AlbumLoadManager.kt:201`：`allAlbums = mediaContentManager.albums + mediaContentManager.privateAlbums`——**直接相加**，私密卡从不参与按名去重。
  - `media/MediaContentManager.kt:91-92`（`setCloudContent`）：`localNames = albums.filterNot{type==CLOUD}.map{name}`，`merged = cloudAlbumList.filterNot{it.name in localNames}`——去重基准 `albums` **不含**私密相册（私密因 `.nomedia` 不进 MediaStore，只在 `privateAlbums` 支路）。
  - 私密卡构造：`media/MediaContentManager.kt:592-603`，`id=albumId`、`name=albumId`（**裸名，无点**）；目录才是 `.名`（`secure/SecureModeManager.kt:466-467`，`newName = ".${originalName}"`）。
  - 连带重复：`media/MediaContentManager.kt:538-539` 取图 `cloudImagesByAlbum[id] ?: cloudImagesByName[id]` 按名并入，两张同名卡都拿到云图。
- **根因**：去重的「同名不新增云卡」逻辑只覆盖 `albums`，未覆盖 `privateAlbums` 这条独立支路。

#### P0-3 意图键错位（RELEASED / PINNED 对本地相册失效）
- **现象**：本地相册点「释放空间」后开自动下载，被释放的图**被重新拉回**（空间白释放）；点「固定到本机」对云端新增图**不回拉**（功能半失效）。
- **证据**：写侧用**相册名**——`sync/media/MediaCloudActions.kt:126`（`releaseSpace`）、`:150`（`unpinAlbum`）、`:172`（`pinAlbum`）均为 `album.cloudDriveId ?: album.name`，本地相册 `cloudDriveId==null` → 键 = 相册名。读侧用 **driveId**——`sync/media/MediaSyncReconciler.kt:67-68` 读 `state.localCloudState[cached.cloudDriveId]`。两者永不相等。
- **注**：纯云相册（有 `cloudDriveId`）键匹配、行为正常；受影响的是**本地相册**。

#### P0-4 删除不联动云端 + 复活循环
- **现象**：删除一张已下载云图 → 只删本地，云端那份保留；下轮自动同步（`pinned || autoDownloadCloudOnly`）**重新下载复活**。关闭自动下载时，残留的 `downloadedIds` 又把云占位过滤掉 → 该图在 UI 消失但云端仍在（用户以为删了）。
- **证据**：
  - `feature/mediaops/manager/DeleteOperations.kt:86` 用 `CloudGuard.localOnly(context, selectedImages, "删除")` **剔除云图**（`utils/CloudGuard.kt`），整条删除链（`DeleteOperations` → `PendingDeleteManager` → `MediaDeletion.deleteFilesArchived` → `FileOperationManager.deleteFiles`）**不触碰 Graph、不写 `media_sync_state.json`**（grep 确认无 `writeMediaSyncState`）。
  - `sync/media/MediaCloudActions.kt:261` `deleteCloudCounterparts` 全仓**0 调用点（死代码）**，删除图片「连云端一起删」当前**无任何 UI 入口**。
  - 复活判定：删后本地无、云端有 → `MediaSyncPlanner.kt:57-62`，`pinned || config.autoDownloadCloudOnly` 为真即 `Plan.Download`。

#### P0-5 外部删除会重传
- **现象**：在 OneDrive 网页/桌面端删掉一张**本地已下载**的照片 → 本地文件仍在 → 被判「仅本地有」→ **重新上传**（用户白删）。
- **证据**：`:delta` 从云端缓存移除该项（`MediaCloudScanner.applyDelta:154-164`），本地文件仍存；`MediaSyncReconciler.kt:70` 的 `localImages` 含它、`remoteByName` 无它 → `MediaSyncPlanner.kt:52-55` 判 `Plan.Upload` → `uploadOne`（`MediaSyncReconciler.kt:126-131`）PUT 回原路径。

#### P0-6 云端目录被改名 → 重复下载
- **现象**：网页重命名云端相册目录后，本地同步**重复**（本地旧名文件 + 新名下载）。
- **证据**：`MediaCloudScanner.applyDelta:138-147` 对目录改名是同 id 覆盖 `name`（非删+增）；reconcile 用**新名**过滤本地——`MediaSyncReconciler.kt:65,70` `allLocalImages.filter { it.albumId == albumName }`，本地文件夹/`albumId` 仍是旧名 → 匹配全落空 → 云图判「仅云端有」→ `Plan.Download` 到新名目录。

#### P0-7 云端移动图片 → 旧父残留幻影
- **现象**：网页把图片从一个云相册移到另一个 → 两个云相册**都显示**该图；`pinned/autoDownload` 下重复下载。
- **证据**：`MediaCloudScanner.applyDelta:166-179` 第二遍只往**新父** add/覆盖，**从不从旧父移除**该 `remoteId`。

#### P0-8 多设备并发无乐观锁 → 丢数据
- **现象**：两设备同时改同一张图（如各自改拍摄时间后上传），**后写者整体覆盖**，先写者内容/时间静默丢失，无冲突检测。
- **证据**：`graph/GraphClientManager.kt:190-204` `uploadSmallFile` 有 `ifMatch` 参数但 reconcile 调用点不传（`MediaSyncReconciler.kt:131-132`）；`:482` `uploadLargeFile` 上传会话硬编码 `"conflictBehavior":"replace"`；`patchItemFileSystem`/`renameItem` 亦无 `If-Match`。ADR 0031 明确未采用 `If-Match` 乐观锁。

#### P0-9 切换 Microsoft 账号 → 串号
- **现象**：登出 A、登录 B 后，媒体同步状态（`media_sync_state.json`）**无账号维度**且登出不清 → 仍用 A 的 `deltaLink` 请求 B 的盘 → 把 **A 的云相册显示给 B**；B 的本地图会按 A 的缓存相册名**上传到 B 盘同名目录**。
- **证据**：`auth/MsalAuthManager.kt:201` `signOut` 只 `invalidateToken`，不碰媒体状态；`MediaCloudInventory.kt:48-51` 读 `state.deltaLink`；非 410/404 错误不回退全量（`:55`）→ 请求失败则缓存不变、沿用 A 的数据。`data/MediaSyncModels.kt` 的状态文件无账号字段。

#### P0-10 相册改名 PATCH 失败静默断链
- **现象**：本地把已接入相册改名成功、但云端 PATCH 失败（网络/权限）→ **同步静默失效**，用户以为已同步。
- **证据**：`feature/album/manager/AlbumMetadataManager.kt:299-301`：`try { renameCloud(album, newName) } catch (_: Exception) { }`——吞异常且**忽略返回 Boolean**；`MediaCloudActions.renameCloudAlbumAwait:285-289` 仅成功时更新缓存 `name` → 云端仍旧名、本地已新名 → reconcile 用旧名过滤本地全落空。

### P1 中等

| # | 缺陷 | 证据 |
|---|---|---|
| P1-1 | **同化循环**：`assimilatePublicAlbums` 把 `名` 目录搬进 `.名` 并删源，而 `名` 正是云下载落点 → reconcile 下轮又下回 `名`，反复循环/重复文件 | `secure/SecureModeManager.kt:64-127`；`MediaSyncReconciler.kt:174` |
| P1-2 | **纯云相册可被「设为私密」**：按钮未排除 CLOUD → 点击只登记垃圾 id `cloud_<driveId>` | `ui/screens/AlbumsScreen.kt:145-158`；`feature/secure/manager/AlbumPrivacyManager.kt:88-99,167-171` |
| P1-3 | **关安全模式时目录合并 vs 下载落点冲突**：`makeAlbumPublic` 走 `mergeIntoFewerToMore`，与 reconcile 落点同目录 | `SecureModeManager.kt:560-576` |
| P1-4 | **重名冲突丢一份**：同名不同内容按 `captureMillis` 新者赢，旧版被覆盖，无避让 | `MediaSyncPlanner.kt:65-71` |
| P1-5 | **标签与云图身份缺口**：打标签隐式触发下载；cloudId 槽只在释放前登记 → 从未释放的纯云图在**其它设备**无法被标签命中 | `TagViewModelNew.resolveCloudTargets`；`MediaCloudActions.linkBeforeRelease`；`FilterEngine.identityOrNull`（对 `isCloudOnly` 返 null）。`TagViewModelNew.kt:407-409` 注释与实现矛盾 |
| P1-6 | **查看器分享低清图**：直接分享缓存缩略图（300/1024 档 + 哈希名），与网格页「先 `ensureLocal` 再分享」口径不一致 | `ui/components/PhotoViewerActivity.kt:257`；对比 `feature/share/manager/ShareActions` |
| P1-7 | **云视频直链过期**：ExoPlayer 无 `onPlayerError`，直链约 1h 过期后播放中途停，需退出重进 | `PhotoViewerActivity` VideoViewHolder；`CloudMediaOrchestrator.openCloudVideo` |
| P1-8 | **401 降级无提示**：媒体链路未登录一律「用缓存/跳过」，无统一重新登录提示 | `MediaCloudInventory`/`MediaSyncReconciler.kt:51`；`MsalAuthManager` |
| P1-9 | **相册名无清洗**：云端目录名直接用本地相册名，未 URL 编码、未过滤 `/:*?"<>|` 与保留名 → 接入/改名失败 | `MediaCloudUploader.kt:100,123`；`GraphClientManager.kt:197,481`（**需实测**各字符失败码） |
| P1-10 | **文件名大小写敏感**：配对按精确 Map key，`IMG.jpg`≠`img.jpg` → 可能重复 | `MediaSyncReconciler.kt:66-73` |
| P1-11 | **配额满永远重试**：上传前无配额预检；507 重试 3 次后仅记日志返回 false，不写状态 → 下轮永远重试 | `MediaSyncReconciler.kt:162`；`GraphClientManager` 重试分支 |
| P1-12 | **离线移动两端发散**：离线把已下载云图移到别的相册，云端旧位置那份仍在 → 两端不一致 | `CopyMoveOperations`；`MediaSyncPlanner.kt:103`（`DeleteRemote` 不执行） |

### P2 低 / 观察项

| # | 观察 | 证据 |
|---|---|---|
| P2-1 | delta 删目录后 `localCloudState[driveId]` 成孤儿（未随 `state.albums` 清理） | `MediaCloudScanner.kt:133-136`；`MediaCloudActions` |
| P2-2 | 无本地/云端占用分项统计（设置页仅云端配额） | `SettingsScreen` `DriveQuotaInfo` |
| P2-3 | `downloadFile` 不校验 Content-Type/Length，理论上 HTML 错误页可能落成 `.jpg`（正常 Graph 错误返 JSON 4xx，概率低） | `GraphClientManager.kt:624-647`（**需实测**） |
| P2-4 | 「所有媒体」页 `badgeForImage` 未传 `syncing`/`failed` → 该页纯云图下载中不显示「同步中」角标 | `ui/screens/AllMediaScreen.kt:77` 对比 `AlbumDetailScreen.kt:270-277` |
| P2-5 | 相册云判据多处不一致：多选浮层有 `cloudDriveId!=null` 兜底，详情顶栏没有 | `AlbumsScreen.kt:355-357` vs `AlbumDetailTopAppBar.kt:142-144` |
| P2-6 | 「所有」相册 count 三个互斥来源（含云不含私密 / 含私密不含云）按时序互相覆盖 | `MediaContentManager.kt:401,110-119,625-628` |

### 设计项（**仅记录，不修**）

| # | 项 | 说明 |
|---|---|---|
| D-1 | **私密相册明文上云** | `MediaCloudUploader.kt:67-74` 弹提示「私密相册将明文上传到 OneDrive（云端可读），不做加密」；`CloudMediaOrchestrator.kt:354-357` 未排除私密相册。用户确认后即明文外传。**按项目决定记为设计项。** |
| D-2 | **安全模式本身无加密** | 仅 `.nomedia` + 点号命名；全仓无 AES/Cipher/KeyStore/Biometric。 |

---

## 四、用户点名专项

| 专项 | 结论 |
|---|---|
| **云相册** | 云端 `album/<名>/` 目录即相册；与本地相册**按名配对**。改名/移动/外部删除均有一致性缺口（P0-6/7/P0-10）。 |
| **隐私相册与安全模式** | 见 §5 S1/S11：**不合并（P0-2）**、**下载落点泄漏（P0-1）**、**同化循环（P1-1）**、**可被设为私密的纯云相册（P1-2）**。 |
| **多选菜单** | 主栏「添加到/删除/编辑标签」对纯云图**不禁用**，点后走 `CloudGuard.localOnly` 剔除或先下载；二级栏按 `isCloudOnly`/`isAlbumNameCloudLinked` 动态显隐（`SelectionSecondaryBottomBar.kt:79-80`）。删除语义见 P0-4。 |
| **分享 / 移动** | 网格页分享/移动先 `ensureLocal` 下载（降级可控）；**查看器分享未守卫**（P1-6）。移动是文件级搬移，云端不跟随（P1-12）。 |
| **标签** | 三槽寻址（`uri`/`path`/`cloudId`）；纯云图打标签隐式下载（P1-5）；cloudId 槽登记时机过窄 → 跨设备标签命中缺口（P1-5）。 |
| **标签虚拟相册** | `TagAlbumProvider` 就地构造 `Album(id="tag_<id>", type=CUSTOM)`，**不落盘、无目录**、不可真删；数据源 = 本地 ∪ 云端（`allImages+allVideos+allCloudImages`），纯云图**会出现**，但**前提是有 cloudId 槽**——无槽的云图只进「疑似」分区、不进虚拟相册。 |

---

## 五、16 个场景组逐组结论

| 组 | 场景 | 结论 |
|---|---|---|
| **S1** | 安全模式 × 接入云端 | **✘ 多重缺陷**。① 接入私密相册时云端目录名取 `album.name`（**无点**，`MediaContentManager.kt:595` / `CloudMediaOrchestrator.kt:366-367`）→ 云端 `album/名`，脱离私密命名体系；② 先接入后设私密 → **两个条目**（P0-2）；③ 私密接入后关安全模式 → `makeAlbumPublic` 合并可能与下载落点冲突（P1-3）；④ 私密相册接入后 reconcile 下载落 `Pictures/名`（**P0-1 泄漏**）；⑤ `attachAlbums` 有明文提示、无排除条件（D-1）。 |
| **S2** | 删除语义三分 × 云态 | **✘** 删已下载云图 = 本地删、云端留、可复活（P0-4）；删纯云图 = 被 `CloudGuard` 剔除、**什么都不删**（`DeleteOperations.kt:86-87`）；删已接入相册 = 两端删（`deleteCloudAlbumAwait`）——三种语义入口分散、纯云图无真实删除能力。 |
| **S3** | 外部改动 | **✘** 网页删目录 → 卡变纯本地、云角标消失、`state.albums` 清（`MediaCloudScanner.kt:133-136`），但 `localCloudState` 残留（P2-1）；网页删单图 → **重传**（P0-5）；网页改名 → **重复下载**（P0-6）；网页移动 → **幻影**（P0-7）。 |
| **S4** | 相册改名 | **✘** 正常路径两端同步；**PATCH 失败静默断链**（P0-10）。私密+已接入相册改名同样受影响。 |
| **S5** | 多设备 | **✘** 并发改同图**覆盖丢数据**（P0-8）；A 删已下载图、B 是否复活取决于 B 的 `pinned/autoDownloadCloudOnly`（默认 false，`MediaSyncModels.kt:90`）；A 释放空间 B 仍可见（`media_sync_state.json` 不上传，**符合预期** ✔）；跨设备标签依赖 cloudId 槽（P1-5）。 |
| **S6** | 移动/复制 × 云态 | **△** 纯云图先 `ensureLocal` 或 `CloudGuard` 剔除（`CopyMoveOperations.kt:59`）；已下载图移动只改本地，云端不跟随（P1-12）。 |
| **S7** | 分享 × 云态 | **✘** 网格分享先下载（✔）；**查看器分享直接给缩略图**（P1-6）。 |
| **S8** | 标签 × 云态 | **△** 纯云打标隐式下载；释放后命中依赖释放前登记 cloudId；虚拟相册含云图但需有槽（P1-5）。 |
| **S9** | 释放 / 固定 | **✘** 本地相册意图键错位（P0-3）：释放后被回拉、固定不回拉。 |
| **S10** | 排序 / 查看器两档 | ✔ 云图与本地图走同一比较器 + 文件名稳定次级键（ADR 0031）；查看器两档（网格档秒开 + 超档拉原图）正常。 |
| **S11** | 安全模式同化 × 云落点 | **✘/△** 同化把 `名` 搬进 `.名`，与云下载落点冲突 → 循环/重复（P1-1）。 |
| **S12** | 账号 | **✘** 切账号**串号**（P0-9）；未登录 reconcile 直接 return、不误判（✔）；401 降级无提示（P1-8）。 |
| **S13** | 网络 / 配额 | **△** 429/5xx 已有退避重试（d0071f0）；配额满**永远重试**（P1-11）；离线移动两端发散（P1-12）。 |
| **S14** | 特殊文件 | **△** >250MB 无总量上限、分片失败返回 Err 不静默（✔）；大小写不同名视为两张（P1-10）；下载不校验 Content-Type（P2-3）。 |
| **S15** | 启动恢复 | **△** 冷启动顺序：缓存 → `initialize` → `MediaCloudRepository.refresh` → `loadAlbumData`（内含 `loadPrivateContent`）。reconcile **不查私密相册**（`MediaSyncReconciler` 全文件无私密过滤）→ 已接入私密相册在清单未拉完时也可能被处理（叠加 P0-1）。 |
| **S16** | UI 口径 | **△** 多处判据不一致：见 P2-4/5/6；私密相册未从云角标/云菜单/私密化目标排除（与文档 `docs/cloud-media-icon-standard.md` §4 及安全预期冲突）。 |

---

## 六、静态审查边界（**必须实测才能确认的项**）

以下结论基于代码推断，真机行为待验证：

1. **改名 PATCH 断链**：`AlbumMetadataManager.kt:301` 的静默 catch 是否真会导致云端与本地名长期不一致。
2. **`applyDelta` 移动旧父残留**：Graph 对「文件移动到另一目录」的 delta 项是否真的不回旧父删除事件（若回，则 P0-7 不成立）。
3. **私密目录下载落点**：Android 10+ 落 `Pictures/名`（代码证实），Android ≤9 legacy 分支行为待测（P0-1）。
4. **切账号串号**：A→B 切换后 `deltaLink` 请求的实际错误码（是否恰好 410/404 触发回退，若触发则串号不成立）。
5. **相册名非法字符**：`/:*?"<>|`、保留名、超 255 字符在真机的具体失败码（P1-9）。
6. **HTML 错误页落盘**：下载域返回 200 HTML 时是否被写成 `.jpg`（P2-3，环境坑见记忆「微软下载域 401 BadContextToken」）。
7. **同化循环**：`assimilatePublicAlbums` 与 reconcile 下载是否真的形成无限循环（P1-1 机制已证实，循环需实测）。
8. **安全模式冷启动时序**：Worker 早于 `loadPrivateContent` 运行时 reconcile 的实际行为（S15）。
9. **多设备并发覆盖**：两设备同时上传同路径，Graph 的实际覆盖语义与 id 是否变化（P0-8）。

---

## 七、修复建议方向（仅列出，本次不实施）

按「消除危险动作」优先（项目偏好）：

- **P0-1/P0-2**：让「私密」成为相册的一等属性，贯穿配对/去重/落点判定——私密相册的云同步要么整体排除，要么落点强制 `.名` 目录；列表组装在 `albums + privateAlbums` 处按名去重。
- **P0-3**：意图键统一为 `cloudDriveId`，本地相册在接入时补齐 driveId 或建别名映射。
- **P0-4/P0-5**：引入「已删除」意图状态，或让删除联动 `deleteCloudCounterparts`（该函数已存在，接上即可）；reconcile 增加「本地曾删」判定。
- **P0-8/P0-9**：上传带 `If-Match`（eTag 已在缓存里）；`media_sync_state.json` 加账号标识，登出清媒体状态。
- **P0-10**：去掉静默 catch，失败要回滚本地改名或提示。
