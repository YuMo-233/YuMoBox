# ADR 0055：云图按需下载只认 remoteId，不再按相册名重列云端目录

- 状态：已采纳（2026-12-11）
- 相关：ADR 0031（下载时间保真）、ADR 0044（云端删除身份判定）、ADR 0032（云端接入与相册归属）

## 背景

云相册里选中图片点「下载」永远失败（界面提示 `下载失败 N 张`），而同一批图「固定到本机」却能成功。

两条路径落盘完全一样（`CloudMediaDownloadCore.downloadOne` + 同一个相册目录 + 同一套时间 hint），差别只在**怎么把 remoteId 变成可下载的目标**：

- 固定到本机（`MediaCloudActions.pinAlbum`）与周期 reconcile（`MediaSyncReconciler`）：直接吃缓存清单 `media_sync_state.json` 的条目 + `remoteId` 下原图，**不查云端目录**。
- 直接下载（`MediaCloudDownloader.downloadSelected`）与分享/复制前的 `ensureLocal`：把 `ImageItem.albumId` 当路径段拼出 `{ROOT}/album/<名>`，重新列一遍该目录，再在列出的子项里按 `remoteId` 找 dto；找不到记 `云端找不到 <id>（<相册>）`、列目录失败记 `列相册失败 <相册>`，两条都落到 `failCount++`。

而 `albumId` 只是缓存里的**相册名**（`MediaCloudScanner.toImageItem` 把缓存的 `name` 塞进 `albumId`），不是下载所需的身份。于是**手上已有权威句柄 `remoteId`，却绕道做了一次名字→路径的翻译**：这一层对任何偏差都零容忍——云端改名尚未同步回缓存、名字里含 URL 保留字符（拼接 `GraphClientManager.listChildrenExpanded` 的路径段不做编码，`#` 会让请求被截断成「取该目录本身」、非法 `%` 直接解析异常）、目录不在 `album/` 顶层、分页/节流导致整册列失败。任一条成立，这一批**每张**都失败。

## 决策

1. **解析与下载分离**：新增 `CloudDownloadPlan`（`sync/media/CloudDownloadPlan.kt`，纯数据、不联网），把「云图条目 → 下载目标」收成唯一一处：`remoteId` 原样作下载句柄，落点相册名 / 文件名 / 时间 hint 从条目自身与缓存清单取（清单里有同 id 就用清单的值——含 `captureTrusted` 与云端相册真名；查不到退回条目自带的 `name` 与时间，`takenTrusted` 保守取 false，绝不把占位时间写进 EXIF）。
2. **删掉两条按名重列目录的路径**：`downloadSelected` 与 `ensureLocal` 不再调 `GraphClientManager.listChildrenExpanded`，改为一次 `ConfigManager.readMediaSyncState()` 建 `remoteId → (相册名, 条目)` 索引。并发度、进度批次、`inFlightIds` 去重、opToken 提示、失败即弹提示的语义一律不动。
3. **时间口径统一**：`CloudMediaDownloadCore.hintOf` 增加缓存条目与条目两个重载，与 `pinAlbum` 内联构造的 `CloudTimeHint` 逐字同口径（时间保真红线：拍摄时间与修改时间各自独立对齐）。

## 代价与不做

- 每次下载批次/ensureLocal 多读一次 `media_sync_state.json`（已在 reconcile、固定等路径常读），换来不依赖网络列表。
- 不改「删除云端对应文件」（`MediaCloudActions.deleteCloudCounterparts`）与上传去重（`MediaCloudUploader`）里同款的「先列 `album/` 再匹配」：前者失败即早退、不会误删，后者本就按名字做去重；且这两条都没法在本机真机验证，单独留作后续。
- 不缓存「已解析的下载目标」——解析是纯内存计算，没必要。

## 验证

- 单测 `CloudDownloadPlanTest`：无缓存条目也能只靠条目自带字段解析；缓存条目优先（相册真名、文件名、可信拍摄时间/视频标记）；`index` 跨相册建索引、空 remoteId 不入索引。
- 变异目标 `cloud_download_plan`（`scripts/mutation_test.py`）：索引丢空、相册名退回条目、忽略缓存文件名、hint 退回条目四条，均由该单测杀死。
- 跑在云端 CI：`assembleDebug` + `testDebugUnitTest` + `lintDebug` + PR 作用域 mutation；本机不跑 Gradle。

## 相关

- ADR 0044：同一类「身份只能用 remoteId，名字只是兜底」的判定；本 ADR 把这条红线从删除延伸到下载。
- ADR 0031：`CloudTimeHint` 的拍摄/修改时间口径来源。
