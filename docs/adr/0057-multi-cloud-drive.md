# 0057：多云盘接入（OneDrive + 阿里云盘）——多账号、统一混排与整本相册迁移

**Status: proposed（产品决策 2026-12-18 已拍板；迁移状态机与存储已落地，已接入云盘中心界面）**

## 背景与动机

本决策提出时，App 只接一朵云（OneDrive）、只支持一个账号：云端身份是裸 `remoteId`（`yumocloud://<remoteId>`），
相册归属只有一个 `Album.cloudDriveId`，登录态是全局单账号。用户要「相册多支持一个阿里云盘」，
且两朵云对用户的取舍不同，**由用户自己选**——郁酱原话：

> 「微软上传空间小但适合存隐私图，阿里云盘大但隐私图会被检测封号」
> 「相册要多支持一个阿里云盘」「登录后存储空间可视为一个」「同一相册尽量只在一朵云上」
> 「点接入云盘时若登录了两个云，要一边好看的选择界面」
> 「架构要干净整洁，我有艺术洁癖，要工程上赏心悦目」
> 「原神一样的丝滑体验」「先找有没有官方 sdk」

由此确定本轮目标：**多账号 + 主页统一混排 + 整本相册迁移**，一期地基按「一册多落点」建好，
只允许一条 `PRIMARY`，迁移可有过渡 `REPLICA`；不搞双写，不引入全局「当前云盘」态。

## 决策（D1–D16，逐条）

| # | 结论 | 理由 |
|---|---|---|
| D1 | 统一空间：主页相册列表 = 本地 ∪ 所有已接入云盘相册混排，每本带云盘角标；**一本相册只归属一朵云**。 | 主页一处看全，用户不必按云盘来回切页。 |
| D2 | 多账号：OneDrive 与阿里云盘都支持多账号；**同一服务商内可跨账号，不跨服务商**。 | 同服务商账号是同构空间，跨服务商涉及配额、接口与隐私差异。 |
| D3 | 分期：一期 = 多账号 + 混排 + 整本相册迁移（地基按「一册多落点」建好，只允许一条 PRIMARY，迁移可有过渡 REPLICA）；二期 = 同册跨账号（放宽约束不改表）。 | 一期先交付可用闭环，二期只放宽约束不返工。 |
| D4 | 不做双写；用户绕过 App 在云端后台搞出两份 → 保留去重设计。 | 双写放大状态一致性成本，迁移的过渡落点不是双写；外部操作产生的副本用去重兜底。 |
| D5 | 云盘由用户自己选；私密相册选阿里云盘给风险提示、默认推荐 OneDrive；提示放接入页 + 迁移确认弹窗两处。 | 隐私图检测风险由用户知情后自决，默认推荐更稳妥的一方。 |
| D6 | 阿里云盘能力与 OneDrive 完全对齐（SDK 缺的能力另列）。 | 上云体验不因服务商分叉，缺口显式登记而不是静默降级。 |
| D7 | 一期迁移只做「同服务商跨账号」，跨服务商（OneDrive→阿里云盘）留二期。 | 跨服务商迁移牵涉隐私与接口差异，一期不默认开放。 |
| D8 | 重复相册提示：首次弹一次 + 角标常驻。 | 首次让用户知道，之后不打扰但状态一直可见。 |
| D9 | 删除遇已确认重复副本：默认「只删这一份」，可选「都删」，不静默连带。 | 云端删除不可逆，默认值必须是损失最小的一侧。 |
| D10 | 去重阈值：内容哈希+大小一致才算同图；相册级命中率 ≥0.9 认定（CONFIRMED），0.5~0.9 只提示；无哈希只标疑似、不自动处理；一律不自动删。 | 只提示不自动处理，避免误判导致照片丢失。 |
| D11 | 迁移完成立即后台删源（切主成功才删源）。 | 切主成功前源是唯一权威副本，删源是唯一数据丢失路径，顺序不能反。 |
| D12 | 改名：默认同步改所属那份的云端目录名，多副本时弹窗问改哪份。 | 云端目录名要对得上逻辑名，多副本时用户必须指定改哪一份。 |
| D13 | 云端身份升级 `CloudRef(provider, accountId, remoteId)`；新写 `yumocloud://<provider>/<accountShortId>/<remoteId>`，旧 `yumocloud://<remoteId>` 只读兼容并解析到默认 OneDrive 账号（标签档案里逐字一致，不能改字面）。 | 加服务商与账号两维才不会串号，同时不能破坏既有标签档案的逐字匹配不变量（ADR 0031）。 |
| D14 | 数据模型：CloudAccount / LogicalAlbum / AlbumLanding / CloudImage + DuplicateGroup；一期 `UNIQUE(album_id) WHERE role='PRIMARY'`（不再加 state 的第二个唯一约束）；二期放开到 `(album_id, account_id)` 即可，不返工。 | 「一本相册只归属一朵云」由数据库约束兜底，二期只放宽约束不改表。 |
| D15 | 不引入全局「当前云盘」状态：选择只发生在动作发起那一刻（云盘中心管账号 + 动作时选云）。 | 一本相册只属一朵云，不存在全局「当前云」，全局态会误导并串线。 |
| D16 | 阿里云盘应用内登录走官方网页，不依赖 Android SDK 或开发者 key；SDK 授权接入仍待核对。 | 网页登录先支持单槽位；SDK 能力与开发者 key 仍按下文跟进。 |

## 数据模型

采用规范化方案（调研报告方案 A/B）：把云端身份从裸 `remoteId` 升级为
`CloudRef(provider, accountId, remoteId)`，拆出四张主表加去重组与迁移任务表。
`Album.cloudDriveId` 降级为只读兼容字段，真实身份落在 `AlbumLanding`。

**命名约定**：SQLite 物理表与列一律 snake_case，Kotlin 实体类 PascalCase；下文表格按 Kotlin 属性名（camelCase）书写，落库为对应 snake_case 列名。表名映射：

| Kotlin 实体 | SQLite 物理表 |
|---|---|
| `CloudAccount` | `cloud_accounts` |
| `LogicalAlbum` | `logical_albums` |
| `AlbumLanding` | `album_landings` |
| `CloudImage` | `cloud_images` |
| `DuplicateGroup` | `duplicate_groups` |
| `AlbumMigration` | `album_migrations` |

### CloudAccount（云盘账号）

| 字段 | 类型 | 说明 |
|---|---|---|
| id | TEXT PK | 本地稳定 id，如 `od_a1b2` / `ali_x9y8`，生成后不变（不拿 token/邮箱当键） |
| provider | TEXT | `ONEDRIVE` / `ALIYUN`（CHECK 约束的扩展枚举） |
| providerAccountId | TEXT | OneDrive: MSAL `homeAccountId`；阿里云盘: 应用内网页登录使用固定值 `aliyun_web`，开放平台稳定 uid 为多账号目标 |
| displayName | TEXT | 展示名（用户可备注，改备注不改 id） |
| avatarUrl | TEXT? | 账号头像（可选） |
| emailOrPhone | TEXT? | 只用于展示/区分同名号，脱敏存储 |
| authRef | TEXT | 指向凭证的引用，DB 不存 token |
| quotaBytes / usedBytes | INTEGER? | 迁移前容量预估（拿不到就 null） |
| status | TEXT | `ACTIVE` / `NEEDS_REAUTH` / `REMOVED`（登出或移除即置 `REMOVED` 软删，保留落点历史） |
| sortOrder / createdAt | INTEGER | 展示顺序与创建时间 |

约束：`UNIQUE(provider, providerAccountId)`。存储池按 `provider` 维度组成，不跨 provider 组成池。

### LogicalAlbum（逻辑相册）

| 字段 | 类型 | 说明 |
|---|---|---|
| id | TEXT PK | 现有相册 id |
| name | TEXT | 逻辑名（展示名）；不再用名字做身份（改名不丢成员） |
| type | TEXT | `LOCAL` / `CLOUD` / `PRIVATE`（沿用现有 AlbumType） |
| isPrivate | INT | 沿用 |
| sortConfig / coverUri | — | 沿用现有排序与封面 |
| provider | TEXT? | 归属服务商（`NULL` = 仅本地）；派生缓存，权威来源是 `AlbumLanding` 的 PRIMARY 行 |
| ownerAccountId | TEXT? | 归属账号（`NULL` = 仅本地）；同上，与落点在同一事务内更新 |
| state | TEXT | `LOCAL_ONLY` / `SYNCED` / `CLOUD_ONLY` / `MIGRATING` / `ORPHANED` |
| origin | TEXT | `LOCAL_BUCKET` / `CLOUD_DISCOVERED` / `MERGED_DUPLICATE` |
| legacyCloudDriveId | TEXT? | 旧 `Album.cloudDriveId`，迁移读入后不再使用 |
| createdAt / updatedAt | INTEGER | |

二期若允许同册多落点，`provider` / `ownerAccountId` 改为「主落点」的派生与查询缓存。

### AlbumLanding（相册落点：一本相册在某账号上的云端目录）

| 字段 | 类型 | 说明 |
|---|---|---|
| id | TEXT PK | 本地 id；动作/缓存键统一用它或 `CloudRef`，不用相册名 |
| albumId | TEXT FK | → LogicalAlbum.id |
| accountId | TEXT FK | → CloudAccount.id |
| provider | TEXT | 冗余自 account，便于按池查询 |
| remoteDirId | TEXT | 云端目录 id（原 `cloudDriveId`：OneDrive driveItem.id / 阿里云盘 file_id）；改名不变 |
| remoteName | TEXT | 云端目录当前名字（可能与逻辑名不同） |
| role | TEXT | 一期只允许一条 `PRIMARY`；`REPLICA` 仅用于迁移暂存与切主后待清理的落点，二期才允许长期副本 |
| state | TEXT | `ACTIVE` / `STAGING` / `PENDING_DELETE` / `ORPHAN`（不引入 `MIGRATING_SRC`；迁移进度看 `album_migrations`） |
| deltaLink | TEXT? | 可选：若按目录级增量则放这里；账号级游标仍放同步分片 |
| lastSeenAt / lastScanAt | INTEGER | 扫描对账用 |
| missingSince | INTEGER? | 云端清单连续 N 次找不到目录的起始时刻（判定被外部删除） |
| createdAt / updatedAt | INTEGER | |

约束：
- `UNIQUE(accountId, remoteDirId)`：同一账号内一个目录只能对应一条落点。
- 部分唯一索引 `CREATE UNIQUE INDEX ux_landing_primary ON album_landings(album_id) WHERE role='PRIMARY'`：
  **一期「一本相册只归属一朵云」的数据库硬保证**（SQLite 3.8+ 支持）。按 D14 只保留这一条 `UNIQUE(album_id) WHERE role='PRIMARY'`，
  **不再加 state 的第二个唯一约束**——落点状态与角色一致性统一走仓库写入方法 + 事务内校验。二期去掉该索引，改为
  `UNIQUE(album_id, account_id) WHERE role IN ('PRIMARY','REPLICA')`。

### CloudImage（云图）

| 字段 | 类型 | 说明 |
|---|---|---|
| id | TEXT PK | 本地 id（可用 `accountId + ':' + remoteId` 派生） |
| provider | TEXT | 冗余自 account |
| accountId | TEXT FK | 云图身份 = 账号内 remoteId，跨账号 remoteId 可能撞，不可只存 remoteId |
| landingId | TEXT FK | → AlbumLanding.id |
| remoteId | TEXT | 云端文件 id（不可变） |
| contentHash | TEXT? | 内容哈希，**没有真实文件时允许 null** |
| hashKind | TEXT? | `SHA256_FULL` / `IMAGE_DHASH` / `NONE`；云端哈希映射表使用 `pixel-sha256-v1`（ADR 0059）。跨算法不可直接比，dHash 仅作候选/快速比对信号 |
| sizeBytes | INTEGER | 字节大小（同图判定的硬护栏） |
| captureMillis / captureTrusted / modifiedMillis | — | 沿用 CachedCloudImage 现有时间字段 |
| eTag / mime / isVideo / name | — | 沿用现有云端文件字段 |
| localState | TEXT | `PRESENT` / `RELEASED` / `ABSENT`；落在 CloudImage 行上，本机 DB 即每设备一份，永不上传 |

约束：`UNIQUE(accountId, remoteId)`。

### DuplicateGroup（去重组）

目标模型：

| 字段 | 类型 | 说明 |
|---|---|---|
| id | TEXT PK | |
| key | TEXT | `hashKind + hash + sizeBytes`（跨相册同图聚合用） |
| memberLandingIds | TEXT | 涉及的落点列表 |
| status | TEXT | `SUGGESTED` / `CONFIRMED` / `DISMISSED` |
| createdAt | INTEGER | |

它只是提示记录，不改主数据，不充当主键约束；不自动删、不自动合并。

判定层复用 `duplicate_groups`，不改表结构。`DuplicateGroupsStore.replaceAll` 在单个事务中全量替换该表的建议记录，不触碰其他表；`key` 存建议的稳定分组键，`member_landing_ids` 存成员 JSON 数组（`accountId` / `albumId` / `albumName` / `remoteId` / `name` / `sizeBytes`），不是落点 ID 列表，可用 `decodeMembers()` 读回。`status` 存判定置信度 `CONFIRMED` / `HINT` / `SUSPECT`，不记录用户处置态；`scope` 与 `hitRate` 不落库。

### 图片身份卡增量（ADR 0031 / 0010）

- 身份卡键仍是按解码像素计算的内容哈希（`pixel-sha256-v1`，见 ADR 0059），不是云盘返回的文件字节哈希；`cloudId` 从单值扩展为 `cloudRefs: List<String>`（元素为 `CloudRef` 串），
  旧 `cloudId` 保留只读兼容。
- 仍遵守「内容哈希 + 至少一个地址 + 字节大小」的完整身份规则（ADR 0010）。
- `ImageItem.uri` 与标签档案 `cloudId` 必须由同一函数产出（`CloudUri.format()`），保持逐字一致；
  旧档案里的 `yumocloud://<remoteId>` 字面不改（D13）。

### 迁移任务表 album_migrations（实体 `AlbumMigration`）

| 字段 | 说明 |
|---|---|
| id / albumId / sourceLandingId / targetAccountId | 任务锚点；迁移态挂在 album_migrations，不往落点状态里塞 |
| phase | `COPYING` / `VERIFYING` / `SWITCHING` / `CLEANING` / `DONE` / `FAILED`（取消尚未实现） |
| total / copied / verified | 进度，供 UI 断点续传展示 |
| manifest_json | 附加迁移锚点与 `failedState`；逐文件清单记录文件名、字节大小、源 `remoteId` 和可空的目标 `remoteId`，不新增表或列 |
| error / retryCount / createdAt / updatedAt | 失败恢复 |

### 一期 / 二期的约束演进（只放宽约束，不返工）

- 一期：`UNIQUE(album_id) WHERE role='PRIMARY'`；所有写路径只通过落点仓库方法 + 事务；云端动作（上传/改名/删）
 只认 `state='ACTIVE'` 的落点，`STAGING` / 迁移源侧拒绝写。
- 二期：去掉上述部分唯一索引，改为 `UNIQUE(album_id, account_id) WHERE role IN ('PRIMARY','REPLICA')`，
  允许长期 `REPLICA`，要求同一 `albumId` 的落点 provider 相同。表结构不加列、键不重写——所有动作/缓存键
  从第一天就用 `landingId` 或 `CloudRef`，身份卡 `cloudRefs` 本来就是列表。

## 去重设计（三层，只提示不自动删）

目标设计：

| 层 | 证据 | 判定 |
|---|---|---|
| L1 单图强证据 | `hashKind=pixel-sha256-v1` 且 `contentHash` 相同且 `sizeBytes` 相同 | **确认同一张图**，可合并展示；按 ADR 0059 优先查按账号隔离的哈希索引（本地缓存优先），缺失时按需下载计算像素哈希并补录 |
| L2 候选 | `sizeBytes` 相同 + 归一化文件名相同（去扩展名/大小写/空格）+ 拍摄时间差 ≤2s（候选生成条件，不自动确认） | **疑似重复**，只提示不自动合并 |
| L3 相册级 | 两落点逐图配对，命中率 = 配对成员数 / 较大相册成员数 | `≥0.9` → `CONFIRMED`；`0.5~0.9` → `SUGGESTED` 只提示；`<0.5` 不算重复；同名/仅差 ` (2)` 序号优先纳入候选 |

规则：
- **无像素哈希时停在 L2，只标疑似，不算确认重复，不自动处理**；旧缓存（`contentHash=null`）可由索引补足证据，两边都只有大小时也停在 L2。
- 同算法才可比；跨算法不可直接比，dHash（`IMAGE_DHASH`）只做候选/快速比对信号，不算 L1。云盘列目录返回的文件哈希只做变更校验或去重候选。
- ADR 0059 的索引包含模型、编解码与合并等纯逻辑，并由 `CloudHashMapStore` 按账号将缓存保存为本地 JSON 文件。`CloudHashMapSync` 读取同步根下的 `cloud-hash-map.json`，与本地索引按最后写入者优先（LWW）合并并落盘；整份上传时有 eTag 则带 `If-Match`，冲突时重读合并后只重试一次。`MediaCloudUploader.attachAlbums` 将新上传成功的图片攒批交给 `CloudHashMapUploadRecorder`，在后台把像素哈希写入对应账号的本地索引，不阻塞接入收尾；仅在对应账号的索引刷新成功后才安排防抖上传。标签仓库在加标签（单张或批量）和解绑（单个或全部）时，若取不到本地像素哈希，`CloudHashMapLookup` 从云图 URI 解析账号与 `remoteId`，只读对应账号的本地索引快照。只接受非空白的 `pixel-sha256-v1` 哈希；查询不刷新、不下载、不计算哈希，未命中则走原有兜底，并调度唯一一次性 WorkManager 任务。任务在非计费网络且电量不低时，按账号逐张下载缺少有效哈希的旧云图，计算 `pixel-sha256-v1` 并写入对应账号的本地索引（见 ADR 0059），不改变当次身份结果。正常下载成功后，若有明确的账号和 `remoteId`，则从落盘文件后台补录 `pixel-sha256-v1`；本地索引已有非空像素哈希时跳过，不阻塞下载。云端删图成功后，只为删除成功的 `remoteId` 在对应账号的哈希索引中写墓碑并调度防抖上传；整册删除成功后，为该相册同步记录中已知的 `remoteId` 写墓碑。墓碑写入失败不改变云端删除结果。`MediaCloudInventory.refreshViaClient` 写完云图清单后，按该账号的清单对账并清理过期墓碑。后台初始化和 OneDrive 周期同步结束后，`CloudHashMapReconcile.refreshAll` 逐个处理活跃 OneDrive 账号，先尝试读取并合并云端索引，再用该账号缓存的清单对账并清理墓碑。对账只取非视频且 `remoteId` 非空白的条目，将索引中不在清单里的条目标为墓碑；没有符合条件的条目时跳过对账，但仍清理过期墓碑。墓碑默认保留 30 天；对账或清理实际改变索引时才调度防抖上传（见 ADR 0059）。去重流程尚未接入同步层。
- 去重只跨「相册/落点」做，不在同一落点内删图；用户刻意放的同内容两张不处理。
- **一律不自动删、不自动合并**；合并存储永远要用户确认。

判定层实现（`DuplicateDetection`）：只生成建议，不直接触发扫描，不删图、不合并。
- 跳过视频；按 `(accountId, remoteId)` 向调用方提供的哈希解析器取值，仅接受非空白的 `pixel-sha256-v1` 哈希。图片级按 `(hash, sizeBytes)` 分组，至少涉及两个不同的 `(accountId, albumId)` 才给出 `CONFIRMED`。
- 图片级无有效哈希时，只对跨册、去掉文件名首尾空白后非空且同名、同大小的图片给出 `SUSPECT`；不去扩展名、不忽略大小写、不比较拍摄时间。
- 相册级逐对比较不同的 `(accountId, albumId)`，不按相册名筛选或排序候选。按 `(hash, sizeBytes)` 一对一配对，命中率 = 配对张数 / 两册有效哈希图片数的较小值。任一册没有有效哈希图片时仅给 `SUSPECT`；否则命中率 `≥0.9` 给 `CONFIRMED`，`0.5 ≤ 命中率 < 0.9` 给 `HINT`，`<0.5` 不出建议。

展示与用户决策（目标设计）：
- 同一逻辑相册两个落点（L3 命中）：统一列表只显示 1 本，封面角标显示双云（如「OneDrive · 阿里云盘」「两份副本」）；
  点进去按内容哈希合并图片列表，重复图标「2 个位置」，抽屉里列两个 `CloudRef`，可分别预览/操作。
- 不同名相册出现同一张图（L1/L2 跨相册）：不合并相册，只在图详情标「另 1 处存在」，用户可选择同步删除另一处。
- 同服务商两个账号各有一份：同样按 L1~L3 判定，展示为一本双账号副本，账号维度在角标/抽屉标出。
- 首次发现重复：非阻塞提示「发现 N 本相册在 OneDrive 与阿里云盘各有一份（共 M 张相同照片）」，
  按钮 `保留一份（选哪边）` / `两份都保留` / `稍后再说`（D8：首次弹一次 + 角标常驻）；
  选「两份都保留」记为 `DISMISSED`，按相册对 + 副本指纹记忆，清单变了才再提示。
- 删除遇已确认重复副本（D9）：默认「只删这一份」，可选「都删」，**不静默连带**；
  删除确认页必须列出「删哪一份、保留哪一份、影响多少张」；「都删」需二次确认。
- 释放空间只删本机文件，永不删云端；被删侧按账号分片记 `deletedMedia` 墓碑，键带 `CloudRef`，不误伤另一份。
- 隐私红线：去重提示/角标只给数量，不暴露照片内容敏感信息（R8）。

展示与用户决策（实现）：
- 相册页刷新云盘角标时，`DuplicateScan` 在后台扫描活跃 OneDrive 账号；没有活跃账号时回落到默认 OneDrive 账号，不扫描阿里云盘。扫描读取各账号缓存的相册同步状态和哈希索引快照，跳过视频和空 `remoteId`，只取非空白的 `pixel-sha256-v1` 哈希；由 `DuplicateDetection` 判定，再由 `DuplicateGroupsStore` 全量替换落库。
- 扫描有建议时，相册页弹出「发现云端重复照片」，只显示组数；关闭后持久化已提示标记，不再主动弹出（D8）。有确认重复组的相册显示「N 组重复」角标，只计 `CONFIRMED` 组。
- 云盘中心有建议时显示「发现 N 组重复照片」入口，列表展示各组的置信度、范围和成员。无建议时不显示入口。
- 在重复组列表中删除成员时进入 D9 确认弹窗，提示另一份所在的相册（无相册名时用账号），默认「只删这一份」，仅 `CONFIRMED` 组可选「都删」。用户确认后复用现有云端删除路径，不自动删除；通用删除弹窗不走此流程。

## 迁移状态机（一期：同服务商跨账号）

核心实现（`AlbumMigrationEngine`）：
- **入口**：`start` 只接受同服务商下两个不同的 `ACTIVE` 账号；前置校验不通过返回 `Rejected`，不创建任务。目录查找仍有阻塞：`listFolder` 会过滤目录，而源、目标相册目录查找都要求条目是目录，因此 `start` 无法找到源相册并进入复制。
- **COPYING**：确保目标目录存在；新建目标落点为 `REPLICA/STAGING`。逐个下载再上传，每次成功后记下目标 `remoteId`；已记录目标 id 或目标已有同名同大小文件时跳过上传，不做哈希去重或时间回写。
- **VERIFYING**：比较源、目标的文件数量与逐文件的名称和字节大小，不比较哈希、不回读内容；校验不通过不切主、不删源。
- **SWITCHING**：在同一 SQLite 事务中把源落点置为 `REPLICA/PENDING_DELETE`、目标置为 `PRIMARY/ACTIVE`，更新逻辑相册归属和清单中已登记云图的账号、落点及 `remoteId`。同步分片缓存于事务提交后尽力迁移，不影响切主结果。
- **CLEANING → DONE**：切主成功后才按清单逐文件删除源文件（非永久删除，`NotFound` 视为已清理），不删源目录。全部成功后移除源落点并结束任务；清理失败不回滚归属。
- **FAILED**：记录错误及 `manifest_json.failedState`；由调用方显式调用 `recover` 从失败阶段续跑，例如清理失败只重跑清理。没有启动自动恢复、后台重试或取消入口，也没有接入配额预检、界面只读、同步互斥或收尾扫描。

目标设计（以下为完整迁移闭环，不代表核心状态机已实现的能力）：

前置：目标账号 `ACTIVE`、配额 ≥ 总字节 × 1.1；目标账号同名目录已存在时先走去重判断，不覆盖；
迁移期间源相册 UI 标「迁移中·只读」，禁止上传/改名/删图。

```
COPYING → VERIFYING → SWITCHING → CLEANING → DONE
   │          │            │           │
   └──────────┴── FAILED ──┘           └─ 失败留在 PENDING_DELETE，后台重试，绝不回滚目标
取消仅允许在 SWITCHING 之前
```

- **COPYING**：目标账号建 `STAGING` 落点，按文件清单逐张上传/复制（沿用 `createdDateTime` /
  `lastModifiedDateTime` 保序），每张写 migration_item(`DONE`, targetRemoteId, hash, size)；
  目标端已存在同哈希文件即跳过（幂等）。
- **VERIFYING**：张数 + 每张大小 + 可用时的内容哈希全部一致（hash 为 NONE 时退化为大小 + 回读比对）才放行；
  不一致 → `FAILED`，源不动。
- **SWITCHING**：单个本地 SQLite 事务内完成：源落点 `ACTIVE` → `PENDING_DELETE`，目标落点 `STAGING` → `ACTIVE(PRIMARY)`，
  `LogicalAlbum.provider/ownerAccountId` 改新，云图 `CloudRef` 地址槽批量改写；部分唯一索引保证任意时刻恰一条 `PRIMARY`，
  事务失败整体回退。
- **CLEANING**：源落点为 `PENDING_DELETE`（不引入 `MIGRATING_SRC`），按源 `remoteDirId` 删云端目录（逐文件或整目录）；
  成功则删行并清源分片缓存；失败保持 `PENDING_DELETE`，后台重试或用户点「继续清理」，
  **绝不回滚已切换的目标**。**切主成功才删源（D11）**——删源是唯一数据丢失路径。
- **DONE**：job 结束，清旧分片里的相册缓存与 `pendingAttach`，目标分片扫描一次确认。

中断恢复：
- 进程被杀/断网：启动时把 `COPYING` / `VERIFYING` 任务恢复为可续跑（跳过已 `DONE` 的 migration_item，源仍 `ACTIVE`，不切）；
  `SWITCHING` 由事务保证要么源要么目标、不会双 `ACTIVE`；`CLEANING` 重试删源。
- 用户取消：仅 `SWITCHING` 之前允许，删目标新建部分与 `STAGING` 落点，源保持 `ACTIVE`。
- 迁移与同步并发：在 source/target 账号分片上拿锁（字段级事务），迁移期间两账号该相册的 delta reconcile 跳过该 albumId。
- 数据保证三条：① 部分唯一索引；② 所有写路径只通过落点事务；③ 云端动作只读 `ACTIVE` 落点。

### 每账号一条同步轨道

- `MediaSyncStateRoot.accounts` 保持「每账号一份」，key 为 `<provider>:<providerAccountId>`（如 `ONEDRIVE:<homeAccountId>`、`ALIYUN:<uid>`；
  不用 DB 自增 id——重装/迁移后仍稳定），value 增加 provider/accountId；
  每账号独立任务，失败只影响该账号分片。支持增量的服务商按账号保存 delta 游标（如 OneDrive Graph delta），游标失效时独立重扫；
  不支持增量的服务商（如阿里云盘 OpenAPI）逐页全量扫描，分页游标不作为增量游标。
- 登出清该分片状态 / 把对应落点置 `ORPHAN`，不删分片；删除账号提供「仅删除登录（保留分片缓存）」与「清除该账号云状态」两档。登出和删除登录都会尝试清除该账号的本机哈希索引缓存（JSON 文件与内存表），不删除云端索引（见 ADR 0059）。
- 后台任务必须显式传 accountId，不能依赖全局「当前账号」单例（R4）。

## 界面与交互（方案 A：云盘中心管账号 + 动作时选云）

三条前提：
- **P1 不引入「当前云盘」全局态**：选哪朵云只发生在动作发起的那一刻。
- **P2 两级身份 = 服务商 + 账号**：账号之间只有「并存 + 默认账号」，默认只用于预选，不改变任何行为。
- **P3 一个组件复用三处**：接入、迁移、管理页共用同一个「云盘选择列表」组件与同一套账号卡样式。

- **云盘中心**：设置页「云盘」卡片进入；按服务商分组列出所有账号（登录/登出、设为默认、重新授权、剩余额度、
  删除登录 vs 清除云状态）；同服务商多账号并存，不设全局切换器。相册页顶部「我的相册 / 云相册」三态斜杠标题升级为 chips。
- **接入选择界面**：点「接入云端」时现读一次账号列表，只把 `ACTIVE` 账号计为可用。0 个时提示「去云盘中心」添加账号或重新授权；
  1 个时自动选中，不弹选择器；2 个及以上才弹「云盘选择列表」。每张账号卡显示服务商、账号名、剩余空间；
  空间不足或当前位置不可选的卡片置灰并说明原因；私密相册默认推荐 OneDrive。
- **主页混排 + 云盘角标**：主页相册列表 = 本地 ∪ 所有已接入云盘相册混排，每本带云盘角标（现有单一蓝云角标需扩展为
  可区分服务商/账号）；目标设计为双云角标 +「两份副本」标签，实际按相册显示已确认的「N 组重复」。
- **隐私提示**：放**接入页 + 迁移确认弹窗两处**（D5）；私密相册默认推荐 OneDrive。接入目标是阿里云盘时，
  无论是单账号自动选中还是在选择器中选中，都须确认隐私风险后才开始接入；跨服务商迁移默认不做（R8）。
- **整本相册迁移**：云盘中心仅列出源账号为 `ACTIVE`、且有 `PRIMARY/ACTIVE` 落点的相册。点「迁移到另一账号」后，只能选择同服务商下其他 `ACTIVE` 账号；没有符合条件的账号时给出提示，不能进入确认。确认弹窗列出源账号、目标账号、相册名和图片数，说明校验与切主成功后才清理源文件；目标为阿里云盘时醒目提示内容检测与封号风险。
  进度弹窗显示阶段和已复制数 / 总数，失败时显示原因；仅 `FAILED` 且有任务记录时可点「重试」，从失败阶段继续。界面接入不改变上述目录查找限制。
- **动作时选云**：迁移选目标账号、改名多副本时问改哪份（D12）、固定到本机/下载按 `CloudRef` 路由。

## 旧存档迁移（一次性、幂等、可重入）

1. **同步分片 key 加 provider 前缀**：同步分片 key 从裸 `homeAccountId` 改为 `<provider>:<providerAccountId>`（`ONEDRIVE:<homeAccountId>` / `ALIYUN:<uid>`，不用 DB 自增 id；旧 key 保留别名读一次）；
   现有 OneDrive `homeAccountId` 片原位保留，生成 `CloudAccount` 行；未登录但有旧单份存档时建临时账号
   （`provider=ONEDRIVE`, `status=REMOVED`）承接，登录后认领。迁移标记存 `migration.json`，可重入。
2. **落点生成**：对每个 `Album.cloudDriveId != null` → 生成 `AlbumLanding(accountId=当前 OneDrive 账号,
   remoteDirId=cloudDriveId, role=PRIMARY, state=ACTIVE, remoteName=album.name)`；本地已有同名但无 `cloudDriveId` 的相册
   按现有「身份统一」逻辑补成同一逻辑相册。
3. **云图 URI**：旧 `yumocloud://<remoteId>` **只读兼容**，解析到默认 OneDrive 账号；新写一律
   `yumocloud://<provider>/<accountShortId>/<remoteId>`；标签档案里旧 `cloudId` 字面不改（逐字一致不变量，ADR 0031）。
   读路径同时接受双格式、单写新格式；`CloudUri.parse()/format()` 统一收口（现有直接拼字符串/比字符串的调用点全部收编）。
4. **意图键**：`localCloudState` / `pendingAttach` / `deletedMedia` 的键从「相册名 / 裸 remoteId」迁到
   `landingId` / `CloudRef`；**意图键从相册名改 albumId**（ADR 0041 原用相册名，跨账号同名会串）；
   `downloadedIds` / `downloadedLocations` 键改为 `CloudRef`。所有写走现有字段级事务，禁止读整份旧快照写回。
5. **未登录 OneDrive 时**：不丢数据，标记 `migration_pending=true`，UI 提示「登录 OneDrive 完成云端身份升级」，
   期间只读本地相册。
6. 迁移前备份原 `media_sync_state.json`，失败回滚旧文件；状态文件永不上传、不进 CONFIG_SYNC_WHITELIST（R9）。

## 二期预留

- **同册跨账号**：模型不改——`AlbumLanding` 本来就一对多；一期只加「单 PRIMARY」索引，二期去掉并允许长期 `REPLICA`，
  迁移状态机复用。所有动作/缓存键从第一天就用 `landingId`/`CloudRef`，身份卡 `cloudRefs` 一期长度 = 1、二期天然多值。
  可选预留 `album_placement_policy` 表（写入账号、固定策略），一期可不建，但不往 LogicalAlbum 加布尔列。
- **跨服务商迁移（OneDrive→阿里云盘）**：留二期；预检先过隐私提示与配额预估（D7、D5）。

## 阿里云盘接入与 SDK

- **应用内网页登录**：从云盘中心点「添加阿里云盘账号」，确认风险告知后才打开官方网页，默认用账号密码或手机验证码登录。命中风控时仅提示需用官方阿里云盘 App 扫码，不自动跳转；登录被拦截或保存失败时在页内显示原因，可重试网页登录。返回键回云盘中心。
- **登录账号槽位**：网页登录路径拿不到稳定的云端用户 id，因此只使用一个 `ALIYUN` 槽位（`providerAccountId = aliyun_web`）。登录成功后先将刷新令牌存入加密库，再写入或刷新 `cloud_accounts` 中的 `ACTIVE` 行，并使该账号的令牌缓存失效。重复登录复用同一行，登出后再登录恢复为 `ACTIVE`；这不等同于 D2 的阿里云盘多账号目标。
- 官方 Android SDK 已存在：GitHub `alibaba/aliyunpan-android-sdk`，JitPack
  `com.github.alibaba:aliyunpan-android-sdk:v0.2.3`（最后更新 2024-10-15）。
- SDK 授权接入的开发者 key/授权信息：**待郁酱注册开发者后补**；SDK 接入实现前先核对实际能力。
- D6：能力对齐 OneDrive；**SDK 缺的能力另列**（待核对清单：多账号授权与静默续期、增量/游标、内容哈希返回、
  目录改名/移动、配额查询、缩略图与视频流播、删除/恢复）。
- **文件客户端**：`CloudDriveClient` 按服务商和账号分发；OneDrive 适配器复用 `GraphClientManager`，阿里云盘适配器走 OpenAPI。
  OpenAPI 请求使用 Bearer token，复用现有令牌来源与刷新机制；网页登录令牌能否直接调用 OpenAPI 文件接口仍待真机验证。
  云媒体清单、下载、缩略图、查看器原图和视频直链、写入链路（上传/建目录/改名/移动/删除/时间回写）按归属账号及服务商走适配器；旧单账号档保留 OneDrive Graph 兼容路径。
  账号列表先展示本地记录，再异步用 `quota()` / `accountInfo()` 刷新活跃账号的配额与显示名；设置页 OneDrive 头像二进制仍走 Graph。
- **适配器能力差异**：
  - 增量：OneDrive 通过 `listAlbumTree` 读取根级 delta，游标失效（410/404）时回退全量；阿里云盘每次全量重建清单，`marker` 只用于翻页，不保存为 `deltaLink`。
  - 缩略图：OneDrive 支持按 id 拉取；阿里云盘不支持，跳过缩略图拉取，不用原图替代。
  - 原图与视频直链：两者均提供原图下载和视频下载直链；OneDrive 的大原图保留 Range 并行下载，阿里云盘使用普通下载。
  - 内容哈希：OneDrive 适配器不返回哈希；阿里云盘返回的 SHA-1 不作为 L1 所需的像素哈希。
  - 删除：OneDrive 适配器只支持移入回收站；阿里云盘适配器支持移入回收站和永久删除。
  - 小文本读取：两者均支持 `readTextFile(remotePath)`，按相对驱动器根的路径读取 UTF-8 小文本。文件不存在返回 `Ok(null)`，网络或认证失败返回 `Err`；成功返回文本、`remoteId` 和可空的 `eTag`。OneDrive 优先用 `eTag`、缺失时回退到 `cTag`；阿里云盘返回 `null` 作为 `eTag`。
  - 条件写：阿里云盘不支持 ETag 条件写；传入 `ifMatch` 时拒绝覆盖同名文件，不等同于 OneDrive 的 `If-Match`。
  - 文件时间回写：OneDrive 通过 `fileSystemInfo` PATCH 回写拍摄/修改时间（支持单条与批量）；阿里云盘开放平台无对应接口，适配器返回显式错误（`supportsFileTimePatch=false`），不伪造成功。
- 账号登录态：现有 OneDrive 侧是单账号 MSAL（`ISingleAccountPublicClientApplication`），多账号需换多账号应用或
  每账号独立 token 缓存；所有云端读写须由调用方显式传账号（R5）。

## 风险清单

- **R1 哈希来源不齐**：两朵云返回的哈希算法可能不同或无哈希。对策：L1 使用 ADR 0059 定义的像素哈希；索引缺失时只按需补录，不全量下载。
- **R2 误判重复**：仅凭同名+同大小会误合并。对策：L1 必须哈希+大小；L2/L3 只提示不自动删/不自动合并；合并要用户确认。
- **R3 URI 字符串比较遍地**：现有直接比字符串/取 remoteId 的调用点改格式后会让标签匹配、过滤、Coil 加载器集体失效。
  对策：全量走 `CloudUri` 解析器，读写兼容双格式、单写新格式，配单测覆盖各调用点；调用点数量不写死进 ADR，实施前以代码实测为准。
- **R4 账号切换串号**：现默认读「当前账号」分片；多账号下后台任务必须显式传 accountId，不依赖单例。
- **R5 MSAL 单账号库**：需换多账号应用或自管 token 缓存；Graph 客户端单例需按账号获取。
- **R6 迁移中断**：切换前失败留 STAGING 垃圾目录；切换后删源失败留两份。对策：staging 目录名带 job_id、可取消清理；
  PENDING_DELETE 幂等重试 + UI 展示「源待清理」，绝不重新激活源。
- **R7 键名/改名耦合**：现有 `localCloudState` 用相册名做键，改名/重名会错位。迁移时一并换键，否则去重副本和迁移写错状态。
- **R8 隐私动机**：提示/角标不能暴露照片内容敏感信息，只给数量；跨服务商迁移默认不做，避免把隐私图自动搬去大池。
- **R9 状态文件不上传**：`media_sync_state.json` 每设备独立，账号分片扩多账号后仍不得进 `CONFIG_SYNC_WHITELIST`。
- **R10 同 provider 两账号是隔离空间**：「跨账号可成池」只对迁移/放置策略成立，不能假设可跨账号访问同一文件。

## 未决项

- **阿里云盘 SDK 接入的开发者 key**：待郁酱注册开发者后补（D16）。
- **SDK 缺的能力清单**：待实机核对 SDK 后在实施 PR 前另列（D6）。
- **调用点改动范围**：按 11 条裁定口径，调用点数量不写死，实施前以代码实测为准。
