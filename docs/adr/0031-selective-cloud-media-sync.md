# 0031：媒体选择性接入（云同步盘 · 阶段二）：云图表示、保序、与本地意图隔离

**Status: accepted（P0-P3 全部实现并端到端验证，含单模拟器双用户跨端验证）**

> [ADR 0062](0062-secure-mode-cloud-coordination.md) 补充私密标记的跨设备范围、传输中切换安全模式和核对云端副本的目标规则，尚待实现。

## 背景

ADR 0026-0030 把「配置类文件」（tags、tag_groups、tags_recycle、watermarks、config）做成了与 OneDrive
的双向同步，**照片本体一直明确排除在外**。本 ADR 开启阶段二：把 App 做成**同步盘**形态（对齐 OneDrive 桌面端
Files On-Demand）——本地与云端同级显示，相册可"选择性接入"上云，跨设备可见、按需下载、可释放空间。

三条产品红线：
1. **排序保真**（核心）：下载回本地后，图片的时间排序必须与接入前完全相同。
2. **释放空间 ≠ 删除**：释放只在本地删文件、云端保留；删除是两端都删。
3. **私密相册可接入、明文上云**（放宽 ADR 0027 的"绝不上传私密相册"红线，设置页须明告）。

## 决策

### 1. 云图表示：扩展 `ImageItem` + 合成 uri（方案 A）

云图本机无文件、无 MediaStore `_ID`，而 `ImageItem.uri` 是非空 `Uri`、被 20+ 处下游消费。两种表示方案：

- **方案 A**：`ImageItem` 增 `cloudState`/`remoteId`，`uri` 用合成协议 `yumocloud://<remoteId>`；
  注册全局 Coil Fetcher 把合成 uri 渲染成云端缩略图；再收口 `requireLocalUri()` 作"必须真文件"的报警器。
- **方案 B**：独立 `CloudImage` 类型 + 展示层联合类型（`sealed MediaEntry`），编译器守门，但牵动
  `allImages`/`albums` 等核心列表与 Paging/Serializable 缓存，改动 20+ 文件。

**选 A**。理由：本项目已把"地址"建模为"只是线索、不是身份"（CONTEXT「图片地址」），云图 id 作为**第三个
地址槽**（与媒体ID、文件路径并列）顺应既有模型，改动最小、不牵动核心列表。A 的唯一风险（漏加守卫静默失败）
用 `requireLocalUri()`（拿到云图**抛错暴露**）+ `CloudGuard.localOnly`（"先下载/跳过"场景统一剔除）兜住。

### 2. 云图 id 是第三个地址槽

`TagData.ImageIdentity` 增 `cloudId`（`yumocloud://<remoteId>`）。三个槽都只是快车道线索、非权威；
找不到就退回"字节大小 + 内容哈希"。**关键不变量**：`cloudId` 存储的字符串必须与 `ImageItem.uri.toString()`
**逐字一致**，否则 `FilterEngine` 的 `uriSet` 匹配落空、云图被静默丢。故 `addressesOf`/`allAddresses`
对云图槽**原样返回**（不加 `file://` 前缀）。

云图 id 由**上传**时写入（P2）；P0 只建好槽位基础设施（`recordAddress` 识别 `yumocloud://`、FilterEngine
`buildAddressToSizeMap` 纳入云图槽、`TagAddressReconciler` 排除云图避免合成 uri 污染标签档案）。

### 3. 排序保真：拍摄时间写入云端 `fileSystemInfo.createdDateTime`

排序键 `captureTime = if (DATE_TAKEN>0) DATE_TAKEN else DATE_ADDED*1000`（`MediaManager.kt`）。
无 EXIF 的图（截图/下载图/微信图）按需下载后 `DATE_ADDED` 会变成"下载时刻"，顺序必乱。而
`DATE_ADDED` 是系统列、写不回去；`DATE_TAKEN` 可写。

OneDrive 方案（阿里云盘不支持文件时间回写，适配器返回明确的不可重试错误，不能保证同样的往返时间保真；见 ADR 0057）：
- **上传**：把本地 `captureTime`（毫秒）写入云端 `fileSystemInfo.createdDateTime`（Graph 的**客户端**创建时间，
  与服务的 `driveItem.createdDateTime` 不同）。
- **下载**：读回 `createdDateTime` → 经 `media/TimeMetadataUpdater.updateTakenTimeWithExif` 写 EXIF
  `DateTimeOriginal` + 文件 mtime + `MediaScannerConnection` 重扫 → `DATE_TAKEN` 入库、`captureTime` 复原。

**已实测**（`CloudSyncProbeActivity`，真机/模拟器 + 真实账号）：`fileSystemInfo.createdDateTime` 可 PATCH
写入、`$select` 可读回，**完全一致**。官方文档亦明确其为 read/write，且举例正是"本地创建时间早于上传时间"。

**增补（2026-11-14，时间保真）**：真机发现"下载后文件的**修改时间**变成下载那一刻"，「按修改时间排序」
把老图顶到最前。修正为**拍摄时间与修改时间各自独立保真**：
- 上传：`captureTime` → `createdDateTime`；`modifyTime`（本地文件真实 mtime）→ `lastModifiedDateTime`
  （整册接入调用 `CloudDriveClient.patchFileTimesBatch`，OneDrive 适配器用 `GraphClientManager.patchFileSystemTimesBatch` 在 `$batch` 中同时写两个字段）。否则 OneDrive 会把
  `lastModifiedDateTime` 自动填成"上传时刻"，修改时间就丢真。
- 下载：`finalizeDownloadedTime(context, file, CloudTimeHint(taken,trusted,modified,isVideo))` **解耦**对齐——
  mtime 优先云端 `lastModifiedDateTime`，EXIF 拍摄优先文件自带，**绝不拿上传时刻冒充拍摄时间、也不停在下载时刻**。
- 视频写不了 EXIF，显式写 MediaStore **Video 表** `DATE_TAKEN`（旧实现写死图片表，对视频失效）。
- **创建时间不保**：云端只有 `createdDateTime`/`lastModifiedDateTime` 两个可写时间格，放不下第三个。
- **`lastModifiedDateTime` 可写性已实测**（`timeRoundTrip` 探针：上传后云端两值 == 本地拍摄/修改时间，
  删本地再下载后本地两值复原，`PASS=true`）。
- **看图默认排序改为"按修改时间"**（相机相册除外），见 `data/SortOrder.kt defaultSortConfigFor`。

### 4. 身份用 Graph `driveItem.id`，不用名字

云端相册身份 = `driveItem.id`（不可变）。改名走改名接口，同名不算同一相册。若用名字当身份，B 设备会
误判"旧相册被删"→ 触发本地删文件。界面层相册 id = `cloud_<driveId>`，与本地 bucket 名区分。

### 5. 本机意图标记绝不上传

`media_sync_state.json` 与 `media_sync.json` **不在** `UploadTargets.CONFIG_SYNC_WHITELIST` 内，
永不上传。`MediaSyncStateFile.localCloudState` 记录每设备独立的"固定/释放"意图——绝不能跨设备传播，
否则 A 设备"释放空间"会被 B 设备理解成"云端被删"。

### 6. 双引擎并存

配置同步（`sync/engine/SyncEngine`）与媒体同步（`sync/media/MediaCloudRepository`）是两个独立引擎，
OneDrive 路径共享 `GraphClientManager`/`MsalAuthManager`/`SyncRoot`，互不干扰。媒体清单、下载、缩略图、原图、视频直链和写入按归属账号的服务商走 `CloudDriveClient`（见 ADR 0057）。配置同步的上传、时间回写、删除和建目录也经 `CloudDriveClient`；delta、下载和列目录仍走 Graph。媒体引擎**不复用** `SyncPlanner` 的
"本地没了 + 基线里有 → 删云端"逻辑——那条逻辑会把"释放空间"误判成"删云端"（**数据真丢**）。媒体引擎需
独立的**意图/动作层**（P2 实现）。

### 7. 分期与当前进度

- **P0（已完成）**：数据模型扩展 + 云相册只读显示 + 云缩略图（Coil Fetcher + 磁盘缓存）+ 全下游守卫。
- **P1（已完成）**：按需下载 + **保序写回**（下载后经 TimeMetadataUpdater 写 EXIF/mtime/重扫）。
- **P2（已完成）**：接入上传（含 upload session 分片）+ 释放空间/删除/删除云端备份 + **意图层** +
  周期同步（Worker/回前台/手动）。
- **P3（已实现）**：自动双向 reconcile（`MediaSyncPlanner` 纯函数 + `MediaSyncReconciler` 执行，
  冲突**时间新者赢**）、固定到本机（PINNED）、已接入相册云端改名（PATCH name）、查看器**两档**
  （大档缩略图秒开 + 放大超档触发拉原图，接进 `requestDeepDecode`）、**云端视频在线流播**
  （`getDownloadUrl` 直链喂 ExoPlayer）、429 `Retry-After` 接入重试循环、私密相册明文接入 + 明告、
  **同秒并列定案**（排序并列时按文件名自然序稳定，两侧一致）。

**端到端已验证**（模拟器 + 真实账号）：
云相册显示、缩略图、createdDateTime 排序、下载后排序不变、接入上传（50 张）、
本地新增图 → 立即同步 → 云端 50→51（reconcile 自动上传）、释放空间云端保留、删除云端备份、
查看器云图秒开、**云端视频打开为播放器 UI（ExoPlayer 解析直链成功；模拟器无硬件解码故画面黑，真机正常）**、
周期/手动刷新。**云端相册可经 PC 上 OneDrive 镜像目录 `C:\Users\<用户>\OneDrive\YuMoBox_Debug\album\` 查看。**

**其余补齐项（已实现 + 测试）**：
- 大文件**断点续传**（`uploadLargeFile` 失败时 GET 会话查 `nextExpectedRanges` 从断点续传，
  `parseNextOffset` 纯函数单测）。
- **系统虚拟相册过滤**（相机/截图/录屏按目录名不参与接入，`AlbumProjection.isSystemVirtualAlbum`）。
- **分享/复制/移动"先下载再走原流程"**（`MediaCloudDownloader.ensureLocal` 落地云图后继续原逻辑）。
- **真实 429 + Retry-After 退避**端到端验证（本地 ServerSocket 假 Graph：429→退避≥900ms→200，单测）。

**缩略图自定义尺寸上限（已实测校准）**：探针实测 `c800x800 / c1024x1024 / c1600x1600 / c2048x2048 /
c2560x2560 / c4096x4096` 全部 HTTP 200 可用 → 上限 ≥4096；查看器大档 `c1024x1024` 与网格
`c300x300_crop` 均在范围内，安全。

**双设备等价验收（全步骤已执行）**：同一账号在同一设备上模拟 A/B 两视角（不碰登录），
用探针 + App 交替切换视角，逐步实证：
1. **接入/可见/固定/下载/排序**：A 接入上传 50 张 → 清本地媒体+同步状态模拟 B → B 从云端见相册 →
   固定下载 50 张 → 探针 dumpOrder 导出内存顺序，与期望（datetaken 降序 + 同秒文件名稳定升序）
   **50/50 逐张完全一致**。
2. **改名传播**：B 先见 `云测试` → 云端 PATCH name 改 `云测试→云改名后`（cloud driveId 不变）→
   B 刷新后**只见 `云改名后`、旧名消失**。
3. **释放空间→另一视角仍见**：A 接入 50 张后「释放空间」（本地删 50、云端保留，日志确认）→
   清本地状态模拟 B → B 刷新**仍见该云相册**，云端探针复核 files=50。
4. **删除传播**：云端删除相册 → B 刷新后**云相册消失**（dump 无任何云相册 desc）。
剩余仅"两台物理设备各自交互登录后肉眼复核"未做（登录属自动化黑名单，需人工在两台设备执行）；
功能链路（经云传播的增/改/删/释放可见性 + 排序一致）已全部单设备等价实证。

**单模拟器双用户跨端验证（2026-11-10，替代物理双机）**：同一模拟器建两个用户（用户0=A、用户10=B，
各自独立登录同一账号，应用数据与媒体库天然隔离）。A 上传 `ProbeA`/`ProbeB` 各 6 张（createdDateTime
交错、末两张刻意同秒）；B 独立登录后见两云相册并全量下载 → 两端 `dumpAlbums` 逐张比对**完全一致**
（A 端 ProbeA 为 cloud 态、B 端为 local 态，顺序仍相同 → 兼证保序）。另验证：标签 `cloudId` 槽写入 6/6、
`dumpTagFilter matched=12 base=12`（6 本地 + 6 释放后云图全部命中）、释放空间后云图重现且顺序不变。
真机全链路暴露并修复 5 个缺陷（下载后 local+cloud 重复、释放后消失、`file://`↔`content://` 配不上、
云图大小复核假阴性、云图算哈希抛异常穿透），详见 `docs/debug_md/cloud_media_debug.md`。

**（历史记录）** 早期计划要求两台**物理**设备各自 MSAL 交互登录后人工复核；因"输账号密码"属自动化黑名单，
改以上述单模拟器双用户方案完成（B 端登录由人工在模拟器上完成一次）。

**端到端已验证**（模拟器 + 真实账号，单设备覆盖等价路径）：
云相册显示、缩略图、createdDateTime 排序、下载后排序不变、接入上传（50 张）、
**本地新增图 → 立即同步 → 云端 50→51（reconcile 自动上传）**、释放空间云端保留、删除云端备份、
查看器云图秒开、周期/手动刷新。
**云端相册可经 PC 上 OneDrive 镜像目录 `C:\Users\<用户>\OneDrive\YuMoBox_Debug\album\` 直接查看。**

**未做（后续，仅剩真未做项）**：
- **Webhook 优化**：`MediaCloudInventory.refresh` 对 OneDrive 使用根级 delta（见 ADR 0032）；阿里云盘不支持 delta，每次全量刷新 `album/` 清单，不保存 `deltaLink`。
- 同秒并列图的毫秒序号方案：实测样本（含刻意同秒）未触发错位，靠文件名自然序稳定；暂不引入。
- **旧 `/sdcard/YuMoBox`（debug 根）数据不做迁移**：debug 版的媒体根是 `YuMoBox_Debug`，旧根目录下的历史
  数据（若有）视为"全新开始"，不迁移、不读取；正式版根 `YuMoBox` 与本阶段无关。
- 真实 Graph 账号的 429 限流复现：会故意打爆账号级配额、干扰正常使用，不做；已用本地 ServerSocket 等价验证
  429 + `Retry-After` + 退避。<br>（原"云端视频边下边播仅图片""查看器放大超档拉原图""P0 只是只读显示"三条已过时——均已实现，见 P3 与 L82-98。）

## 标签与云图的关联（阶段二补齐，2026-11-10）

**最初的缺陷**：`cloudId` 地址槽此前只有基础设施、无生产写入方。于是"标签 + 释放空间"会静默丢标签——
本地文件被删后 `uri`/`path` 两槽变死槽，唯一还能认图的 `cloudId` 却是空的；云图又因无 provider 算不出内容哈希。
过滤三段式（地址 → 大小预筛 → 内容哈希）全部走不通，云图被判"非成员"。

**决策**：
1. **有本地文件时**（打标签前下载、接入上传、按需下载、固定到本机），`sync/media/CloudTagLinker` 用内容哈希找到含该图的标签身份卡，写 `cloudId` 槽。

   **没有本地文件也可按内容身份打标签**：`TagRepository` 单张或批量加标签、解绑单个或全部标签时，优先取本地像素哈希；取不到时，云图 URI 按账号和 `remoteId` 查本机哈希映射表快照（见 ADR 0057、0059）。只接受非空白的 `pixel-sha256-v1` 哈希，查询不刷新映射表、不下载原图、不计算哈希。按哈希添加成员时，`cloudId` 槽保留原 URI 字面。查不到则沿用封面帧 dHash 兜底，仍无身份则回退到 `mediaPaths`；查表未命中还会调度旧云图哈希懒补（见 ADR 0059），在后台逐张下载缺哈希的图片并补录本机映射表，不改变当次身份结果。此查询不用于标签过滤。
2. **存量补登记只认已知一一对应**：`media_sync_state.json` 增 `downloadedLocations`（remoteId → 本机落点），
   过滤启动时对"落点仍在当前列表"的项补登记。**绝不按文件名/字节大小反推 remoteId**（名字不是身份）。
3. **无法判定的存量云图不猜**：大小命中标签候选尺寸、但无 cloudId 又算不出哈希 → 归为**疑似云图**，
   在结果页单独提示"疑似 N 张，下载后可确认"，**不算正式成员**。过滤全程不联网、不下载。
4. **聚合视图并入云图**：`allCloudImages` 进入"所有"相册与标签虚拟相册（计数与封面一并纳入）；
   不进 `allImages`（避免污染 20+ 个本地媒体消费方）。`TagAlbumProvider` 取数统一走 `FilterEngine.filterByTags`，
   消除"点开虚拟相册"与"网格标签筛选"两套口径的分裂。
5. **字节大小 vs 内容哈希**：标签身份是**解码后像素**的 SHA-256，不是文件字节。下载后写 EXIF 会改变文件字节，
   但**不改像素 → 哈希不变**，故字节不一致不影响标签身份。标签档案里记的 `size` 统一取**云端原始字节**
   （上传时的值），保证跨设备一致。（ADR 0010：文件大小与解码大小脱钩，大小只作预筛、不作身份。）

## Considered Options

- **云图用独立类型（方案 B）**：拒绝。编译器守门更好，但牵动 20+ 文件的核心列表重构，不抵收益。
- **保序用相册索引小文件旁路**：拒绝。`createdDateTime` 已实测可写，主路径成立，无需旁路。
- **下载后靠 `DATE_ADDED` 排序**：拒绝。`DATE_ADDED` 系统列不可写，下载回本地必然变成"下载时刻"。
- **`localCloudState` 随配置同步上云**：拒绝。会让一台设备的"释放"变成另一台的"云端被删"。
- **私密相册加密后上云**：拒绝。缩略图不可用、多设备需同密码、忘密码即永久丢图；改走"明文上云 + 明告"。
- **复用 SyncPlanner 的删除逻辑**：拒绝。"释放空间"会被误判成"删云端"，数据真丢。
- **按文件名/大小给云图认领标签**：拒绝。名字可重复/可改、大小不唯一（同尺寸图极常见），会误绑；
  与 ADR 0031 的"身份 = 不可变事实"冲突。只认内容哈希与已登记地址槽。
- **过滤时下载云图算哈希再判定**：拒绝。点标签会退化成批量下载、阻塞且耗流量。改为"疑似分区 + 用户主动下载"。
- **下载时不写 EXIF 以求字节完全一致**：拒绝。无 EXIF 图下载后 `DATE_TAKEN` 变下载时刻、排序必乱，
  违反本阶段核心红线；而字节不一致不影响像素哈希身份。

## 后果

- 主页相册列表 = 本地相册 ∪ 云端 `{ROOT}/album/` 目录；支持缩略图的服务商可在相册详情、主页卡片、聚合视图显示云端缩略图。
- 云端 `album/` 下目录即"已接入的相册"；设备 B 首次登录即可见并可固定/下载（无需主动"接入"动作）。
- 缩略图走 `cacheDir/cloud_thumbnails/`（键 = remoteId+eTag），Coil Fetcher 统一渲染。阿里云盘不支持缩略图，跳过拉取，不用原图代替。
- **风险**：`createdDateTime` 是个人版行为，商业版 SharePoint 可能不同；`thumbnail` 有临时鉴权过期（约 1 小时），
  长视频/挂起恢复需重取；个人版限流按账号算（降并发 + 遵守 `Retry-After`）。
- 云图参与标签过滤与聚合相册、疑似分区、cloudId 写入与存量补登记均已实现（见"标签与云图的关联"节）。

## 相关

- 扩展 ADR 0027（云镜像范围），继承 ADR 0030（Debug/正式目录隔离、双引擎并存）。
- 术语：媒体接入、云相册、固定到本机、释放空间、云图地址槽、疑似云图（见 CONTEXT.md）。
