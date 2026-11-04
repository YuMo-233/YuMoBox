# 0028 — 云端设置镜像：后台自动同步、开关、账户信息缓存

## Context

ADR 0027 把上传范围扩到全部用户设置，但触发仍只有设置页的一个手动按钮。用户要求做成「后台自动同步」，同时修掉设置页三个观感/功能缺陷：

1. 存储容量数字会来回跳。根因是 UI 里写死的假兜底 `"2.1 GB / 5.0 GB"`（网络失败时退回它），且配额/头像**完全没有磁盘缓存**，每次进设置页都从零刷新。
2. 头像从未成功显示过。`getUserPhoto` 请求的 URL 是 `beta/me/photo/value`，**少了 `$`**（必须是 `/photo/$value`），个人账户恒 404，永远落回首字母。
3. 财务/身份信息每次都重新拉网，进页面有可见的空白/跳变。

用户关心性能：相册有 8000+ 图片，只新增一张图时自动同步会不会卡。已确认**不会**——同步只覆盖约 190 个小 JSON/yumowm（`UploadTargets` 的 5 个目录），照片本体不在范围内，指纹命中即跳过。

## Decision

### 1. 周期 15 分钟 + 回前台补跑

WorkManager 周期任务最短 15 分钟，受 Doze/Standby 推迟，所以：

- `OneDriveSyncWorker` 周期 15 分钟、约束 `NetworkType.CONNECTED`、退避 EXPONENTIAL 30s、`ExistingPeriodicWorkPolicy.UPDATE`（保留原排期，不重置计时）。
- `CloudSyncForegroundTrigger` 监听 `ProcessLifecycleOwner` 的 ON_START（进程级前后台切换），回前台时补跑一次。只在「整个 App 从后台回前台」触发，从查看器/水印页返回主页不触发；5 分钟节流挡住锁屏、通知栏等频繁切换。

**不做本地改动即时触发**：配置、回收站、水印没有变更信号，为它补三套事件流的复杂度不抵收益；190 个文件的指纹扫描本身极廉价。

### 2. 自动跑跳过列回自检

`runUpload` 末尾的 `verifyAll` 要对 5 个目录各列一次（网络往返）。自检的用途是手动点完后给人看结果；每 15 分钟多打 5 次请求没有收益。故 `runOnce(force, selfCheck)` 增加开关，自动路径传 `false`。

`UploadState.Finished` 增 `selfCheckRan: Boolean`，避免 UI 把「没做自检」的零值当成「本地 0 / 云端 0」展示。

### 3. 单一路径 `runOnce`，竞争只由互斥锁一处判定

`start()` 从「自己 tryLock + runUpload」改为「`scope.launch { runOnce(...) }`」，新增 `suspend fun runOnce(...): UploadState?`。Worker 直接 `await` 它。两条路径共用同一个 `runMutex` 与 `_state`。互斥失败返回 `null`，不排队：自动那次的需求已被正在跑的那次覆盖。

**不用「读状态判断是否在跑」作为第二把门**。旧 `start()` 既有状态门（`if (_state is Preparing/Running) return`）又有锁门，两者不是同一临界区，构成 TOCTOU：在跑者写终态与释放锁之间，`start()` 可能读到终态、预置 `Preparing`、随后抢锁失败即返回 —— 状态永久卡在 `Preparing`，按钮锁死，直到下个周期 Worker 绕过状态门自愈。改为：`start()` 只同步预置 `Preparing` 拿一个可观察起点，竞争全部交给协程里的 `runMutex.tryLock()`；抢锁失败的一方用 `_state.compareAndSet(Preparing, previousState)` 原子回滚自己那一次预置（不覆盖在跑者已写的 `Running`/终态）。Worker 直调不预置、不回滚。

### 4. 开关，默认开启

设置页加 Switch，存 `PreferencesManager`。关闭 → `cancelUniqueWork("one_drive_sync")`，手动按钮仍可用。周期任务在 `MainActivity.onCreate` 落地（不是 `Application.onCreate`：后者在 WorkManager 冷启进程时也会跑，会 UPDATE 正在执行的任务）。

### 5. 配额/头像缓存进 SharedPreferences

复用现有 `PreferencesManager`，不新建文件、不引 DataStore：

- 配额存 `cloud_quota_total` / `cloud_quota_used`；进设置页首帧直接用它构造 `DriveQuotaInfo`，网络回来再淡入更新（`AnimatedContent`）。
- 真名存 `cloud_display_name`（来自 v1.0 `/me` 的 `displayName`），头像存 `cloud_avatar_base64`（Base64，上限 256KB，超出不缓存）。
- 登出时 `clearCloudAccountCache()`，避免泄露上一个账户的数字与头像。

### 6. 手动刷新按钮移除

进页面即自动刷新，手动按钮是冗余入口。同时**删掉写死的假兜底 `"2.1 GB / 5.0 GB"` 与 `0.42f`**——它们正是「数字跳变」的直接原因。无数据时显示 `"—"`。

### 7. 修 `/photo/$value`

`getUserPhoto` 的 URL 少了一个 `$`，这是头像从未成功的唯一原因。三处只读 Graph 方法改用已有的共享 `fileHttpClient`（此前每次 new 一个 OkHttpClient）。

## Considered Options

- **后台用前台服务常驻**：拒绝。Android 14+ 限 `dataSync` 前台服务每日时长，日常同步不该吃这个额度。
- **回前台补跑用 OneTimeWorkRequest**：拒绝。要经过 WorkManager 排队与约束，延迟明显且状态不进 `_state`；直调复用已被验证的手动路径。
- **缓存写独立 JSON 文件**：拒绝。需处理目录、上传白名单排除、启动异步读；SharedPreferences 一个键就够。
- **头像缓存 Bitmap 序列化**：拒绝。存原始字节的 Base64 更简单，解码在 IO 线程。
- **周期注册放 Application / BackgroundInitService**：拒绝。两者在 Worker 冷启进程时都会执行，会 UPDATE 正在跑的任务。
- **补三套本地变更事件流做即时同步**：拒绝。无信号源，复杂度不值。

## Consequences

- 云端设置最多滞后约 15 分钟（周期）+ 前台补跑兜底；用户主动点按钮仍立即生效。
- 周期任务冷启进程时，`BackgroundInitService` 的前台服务启动可能被 Android 12+ 拒绝（已捕获记日志）；Worker 自行 `MsalAuthManager.initialize`，不依赖该服务。
- MSAL 冷启 5 秒超时可能让某轮自动同步失败，靠下个周期重试；`common` 多租户偶发需交互的静默刷新同样靠重试兜底。
- 自动同步失败在设置页如实显示 `Failed`（不降噪）；未登录时 Worker 与前台补跑都先预检 token，静默跳过、不污染 UI 状态。
- `allowBackup=true` 下头像与显示名会进系统备份；体量小、非敏感，暂不加排除规则。
- 仍然只有上行、没有下载与冲突合并，因此术语上仍属「云端设置镜像」，不叫「同步盘」。
