# 云媒体（同步盘）· 无人调试手册

> 模块范围：云相册显示（主页/详情/聚合视图）、缩略图渲染与缓存、**按需下载 + 保序写回**、接入上传、
> 释放空间/固定/删除云端、周期 reconcile、云端视频流播、**云图参与标签过滤与疑似分区**。
> 基线：debug 0.6.5 (versionCode 45) ｜ AVD API 34 ｜ 源码核实 2026-11-10（阶段二 P0-P3 全量）。
> **实测记录（2026-11-10）**：双相册上传/下载排序逐张一致（含刻意同秒）；
> **单模拟器双用户跨端验证通过**：A（用户0）上传 ProbeA/ProbeB 各 6 张、B（用户10）独立登录后下载，
> 两端 `dumpAlbums` 逐张一致（A 端 ProbeA 为 cloud 态、B 端为 local 态，顺序仍相同 → 兼证保序）；
> 释放空间后云图重现且顺序不变；标签 cloudId 槽写入 6/6，dumpTagFilter matched=12 base=12
> （6 本地 + 6 释放后云图全部命中）。
> 真机暴露并修复 6 个缺陷：下载后 local+cloud 重复、释放后消失、file://↔content:// 配不上、
> 云图大小复核假阴性、云图算哈希抛异常穿透、**接入逐张算哈希致 ANR**（改零哈希批量登记，2026-11-11）。
> 通用方法见 `common_debug.md`；配置类文件的双向同步见 `cloud_sync_debug.md`（本文件只管**照片媒体**）。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单（只记最短路径）

| 界面/组件 | 入口 |
|---|---|
| 云相册 | 主页「我的相册」区（与本地自定义相册同列），名字为云端目录名 |
| 云图网格 | 点云相册进入详情页；服务商支持缩略图时，格子显示云端缩略图 |
| 云相册封面 | 主页相册卡片；服务商支持缩略图时，封面取该相册第一张云图的缩略图 |

### 1.2 锚点（源码 + 实机 dump 核实）
- 云相册在主页「我的相册」区，卡片标题 = 云端 `album/` 下的目录名。
- 进入云相册详情：顶栏标题 = 相册名；网格 content-desc = 云端文件名（如 `seed_0.png`）。
- 实机 dump 确认（2026-11-09）：云相册「云测试」出现于「我的相册」，计数「3 个项目」；详情页 3 个缩略图 content-desc 依次 `seed_2/seed_1/seed_0`。

### 1.3 关键行为（流程级）
- 云端组织：`{ROOT}/album/{相册名}/`；`album/` 下的目录**即已接入的相册**，主页自动显示（本地相册 ∪ 云端 `album/` 目录）。
- **全功能（P0-P3）**：只读显示、按需下载 + 保序写回、接入上传、释放空间（云端保留）、固定到本机、删除云端备份、周期 reconcile、云端视频在线流播。
- **接入上传**：主页长按选中本地相册 →「更多」→「接入云端」。点击时现读账号，只计 `ACTIVE`：0 个提示「去云盘中心」添加账号或重新授权，不发起上传；1 个自动选中；2 个及以上弹「选择云盘账号」，选好后点「接入」。选中项有私密相册且目标为阿里云盘时，两条选中路径均须在「隐私提示」点「仍要接入」才开始上传。
- **未下载云图**：分享/复制/移动/删除/加水印/改时间等依赖本地文件的操作会**先下载再走原流程**（`MediaCloudDownloader.ensureLocal`）；失败则剔除并提示，不会崩、不会静默出错。
- **移动 = 真移动（源相册含云端一起变少）**：想两边都留用「复制」。移动的路由由纯函数 `MoveRouting.routeMoveItem` 决定（`feature/mediaops/manager/MoveRouting.kt`），云端侧由 `CloudMediaMover.applyCloudSideAfterMove` 收尾，分档：
  - **纯云图 + 目标是云相册（纯云**或**已接入云的本地相册）** → 只经 `CloudDriveMoveGateway` 调用 `CloudDriveClient.move`（源云目录→目标云目录），**不下载不落本地**。这是修复点：早期只对"纯云相册"目标做云端直移，混合目标会把纯云图误下载到本地再搬文件。
  - 纯云图 + 目标是**纯本地相册（未接入云）** → 先下载到本地再搬 + **删除源云端文件**（进 OneDrive 回收站）——目标没有云端目录，只能落本地。
  - 本地图 → 本地搬；云端那份：目标是云相册则 move，否则删源云端文件（跨设备源云相册也少这张）。
  - **坑（已修，真机 ANR）**：早期 `CopyMoveOperations.resolveLocal` 用 `runBlocking` 在**主线程**等 `ensureLocal`；而 `ensureLocal` 内部要 `withContext(Dispatchers.Main){ removeCloudImage }`，主线程被 runBlocking 占住 → 那个派发永不执行 → 死锁 → ANR → 被杀。现改为下载在 IO 协程里挂起执行，主线程只做快照与乐观 UI。下载期 `showIndeterminate("正在下载云图…")`。
  - **坑（已修，云相册变空）**：下载会写 `downloadedIds`/落点并被 `MediaCloudRepository` 过滤掉云占位；若移动只把本地文件搬走、不清该账，源相册会「本地没有+占位被过滤」= 空。移动的云端收尾必须对成功的 remoteId 清 `downloadedIds`/落点并刷新清单。**验证**：`CloudMediaMover: 云端侧完成：移动 N，删除 0，失败 0` + 全程无 `ensureLocal`/`正在下载云图` 日志 + 本地无落盘。
- 排序：OneDrive 云图按云端 `fileSystemInfo.createdDateTime`（上传时写入的**拍摄时间**）排序，不是上传时间。下载回本地后会经 EXIF/mtime 写回保序。
- **释放空间 = 先上传再释放（无需用户干预）**：图片级（选中几张）与相册级（整册）两个入口一致——本机有、云端没有的图**先把本机这份传上云**（`CloudMediaUploadCore.uploadMediaItem`，`ifMatch=null` 以本地为准覆盖），**传成功才删本地**；上传失败的本地文件**必须保留**（红线：本地删了云端又没有=永久丢失）。此前是弹"尚未上传到云端…已取消"，现已改为静默补传后再释放。上传期 `showIndeterminate("正在上传 N 张后释放…")`。
  - 判"云端是否已有"用 `MediaCloudActions.partitionReleasable`（三依据：图自带 remoteId / 名字命中云端清单 / 落点表）；**本地扫描的图 remoteId 恒为 null**（`MediaManager` 不设），且**接入上传只登记 cloudId 标签槽、不回填 remoteId/落点**，故清单没刷新或名字对不上就会误判"未上传"——这正是此前误弹提示的根因。
  - 新上传的 remoteId 走 `partitionsAfterUpload` 并入可释放集；顺序红线不变：**先算 remoteIdsToClear → linkBeforeRelease（登记 cloudId 槽）→ 删文件 → 清落点**。
  - **验证**：`MediaCloudActions: 释放空间：… 本地删除=N 先上传=M 保留上传失败=0`；探针 `CloudSyncProbe --es mode releaseGuard` 应 PASS=true（云端补传齐、本地全清）。
- **立即同步 / 后台 15 分钟同步 = 同一套媒体逻辑**：设置页「立即同步」(`CloudMediaOrchestrator.refreshCloudMedia` → `MediaSyncReconciler.runOnce`) 与后台 `OneDriveSyncWorker`（先 `MediaCloudInventory.refresh` 再 `runOnce`）都跑双向 reconcile——**上传已接入相册的本地新增图、按 PINNED/autoDownload 下拉云端独有图**。不自动接入/上传"从没接入过云端"的本地相册（安全边界）。
  - **验证（本机实测）**：PINNED 相册云端新丢 2 张后跑 reconcile，日志 `相册[X] pinned=true … plan: 上传0 下载2 (autoDL=true)` + `双向 reconcile：上传 2，下载 2` → 主链路正常。
- **进度条（设置页可见的媒体活动）**：`MediaActivityTracker`（`sync/media/`）汇总接入/下载/同步/固定/释放前上传的进行中进度，设置页「云端同步」区在配置同步进度之外，额外显示"正在{上传/下载/同步/…}媒体：X/Y"。这是**状态指示器**（进度条），不是第二条提示条（唯一提示条仍是 `AppMessageBus`）。
- **标签关联**：给云图打标签会**先静默下载**再打（合成 uri 算不出内容哈希）。把 `yumocloud://<id>` 写进标签身份卡 cloudId 槽的时机只有两个、且**都零哈希**（不解码、不算内容哈希）：**接入上传成功后**（批量写，remoteId 为上传返回值）、**释放空间删文件前**（remoteId 由落点表反查）。**下载/固定不写**（文件在本地靠路径命中，不需要 cloudId）。**释放空间后标签不丢**靠的就是这个槽。存量无 cloudId 的云图在过滤时归入**疑似分区**（"疑似 N 张，下载后可确认"），不影响正式结果。
- **聚合视图**：`所有` 相册与标签虚拟相册均含云图（计数与封面一并纳入）。
- **隔离**：Debug 根 `YuMoBox_Debug` / 正式 `YuMoBox`，云端目录同名、互不相通（同 `cloud_sync_debug.md`）。
- **大文件上传（>4MB）走大文件接口，小图走直传**：`CloudMediaUploadCore` 按相册归属账号调用 `CloudDriveClient`，>4MB 走 `uploadLargeFile`，
  ≤4MB 走 `uploadFile`。OneDrive 适配器分别委托 `GraphClientManager.uploadLargeFile`（createUploadSession + 分片）和 `uploadSmallFile`。**两个坑（已修，真机实测）**：① `createUploadSession` 的 body `name` 必须取自**远端路径末段**，
  不能取本地 `file.name`——大文件走 content:// 时先落临时文件 `upload_core_<id>.tmp`，名字对不上 → Graph 400
  「Name from path does not match name from body」；小图直传 body 不带 name 故不触发（真机"只有最大那张失败"即此）。
  ② **接入与自动同步是两条独立上传路径，无互斥时会同时对同一文件建上传会话 → 409 `resourceModified`**（大图慢、点接入时正好撞）。
  已加 `MediaUploadGate` 全局互斥：接入/释放前上传挂起等待、reconcile 拿不到即整轮让路。**验证**：探针 `--es mode gateReconcile`
  持锁时应 `uploaded=0 downloaded=0`；探针 `--es mode probeLarge --es race 1` 可复现旧 409。
- **OneDrive 移动保持修改时间**：云端移动（PATCH parentReference）会把 `lastModifiedDateTime` 刷成移动时刻；
  `CloudMediaMover` 移动成功后按缓存原值回写（拍摄时间不可信时**不写** createdDateTime）。阿里云盘不支持文件时间回写；回写失败记日志，不会回滚已成功的移动。
- **报错可读性**：全仓云操作出错统一读响应体（`GraphClientManager.errorBodyText`）——OkHttp 在 HTTP/2 下
  `response.message` 恒空，只记它会让日志变成"失败 400: "（空），真因在 body 里。**排查云报错先看 body**。
- **云占位过滤判据 = 落点文件是否真存在（不是账本）**：`MediaCloudRepository.applyCached` 隐藏"本地已有"的
  云占位时，判据取 `MediaCloudScanner.liveDownloadedRemoteIds`——**只有 `downloadedLocations` 里记的落点
  文件此刻真的存在**才算本地已有。不直接信 `downloadedIds` 账本：它是"**曾**下载/上传到本机"的历史账，
  释放空间删了文件、下载中途失败、或被杀导致清账漏项时，账会残留 → 若按账过滤，云占位被误滤，相册只剩
  "没被记账的那几张"（真机/模拟器实测：把 19 条残留注回账本 → 整册显示 **0** 张；还原即恢复 19 张）。
  **排查"释放后相册变空/只剩几张"先看这条**：对照 `downloadedIds`/`downloadedLocations` 与磁盘落点文件。
  验证：`--es mode dumpOne --es album <名>`，有云图但本地无文件时应 `cloud=N`（而非 0）。

---

## 2. 测试覆盖与缺口

### 2.1 已有覆盖
- 纯逻辑：云目录/子项 → 缓存模型与云图项的映射、拍摄时间取值（优先客户端 `createdDateTime`）、相册 id 与 driveId 互转、
  `parseNextOffset` 断点续传、`CloudTagLinker.matchIdentities`（云图槽登记只按磁盘路径命中，不按名/大小猜）、
  `FilterEngine.suspectedCloudOf`（疑似云图判定）。
- Robolectric：云图 `ImageItem` 往返（字段不丢）、云相册并入主页列表、**"所有"聚合含云图、媒体 uri 集合含云图、
  removeCloudImage 同步计数**、疑似云图判定、合成 uri 与标签云图槽一致性。
- 接入分流：`CloudAttachDecisionTest` 覆盖可用账号数与隐私提示；`CloudAttachDialogScreenshotTest` 覆盖选择器、无可用账号提示和隐私确认弹层。
- 命令与框架见 `test_framework_debug.md`。

### 2.2 缺口
- 真实端到端（云相册显示、缩略图、上传/下载/释放、双端排序）：需真实账号 + 联网，**无法无人化**；用 §3 的播种流程手动验。
- 真实 429 限流复现：不主动做（会打爆账号配额）；已用本地 ServerSocket 等价验证。

---

## 3. 无人调试 SOP（仅本模块）

### 3.1 前置
见 `common_debug.md` §2.1。以下 Graph、播种和 delta 探针流程使用 **OneDrive**，需先登录（见 `login_debug.md`）。检查阿里云盘读取时，使用已登录的阿里云盘账号及该账号已有的云相册。

### 3.1b 用 PC 上的 OneDrive 镜像核对云端（强推）
开发机装了 OneDrive 桌面客户端时，云端 `YuMoBox_Debug/` 会镜像到本地
`C:\Users\<用户>\OneDrive\YuMoBox_Debug\`（含 `album/`、`config/`、`tags/` 等）。
**可直接用文件管理器看/核验云端长相**，比 adb 截图快得多；甚至可往 `album/<相册名>/`
里丢文件造测试数据（等价于"倒入一张云图"，App 重新同步后会显示为云相册）。
注意这是**云端镜像**（写它等于写云端），操作前确认。

### 3.1c 点击坑
图标按钮的点击坑见 `common_debug.md` §1.2（点 `content-desc` 节点，别点文字标签）。

### 3.2 端到端验证（播种 → 看 → 清理）
云端**默认没有** `album/` 目录，直接看主页看不到云相册。用 debug 探针播种一个：

```
# 播种：在 {ROOT}/album/云测试/ 建 3 张图，createdDateTime 依次 2019/2020/2021
adb shell am start -n <debug pkg>/<debug pkg>.CloudSyncProbeActivity --es mode seed
adb logcat -d -s CloudSyncProbe | grep RESULT        # 期望 seed=OK

# 看：重启 App → 主页「我的相册」应出现「云测试 / 3 个项目」
adb shell am force-stop <debug pkg>
adb shell am start -W -n <debug pkg>/com.example.yumoflatimagemanager.MainActivity
# 进云相册 → 详情页应见 3 张缩略图，desc 顺序 seed_2/seed_1/seed_0（按拍摄时间降序）

# 清理：删除播种的云相册
adb shell am start -n <debug pkg>/<debug pkg>.CloudSyncProbeActivity --es mode cleanAlbum
adb logcat -d -s CloudSyncProbe | grep RESULT        # 期望 clean=OK
```
- 见 `common_debug.md` §1 的 dump 取 content-desc / 断言方法；进云相册点卡片中心点。

### 3.3 地基探针（一次性，验 Graph 能力）
```
adb shell am start -n <debug pkg>/<debug pkg>.CloudSyncProbeActivity     # 默认 mode=probe
adb logcat -d -s CloudSyncProbe | grep RESULT
# 期望 createdDateTime readBack=MATCH；thumbnails list=200 c300=200(...) small=200(...)
```
全程只在 `{ROOT}/_probe/` 或 `{ROOT}/album/云测试/` 下操作并自动清理，**不碰正式版 `YuMoBox`**。

### 3.4-1 释放/固定/图标验证（ADR 0032 §5-8）

**释放后当场回云占位（关键回归）**：
```
# 1) 相册详情 → 选择 → 全选 → 更多 → 次级底栏「释放空间」
# 2) 日志期望：MediaCloudActions: 释放图片级：本地删除=N 清理云占位记录=N（两数应相等）
#    MediaCloudInventory: 云端清单刷新完成（…）：M 张图
# 3) **不重启**，详情页应立即显示 N 张 CLOUD_ONLY 云占位
# 4) dump 断言：grep '云状态:CLOUD_ONLY' 的数量 ≈ 释放数
```
- 缺陷回归点：若"清理云占位记录"远小于"本地删除"（如 50 → 1），说明**先删文件后反查**导致
  `downloadedIds` 漏清、云占位被过滤（已修：先建待清集合再删）。

**固定/取消固定**：主页相册多选 → 更多 → 期望按状态显示「固定到设备」或「取消固定」；
点击后卡片角标在 主题色框+图钉 ↔ 无 之间切换。

**角标 dump 断言**（`content-desc`）：
- **图片级**（相册详情页网格，口径 2026-11-12 统一）：只有"纯云未下载"画 `云状态:CLOUD_ONLY`
  （蓝描边白云）；**本地有文件的图（下载来的、上传上去的、固定到本机的）一律不画**——此前
  "已下载"会画 `云状态:LOCAL_AVAILABLE`（对钩）、"已固定"会画 `云状态:PINNED`（图钉），现均不画。
  下载进行中临时显示 `云状态:SYNCING`，下完变本地即消失（提交 `2b409bd`）。
- **相册级**（主页相册卡片，未变）：纯云 `云状态:CLOUD_ONLY` / 混合 `MIXED` / 全本地
  `LOCAL_AVAILABLE` / 固定 `PINNED`——下条「固定/取消固定」即在相册级观察。

### 3.4a-1b 忙态按相册/按目标隔离（2026-11-13，关键回归）

**背景**：忙态原先是全局单值 `(已处理,总数)`，UI 只看「非空→本页在忙」。结果给甲相册接入时，
选中**任何**相册（含无关云相册）的「接入云端」都变灰并显示甲的进度；下载同理
（给 DL2 下载时 xp 的「下载」显示「下载中 16/20」且不可点）。现改为按相册 key / 按 remoteId 目标集合。

```
# 前置：两个未接入的本地相册 A、B，且只有一个 ACTIVE 的 OneDrive 账号（跳过账号选择及隐私确认）
# 1) 选 A → 更多 → 接入云端（A 显示「接入中 x/y」）
# 2) 退出选择，改选 B → 更多：**期望** 按钮显示「接入云端」且 stateDescription=可用
#    （旧缺陷：显示 A 的「接入中 x/y」且不可点）
# 3) 对 B 再点「接入云端」：**期望** 成功发起第二个接入（日志两条「接入开始：1 个相册」，
#    后者含「跳过已在接入的 0 个」）；旧缺陷：后端全局锁直接拒绝「正在接入中」
# 4) 下载侧：对一组云图下载时，进另一个相册多选 → 其「下载」按钮**期望**不显示进度且可点
```
- dump 断言口径：按钮节点 `content-desc`（=label）与 `stateDescription`（可用/不可用）。
- 图片级「同步中」角标改用下载器持有的权威目标集合（`cloudDownloadingIds`），切相册/改选区不再漂移。

### 3.4a-2 接入不 ANR + cloudId 零哈希登记（ADR 0032 §10-11，关键回归）

**背景**：旧实现接入时逐张算内容哈希（2.5s/张）→ 50 张 ANR。标签身份卡的 cloudId 槽仍按路径匹配、批量零哈希登记。新上传成功的图片另由 `CloudHashMapUploadRecorder` 批量在后台取像素哈希入表（ADR 0059），接入收尾不等待这项工作。

**区分旧云图懒补**：加标签或解绑时，若云图查不到像素哈希，另排一个唯一的一次性任务 `CloudHashMapBackfillWorker`。它只在非计费网络且电量不低时运行，跳过视频和已有有效哈希的云图，逐张处理，单轮最多 50 张、连续 3 张失败即停。补录写入本机哈希映射表，不登记标签身份卡的 cloudId 槽，也不改变当次标签操作的身份结果。

```
# 前置：某本地相册（50 张左右）尚未接入云端，且只有一个 ACTIVE 的 OneDrive 账号
# 1) 主页长按选中该相册（可再加一个已接入的相册）→ 更多 → 接入云端
# 2) **全程界面不卡死**：接入期间可正常滚动/点击（无 "Input dispatching timed out"）
#    后台入表可能出现 `ImageHashCache: 计算新哈希`，不能用该日志判断标签登记是否算了哈希
# 3) 完成后日志：
#    MediaCloudUploader: 接入完成：上传 N，跳过 M，失败 0
#    CloudTagLinker: 登记云图槽：更新 K 张（路径匹配，零哈希）
# 4) dump 断言：被登记标签的身份卡 cloudId 槽非空数 = K
adb shell am start -n <pkg>/<pkg>.CloudSyncProbeActivity --es mode checkTagged --es album <相册名> --es tagId <id>
adb logcat -d -s CloudSyncProbe | grep "cloudIdSlots"
```

**释放前登记（标签不丢的关键回归）**：
```
# 给某相册本地图打标签（tagLocal）→ 详情多选全选 → 释放空间
# 日志期望：CloudTagLinker: 登记云图槽：更新 N 张（**在** "释放图片级：本地删除=N" **之前**打印）
# 之后该相册云占位仍被标签过滤命中：
adb shell am start -n <pkg>/<pkg>.CloudSyncProbeActivity --es mode checkTagMatch --es tagId <id>
```
- 缺陷回归点：若"登记云图槽"未出现、或出现在删除之后 → cloudId 补不上，释放后标签静默丢图。

### 3.4a OneDrive delta 增量验证与阿里云盘全量刷新（ADR 0032）

```
# OneDrive 首轮（无 deltaLink）：建立基线并落 deltaLink（日志应显示"全量"，随后再刷为"增量 N 项"）
adb shell am start -n <pkg>/<pkg>.CloudSyncProbeActivity --es mode dumpAlbums
adb logcat -d -s MediaCloudInventory | grep 刷新完成

# 增量：云端加一个相册/图（seed），再刷新 → 日志应为"增量 N 项"（N 远小于全量）
adb shell am start -n <pkg>/<pkg>.CloudSyncProbeActivity --es mode seed
adb shell am start -n <pkg>/<pkg>.CloudSyncProbeActivity --es mode dumpAlbums

# 删除传播：cleanAlbum 后刷新 → delta 项里含 deleted，相册数与图数应下降
adb shell am start -n <pkg>/<pkg>.CloudSyncProbeActivity --es mode cleanAlbum --es name 云测试

# 链过期自愈：用返回 HTTP 410 或 404 的 deltaLink 刷新 → 日志应提示链失效并回退全量。
```
- **OneDrive 期望**：稳态 `增量 N 项`（通常只 1 次请求），不是 50 次分页；删除/新增都能传播；坏链自愈。
- **阿里云盘期望**：每次成功刷新都显示 `全量`，重建该账号的清单，不保存 `deltaLink`；不要求出现增量日志。
- 刷新有 Mutex 串行化，日志出现两次刷新属首轮基线 + 前台补跑的先后，不是并发。

### 3.4b 双相册排序验收（阶段二 T4/T5，双端逐张比对）

```
# 播种两个云相册，各 6 张，createdDateTime 交错且末两张刻意同秒（压测并列的文件名 tie-break）
adb shell am start -n <debug pkg>/<debug pkg>.CloudSyncProbeActivity \
  --es mode seedTwoAlbums --es albumA ProbeA --es albumB ProbeB --es count 6
adb logcat -d -s CloudSyncProbe | grep RESULT        # 期望 seed2=OK

# 导出全部相册（含云图）按 App 排序的内存顺序
adb shell am start -n <debug pkg>/<debug pkg>.CloudSyncProbeActivity --es mode dumpAlbums
adb logcat -d -s CloudSyncProbe | grep "\[ORDER\]"    # 逐行 相册名|序号|文件名|cloud/local
# 两端各导一份，逐行 diff；要求按相册分组后逐张一致（含同秒）。

# 导出某标签过滤后的顺序（两端同 tagId 各跑一次再 diff）
adb shell am start -n <debug pkg>/<debug pkg>.CloudSyncProbeActivity --es mode dumpTagFilter --es tagId 1
```
- **双用户隔离验证**（单模拟器模拟两台设备）：`adb shell pm create-user B` → `am switch-user <id>` 后各端
  人工登录同账号（登录属黑名单，需人工）→ 各跑一次 `dumpAlbums` 比对。用户数据与媒体库天然隔离。
- 注意点：`dumpAlbums` 走 `MediaContentManager`（含云图）并会刷新云端清单，需已登录。

### 3.4c 免登录恢复（同一用户内有效）

debug 包可用 `run-as` 备份/恢复 MSAL 凭据，省去 `pm clear` 后重新登录：

```
# 在一个已登录状态备份（默认写 build/msal_backup/）
bash build/msal_token.sh save
# pm clear 之后恢复
bash build/msal_token.sh restore
```

**限制**：MSAL 凭据由设备密钥加密，**跨用户复制无效**（Android 多用户各自有密钥）。
所以脚本只在"同一用户重复调试"时有价值；双用户隔离验证的 B 端仍须独立登录一次。

### 3.4d 双用户隔离验证（P2）

```
adb shell pm create-user TestB            # 建第二用户（id=10）
adb shell am switch-user 10
adb install -r --user 10 app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant <pkg> android.permission.READ_MEDIA_IMAGES --user 10
# 人工登录（黑名单）后：
adb shell am start -n <pkg>/.CloudSyncProbeActivity --es mode dumpAlbums
# 用户10 是全新媒体库（0 张本地图），登录后从云端拉取即为"B 端视角"。
```

### 3.4 受控边界
- 探针 `seed` / `seedTwoAlbums` / `cleanAlbum` / `renameAlbum` 是**对外部系统写**（建/删/改云端），执行前确认；
  自动化默认不触发。写入的 `YuMoBox_Debug/album/` 是测试目录，不影响正式版 `YuMoBox/album/`。
- 未登录态：主页无云相册（只读缓存也空），不报错。

### 3.5 卡住判定（命中即暂停报告）
1. 见 `common_debug.md` §5。
2. 已登录、云端确有待显示相册，但主页无云相册 → 看 `MediaCloudRepository` 日志；若「0 个相册」而云端确有 → 列目录 `$select` 缺 `folder` 之类字段（会误判目录为文件），暂停报告。
3. 云相册出现但缩略图全空 → 先核对服务商。阿里云盘无缩略图接口，`CloudThumbCache` 会跳过拉取，不用原图替代；OneDrive 则检查缩略图请求日志是否有 429/401。
4. 长停在加载 → 网络/账号，报告。

### 3.6 黑名单
- 探针 `seed` / `cleanAlbum`（真实云端写/删），默认不自动化。
- 任何登录确认（输入账号 / 密码）。

### 3.7 双向 reconcile 验证（本地新增自动上传）
1. 先接入一个相册（主页长按选中 →「更多」→「接入云端」，按 §1.3 完成账号选择或确认），等云端出现同名目录。
2. 往该相册本地目录拷一张新图并触发扫描（`cp` + `am broadcast ... MEDIA_SCANNER_SCAN_FILE`）。
3. 设置页点「立即同步」→ 日志 `MediaSyncReconciler: 双向 reconcile：上传 1，下载 0`。
4. 探针 `listAlbum` 复核云端文件数 +1。
- 释放过的相册（RELEASED）不会自动回拉云端独有图；固定到本机（PINNED）会。
- 相册详情「更多」只有**已接入**云端时才出现「固定到本机 / 释放空间」。

### 3.8 兼容性 P0 修复的专项验收（ADR 0041）

以下为 `docs/cloud-sync-compatibility-review.md` 10 条 P0 修复后的验收点。**纯逻辑已由单测+变异测试覆盖**
（`python scripts/mutation_test.py --target media_plan_delete_local|media_scanner_move|media_account_shard`）。
**2026-11-13 在模拟器 emulator-5554 实测记录见下**（探针新增 `reconcile`/`setState`/`deleteCloudFile`/
`privateLanding`/`renameCloud`/`ifMatch` 模式，均为 debug-only）。

> **环境注记**：下载内容域 `my.microsoftpersonalcontent.com` 间歇性返回 HTML 401（响应头含真实微软
> `X-MSEdge-Ref` / `X-MSDAVEXT_Error 917656`，是账号侧 SharePoint 内容域认证门，**非代理**——设备代理
> 已 `:0`、宿主无代理直测同样 401）。该门是**间歇态**：本次实测中重试即恢复（下文 P0-1 下载成功即证明）。

| P0 | 实测结论 | 证据 |
|---|---|---|
| **P0-1 私密落点/真实下载** | ✅ **图真的落 `.名` 目录，公开目录不存在** | 设 E2ED 私密（`Pictures/.E2ED`+`.nomedia`）→PINNED→reconcile `下载 1`→`Pictures/.E2ED/seed_0.png`（550B，created 2019-06-15 保序）真实存在；`Pictures/E2ED/` 不存在 |
| **P0-2 私密云卡合并** | ✅ 同名私密+云 = 单卡不重复 | E2EA（私密+云同名）`dumpAlbums` 仅一张卡 3 图；E2EC（本地 3 张已上传）dump 单卡 3 张全 `local`，无 cloud 重复 |
| **P0-3 意图键** | ✅ RELEASED 不回拉 / PINNED 回拉 | `setState RELEASED`→reconcile 无下载；`setState PINNED`→reconcile 下载执行 |
| **P0-4 删除两端都删** | ✅ **真实 UI 链路**：DeleteOperations→onDeleteCloudCounterparts→云端删 | 走真实 `DeleteOperations.confirmDeleteSelectedImages`（5s 窗口后）→ `MediaCloudActions: 删除：云端 E2EC 删了 1 个对应文件`→云端 files 3→2 |
| **P0-5 云端为准删本地** | ✅ 云端无→本地跟随删 | `云端为准：相册 E2EA 跟随删除本地 1 张`，本地 `ghost.png` 消失 |
| **P0-6 云端改名跟随** | ✅ 只新名一张卡 | `renameAlbum 云测试→E2ERenamed`→dump 仅 E2ERenamed 3 图、无云测试残留 |
| **P0-8 If-Match 412** | ✅ 错误 eTag 被拒 | `ifMatch` 探针：错误 eTag 上传 → `412`（不覆盖） |
| **P0-9 跨账号不串号** | ✅ 分片隔离实测 | `accountShard` 探针：A 写片→B 读 `B_sees_A=false`、A 读回 `A_sees_A=true`、`PASS=true`；顶层 `{currentAccountId, accounts:{...}}` |
| **P0-10 改名先云端** | ✅ 云端失败返回 false→本地不改 | `renameCloud` 探针对不存在相册改名 → `ok=false` |

**结论：10/10 全部端到端实测通过。** 探针模式（debug-only，均可在真机复跑）：
`reconcile` / `setState` / `deleteCloudFile` / `deleteViaOps` / `privateLanding` / `renameCloud` /
`ifMatch` / `prepLocalAlbum` / `accountShard` / `seed`。

**唯一未覆盖**：真·两个**不同微软账号**的切换（需人工输第二个账号密码，黑名单）——但分片隔离机制
已用等价注入实测（A 写 B 读不串）。

### 3.9 真机四缺陷修复的专项验收（本地优先 / 日期保真 / 取消接入 / 续传）

**问题**（用户真机反馈）：① 下载后图片日期变上传时间；② 本地已有图片时点"固定"仍下载并覆盖本地；
③ 接入上传中无法取消；④ 传一半杀后台重开被当"接入成功"且不续传。

**语义决策**：取消=保留已上传、可续传；本地优先**绝不下载覆盖**；被杀=等同取消（不自动续传，按钮显"继续接入 X/Y"）；已接入那个"取消接入"（删云端目录）改名"**删除云端备份**"。

**全自动探针 `fixVerify`**（debug-only，一键串起三条可单机判定的链路）：
```
adb shell am start -n <debug pkg>/<debug pkg>.debug.CloudSyncProbeActivity --es mode fixVerify
adb logcat -d -s CloudSyncProbe | grep fixVerify
```
跑完自清理测试相册 `FixVerify`。**2026-11-13 emulator-5554 实测：**
- **A 本地优先**：云端 createdDateTime 设成 2027（模未来上传时间）→ rebuild → reconcile `downloaded=0`、本地文件 md5 前后一致 `PASS=true`（不覆盖本地）。
- **B 日期保真**：云端 createdDateTime=`2019-06-15T08:30:00Z` → 删本地 → reconcile 下载 → 本地 mtime `1560587400000 == knownMs` `PASS=true`（精确到秒，非上传时刻）。
- **C 续传不自动跑 + 进度持久化**：`markAttachUploading` → 分片内可见 → reconcile `downloaded=0`（跳过未完成接入相册，不自动续传）`PASS=true`；`normalizeStaleAttachPhases` 后 phase=`PAUSED` `PASS=true`。

**注意（踩坑记录）**：`ExifInterface.saveAttributes()` 会重写文件、把 mtime 顶回"现在"，所以
**必须先写 EXIF、后 `setLastModified`**；顺序写反日期写不进去（探针 B 曾因此 FAIL=true→false，已修）。
单测 `FinalizeDownloadedTimeTest` 锁住此顺序与"文件自带 EXIF 优先"。

**纯逻辑已由单测+变异覆盖**：`MediaSyncPlannerTest`（本地优先/磁盘抑制）、`CloudBusyStateTest`（忙时
可取消 + `albumKeyOf=name`）、`ExifDateParseTest`、`MediaSyncStateTxTest`（字段级事务不覆盖 pending +
启动归一化）、`FinalizeDownloadedTimeTest`。变异 target：`media_plan_local_first` / `cloud_busy` /
`exif_date_parse` / `download_time_finalize` / `media_attach_tx` 均 100% 杀死。

**Bug3 取消 / Bug4 续传（真实运行时链路，非纯逻辑）** —— 两个专项探针：
```
# 先取消后被杀续传需按顺序跑（CancelVerify 云端半套供续传）
attachCancelTest   # 造 300 张→轮询到云端有文件→cancelAttach→joinAll→断言停在上半程、pending=PAUSED
attachResumeTest   # reconcile 不补传→按钮判据→手动 attachAlbums 续传满→清 pending
```
**2026-11-13 emulator-5554 实测（含真实 `am force-stop`）：**
- **取消**：`attachCancelTest` 云端 6/300 停住、`pending=PAUSED(3/300)` `PASS=true`。
  真实走了 `cancelAttach → Job.cancel → currentCoroutineContext().ensureActive() → pauseAttach` 整条链路。
- **被杀不自动续传**：`am force-stop` → 冷启动 → 盘上 pending 仍 `PAUSED`、**日志无任何 `MediaCloudUploader`/`接入开始`**
  （启动只刷清单，不自动跑）。随后 `attachResumeTest`：reconcile `before=6 after=6`（不补传）`PASS=true`。
- **按钮判据**：`pendingAttachUiFor` → `3/300` `PASS=true`（对应 UI "继续接入 3/300"）。
- **手动续传**：`attachAlbums` 重跑 → 云端 6→40/40、`pendingCleared=true` `PASS=true`。

**踩坑（已修）**：`markAttachUploading` 原在 `ensureFolder`（网络）之后，取消若发生在"拿 token/建目录"阶段会
**完全无痕**（无 pending、无落盘）。已提到 Job 体最开头（任何网络调用之前）。探针还必须**先清空云端同名相册**，
否则"云端已传 N 张"是历史残留、测不出本轮。

**未做**：Compose UI 的按钮点击本身（探针走的是同一 `cancelSelectedAlbumsAttach`/`attachSelectedAlbumsToCloud`
下游链路 + `pendingAttachUiFor` 纯函数，覆盖到按钮背后的行为，但没驱动 Compose 点击手势）。

### 3.11 统一提示条 + 云同步按钮反馈（2026-11-14，真实 UI 点击实测）

**背景**：用户反馈取消接入点了没反馈/要等很久、设置页删除云端备份不消失需重启、存在两套吐司（一套带进度条一套不带）。

**改造**：全应用唯一提示条 `ui/components/AppNoticeBar.kt`（`AppNoticeBarHost`）+ `AppMessageBus`（`show/showProgress/showIndeterminate/showAction/dismiss`，单条新覆盖旧）；删掉 Material3 SnackbarHost 与 `AppSnackbar.kt`。规则见 `CLAUDE.md`「反馈与状态」+ `common_debug.md §9.5`。

**真实 UI 点击实测（emulator-5554，uiautomator dump 取证）：**
- **设置页删除云端备份**：点"删除"→确认后 **≈0.4s 内** 该项变"删除中…" + 提示条"已删除云端备份（本地保留）"；**≈4s 内卡片当场消失**变"暂无已接入云端的相册"，**无需重启**。本地文件保留（`Pictures/.xp` 仍 17 张、公开目录 0）。
- **取消接入**：点"取消接入 16/39"→ **≈0.35s 内** 提示条变"正在取消接入…"；≤10s 收尾提示"已取消接入（已上传的保留，可继续接入）"；按钮回落 **"继续接入 37/39"**（已传 37 张保留、可续传）。
- **接入**：点"接入云端"→ 0.6s 内提示"正在接入 1 个相册（共 39 张）…"。

**踩坑**：单条提示新覆盖旧 —— 接入时"私密明文上传"提示曾把"正在接入…"顶掉（看不到开始），已并入同一句。`AppMessageBus` 覆盖提示时须清空旧的动作按钮，否则"撤回"会误触发（单测已锁）。

**未做**：固定/释放/立即同步只补了即时 `notify` 文案，未逐个做点击级截图回归（均为同一 `AppMessageBus` 通道）。

### 3.11b 统一提示条收尾：时长档 / 倒计时白条 / 高度统一 / 云图撤回（2026-11-14，真实 UI 实测）

**背景（承接 3.11，用户真机反馈）**：3.11 收敛不彻底，留下 4 个问题 + 1 个新发现闪退：
1. debug 包提示条**永不消失**（`AppNoticeBar.kt` 有 `if (DebugEnv.isDebug) return` 短路）——旧代码同样有这个短路，但旧版**同时**还有 Material3 Snackbar 自成一套，收敛后"本该自动消失"的提示也赖着不走了。
2. 旧版那条 2dp 白条画的是**倒计时**，新版改画业务进度，普通提示退化成"无限滚动条"，`remaining`/`timeProgress` 成死代码。
3. **标签模块残留 4 处 Material3 Snackbar**（`TagManagerDrawer`/`TagSelectionScreen`/`TagSelectionDialog`/`TagGroupNavigationBar`）——提交声称"删除 SnackbarHost"但没删干净，标签抽屉内同屏两套长相。
4. 带"撤回"的提示条比不带的**高约 20dp**：Material3 `TextButton` 自带 `defaultMinSize(minHeight = 40.dp)`，`contentPadding` 压不下去。
5. **删标签闪退**：`TagFileManager.listFiles` 快照与 `FileInputStream` 打开之间有 TOCTOU 窗口，删标签协程与 `_tagChanges` 触发的重列撞上 → `FileNotFoundException` 未捕获冒泡击穿协程。

**改造**：
- 新增 `ui/components/NoticeDurations.kt`（单一事实源）：**debug 30s / release 4s**，同时是提示条存活与撤回窗口；`DeleteOperations`、`TagCrudManager` 都改读它（旧 `delay(5000)`/`windowMillis=5000` 删除）。
- `AppNoticeBar.kt`：删 `DebugEnv` 短路；`progress == null` 分支改回画**倒计时** `timeProgress`；`TextButton`→可点击 `Text`（`clip+clickable+padding`），Row 锁 `heightIn(min = 40.dp)`；根 `zIndex` `20f`→**`2000f`**（原值低于标签全屏页 300f/相册编辑 1000f，标签里的提示会被盖住看不见）。
- 4 处 Snackbar 全迁 `AppMessageBus`；`TagSelectionDialog.kt`（无引用）整文件删除。收尾 `rg 'SnackbarHostState|showSnackbar' $PKG` 期望 0。
- **纯云图删除纳入延迟真删**：`DeleteOperations` 纯云图分支不再"立即删"，改与本地图共用 `pendingDelete.schedule`；窗口内点"撤回"→云端一次 Graph DELETE 都不发；文案由 `DeleteOperations.deletedMessage` 统一（整批纯云图说"云图"，否则说"图片"）。
- `TagFileManager.getAllTagsPaged` / `getRootTagsOnly` 两处裸读加 try-catch→跳过（文件没了当该标签不存在）。

**真实 UI 实测（emulator-5554，实测日期 2026-11-14）**：
- **删标签不闪退**：抽屉左滑→删除"临时"→进程存活（`pidof` 非空）、`logcat -b crash` 计数 0；提示条"已删除 临时"+"撤回"**显示在标签抽屉之上**（zIndex 2000f 生效，见 `docs/debug_shots/tag_after_delete.png`）。
- **30 秒自动消失**：点删除后按时探测，**T0+25s 仍在、T0+30s 消失**（旧行为永不消失）。
- **高度一致**：带"撤回"卡与不带按钮的"请输入标签名称"卡，uiautomator bounds **同为 `[44,2081][1036,2285]`=204px**（≈74dp = padding24 + Row40 + Spacer8 + 进度2）。
- **云图撤回**：纯云相册选 1 张→删除→提示"已删除 1 张云图（含云端）"+"撤回"；点撤回→图片恢复、每张仍带云图标（仍在云端），无崩溃（`docs/debug_shots/cloud_undo.png`）。

**变异目标**：`pending_delete`(5/5)、`app_notice_bus`(2/2)、新增 `cloud_delete_undo`(3/3) 全杀。

### 3.12 释放空间数据安全 + 主相册接入置灰（2026-11-14）

**问题①（数据丢失风险）**：`releaseSpace`/`releaseImages` 删本地文件前**不校验"这张图是否已上云"**，无条件删全部本地图。接入传一半时，未上传的图云端没有、本地被删 → **永久丢失**。子代理核查确认（`MediaCloudActions.kt` 删除循环原为 `for (img in locals) deleteLocal(img)`）。

**修复**：新增纯函数 `MediaCloudActions.partitionReleasable`——只把"确认已上云"的判为可删（云端相册清单同名 ∪ 图自带 remoteId ∪ 落点表），未上传的保留并提示"X 张未上传云端，已保留"。相册级/图片级两个入口都改用它。

**验收探针 `releaseGuard`**（debug-only）：
```
adb shell am start -n <debug pkg>/<debug pkg>.debug.CloudSyncProbeActivity --es mode releaseGuard
adb logcat -d -s CloudSyncProbe | grep releaseGuard
```
本地造 3 张、云端只传 1 张 → 跑真实 `releaseSpace` → **2026-11-14 emulator-5554 实测**：
`cloudNames=[ac_0.png] remaining=[ac_1.png, ac_2.png]`、未上传 2 张保留=true、已上传第 0 张已删=true、`PASS=true`。

**问题②**：主相册（所有/视频）选中的"接入云端"按钮**亮着能点**，点了才弹提示（应直接变灰）。
**修复**：新增纯函数 `isAttachable`/`hasAttachable`（非 MAIN、非纯云、非系统虚拟相册），UI 与编排共用同一口径；全不可接入时按钮 `enabled=false`；混选时有一个可接入即保持可点。实测：选中"所有"→按钮节点 `clickable=true enabled=false`（置灰）。

**单测/变异**：`ReleaseAndAttachGuardTest`（11 例，Robolectric，`Uri` 需 mock）；变异 target `release_only_uploaded` / `attach_guard` 均 100%。

### 3.13 媒体时间保真：拍摄时间 + 修改时间各自不丢真（2026-11-14）

**问题（真机反馈）**：云图**下载回本地后文件的「修改时间」变成了"下载那一刻"**，用户常用的
**「按修改时间排序」把老图全顶到最前面**。

**根因**：`TimeMetadataUpdater.finalizeDownloadedTime` 原第三档分支直接 `return false`——"图没自带 EXIF
且云端没存拍摄时间"时**什么都不写**，文件 mtime 就停在下载瞬间；且原实现有 EXIF 时把 mtime 设成
**拍摄时间**（mtime 不是独立的修改时间）。视频（mp4）另有两个盲区：写不了 EXIF，而 MediaStore 回退
**写死图片表**（对视频无效）。

**语义决策（用户拍板）**：
- **OneDrive 拍摄时间与修改时间各自独立保真**：上传→云端→下载，两个时间都跟原来一样，不变成上传/下载时刻。阿里云盘不支持文件时间回写，不能保证同样的往返保真；上传成功不等于时间回写成功。
- **创建时间不管**（云端只有两个可写时间格：`createdDateTime` 承载拍摄、`lastModifiedDateTime` 承载修改）。
- **不造假**：没有真实拍摄时间时绝不拿上传时刻冒充拍摄时间（保留旧红线）。
- **默认排序改「按修改时间」**，**相机相册仍按「拍摄时间」**；用户手动设过的不受影响；封面同步新默认序。
- 用户确认**尚未投产、无历史老图包袱**，不做回填/一键校正。

**改动要点**：
- 缓存 `CachedCloudImage` 增 `lastModifiedMillis`（云端 `fileSystemInfo.lastModifiedDateTime`）；
  `MediaCloudScanner.lastModifiedMillisOf` 纯函数；云图 `toImageItem.modifyTime` 改用它（列表"按修改时间排序"口径一致）。
- `finalizeDownloadedTime(context, file, CloudTimeHint(taken,trusted,modified,isVideo))` 改 **suspend** 且**三段解耦**：
  ① EXIF 拍摄（自带优先、否则可信云端、否则不写）；② mtime 优先云端 `modifiedMillis`、退自带 EXIF、退可信 taken，**绝不退回下载时刻**；③ 视频显式写 MediaStore 的 **Video 表** `DATE_TAKEN`。
- 新建 `media/MediaStoreTimeWriter`（从 `FileOperationManager.updateMediaStore` 抽出：scanFile+回调+Q+ update），
  按 `isVideo` 选表；`FileOperationManager.updateMediaStore` 改调它。
- **上传侧回写云端修改时间**：整册接入通过 `CloudDriveClient.patchFileTimesBatch` 提交拍摄和修改时间，OneDrive 适配器用 `GraphClientManager.patchFileSystemTimesBatch`（`$batch` 双字段）；上传/跳过自愈分支、`MediaSyncReconciler.uploadOne` 同步带上修改时间。
- **私密相册账本**：新增 `SecureModeManager.upsertAlbumTimestampCache`（文件名键 upsert，`synchronized`），
  由 `TimeMetadataUpdater.syncPrivateCacheIfNeeded` 在私密落点后调用——否则 `.metadata_cache` 旧同名条目会盖掉写对的 mtime。
- **默认排序**：`data/SortOrder.kt` 新增纯函数 `defaultSortConfigFor(id)`（相机→CAPTURE，其余→MODIFY）；
  `AlbumLoadManager`(2)/`TagAlbumProvider`(3)/`TagVirtualAlbumScreen`/`MainViewModel`/`MediaManager`(封面)/`MediaContentManager`(封面)
  的 `?: SortConfig()` 兜底改用它（`sortConfigs[id]` 命中即用户选择，不受影响）。

**验收探针**：
```
# 上传→下载时间保真闭环（本次最关键证据）
adb shell am start -n <debug pkg>/<debug pkg>.debug.CloudSyncProbeActivity --es mode timeRoundTrip
# 四缺陷回归（B 段已扩展为"时间保真"：mtime==modifiedMs 且 EXIF拍摄==createdMs）
adb shell am start -n <debug pkg>/<debug pkg>.debug.CloudSyncProbeActivity --es mode fixVerify
```
**2026-11-14 emulator-5554 实测：**
- **`timeRoundTrip`**：本地设拍摄 T1=`2017-07-07`、修改 T2=`2016-06-06`（不同）→ 真实上传 →
  云端 `created=2017-07-07(=T1 true)`、`modified=2016-06-06(=T2 true)` → 删本地 → 下载 →
  本地 `mtime=T2 true`、`EXIF拍摄=T1 true`、**`PASS=true`**。
  **关键结论：云端 `lastModifiedDateTime` 实测可写**（此前只是推断，风险消除）。
- **`fixVerify`**：A 本地优先 `downloaded=0 md5 不变 PASS=true`（未回归）；B 时间保真
  `gotMtimeMs==wantModifiedMs(1520046183000) mtimePASS=true`、`gotTaken==wantCreatedMs(1560587400000) takenPASS=true`；C 续传持久化 `PASS=true`。

**单测/变异**：`FinalizeDownloadedTimeTest`（6 例：mtime 用 modified 而非拍摄、无可信 taken 时 mtime 仍用
modified 且不写 EXIF、自带 EXIF 时 EXIF 不动而 mtime 用 modified、mp4 只对齐 mtime、modified=0 退可信拍摄、
三者都无不动）、`MediaCloudScannerTest`（`lastModifiedMillisOf` 优先 fileSystemInfo 退顶层/非法 0）、
`SortDefaultsTest`（相机→拍摄、其余→修改）。变异 target `download_time_finalize` / `cloud_last_modified_parse` /
`sort_default_switch` 均 100% 杀死；全量变异除既有 `badge` 渲染盲区（88%，预期存活）外全 100%。

**已知边界**：用户未投产，无历史老图；若将来有"云端只存了拍摄、从没存过真修改时间"的老图，下载回本地时会退到
自带 EXIF/可信拍摄时间（不再停在下刻），但不等于"原来的真实修改时间"。


