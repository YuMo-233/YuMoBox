# ADR 0059：云端哈希映射表（云图免下载拿哈希）

- 状态：已采纳（2026-12-18，Item 404 阶段 1）
- 相关：ADR 0057（多云盘接入）、ADR 0055（云图按需下载只认 remoteId）

## 背景

标签身份是本地解码像素的 SHA-256（`utils/ImageHashCalculator.kt` 的 `sha256OfBitmap`，`pixel-sha256-v1`），
不是文件字节哈希。云图在本地已释放时，打标签必须先下载才能算哈希；去重 L1 也缺云端哈希来源。
`cloud_images` 表虽已有 `content_hash` / `hash_kind` 列，但目前只读、没有任何写入点。

两家云盘列目录返回的文件哈希（OneDrive quickXor/SHA1、阿里云盘 content_hash 多为 SHA-1）
算法与本地标签身份不同，**不能直接当标签身份**，只能当变更校验 / 去重候选。
云盘文本文件没有原地编辑接口，OneDrive Graph 与阿里云盘 OpenAPI 都是整份覆盖上传小文件。

郁酱原话（2026-12-18）：云端存一份图片哈希和云 id 的映射表，打标签 / 去重时可以直接查表拿哈希，
不用下载云图；关键点是读云上还是本地缓存、算哈希的时机（上传时算不阻塞上传）、
旧版已上传云图没有映射表的回退路径、删图后映射表要清理，以及两种读写方式都权衡。

## 决策

1. **每账号一份云上小 JSON 索引为权威副本**：放在该账号云盘应用目录下，结构带 `version`，
   条目 `remoteId -> { hash, hashKind, sizeBytes, updatedAt }`，墓碑 `remoteId -> { deletedAt }`。
   本机 `cloud_images.content_hash` + 内存/本地缓存是快路径（本地缓存优先，绝不逐次直读云上）。
2. **读**：本地缓存/内存 map 优先；启动/定时后台拉云端文件对账更新；云上拉不到不阻塞，复用旧路径。
3. **写**：本地先改立即生效 + 标脏防抖批量整份覆盖上传。冲突检测：OneDrive 用 eTag/If-Match；
   阿里云盘无 eTag，用 version + 先拉后合并，逐 remoteId LWW（时间大者胜；同时间 entry 胜墓碑；
   entry 对 entry 同时间取 hash 字典序大者；墓碑对墓碑同时间结果相同；两版本不等抛错）。
4. **哈希时机**：上传成功拿到 remoteId 后异步入表，不阻塞上传主流程；复用 `ImageHashCache` 命中零成本；
   `hashKind = pixel-sha256-v1`，绝不把文件字节哈希当标签身份。
5. **回退路径（旧云图无映射）**：不批量下载。阶段 2 按需懒补：打标签 / 去重需要且索引无 hash 时
   入低优先级后台队列（一次一张、空闲/Wi-Fi 才跑），下载算哈希写回；用户正常看/下载该图时顺手补录；
   列目录自带哈希只做变更校验 / 去重候选，不当标签身份。
6. **清理**：删云图 / 取消接入 / 登出账号同步删条目（写墓碑）；定期与列目录对账
   （索引有云端无 → 删 entry 并写墓碑 deletedAt=now，已有墓碑不动，云端有索引无不补录）；
   墓碑定期 compact（删 `deletedAt <= now - retentionMillis` 的墓碑，默认保留 30 天，entries 不动）。

## 本阶段（阶段 1）范围与非目标

- 只新增包 `com.example.yumoflatimagemanager.data.cloud.hashmap` 的纯逻辑：
  `CloudHashMapModels.kt`（模型与常量）、`CloudHashMapCodec.kt`（确定性 JSON 编解码）、
  `CloudHashMapOps.kt`（recordEntry / markDeleted / mergeCloudHashMaps / reconcileWithListing / compact），
  及单测 `CloudHashMapTest.kt`、变异目标 `cloud_hash_map` / `cloud_hash_map_codec`。
- 非目标：不改任何现有调用点、DB 迁移、`CloudDriveClient`、上传 / 标签 / 去重代码；不做云端文件读写；
  不批量回填旧图；不加数据库迁移与兜底。

## 阶段 2 接点

- 本机缓存仓库：`CloudHashMapStore` 每账号落盘到 `<cacheDir>/<sanitize(accountId)>.json`
   （`[A-Za-z0-9._-]` 以外字符替换为 `_`），每次变更先走阶段 1 纯操作再原子写回（同目录 `.tmp` → rename）。
- 上传成功拿 remoteId 后异步入表（`recordEntry`）；删图 / 登出写墓碑（`markDeleted`）。
- 扩展 `CloudDriveClient` 读小文件内容（`readFileBytes` 等）；同步时拉云端索引与本地合并（`mergeCloudHashMaps`），
  整份防抖覆盖上传（OneDrive If-Match；阿里云盘 version + 回读合并）。
- 定期列目录对账（`reconcileWithListing`）与墓碑清理（`compact`）。
- 标签 / 去重路径优先查索引拿哈希，缺失才走懒补队列；旧图不批量下载。
 - 同步层：`CloudHashMapSync` 读写 `<SyncRoot.ROOT_NAME>/cloud-hash-map.json`（release 即 `YuMoBox/cloud-hash-map.json`）；
   `refreshFromCloud` 拉取后与本地 LWW 合并，`flush` 整份上传并携带上次 eTag 的 If-Match；冲突时重读合并只重试一次；
   `recordUpload` / `markDeleted` 只标脏不自动上传，`scheduleFlush` 在防抖窗口内合并为一次上传。
- 上传成功接线（阶段 2d）：`MediaCloudUploader.attachAlbums` 的新上传成功分支把 `(accountId, remoteId, img)` 攒批交给
  `CloudHashMapUploadRecorder.enqueueUploadBatch` 异步算哈希入表（不阻塞接入收尾）；`CloudHashMapSyncRegistry`
  按账号缓存同一 `CloudHashMapSync`，`lastRefreshOk` 为 false 时按需 refresh，refresh 失败仍写本地表但不调度 flush。
- 旧云图懒补（阶段 2f）：标签路径查映射表仍无哈希时调度唯一一次性 WorkManager 任务（非计费网络 + 电量不低），由 `CloudHashMapBackfillWorker` 顺序一次一张下载算 `pixel-sha256-v1` 并写回本地表，单次最多 50 张、连续 3 张失败即停，已有映射条目不下载；不做清理/登出/对账，也不在正常下载时顺手补录。
- 下载 / 删除 / 登出清理（阶段 2g）：正常下载成功后 `CloudHashMapUploadRecorder.enqueueFileHash` 在后台用本地文件补录 `pixel-sha256-v1`（已有像素哈希则连哈希都不算，不 await 主流程）；删云图 / 删云端相册成功后对删除成功的 remoteId 写墓碑并 `scheduleFlush`（失败只记日志，不影响删除语义）；删账号（`CloudStore.deleteAccountAndLandings`）与登出置 REMOVED（`CloudStore.updateAccountStatus`）清掉本机缓存文件与内存表（`CloudHashMapSyncRegistry.clearAccount`，无缓存实例时直接删文件）。不接对账 / compact / 启动刷新。
- 对账 / 过期墓碑清理 / 启动与周期刷新（阶段 2h）：`CloudHashMapSync.reconcile(remoteIds, now)` 用列目录清单调 `CloudHashMapStore.reconcile`（本地有、清单没有的条目变墓碑，`deletedAt = now`），`CloudHashMapSync.compact(now, retentionMillis = 30 天)` 清掉 `deletedAt <= now - 30 天` 的旧墓碑；两者有变化才写脏标记并 `scheduleFlush`，返回是否变化。`CloudHashMapReconcile.refreshAll` 逐账号先 `refreshFromCloud` 合并云端表，再用该账号缓存的云图清单（跳过视频与空白 remoteId；清单为空不 reconcile，防把未扫描账号整表写成墓碑）对账并 compact，全程 runCatching 不抛。接入点：`MediaCloudInventory.refreshViaClient` 清单刷新成功后同步对账；`OneDriveSyncWorker` 周期同步结束后后台跑一次；`BackgroundInitService.initializeAll` 启动第 7 步跑一次。

## 验证

- 单测 `CloudHashMapTest`：编解码往返、编码 key 排序确定性、version 不符 / 坏 JSON 抛错、
  recordEntry 覆盖并清墓碑、markDeleted 删 entry 写墓碑、merge 四类 LWW 与可交换性、
  reconcile 只删缺失且不补未知 id、compact 边界（刚到期删 / 未到期留、entries 不动）。
- 变异测试目标 `cloud_hash_map`（Ops）与 `cloud_hash_map_codec`（Codec）注入 version 校验、
  merge 墓碑规则、reconcile 缺失删除、compact 边界等变更，均由该单测杀死。
- 阶段 2g 单测 `CloudHashMapUploadRecorderTest`（下载补录：文件哈希入表、空哈希拒绝、已有像素哈希不重算）、`CloudHashMapStoreTest`（`deleteLocal` 删文件并重置内存）、`CloudHashMapSyncRegistryTest`（有 / 无缓存实例两种路径都删本机缓存）；变异目标 `cloud_hash_map_recorder` 新增空哈希返回成功、字节数恒 0、已有哈希仍重算三条，`cloud_hash_map_store` / `cloud_hash_map_registry` 覆盖 `deleteLocal` 与清理分支。
- 阶段 2h 单测 `CloudHashMapReconcileTest`（对账保留清单内 / 清单外变墓碑 / 跳过视频与空 remoteId、compact 超 30 天删旧墓碑保留 30 天内、空清单跳过 reconcile 不误写墓碑、合并云端后对账并 flush 上传、读云失败不抛仍按本地清单对账）与 `CloudHashMapSyncTest` 追加 reconcile/compact 返回值语义；变异目标 `cloud_hash_map_reconcile` 新增空清单不跳过、不调 compact、不先读云三条，均由该单测杀死。
- 本机不跑 Gradle，构建 / 单测 / lint / mutation 全部交给云端 CI。