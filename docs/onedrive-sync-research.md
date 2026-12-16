# OneDrive 同步盘方案调研

> **2026-11-09 更新**：本文结论已落地。阶段一（配置类文件双向同步）实现见
> `docs/adr/0030-debug-isolated-bidirectional-config-sync.md`。选定的路径 = 自研 OkHttp Graph +
> 全量枚举三方基线比对（**未用 delta**，因阶段一文件量小）、冲突纯时间戳覆盖 + mtime 回写。
> **阶段二（媒体选择性接入）P0 已实现**见 `docs/adr/0031-selective-cloud-media-sync.md`：云相册只读显示 +
> 云缩略图（`thumbnails` 的 `c300x300_crop`，实测可用）+ 拍摄时间写云端 `fileSystemInfo.createdDateTime`
> （实测可写可读，作保序地基）。上传（upload session）、下载原图、释放空间/意图层待 P1-P3。

调研时点：2026-11-03。项目现状：MSAL for Android 登录 + 手写 OkHttp 调 Graph v1.0，已实现单向手动上传 `YuMoBox/` 下 tags/tag_groups/tags_recycle/watermarks/config 到 OneDrive（ADR 0026、0027）。

## 一、Microsoft Graph 官方能力（有据可查）

### Delta query 增量同步
- 首次 `GET /me/drive/root/delta` 无参数，返回分页 `@odata.nextLink`；翻到最后一页才给 `@odata.deltaLink`。
- `deltaLink` 内含的 `$deltatoken` 是**不透明字符串**（可能 >2KB），原样存，下次直接 GET 完整 URL 取增量。
- 中途页可能同时出现 nextLink 和 deltaLink —— **只在没有 nextLink 的那页保存 deltaLink**。
- 删除项带 `deleted` facet；`410 Gone` 表示 token 过期，需从头全量重扫。
- 坑：delta 返回的是**每项最新状态**（重命名两次只出一条）；**必须按 `id` 而非路径追踪**；`parentReference` 不含 path。

来源：<https://learn.microsoft.com/en-us/graph/api/driveitem-delta>

### 上传分界
- 简单 `PUT .../content` 上限 **250MB**；官方建议 **>10MiB 就用 upload session**。
- Session 分片须为 **320KiB 倍数**，单请求 <60MiB，推荐 5–10MiB，顺序上传；`404` 表示会话过期需重来。

来源：<https://learn.microsoft.com/en-us/graph/api/driveitem-createuploadsession>、<https://learn.microsoft.com/en-us/graph/api/driveitem-put-content>

### 冲突原语
- `eTag` = 整项（元数据+内容）；`cTag` = 仅内容（文件夹不返回）。
- `If-Match: <etag|ctag>` 不匹配返回 **412** —— 官方推荐的乐观锁冲突检测方式。
- `quickXorHash` 是微软/SharePoint 唯一保证可用的哈希（个人版 SHA1 正在淘汰），**判内容是否真变应用它**，而非 cTag。
- **合并不是 Graph 的职责**，官方明确"由客户端自己做"。

来源：<https://learn.microsoft.com/en-us/graph/api/resources/hashes>、<https://learn.microsoft.com/en-us/graph/api/resources/driveItem>

### 官方没有 Android 同步 SDK
`msgraph-sdk-java`（MIT）只提供请求构建，**不含同步/冲突逻辑**。OneDrive picker（MIT）只做选文件。→ **同步算法必须自研或移植。**

来源：<https://github.com/microsoftgraph/msgraph-sdk-java>、<https://github.com/onedrive/onedrive-picker-android>

## 二、开源候选（含许可证）

| 项目 | 语言 | 许可 | Android 可复用 | 算法/冲突 | 活跃 |
|---|---|---|---|---|---|
| rclone（onedrive backend + bisync） | Go | **MIT** | 逻辑可读，代码不可直接嵌（Go） | 三方基线比对；`--conflict-resolve`；size+modtime+quickXorHash | ✅ 极活跃 |
| Nextcloud Android（PR #13294 双向同步） | Kotlin/Java | **GPLv2** | ✅ 同步 Worker 可读 | 双向，15 分钟后台 job | ✅ |
| Syncthing | Go | MPL-2.0 | 局域网 P2P，非云 | 向量时钟 | ✅ |
| naipi11/onedrive-bidirectional-sync | JS | MIT | ❌ 非 Android | 基线快照 + ETag 三方比对，冲突保留本地副本 | 实验性 |
| gzxu/onedrive-sync-client | Python | AGPL-3.0 | ❌ 逻辑可读 | 三树比对，冲突即失败保数据 | 早期 |
| openmobilehub/android-omh-storage | Kotlin | Apache-2.0 | ✅ 但只做 CRUD，**无同步** | — | ✅ |

**结论：没有现成的"Android + OneDrive 双向同步"开源库可直接用。** rclone/bisync 是最成熟的算法参考（MIT，可放心抄逻辑）；Nextcloud 是 GPLv2，**代码不可抄**（传染风险）。naipi11 的基线+ETag 方案最适合小文本文件场景，可读性最好。

## 三、Android 平台机制

- **WorkManager**：周期任务最短 **15 分钟**，受 Doze/Standby 推迟；用 `enqueueUniquePeriodicWork` + `KEEP` 防重复；约束 `NetworkType.CONNECTED`/`UNMETERED`、`BatteryNotLow`。长任务(>10min)用 `setForeground` 提升为前台 worker。
- **前台服务**：Android 14+ 须声明 `dataSync` 类型 + `FOREGROUND_SERVICE_DATA_SYNC` 权限；**Android 15+ dataSync 前台服务每 24h 限 6 小时**。→ **日常同步走 WorkManager，别滥用前台服务**；只有用户主动"立即同步"才升前台。
- **SAF / DocumentsProvider**：**可以**把 OneDrive 挂进系统文件选择器（像 Google Drive）。但工作量大、需在线取流，属**独立可选功能**，非同步盘必需。

来源：<https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work>、<https://developer.android.com/develop/background-work/services/fgs/service-types>、<https://developer.android.com/guide/topics/providers/create-document-provider>

## 四、冲突与一致性策略

- **三方比对**（rclone bisync / naipi11 都用）：维护"上次同步基线快照"（id→hash/mtime），diff (本地, 基线) 与 (云端 delta, 基线)：仅一边变→单向传播；两边都变→冲突。
- 策略：`last-writer-wins`（简单但丢数据）／**保留双方副本**（如 `file.conflict1`，最安全）／按 etag/mtime。**配置文件类建议保留双方副本。**
- 本地外部改动监测：Android 无 inotify 全量可用，主流做法是**定时重扫 + (size,mtime) 指纹**（项目已有此指纹逻辑）。

## 五、推荐路径（分阶段自研轻量同步）

移植 rclone/naipi11 思路（MIT/无许可风险），不引 GPL 代码：

1. **阶段一（小文本，风险最低）**：delta query + 持久化 deltaLink 做云端增量；本地用现有 size+lastModified 指纹；冲突保留双方副本。仅同步 `YuMoBox/` 配置/标签。**← 当前已完成反向（上传）这一半**
2. **阶段二（自动化）**：`enqueueUniquePeriodicWork`(≥15min) + 网络/电量约束；进 App 前台时立即触发一次（弥补 Doze 延迟）。保留手动按钮。
3. **阶段三（图片大文件）**：>10MiB 走 upload session；用 `If-Match` cTag 做并发写保护；量大时按需同步（懒加载）而非全量镜像。
4. **可选**：DocumentsProvider 挂载为系统云盘。

**代价**：自己维护冲突与 delta token 生命周期（410 重扫、pendingOperations 等边界）。

## 来源汇总

- Graph delta：<https://learn.microsoft.com/en-us/graph/api/driveitem-delta>
- Graph upload session：<https://learn.microsoft.com/en-us/graph/api/driveitem-createuploadsession>
- Graph hashes：<https://learn.microsoft.com/en-us/graph/api/resources/hashes>
- rclone bisync：<https://rclone.org/bisync/>、<https://rclone.org/onedrive/>
- Nextcloud 双向同步 PR：<https://github.com/nextcloud/android/pull/13294>
- naipi11/onedrive-bidirectional-sync：<https://github.com/naipi11/onedrive-bidirectional-sync>
- android-omh-storage：<https://github.com/openmobilehub/android-omh-storage>
