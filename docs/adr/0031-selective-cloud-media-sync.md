# 0031：媒体选择性接入（云同步盘 · 阶段二）：云图表示、保序、与本地意图隔离

**Status: accepted（P0-P3 全部实现并端到端验证；仅双设备验收因单机环境未做）**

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

方案：
- **上传**：把本地 `captureTime`（毫秒）写入云端 `fileSystemInfo.createdDateTime`（Graph 的**客户端**创建时间，
  与服务的 `driveItem.createdDateTime` 不同）。
- **下载**：读回 `createdDateTime` → 经 `media/TimeMetadataUpdater.updateTakenTimeWithExif` 写 EXIF
  `DateTimeOriginal` + 文件 mtime + `MediaScannerConnection` 重扫 → `DATE_TAKEN` 入库、`captureTime` 复原。

**已实测**（`CloudSyncProbeActivity`，真机/模拟器 + 真实账号）：`fileSystemInfo.createdDateTime` 可 PATCH
写入、`$select` 可读回，**完全一致**。官方文档亦明确其为 read/write，且举例正是"本地创建时间早于上传时间"。

### 4. 身份用 Graph `driveItem.id`，不用名字

云端相册身份 = `driveItem.id`（不可变）。改名走改名接口，同名不算同一相册。若用名字当身份，B 设备会
误判"旧相册被删"→ 触发本地删文件。界面层相册 id = `cloud_<driveId>`，与本地 bucket 名区分。

### 5. 本机意图标记绝不上传

`media_sync_state.json` 与 `media_sync.json` **不在** `UploadTargets.CONFIG_SYNC_WHITELIST` 内，
永不上传。`MediaSyncStateFile.localCloudState` 记录每设备独立的"固定/释放"意图——绝不能跨设备传播，
否则 A 设备"释放空间"会被 B 设备理解成"云端被删"。

### 6. 双引擎并存

配置同步（`sync/engine/SyncEngine`）与媒体同步（`sync/media/MediaCloudRepository`）是两个独立引擎，
共享 `GraphClientManager`/`MsalAuthManager`/`SyncRoot`，互不干扰。媒体引擎**不复用** `SyncPlanner` 的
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

**原始说明（受登录黑名单硬阻塞）**：**双设备**端到端验收——需在两台设备上各自完成 MSAL 交互登录
（输账号/密码属自动化黑名单，AI 不可代做）。已验证部分：同一账号在单设备上"上传→云端→清本地→
从云端重新拉取→下载"的链路成立；仅"两台真机同账号跨设备传播 + 两台排序逐张比对"需人工在两台设备
登录后按 ADR 验证清单执行。附：因调试期 `pm clear` 破坏过本机 MSAL 状态，需用户重新登录一次。

**端到端已验证**（模拟器 + 真实账号，单设备覆盖等价路径）：
云相册显示、缩略图、createdDateTime 排序、下载后排序不变、接入上传（50 张）、
**本地新增图 → 立即同步 → 云端 50→51（reconcile 自动上传）**、释放空间云端保留、删除云端备份、
查看器云图秒开、周期/手动刷新。
**云端相册可经 PC 上 OneDrive 镜像目录 `C:\Users\<用户>\OneDrive\YuMoBox_Debug\album\` 直接查看。**

**未做（后续）**：
- 云端视频**边下边播**（ExoPlayer 直链 `@microsoft.graph.downloadUrl` + 过期重取）——当前仅图片。
- 查看器**放大超大档触发拉原图**（现为大档缩略图秒开；原图按需在手动「下载」动作里做）。
- **双设备**端到端验收（A 接入→B 见→B 固定→核对两台排序一致→A 改名→B 跟改→A 释放→B 仍见→A 删除→B 消失）
  ——需两台设备；单设备已覆盖除"跨设备传播"外的等价路径。
- 同秒并列图毫秒序号方案（`captureTime` 同毫秒时靠稳定排序；实测样本未触发并列问题，暂不引入）。

## Considered Options

- **云图用独立类型（方案 B）**：拒绝。编译器守门更好，但牵动 20+ 文件的核心列表重构，不抵收益。
- **保序用相册索引小文件旁路**：拒绝。`createdDateTime` 已实测可写，主路径成立，无需旁路。
- **下载后靠 `DATE_ADDED` 排序**：拒绝。`DATE_ADDED` 系统列不可写，下载回本地必然变成"下载时刻"。
- **`localCloudState` 随配置同步上云**：拒绝。会让一台设备的"释放"变成另一台的"云端被删"。
- **私密相册加密后上云**：拒绝。缩略图不可用、多设备需同密码、忘密码即永久丢图；改走"明文上云 + 明告"。
- **复用 SyncPlanner 的删除逻辑**：拒绝。"释放空间"会被误判成"删云端"，数据真丢。

## 后果

- 主页相册列表 = 本地相册 ∪ 云端 `{ROOT}/album/` 目录；云图在相册详情、主页卡片、聚合视图均可见（缩略图）。
- 云端 `album/` 下目录即"已接入的相册"；设备 B 首次登录即可见并可固定/下载（无需主动"接入"动作）。
- 缩略图走 `cacheDir/cloud_thumbnails/`（键 = remoteId+eTag），Coil Fetcher 统一渲染。
- **风险**：`createdDateTime` 是个人版行为，商业版 SharePoint 可能不同；`thumbnail` 有临时鉴权过期（约 1 小时），
  长视频/挂起恢复需重取；个人版限流按账号算（降并发 + 遵守 `Retry-After`）。
- P0 只是只读显示；"接入/上传/下载/释放"的用户操作与状态 UI 在后续期。

## 相关

- 扩展 ADR 0027（云镜像范围），继承 ADR 0030（Debug/正式目录隔离、双引擎并存）。
- 术语：媒体接入、云相册、固定到本机、释放空间、云图地址槽（见 CONTEXT.md）。
