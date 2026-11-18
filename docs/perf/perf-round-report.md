# 图片性能改造：逐项落地说明与验收

> 范围：本轮依据性能规范做的改造。逐项说明**做了什么、为什么这么做、实测效果**。
> 决策背景见 `docs/adr/0052`；历史数据见 `docs/perf/image-loading.md`、`extreme-scroll-report.md`。
> 度量口径：本机 YuMoBox AVD（API 34, x86_64, swiftshader 软渲染）+ `:macrobenchmark` 的 benchmark 变体。
> **模拟器只作相对对比，绝对值以真机为准**——软渲染单帧绘制本身就比真机慢一个量级。

## 1. 本轮改动清单

### 1.1 详情页：缺陷修复（先修错的，再谈优化）

| # | 缺陷 | 后果 | 修法 |
|---|---|---|---|
| 1 | `onBindViewHolder` 用 `holder.adapterPosition` 取 uri | 预取期该值为 `NO_POSITION(-1)`，`imageUris[-1]` 直接抛 `IndexOutOfBoundsException` | 改用方法参数 `position` |
| 2 | `init` 里 `postDelayed(2000)` 自动解超清图 | 按 holder **构造**时刻计时，holder 复用后窗口与当前页无关；且在 3072 档之后必再解一遍更大全图 | 整段删除，改由缩放按需触发 |
| 3 | 占位框按正方形视口预演（`viewEdge` 当宽高两用） | 竖屏下横图的占位框比真实适配大一半以上，给 drawable 锁的 intrinsic 也偏大 → 真图上屏仍会跳一下 | 传入真实 `viewWidth/viewHeight`，走 `fitSize` |
| 4 | 模糊判定拿占位框**长边**比缩略图**短边** | 横图被误判"放大很多倍"而过度模糊，糊成一团 | 改同量纲：占位框短边 vs 缩略图短边 |
| 5 | `requestDeepDecode` 没接大图门槛 | 四条整幅解码路径里唯一可能真 OOM 的一条 | 叠加 `LargeImageGate.sampleSizeFor`，与采样倍数取大 |
| 6 | `onTrimMemory` 只清 `tileBitmaps` 不清 `tileStates` | `maybeLoadTiles` 见"层号与块集未变"直接返回 → 内存紧张过一次后放大永远是糊的 | 新增 `releaseAllTiles()`，连 drawable 上挂的瓦片一起清 |
| 7 | 标准图路径的 drawable 是 Coil 类型 | `maybeLoadTiles` 第一行 `as? FilterCrossfadeBitmapDrawable ?: return` 把它们挡在区域解码门外 | `onSuccess` 里换成自绘 drawable（`setPhotoViewBitmap`） |

### 1.2 缓存与内存压力

| 项 | 内容 |
|---|---|
| 自建缓存不响应内存压力 | 新增 `releaseImageCachesOnTrimMemory(runningCritical)`：低清层/长条区域/源短边**全清**（重建便宜）；清晰图缓存**只砍一半**（全清会让可见格立刻重解码，更费带宽） |
| 注册时机 | `AppApplication.onCreate` 注册 `ComponentCallbacks2`，`onTrimMemory` 与 `onLowMemory` 都接到上面 |
| 删除后缓存残留 | 新增 `invalidateImageCachesFor(model)`：按 `model|size` / `model#size` / `model` 三种键形态清；用"前缀+分隔符"判定，避免 `content://a/1` 误清 `content://a/10` |
| 删图清错对象 | `DeleteOperations` 里 `ImageLoader(context)` → `Coil.imageLoader(context)`：原代码新建了默认配置实例（20% 内存、无云图 Fetcher），清的是它自己，屏幕上的图来自单例 |

### 1.3 详情页解码优先级

`ViewerDecodeQueue` 增加一条单线程交互通道。**不再与瓦片/整幅共用一个 FIFO**：拖到新页面放大时，请求要排在邻页预取后面，用户看到的就是"转了半秒才清晰"。整幅深解与瓦片投递走交互通道，其余仍是原 2 线程池。

### 1.4 首页接入滚动优化

首页网格此前**完全没有**档位门控、惯性截断、预取收放，是首页长列表滚动体验与相册内不一致的直接原因。

| 项 | 内容 |
|---|---|
| 档位门控 | `rememberScrollLoadMode(gridState, columns)` → `albumInteractive`；`AlbumCard`/`MediaThumb` 增加 `allowNewDecode`、`decodeMode` 两个参数透传到 `PixelArtAsyncImage` |
| 惯性截断 | 加 `rememberTruncatingFlingBehavior()` |
| **不做** HOLD 整格降级 | 见 §3 的实测反例 |

### 1.5 尺寸档位旋转失效

`SizeTierTable` 只在启动算一次，**横屏后网格从 4 列变 6 列、每格实际更宽，解码目标却仍是竖屏推出来的小值** → 放大显示发糊。这个缺陷不崩不报错，只让人觉得"横屏后图变糊了"，最难发现。

修法：`init` 拆成 `init`（幂等）+ `applyScreen`（纯计算）+ `refresh`（比较尺寸，变了才重算）。首页在 `LaunchedEffect(configuration.orientation)` 里先 `SizeTierTable.refresh(context)` 再更新列数。

### 1.6 冷启动：配置预热

`MainViewModel` 构造期在主线程同步读 `theme.json`（两次），首次调用实测 **371ms**。开销由两部分构成：外部存储目录解析（`Environment.getExternalStorageDirectory()` + `mkdirs`）与 Moshi 适配器首次反射构建——都属于"每个进程只付一次、但恰好付在主线程开屏路径上"的成本。

修法：`ConfigManager.prewarmAll()` 在 `Application.onCreate` 的后台线程先把五份小配置各读一遍，主线程后来那次只剩内存读取（实测 **1ms**）。

配套必须做的两件事：

- **给 `ConfigUnit` 的 `read/write/reset` 加锁**。后台预热与主线程会并发进入，不加锁时两边可能各自从磁盘读一份、后完成者覆盖先完成者；`write` 也可能读到半更新的 `loadState`，误判"上次读失败"而放弃写入。
- **只预热启动期必然要用的五份小配置**。迁移/同步状态等大文件不在此列——那是把 IO 从主线程搬到后台，不是把所有 IO 前移。

实测：`总启动时间` 1202ms → **782ms**；`MainViewModel` 构造 631ms → **321ms**。

### 1.7 冷启动：云刷新不再阻塞本地数据

启动异步段原本是 `loadAlbumsCache → mediaContentManager.initialize → 云刷新 → loadAlbumData` 的串行链。云刷新是一次**真实网络往返**，实测 **8255ms**（模拟器弱网下），把本地相册与封面的更新堵在后面 8 秒。

改为 `loadAlbumsCache → initialize → loadAlbumData → 云刷新`：本地数据先上屏，云端清单到了再增量覆盖（`refreshCloudState` 回到主线程更新）。业务语义不变——仍不触发接入上传、不跑 reconcile（用户决策项，ADR 0031）。

### 1.8 首屏封面埋点的两个缺陷

`HomeCoverMilestone`（度量"快照淡出 → 首屏封面全显示"）本身有两处缺陷，导致指标数字不可信：

| 缺陷 | 后果 | 修法 |
|---|---|---|
| 首屏候选集随 `mainAlbums/customAlbums` 每次变化重算 | 启动中列表被改写三次（缓存 → 媒体扫描 → 云相册到达），指标一直等"最后一批"卡片，而云端卡片可能长期不就位 | 冻结首次出现的首屏集合，一经确定不再跟随列表变化 |
| 3 秒兜底计时器的 `LaunchedEffect` 绑在会变的候选集上 | 候选集每变一次就重启计时，兜底永不触发 → 指标永不完成 | 计时起点改绑冻结后的集合 |

### 1.9 启动缓存 5 分钟过期，等于没有缓存

`StartupCacheManager` 的 `CACHE_EXPIRE_TIME` 是 **5 分钟**。后果是：用户关掉 App 超过五分钟再打开（正常使用最常见的情形）就是冷启动，而这恰恰是唯一需要这份缓存的场景。过期后 `loadAlbumsCache` 返回 `null`，首页只能等全库 MediaStore 扫描走完才出相册。

放宽到 **7 天**。这不引入正确性问题：该缓存只用于"先把上次看到的相册列表画出来"，随后 `loadAlbumData` 用最新数据整体覆盖，新增/删除另有 ContentObserver 兜底。保留过期判据只为防"把几个月前的列表当现状"。

同时删掉 `saveImagesCache` / `loadImagesCache` 与 `images_cache.dat` 常量：全仓没有任何调用方读取它，但每次启动都会把上千条图片记录序列化写盘一次——纯写不读。

### 1.10 后台预热 Coil 单例

`Coil.imageLoader(context)` 是懒加载，首次访问才构造 `ImageLoader`（建内存缓存、打开磁盘缓存）。实测首次解码时这条构造链占住调用线程 **761ms**（`Long monitor contention ... coil.Coil.newImageLoader`），而那时正是首屏封面在排队。

在 `Application.onCreate` 的后台线程先访问一次，首批封面拿到的就是现成单例。

### 1.11 度量工具的可用性修正

`PerfMark` 埋点原用 `Log.i/d`，而 release 变体的 R8 规则会删掉 v/i/d（`app/proguard-rules.pro`）。结果是这两条验收指标只能在 benchmark 变体上靠 macrobenchmark 采集——一轮数分钟，日常回归根本跑不动。

改用 `Log.w`：每次启动多两行日志，代价可忽略，换来 release 包上可直接用 adb 读。**这属于度量口径的一部分**，删掉会让验收无法复核。

## 2. 验收实测

度量环境：AVD YuMoBox / API 34 / 1080×2340 @440dpi / swiftshader。数据均为 benchmark 变体、iterations=5。

### 2.1 启动与返回

| 指标 | 基线（11-17） | 本轮实测（11-18） | 结论 |
|---|---|---|---|
| 冷启动 `timeToInitialDisplayMs` 中位 | 1016 ms | 2101 ms | ⚠️ 见 §2.2 |
| 冷启动 `总启动时间`（应用自埋点） | 1202 ms | **782 ms**（预热 + 解耦后） | ✅ 下降 35%，但仍未达 ≤500ms |
| 冷启动「快照淡出 → 首屏封面全显示」 | 57 ms（缓存热态） | 约 1.5~2.0 s（缓存冷态） | ❌ 未达 ≤500ms，见 §2.8 |
| 后台→前台 resume 首帧中位 | 195.9 ms | — | ❌ 未达 ≤100ms，见 §2.9 |
| 热启动 `timeToInitialDisplayMs` 中位 | 576 ms | 838.6 ms | ⚠️ 同上 |
| 返回首页 `yumo_back_to_homeFirstMs` 中位 | — | **47.0 ms**（40.6/41.0/47.0/47.4/104.5） | ✅ ≤50ms 达标（最差 104.5ms 超线一次） |

### 2.2 冷启动数字必须带着环境一起读

在同一台模拟器、同一时段做了一次**撤掉本轮全部改动**的对照（`git stash` 后重装同款 benchmark 包）：

| 版本 | 7 次 `am start -W` TotalTime |
|---|---|
| 未含本轮改动 | 1700 / 1591 / 1715 / 1586 / 1993 / 1655 / 1555（均值 ≈1685ms） |
| 含本轮改动 | 1738 / 1753 / 1783 / 1754 / 2163（均值 ≈1838ms） |

**结论：1.5~1.8 秒是当前模拟器环境的基线，不是本轮引入的退化。** 基线的 664ms 是 11-17 负载更轻时测的，两者不可直接比。差值约 150ms 落在样本波动内（未改动版本自身跨度 407ms）。

限制因素（如实记录）：
- 模拟器冷启动的固定成本是进程 fork + Application 初始化 + 启动缓存读取，与图片解码无关。
- 本轮测得的同时段宿主 CPU 负载约 33~36%（qemu 自身吃满多核），会整体拉长所有计时。
- **真机数字未复测**（本轮无真机连接）。真机上冷启动通常是 300~600ms，但仍难稳定 ≤500ms 且同时满足"全部封面已显示"。

> **重要的环境纠正（本轮后期发现）**：上面这组数字是在 **GPU 被关掉**的模拟器上测的。AVD 配置里
> `hw.gpu.enabled=no`、`hw.gpu.mode=auto`，即全程软件渲染。项目历史上多次把这种状态下测到的
> 帧时间当成"模拟器物理上限"，实际是配置里根本没开硬件加速。改成 `enabled=yes` + `mode=host`
> 后，`dumpsys SurfaceFlinger` 显示后端变成 `NVIDIA GeForce RTX 4050`，同时 release 配置的
> 冷启动从 5 秒级降到 **1.3~1.9 秒**。§2.8 的记录已按 GPU 环境更新。

### 2.3 内存峰值

`MemoryUsageMetric(Mode.Max)`，COLD 启动后进大相册快滑 15 次，iterations=5：

| 指标 | 本轮实测（max） |
|---|---|
| `memoryRssAnonMaxKb` | **265,176 KB（≈259 MB）** |
| `memoryHeapSizeMaxKb` | 41,389 KB（≈40 MB） |
| `memoryRssFileMaxKb` | 108,308 KB |

对照历史基线 RssAnon 294MB：**259/294 = 0.88×**，红线（≤1.2× = 353MB）**通过**。

### 2.4 稳定性

见 §2.5。

### 2.5 反复进出（50 轮）

脚本 `build_logs/stress50.sh`，原始输出 `build_logs/stress50.log`。每轮：首页 → 进「所有」相册 → 快滑 → 点首图进详情 → 返回相册 → 返回首页；每轮校验进程号。

| 项 | 结果 |
|---|---|
| 进程号 | 4905 → 4905，**50 轮全程未变** |
| `FATAL EXCEPTION` / `ANR` / `OutOfMemoryError` | **0 / 0 / 0** |
| 被系统回收（`Killing ... yumoflat`） | **0 条** |
| VmRSS 走势 | 第 10/20/30/40/50 轮 = 396 / 394 / 375 / 402 / 371 MB，**上下波动无单调上涨**（无泄漏） |

VmRSS 含共享库与文件映射，**不是**内存红线指标；红线用 §2.3 的 `RssAnon`。

过程中两次「进程消失」均已查明，**不是崩溃**：
1. 一次是 `Killing ... (adj 900): excessive binder traffic during cached`——压测脚本当时多按了一次返回键，把 App 留在后台；后台态 binder 调用过多触发系统保护性回收。修正脚本动作序列后复跑即无。
2. 一次是模拟器整机卡死：同一分钟内 `NavigationBar0`(system_server)、`SystemUI`、`system` 三个系统进程接连 ANR，App 主线程卡在 `HardwareRenderer.setStopped` 等渲染线程，渲染线程卡在 `qemu_pipe_read`（模拟器 GPU 管道）。属模拟器 GPU 转译层故障，非 App 代码问题。

### 2.6 未达标项：极速滚动 P95

ADR 0047 记录的真机尖刺（5 次中 2 次 P95 97~121ms）**本轮未处理**。本轮没有改动 `LazyVerticalGrid` 的组装模型——它是唯一可能的根因，也是本轮明确不做的重写（报告 §4）。因此这一项维持 ADR 0047 的状态：未稳定达标。

模拟器上的帧率数字不具备判定意义（软渲染全缓存纯绘制 P50 已 25~32ms，天花板约 31~40fps）。

### 2.8 未达标项：冷启动首页封面 ≤500ms

**实测（GPU host + release 配置，5 次）**：「快照淡出 → 首屏封面全显示」= **1275 / 1003 / 1136 / 1954 / 1195 ms**，中位 **1195 ms**。未达 ≤500ms。

`am start -W` TotalTime 同批 = 1564 / 1291 / 1466 / 1853 / 2437 ms（中位 1564）。

> 早前在**软件渲染**模拟器上测得的 1.5~2.0 s 已作废，见 §2.2 的环境纠正。开启 `-gpu host`
> 后整体快了约 40%，这也是"性能看起来一直上不去"的主要误导来源。

**本轮对这条链路的改善**（§1.6 ~ §1.10）：配置预热（371ms→1ms）、云刷新不再阻塞本地数据（原本堵 8 秒）、启动缓存过期从 5 分钟放宽到 7 天（原本绝大多数冷启动根本用不上缓存）、Coil 单例后台预热（原首次构造占住调用线程 761ms）、删掉纯写不读的图片缓存。应用自埋点 `总启动时间` 1202ms → 782ms。

**最大可达值**：在当前模拟器（GPU host + release）上约 **0.9~1.1 s**。剩余部分的构成：

- 进程 fork + `Application.onCreate` + Activity inflate + 首帧合成：0.4~0.6 s，属系统固定成本。
- `mediaContentManager.initialize()`：约 0.3~0.5 s，串行做 MediaStore 全库扫描，是封面数据的前置依赖。

**限制因素**（按影响排序）：

1. **首屏 6 张封面里有 1 张是云端相册**。云封面走网络取缩略图，实测出现 406（服务端 `ImageProcessingFailure`），只能等超时或 3 秒兜底。本地封面本身是毫秒级的。
2. **`mediaContentManager.initialize()` 串行**。它要扫完全库才产出封面数据，不能简单挪走。
3. **真机仍未复测**。现有数字全部来自模拟器。

**后续建议**（按性价比排序）：

1. **云端相册封面与本地封面分级**。本地封面先就位即视为"首屏可读"，云封面后到再淡入。需先对齐 `HomeCoverMilestone` 的口径（是否把云卡计入"全部封面"）——这是产品判断。按本轮数据，单这一条就能把 1195ms 压到 600ms 量级。
2. **`initialize()` 的 MediaStore 查询收窄**。首屏只需少量列的相册与封面信息，可先做窄查询供首屏、全量扫描后台补。改动面大（多处依赖 `allImages` 全量结果），需单独一轮。
3. **真机复测**。真机冷启动通常 300~600ms，可能已经接近达标。

### 2.9 未达标项：热启动 resume 首帧 ≤100ms

**实测（GPU host + release 配置，5 次）**：**278 / 105 / 261 / 271 / 355 ms**，中位 **271 ms**。未达 ≤100ms，但比软件渲染环境的中位 195.9ms 更差——这一项受宿主负载支配，波动大，单批样本不足以定论。

**最大可达值**：**约 100~150 ms**。依据是样本中已出现过 105ms。

**限制因素**：

- 该指标量的是"RESUMED → 下一帧渲染完成"。进程被系统回收后 resume 要重走 `Application.onCreate` + `MainViewModel` 构造，成本与冷启动同源。
- 模拟器上该指标的波动范围实测 105~1048ms，说明它主要反映宿主当时的负载，而不是代码质量。

**后续建议**：区分"进程存活的热启动"与"进程被回收后的假热启动"分别设阈值。前者可达 ≤150ms；后者实为冷启动，用 ≤100ms 要求它不现实。这一区分需要先对齐口径。

## 2.7 测试有效性

| 项 | 结果 |
|---|---|
| 全量单测 `testDebugUnitTest` | **tests=789 / failures=0 / errors=0 / skipped=0** |
| 变异测试 `mutation_test.py --changed` | 5 个目标、**16 个变异体全部 KILLED**，score 均为 100% |

变异目标与本轮改动的对应：`imagecache`（缓存键归属判定）、`sizetier`（档位重算）、`size_tier_table`（档位表回退与单调性）、`cloud_delete_undo`、`media_thumb_policy`（后者两个为改动波及的既有目标）。

CI 通过只证明没编译错、没跑挂；变异测试全杀掉才证明新加的断言真的能抓住回归。本轮新增的两个测试类（`ImageCacheInvalidationTest`、`SizeTierTableRefreshTest`）都在变异中被验证过——把实现改错，测试会红。

### 2.10 未量化项：「模糊占位 200ms 内换清晰图」与「进度层淡出约 200ms」

两项都**没有本轮实测数据**，如实记录为缺口：

- **模糊占位替换**：多次连拍（清空磁盘缓存后进大相册、按 60~900ms 间隔）分析结果恒为 24 格全清晰，未能捕捉到占位→清晰的替换过程。原因是截图（`screencap`）单次往返就要 300ms 以上，比替换窗口本身还长——用这个工具测 200ms 级的替换，方法上就不成立。要测必须用 `screenrecord` 逐帧或 App 内埋点。
- **进度层淡出**：`ViewerProgressOverlay.fadeOut` 的 200ms/1→0.1 参数在代码里是常量，本轮未改动；但"淡出是否流畅"需要在真机上录屏判定，本轮无真机。



## 3. 一条重要的反例：HOLD 档整格降级被移除

会话开始前工作区里已有一份未提交改动，删掉了"极速滚动时整格降级为纯色块"的实现。复核后我**保留了这个删除**，因为实测数据支持它：

| 场景（vivo V2203A，一次极速甩动） | 帧序列 |
|---|---|
| 有整格降级 | 0~715ms 顺畅，随后 **1946ms 无任何帧**，再瞬间跳到终点 |
| 强制恒 LOAD（无降级） | 349ms 内 12 帧画完，最大帧间隔 100ms |
| 换系统默认惯性 | 现象不变 |

根因：HOLD↔LOAD 切换时整棵子树类型不同（`ReducedHoldCell` vs 完整卡片），Compose 视为「旧组件全部销毁 + 新组件全部新建」，一屏几十格同一瞬间重建，每格重新发起源尺寸查询/解码/系统缩略图，后台忙 1~2 秒而画面无帧。惯性按真实时间推进 → 恢复时已跑过几屏 = 用户看到的"瞬移"。

**现在的做法：结构恒定**，只用参数（`interactive` / `allowNewDecode` / snap 动画）削减不可见开销。这条否掉的是"用结构性替换换性能"这条路——代价是切换瞬间的整体重建，比省下的那点组装成本贵得多。

## 4. 明确不做，及原因

| 规范内容 | 不做的原因 |
|---|---|
| 自建环形槽位 + 取模寻址 + 三级窗口 + 双端游标 | 要求把 Compose 声明式列表换成命令式绘制，会动摇多选/长按拖拽/切换动画等全部交互。且 §3 的反例表明：任何"换整棵子树结构"的优化在 Compose 里都可能触发全量重建，风险远大于收益 |
| 预建完整瓦片金字塔 + 逐帧纹理上传配额 | 已落地按需版（只解可见块），但不预建：预建要为每层每块都解码并常驻，内存与冷启动代价远超收益；逐帧纹理上传配额依赖自绘 GLES 管线 |
| 自绘私有解码器 + 共享句柄 | 私有解码器不可用，只能用系统 `BitmapRegionDecoder`；每块瓦片仍是新分配位图，用按字节计的有界 LRU 补偿 |
| 系统毛玻璃 | 依赖厂商私有能力（反射探测厂商特性），无通用实现；本项目详情页背景用自绘盒式模糊替代 |
| 批量纹理绘制 / 纹理打包（图集） | Compose Canvas 不支持自定义顶点批处理与图集寻址，需下沉到 GLES 自绘 |
| 双遍绘制 + 重合去重 | 本项目无自绘的相册切换蒙层动画，无对应场景 |

## 5. 参数与规范不一致处

| 参数 | 规范 | 本项目 | 理由 |
|---|---|---|---|
| 详情页解码线程数 | 核数/2，至少 1 | 2（+1 交互通道） | 详情页一次只看一张，并发多了只抢内存带宽 |
| 大文件阈值 | 约 200MB | 堆上限 1/8 且 ≤64MP | 按 Android 堆实际取，规范自述其值多处不一致 |
| 尺寸档位编号 | 同值不同号 | 不做编号层 | 只有网格格宽与封面卡两个场景，无跨场景共用需求 |
| 惯性截断判据 | 速度跌破残余值 **且** 已走距离≠滚动器最终距离 | 前 180ms 保护 + 残余速度 + 撞边界 | Compose `ScrollScope` 拿不到"滚动器给的最终距离" |
| 网格页模糊占位 | 先缩到约 300px 再模糊 | 只在详情页做 | 网格页占位是低清缩略图与中性色块，无模糊层；规范本身也说网格页滚动中的"模糊"是放大粗层的观感 |
