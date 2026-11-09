# 0030 — Debug 隔离 + 配置双向同步（阶段一：全量枚举）

## Context

ADR 0026/0027/0028 实现了"云端设置镜像"：把本地 `YuMoBox/` 下 5 类元数据（tags / tag_groups /
tags_recycle / watermarks / config）**单向上传**到 OneDrive 同名目录，本地始终权威、**不下载、不删云端、无冲突处理**。

用户要做两件新事：
1. **Debug 版与正式版完全隔离**：Debug 同步根目录改为 `YuMoBox_Debug`，正式版保持 `YuMoBox`；两版本地路径、
   配置、缓存、DB、日志互不读写。
2. **配置类文件双向同步**：本地与云端双向、自动监听变更、冲突可处理，体验对齐桌面端 OneDrive。
   （媒体同步明确留待后续单独做——照片在 `DCIM/`、`Pictures/` 的 MediaStore 库，不在同步目录内。）

`docs/onedrive-sync-research.md`（2026-11-03）已调研：**无可用"Android + OneDrive 双向同步"开源库**，
须基于官方 Graph API 自研；算法移植 rclone bisync（MIT）/ naipi11（MIT）的三方基线比对。

## Decision

### 1. 选型：复用自研 OkHttp Graph 客户端，删除休眠的 Graph SDK

- 项目已声明 `com.microsoft.graph:microsoft-graph:5.74` 但**代码零引用**（休眠依赖）。它**依赖 JVM 版
  msal4j，与项目用的 MSAL Android 是两套不兼容的认证**（ADR 0026 已记）——换用它必须推倒整套已跑通的
  登录栈，安卓上不可行。且 Graph SDK 同样不含同步/冲突逻辑。
- 结论：**扩展自研 `GraphClientManager` 的 4 个原语**（download / delete / patchItemMtime / upload 加 If-Match），
  并**删除 Graph SDK 依赖声明 + 其 proguard keep 规则**（该 keep 会阻止 R8 收缩，删后能减 APK）。
- 许可证：MSAL(MIT)、rclone(MIT)、naipi11(MIT) 无风险；**Nextcloud GPLv2 不抄码**。

### 2. 目录隔离：单一出口 `utils/SyncRoot`

`SyncRoot.ROOT_NAME = if (DebugEnv.isDebug) "YuMoBox_Debug" else "YuMoBox"`，同时充当本地目录名与云端根名。
所有取根路径的地方只经此一处：
- `StoragePathCompat.getYuMoBoxDirectory()` 改读 `SyncRoot.ROOT_NAME`（一处即覆盖 tag/tag_group/config/watermark 全部路径）；
- `UploadTargets.REMOTE_ROOT` 由 `const` 改 `val get() = SyncRoot.ROOT_NAME`；
- 三处孤儿硬编码（`SecureModeManager` 私密相册扫描、`TemporaryUriIndex` 临时图匹配、debug `IdentityProbeActivity`）改读之；
- 删除 `ConfigManager` / `TagFileManager` / `TagGroupFileManager` 里的死常量 `YUMOBOX_DIR_NAME`。

**release 下 `isDebug=false` → 恒为 `YuMoBox`，行为零变化。** Room DB 名、SharedPreferences 名已随
`applicationIdSuffix=".debug"` 自动隔离，无需改。WorkManager 唯一工作名加 debug 后缀（唯一名是全局的，
不随 applicationId 隔离，不加后缀两版会互抢周期任务）。

### 3. 双向同步引擎：全量枚举 + 三方基线比对（不用 delta）

新增 `sync/engine/`：`SyncEngine`（编排）、`SyncPlanner`（纯比对）、`LocalScanner`、`SyncState`。

- **不做 Graph delta**：阶段一只同步约 190 个小 JSON。全量枚举（扫全本地 + 列全云端 5 目录）秒级完成，
  且**删除天然靠"基线里有、某一端没了"检出**，无需墓碑。delta 的 token 过期(410)/按 id 跟踪等边界
  在此收益为零。**媒体阶段（大文件、8000+ 图片）再单独给媒体那一路引入 delta**，两套引擎不冲突。
- 三方比对：`local(now)` vs `baseline` vs `remote(now)`，**按相对路径** join（阶段一目录扁平、无重命名诉求）。
  仅本地变→上传；仅云端变→下载；两端都变→冲突；本地缺失且基线存在→删云端；云端缺失且基线存在→删本地。
- 复用 `UploadTargets` 作为"同步范围"的唯一来源——ADR 0027 的安全红线（不递归整个根目录、config 白名单、
  排除 `sync_state.json`/`tag_cloud_sync.json`）在此天然继承，不会另开扫描面而泄露私密相册。
- 基线持久化到 `config/sync_state.json`（**必须排除在上传白名单外**，否则会同步自己的状态）。

### 4. 冲突策略（阶段一）：纯时间戳覆盖 + mtime 回写补丁

用户选定"修改时间较新者赢，被覆盖那份丢弃"。但 **OneDrive 上传后会把云端 `lastModifiedDateTime` 改成
上传时刻**，导致"云端永远比本地新"、策略恒覆盖本地。故必须配 **mtime 回写**：
- 上传成功后 → `PATCH /items/{id}` 把云端 mtime 写回**本地真实 mtime**；
- 下载成功后 → 把本地文件 mtime 设为**云端值**。

这样两端时间才可比。冲突判定 = `localMtime >= remoteMtime`（相等时本地赢，避免横跳）。

**已知取舍**：纯覆盖在真碰双设备并发编辑时丢弃被覆盖那份（无存档）。用户已确认接受。

### 5. 后台与触发统一到 SyncEngine

`OneDriveSyncWorker`（周期 15min）、`CloudSyncForegroundTrigger`（回前台补跑）、设置页按钮三条触发
统一调 `SyncEngine.runOnce()`。断网恢复靠下轮全量枚举一次性补齐，无需特殊补丁。
`SyncEngine` 取 token 前幂等 `MsalAuthManager.initialize()`——冷启且 `BackgroundInitService` 未跑过时，
直接取 token 会误报"请先登录"（账户其实还在）。

### 6. 删除 CloudUploader，状态机升为 SyncState

双向同步取代单向上传，`CloudUploader`（及专属的 `CloudSyncConfig`/`UploadedFileRecord`/进度文件读写）
成死代码，**一并删除**（未用抽象是负担）。状态机由 `UploadState` 升为 `SyncState`
（Idle/Preparing/Running/Finished/Failed），设置页分区改显"上传/下载/删除/失败"，失败分支加「重试」按钮。

## Considered Options

- **换用 Graph SDK**：否决。被迫换掉整套认证栈（msal4j vs MSAL Android），破坏已跑通的登录。
- **阶段一就上 Graph delta**：否决。190 个小文件，全量枚举秒级；delta 的边界收益为零。媒体阶段再上。
- **删除墓碑**：否决。仅 delta 场景需要；全量枚举下删除靠基线天然检出。
- **冲突保留双方副本**：用户否决，选定纯时间戳覆盖（接受丢被覆盖份）。
- **JSON 字段级三方合并**：调研后否决（见 Consequences）。留未来选项。
- **正式版保持单向、只 Debug 双向**：用户否决，要求两版都双向（隔离仅指目录/环境，非功能差异）。

## Consequences

- 云端在 Debug 用 `YuMoBox_Debug/`、正式用 `YuMoBox/`，两版本地目录、DB、SharedPreferences 全隔离。
- **正式版行为也变了**：从"只上传"升级为"双向同步"（会下载、会删云端），这是用户明确要求。
- 云端时间与本地时间经 mtime 回写对齐，冲突策略可预期；跨设备时钟偏移仍是理论风险（用户接受）。
- 删除 `msgraph` 依赖声明 + keep 规则，APK 预期略减（该 keep 曾阻止 R8 收缩）。
- **JSON 字段级三方合并暂不做**：调研（GitHub/Maven/npm/PyPI 实测）确认 **JVM 生态无成熟 JSON 三方合并库**；
  配置是几 KB 小文件 + 整份重写式保存，基线 diff 几乎永远"整份变化"，逐字段合并收益被稀释、工作量约 10 倍。
  真出现高频双设备并发编辑再加（可移植 MIT 的 `trimerge`/`jsondiffpatch`，避开 GPL 的 `json-merger`）。
- 媒体（照片/视频）同步不在本 ADR 范围，后续单独做（MediaStore + upload session + delta）。

## 验收（2026-11-09 实测）

| 验收项 | 结果 |
|---|---|
| Debug 只在 `YuMoBox_Debug` 读写；`YuMoBox` 零改动 | ✅ 全程 md5 逐字节一致 |
| 本地增/改/删 ↔ 云端双向同步 | ✅ 上传 1 / 下载 1 / 删除 1 均实测通过 |
| 断网恢复自动补齐不丢数据 | ✅ 离线改文件，恢复后自动上传（etag 更新） |
| 冲突有明确可预期结果 | ✅ 本地新→上传、本地旧→下载，单测覆盖规则 |
| 状态可见、异常有提示、可重试 | ✅ 立即同步/进度/失败红字+重试按钮 |
