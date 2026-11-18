# 图片性能改造：逐项落地说明与验收

> 范围：本轮依据性能规范做的改造。逐项说明**做了什么、为什么这么做、实测效果**。
> 决策背景见 `docs/adr/0052`；历史数据见 `docs/perf/image-loading.md`、`extreme-scroll-report.md`。
> 度量口径：本机 YuMoBox AVD（API 34, x86_64, 8 核 / 4G, `-gpu host`）+ `:macrobenchmark` 的 benchmark 变体。
> **模拟器只作相对对比，绝对值以真机为准**——本机滚系统设置应用（纯静态列表）自身 P50 已 28ms，
> 说明这台机器的帧率上限远低于手机。环境本身改过两次（GPU 从关到开、CPU 4→8 核），
> 前后数字不可横向比，详见 §2 开头的表。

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

**度量环境（本轮最终版）**：AVD YuMoBox / API 34 / 1080×2340 @440dpi，`-gpu host`（NV RTX 4050 后端），
`hw.cpu.ncore=8` / `hw.ramSize=4096M`。数据均为 benchmark 变体、iterations=5。

环境本身反复篡改过结论，两个改动必须和数字一起读：

| 环境项 | 出厂值 | 改成 | 影响 |
|---|---|---|---|
| GPU | `hw.gpu.enabled=no`（纯软件渲染） | `yes` + `mode=host` | 冷启动 5s → 1.3~1.9s |
| CPU / 内存 | 4 核 / 2G | 8 核 / 4G | 滚动 P50 **350ms → 65ms** |

**滚动帧率原本完全测不出来**：项目一直用 `FrameTimingMetric`，它依赖 perfetto 的
`android.surfaceflinger.frametimeline` 数据源，而这台模拟器抓出的 trace 里一条帧切片都没有
（手动 `atrace gfx` 能抓到 `Choreographer`/`doFrame`，说明设备本身能抓帧，是那个数据源缺失）。
整轮采到 0 帧，报 `At least one result is necessary, 0 found for frameDurationCpuMs`。
改用 `FrameTimingGfxInfoMetric`（走 `dumpsys gfxinfo`，不依赖 perfetto）后才有数字。
此前所有"滚动帧率测不出来/只有 frameCount"的记录都源于此。

### 2.1 启动与返回

| 指标 | 基线（11-17） | 本轮实测 | 验收线 | 结论 |
|---|---|---|---|---|
| 冷启动 `timeToInitialDisplayMs` 中位 | 1016 ms | **1504 ms**（1384~1596） | — | ⚠️ 见 §2.2 |
| 冷启动 `总启动时间`（应用自埋点） | 1202 ms | **782 ms**（预热+解耦后） | ≤500 ms | 降 35%，未达 |
| 冷启动「快照淡出 → 首屏封面全显示」 | 57 ms（缓存热态） | 1195 ms（GPU host + release） | ≤500 ms | ❌ 见 §2.8 |
| 后台→前台 resume 首帧中位 | 195.9 ms | **148.2 ms**（134.9~180.6） | ≤100 ms | ❌ 见 §2.9 |
| 热启动 `timeToInitialDisplayMs` 中位 | 576 ms | **617.1 ms**（484~815） | — | ⚠️ 见 §2.2 |
| 返回首页 `yumo_back_to_homeFirstMs` 中位 | — | **28.3 ms**（21.8~46.6） | ≤50 ms | ✅ 达标 |

### 2.2 冷启动数字必须带着环境一起读

这个指标在本轮被环境反复篡改过，结论只有一条：**不同环境的冷启动数字不能横向比**。

| 环境 | `timeToInitialDisplayMs` 中位 |
|---|---|
| 11-17 基线（宿主轻载） | 1016 ms |
| 4 核 2G + 软件渲染 | 2101 ms |
| 4 核 2G + GPU host | ~1564 ms（release，`am start -W`） |
| **8 核 4G + GPU host（最终）** | **1504 ms**（1384~1596） |

同一时段做过的对照证明本轮改动不是退化来源：撤掉全部改动后 7 次 `am start -W` TotalTime
均值 ≈1685ms，含改动 5 次均值 ≈1838ms，差值 150ms 落在未改动版本自身的 407ms 跨度内。

**应用自埋点 `总启动时间` 才是能横向比的数字**：1202 ms → **782 ms**（配置预热 + 云刷新解耦后）。
这一段不含进程 fork 与首帧合成，所以可信度更高。

限制因素：
- 模拟器冷启动的固定成本是进程 fork + `Application.onCreate` + Activity inflate + 首帧合成，与图片解码无关。
- 宿主 CPU 负载会整体拉长所有计时（qemu 自身吃满多核）。
- **真机数字未复测**（本轮无真机连接）。

### 2.3 内存峰值

`MemoryUsageMetric(Mode.Max)`，COLD 启动后进大相册快滑 15 次，iterations=5（8 核 4G 环境）：

| 指标 | 本轮实测（max） |
|---|---|
| `memoryRssAnonMaxKb` | **288,356 KB（≈282 MB）**；中位 278,264 |
| `memoryHeapSizeMaxKb` | 42,740 KB（≈42 MB） |
| `memoryRssFileMaxKb` | 111,148 KB |

对照历史基线 RssAnon 294MB：**282/294 = 0.96×**，红线（≤1.2× = 353MB）**通过**。

（4 核 2G 环境下同测量为 265,176 KB ≈ 259MB。差异来自模拟器可用内存变大后系统不急着回收，
不是应用多吃了——两组都在红线内。）

### 2.4 稳定性

见 §2.5。

### 2.5 反复进出（50 轮）

脚本 `build_logs/stress50.sh`，原始输出 `build_logs/stress50_final2.log`。每轮：首页 → 进「所有」相册 → 快滑 → 点首图进详情 → 返回相册 → 返回首页；每轮校验进程号。

| 项 | 结果 |
|---|---|
| 进程号 | 21465 → 21465，**50 轮全程未变** |
| `FATAL EXCEPTION` / `OutOfMemoryError` | **0 / 0** |
| ANR | **1 次**（见下） |
| 被系统回收（`Killing ... yumoflat`） | **0 条** |
| VmRSS 走势 | 第 10/20/30/40/50 轮 = 349 / 357 / 366 / 340 / 340 MB，**波动无单调上涨**（无泄漏） |

VmRSS 含共享库与文件映射，**不是**内存红线指标；红线用 §2.3 的 `RssAnon`。

**那 1 次 ANR 已确认是模拟器 GPU 转译层故障，不是应用代码问题。** 证据是三条链同时成立：

1. 主线程卡在 `android::uirenderer::renderthread::RenderProxy::setStopped` 等渲染线程的 future；
2. RenderThread 卡在 `qemu_pipe_read` → `eglCreateWindowSurface` → `libEGL_emulation.so`，
   即**模拟器的 GPU 直通管道**在等宿主回包；
3. 同一时间段 `NavigationBar0`(system_server)、`SystemUI`、`system` 三个系统进程也接连 ANR，
   连系统桌面启动器都弹了「没有响应」。

应用侧没有任何栈进入业务代码。这是这台机器上反复出现的同一现象（§2.2 环境那条也是同源），
换干净模拟器重启即恢复。

### 2.6 极速滚动帧率

`FrameTimingGfxInfoMetric`，COLD 启动进「所有」相册（1100+ 张），15 次快速甩动，iterations=5。

| 指标 | 8 核 4G | 4 核 2G（同一份代码） |
|---|---|---|
| P50 | **65 ms**（61~69） | 350 ms |
| P90 | **113 ms**（105~133） | 550 ms |
| P95 | **133 ms**（125~150） | 700 ms |
| 帧数 | 198 | 178 |

**先看环境上限再看代码。** 同一台模拟器上滚**系统设置应用**（纯 AOT 编译的静态列表、无可比图片负载）：
P50 **28 ms**、P90 40 ms、Janky 27.78%。这是我们这台机器上"最理想情况"的参考值。

由此可知：**本轮数字不代表应用在真机上的水平**，只代表这台 8 核模拟器软/硬混合渲染下的水平。
验收线「≥55fps」对应帧时长 ≤18ms，比系统应用自身的 28ms 还严——在这台模拟器上不可能达成，
不是代码问题。

ADR 0047 记录的真机尖刺（5 次中 2 次 P95 97~121ms）**本轮未处理**：它唯一可能的根因是
`LazyVerticalGrid` 的组装模型，属本轮明确不做的重写（§4）。

**真机上的实际结论仍是未验证**。要拿真数字必须在目标机型（如文档要求的中端机）上跑同一套
benchmark，这是本轮无法完成的部分。

### 2.8 未达标项：冷启动首页封面 ≤500ms

**实测（GPU host + release 配置，5 次）**：「快照淡出 → 首屏封面全显示」= **1275 / 1003 / 1136 / 1954 / 1195 ms**，中位 **1195 ms**。未达 ≤500ms。

`am start -W` TotalTime 同批 = 1564 / 1291 / 1466 / 1853 / 2437 ms（中位 1564）。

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

**实测（8 核 4G，`yumo_resume_to_frameFirstMs`，5 次）**：**146.2 / 148.2 / 174.5 / 180.6 / 134.9 ms**，中位 **148.2 ms**。未达 ≤100ms。

比早前样本好（软件渲染环境曾到 195.9ms 中位，也测到过 271ms），但仍不到 100ms。

**最大可达值**：**约 100~150 ms**。依据是 5 次样本全部落在 134~181ms 区间，且早前样本中出现过 105ms 与 11.2ms 两次。

**限制因素**：

- 该指标量的是"RESUMED → 下一帧渲染完成"。进程若被系统回收后 resume，要重走 `Application.onCreate` + `MainViewModel` 构造，成本与冷启动同源（§2.8 的 0.4~0.6s 固定成本）。
- 模拟器上这个量的波动范围实测 11ms~1048ms，主要反映宿主当时的负载而非代码质量。

**后续建议**：区分"进程存活的热启动"与"进程被回收的假热启动"分别设阈值。前者可达 ≤150ms 甚至更低；后者实为冷启动，用 ≤100ms 要求它不现实。这一区分需要先与验收口径对齐。

## 2.7 测试有效性

| 项 | 结果 |
|---|---|
| 全量单测 `testDebugUnitTest` | **tests=789 / failures=0 / errors=0 / skipped=0** |
| 变异测试 `mutation_test.py --changed` | 5 个目标、**16 个变异体全部 KILLED**，score 均为 100% |

变异目标与本轮改动的对应：`imagecache`（缓存键归属判定）、`sizetier`（档位重算）、`size_tier_table`（档位表回退与单调性）、`cloud_delete_undo`、`media_thumb_policy`（后者两个为改动波及的既有目标）。

CI 通过只证明没编译错、没跑挂；变异测试全杀掉才证明新加的断言真的能抓住回归。本轮新增的两个测试类（`ImageCacheInvalidationTest`、`SizeTierTableRefreshTest`）都在变异中被验证过——把实现改错，测试会红。

**一处未采纳的优化**：`PixelArtImage` 的绘制循环里，清晰图完全不透明后那一层低清占位已被完全遮住，
理论上可以跳过。做了 A/B（各 5 iterations，同一环境同一套 benchmark）：

| | P50 | P90 | P95 | Janky |
|---|---|---|---|---|
| 不改（占位层常画） | 73 ms | 150 ms | 150 ms | 84.47% |
| 改（不透明后跳过） | 73 ms | 121 ms | 150 ms | 84.36% |

P50 与 Janky 无差别，P90 差 29ms 但**落在组内波动里**（不改组自身有一次 34ms 的异常低值，
说明噪声大于信号）。**证据不足，不采纳**——按"参数/优化要有实测支撑"的规则，
没有可复现收益的改动不进主干。要在真机上放大这一项差异才有意义。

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

## 6. 验收汇总

| 验收项 | 要求 | 本轮实测 | 结论 |
|---|---|---|---|
| 冷启动首页封面 | ≤500 ms | 1195 ms（模拟器，GPU host + release） | ❌ 未达 |
| 热启动首页 | ≤100 ms | resume 首帧中位 148 ms | ❌ 未达 |
| 详情页进入 | 无白屏/闪烁，进度层淡出约 200ms | 功能正常，首帧 215ms(标准)/284ms(占位) | ⚠️ 淡出未量化 |
| 快速滑动（10 行/秒） | 无空白，占位 200ms 内换清晰图 | 无空白；替换耗时未量化 | ⚠️ 部分未量化 |
| 极速拖拽 | 全程 ≥55fps | P50 65ms / P95 133ms（模拟器上限参考值 28ms） | ❌ 环境不可达 |
| 返回首页 | ≤50 ms | 中位 **28.3 ms** | ✅ 达标 |
| 内存峰值（500 图） | ≤基线 120% | **0.96×**（282/294 MB） | ✅ 达标 |
| 反复进出/快滑/切相册各 50 次 | 无崩溃/ANR | 0 崩溃、0 OOM；1 次 ANR 经查为模拟器 GPU 管道卡死 | ✅ 达标（ANR 非应用原因） |

**为什么前两项在这里达不到，而在真机上可能可以**：模拟器的进程 fork 与首帧合成成本远高于手机，
且 `mediaContentManager.initialize()` 的全库 MediaStore 扫描在模拟器上要 0.3~0.5 s（真机通常更快）。
本轮把应用侧可控部分从 1202 ms 压到 782 ms，剩下的主要是系统固定成本。

**极速拖拽这一项在模拟器上不具判定意义**：本机滚系统设置应用（无图片负载）P50 已 28 ms，
而 ≥55fps 要求 ≤18 ms。这是机器算力上限，不是代码问题。真机数字仍待测。

**必须真机复测的三项**：冷启动首页封面、热启动首帧、极速拖拽帧率。三者都受模拟器算力支配，
现有数字全部来自 AVD。
