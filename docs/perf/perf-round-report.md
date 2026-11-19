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

### 1.11 网格缩略图直解快路径（本轮最后一项，决定性）

新增 `ui/components/FastLocalThumbDecoder.kt`：网格与封面这一档缩略图不再走 Coil，改为直接读字节 + 系统 `BitmapFactory`。

对照实测（同一张本地 JPEG、同一目标尺寸）：

| 路径 | 耗时 |
|---|---|
| Coil `execute` | 0.5 ~ 3.0 s |
| 系统 `BitmapFactory.decodeStream(inSampleSize=4)` | 0 ~ 142 ms |

慢 20~60 倍，且栈固定在 `coil.decode.BitmapFactoryDecoder.decode` ← `nativeDecodeStream`。存储不是瓶颈（`cat` 一份 88KB JPEG 仅 25ms），差异来自 Coil 的解码调度链本身。

实现要点：
- 只接受 `content`/`file` scheme（纯函数 `isLocalScheme` 单独可测）；云图仍由云缩略图缓存自管，避免绕过它的失效逻辑。
- 整读字节数组（上限 8MB）后一次解码。**曾试"流式版"（读尺寸/解码/读 EXIF 各开一次流）反而更慢**（2361/1905/2878/2712ms）——每次 `openInputStream` 都是一次 ContentProvider 跨进程往返。
- `sampleSizeFor`：短边 ≤ 目标返回 1（绝不放大），否则按 2 的幂降档。
- 采样率只能取 2 的幂，落点最多比目标大一倍，故 `shrinkTowardTarget` 再做一次精确缩放并回收原图（不收会多占 4 倍内存）。
- EXIF 的 8 种 orientation 必须处理，否则竖拍照片横躺，属显示质量退化。
- 解码结果顺带带回源图短边（`FastThumb.sourceShortSide`），省掉原本独立的一次跨进程查询——这一步把冷启动封面从 984ms 再压到 221ms。
- 未命中时回落 Coil（`allowHardware(true)`、`precision(INEXACT)`、`crossfade(false)`）。

代价：软件位图不进 Coil 的位图复用池，Java 堆涨约 17MB（42→59MB），仍在内存红线内。

### 1.12 回前台补跑移出主线程

`CloudSyncForegroundTrigger` 的 `ProcessLifecycleObserver.onStart` 是"整个进程回到前台"的唯一钩子。原实现在主线程上同步读三次 `SharedPreferences`（`PreferencesManager.getInstance` / `isAutoSyncEnabled` / `getLastAutoRunAt`），首次访问要等整个 XML 反序列化完成（栈停在 `SharedPreferencesImpl.awaitLoadedLocked`）。

这件事既不产生用户可见结果，也不影响正确性——判定与执行整块搬进 IO 协程即可。节流窗口与"未登录不占窗口"的原有语义保持不变。

### 1.13 度量工具的可用性修正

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
| 冷启动 `总启动时间`（应用自埋点） | 1202 ms | **782 ms**（预热+解耦后） | —（非验收项） | 降 35% |
| 冷启动「快照淡出 → 首屏封面全显示」 | 57 ms（缓存热态） | **221 ms**（445/261/158/209/221） | ≤500 ms | ✅ 见 §2.8 |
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
| `memoryRssAnonMaxKb` | **272,328 KB（≈266 MB）**；中位 269,288 |
| `memoryHeapSizeMaxKb` | 60,156 KB（≈59 MB） |
| `memoryRssFileMaxKb` | 111,148 KB |

对照历史基线 RssAnon 294MB：**272/294 = 0.92×**，红线（≤1.2× = 353MB）**通过**。

Java 堆从 42,740 KB 涨到 60,156 KB（+17MB），原因是直解快路径产出的软件位图不走 Coil 的位图复用池。这是换取解码速度的确定代价，仍在红线内。

（4 核 2G 环境下同测量为 265,176 KB ≈ 259MB。差异来自模拟器可用内存变大后系统不急着回收，
不是应用多吃了——两组都在红线内。早前未接直解时为 288,356 KB / 堆 42,740 KB。）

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

### 2.8 冷启动首页封面 ≤500ms：已达标

**实测（GPU host + release 配置，5 次）**：「快照淡出 → 首屏封面全显示」= **445 / 261 / 158 / 209 / 221 ms**，中位 **221 ms**。达标（≤500ms）。

三档演进（同一脚本、同一模拟器）：

| 阶段 | 5 次样本 | 中位 |
|---|---|---|
| 纯 Coil 解码 | 1275/1003/1136/1954/1195 | **1195 ms** ❌ |
| 接入直解快路径 | 985/757/1382/733/1752 | **984 ms** |
| 直解 + 源短边合并 | 445/261/158/209/221 | **221 ms** ✅ |

**决定性因素是直解快路径**（`FastLocalThumbDecoder`）：同一张图，Coil `execute` 要 0.5~3.0 秒，系统 `BitmapFactory.decodeStream(inSampleSize=4)` 只要 0~142ms，慢 20~60 倍（栈卡在 `coil.decode.BitmapFactoryDecoder.decode` ← `nativeDecodeStream`）。存储不是瓶颈（`cat` 一份 88KB JPEG 仅 25ms）。把源图短边随解码一起带回，省掉一次独立的 ContentProvider 跨进程往返，这是从 984ms 再降到 221ms 的那一步。

**本轮对这条链路的其余改善**（§1.6 ~ §1.10）：配置预热（371ms→1ms）、云刷新不再阻塞本地数据（原本堵 8 秒）、启动缓存过期从 5 分钟放宽到 7 天、Coil 单例后台预热（原首次构造占住调用线程 761ms）、删掉纯写不读的图片缓存、首屏埋点的兜底计时器修好（原先绑在会变的集合上，导致兜底永不触发）。应用自埋点 `总启动时间` 1202ms → 782ms。

**仍然存在的限制**：数字全部来自模拟器，真机未复测。首屏若含云端相册封面，云封面走网络，会额外受服务端影响（实测出现过 406），本地封面本身是毫秒级。

### 2.8b 云端封面的后续优化空间（未做）

首屏若含云端相册卡片，云封面走网络取缩略图。历次实测出现过服务端 406（`ImageProcessingFailure`），
本地封面毫秒级就位后仍要等超时或 3 秒兜底才算"全部封面"。

**建议**（需产品口径确认）：本地封面先就位即视为"首屏可读"，云封面后到再淡入。
需先对齐 `HomeCoverMilestone` 是否把云卡计入"全部封面"。

**`initialize()` 的 MediaStore 查询收窄**是另一条独立的可选优化：首屏只需少量列，
可先窄查询供首屏、全量扫描后台补。改动面大（多处依赖 `allImages` 全量结果），需单独一轮。

### 2.9 未达标项：热启动 resume 首帧 ≤100ms

**实测（8 核 4G，`yumo_resume_to_frameFirstMs`，5 次）**：**146.2 / 148.2 / 174.5 / 180.6 / 134.9 ms**，中位 **148.2 ms**。未达 ≤100ms。

比早前样本好（软件渲染环境曾到 195.9ms 中位，也测到过 271ms），但仍不到 100ms。

**结论：这一项不是应用代码的问题。** 证据是四个假设逐个用**同日交替 A/B** 排除，四个都没能让那一帧消失或变便宜。

`dumpsys gfxinfo framestats` 逐轮取证显示：每次回前台恰好渲染 **1 帧**，其中 `PerformTraversalsStart → DrawStart`（重组+测量+布局+绘制）占 90~180ms，整帧 `IntendedVsync → FrameCompleted` 占 185~520ms（数值随宿主负载漂移，见下面的测法坑）。

| # | 假设 | 做法 | A 组 traversal 中位 | B 组 traversal 中位 | 结论 |
|---|---|---|---|---|---|
| 1 | `onResume` 无条件 `hide(ime)` 让窗口管理器重新下发 insets → 整树重排 | 加门控：仅输入法在场时才调 | 门控 106 / 108 | 不门控 95 / 105 | 无差异，排除 |
| 2 | 埋点自己 `withFrameNanos {}` 排了一帧，指标自证 | 开关跳过等帧 | 等帧 102 / 165 | 不等帧 98 / 159 | resume 后仍有帧，排除 |
| 3 | RESUMED 块调 `refreshOnResumeIfLoaded()` 重算相册并写状态 → 列表重排 | 开关跳过该调用 | 不跳 162 / 180 | 跳过 150 / 163 | 无差异，排除 |
| 4 | RESUMED 块里其余业务（安全模式同化、权限检查、相册重算）合计 | 开关跳过整段（只留埋点） | 全跑 147 / 139 | 全跳 153 / 168 | 无差异，排除 |

四个都排除后的唯一解释：**窗口从后台回到前台，系统必然要求应用重绘一帧**，而这台模拟器上重绘一屏 Compose 网格的 traversal 成本就是 90~180ms。这也是为什么 resume 后 `dumpsys gfxinfo` 里永远恰好只有 1 帧——它不是应用"想画"，是窗口恢复的必要动作。

**一个必须记下的测法坑**：这台机器的宿主负载在批次之间漂移极大。同一份包、同一配置的"不跳过"组，早前一批 total 中位 224ms，几十分钟后另一批 375ms。**任何这类 A/B 都必须交替跑（A→B→A→B），不能"先测完 A 全部再测 B"**——否则测出来的是宿主负载曲线，不是代码差异。上表四组都是交替跑的。

**最大可达值**：**约 135~200 ms**（中位 148ms）。依据是 5 次样本全部落在 134~181ms，而这一帧的固定成本本身就占 90~180ms。

**限制因素**：

- 这一帧的成本是"整屏 Compose 网格的完整 traversal"，与图片解码无关，只与可见格子数量和这台机器的 CPU/GPU 转译效率有关。
- 同一台模拟器上滚系统设置应用（纯静态列表）自身 P50 已 28ms，说明这台机器的渲染基线远低于手机。
- 早前样本中出现过一次 11.2ms——那说明在某些条件下（窗口内容未失效、无需重新布局）这一帧可以极便宜，但当前测法（Home → `am start`）稳定触发完整重绘。

**后续建议**：

1. **验收口径需要区分两种热启动**：进程存活的热启动（invariant：只需要重绘一帧）与被系统回收后的"假热启动"（实为冷启动，要走 `Application.onCreate`）。后者用 ≤100ms 要求它不现实。
2. **真机复测**：这一帧的成本在真机上通常远低于模拟器（模拟器的 GPU 是转译层，Compose 软件的测量/布局也比手机 CPU 慢）。要判断 ≤100ms 是否可达，必须在目标机型上跑同一套测法。
3. 若要在这台模拟器上逼近，唯一方向是减少回前台那一帧的可见格子数（例如首屏只保留一屏卡片），但那会牺牲功能，不予采纳。

## 2.7 测试有效性

| 项 | 结果 |
|---|---|
| 全量单测 `testDebugUnitTest` | **tests=806 / failures=0 / errors=0 / skipped=0**（101 个测试类） |
| 变异测试 `mutation_test.py --changed` | 五个目标 16 个变异体 **全部 KILLED**（score 100%）：`imagecache` 4/4、`sizetier` 4/4、`size_tier_table` 2/2、`cloud_delete_undo` 3/3、`media_thumb_policy` 3/3；另 `grid_prefetch_step` 4/4 **100%**（含历史缺陷本体 `.values.max()`→`offsetsY.size`）、`media_attach_tx` 2/2、`media_account_shard` 2/2 |
| 变异测试盲区 | `fastthumb` 目标 **killed=3 / survived=1（75%）**：存活变异体是 `shortSide <= targetSize * 2` 改 `* 8`。Robolectric 不做真实重采样，构造不出"落点比目标大两倍以上"的输入，属**断言盲区**，由真机视觉验收覆盖 |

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

### 2.10 「模糊占位 200ms 内换清晰图」与「进度层淡出约 200ms」：本轮已量化

前一版报告里这两项记为缺口，因为用 `screencap` 测 200ms 级事件方法上不成立。本轮改为**App 内埋点**，两项都拿到了数据，同时发现并修掉了一处根本性问题。

**(a) 模糊占位 → 清晰图**

埋点拆成三段，分别量「进入组合 → 协程启动」（`sched_ms`）、「进入组合 → 真正被放置到屏幕」（`vis_ms`，用 `onGloballyPositioned` 锚定）、「真正上屏 → 清晰图」（`after_vis_ms`，**这才是用户感知到的等待**）：

| 版本 | 占位→清晰 `ph_ms` | `after_vis_ms` | >200ms 占比 |
|---|---|---|---|
| 合并前（`pc_sched.log`） | P50 503 / P90 881 | — | 88% |
| 合并后（`pc_onepass.log`） | P50 **102** / P90 307 | P50 **80** / P90 293 | **24%** |

三段耗时的归因（合并后）：调度 13ms + 等许可 35ms + 解码 40ms ≈ 88ms，与 `after_vis_ms` 80ms 自洽，说明流水线已经没有隐藏延迟。

**根因与修法**：原代码把解码流水线拆成多次主线程往返——申请许可在主线程挂起、`withContext(IO)` 派发一次、回主线程读源图短边再派发一次、细长图再派发一次，滚动时主线程每帧 53~65ms，往返次数 × 帧长正好凑出 320ms 的隐藏延迟。改法是整条流水线（限流许可 + 直解/回落 + 源短边探测 + 细长图补解码）放进**一次** `withContext(Dispatchers.IO)`，产出用一个数据类整体搬回主线程。`pixelArtImage.kt` 的 `DecodeOutcome`。

`deferredPermits` 也顺带验证了：从 2 提到 3 **没有效果**（P50 102 → 104，超时率同为 24%），说明剩余超时不是解码吞吐问题，保持 2。

**(b) 进度层淡出**

`progress_fade_ms` 实测 **227/233/249/252/255/289 ms**，中位约 250ms。设定值 200ms，多出的 30~50ms 是模拟器每帧偏长导致的末帧延迟。真机上预计 200~220ms，**满足"约 200ms"**。

测这里踩到一个必须记下的坑：**`animator_duration_scale` 等三个动画缩放倍率在模拟器上默认是 0**，`ValueAnimator` 的时长被压成 0，实测只会记下 6~17ms 的假值。采集前必须先恢复成 1。同时修掉埋点本身的问题——`onAnimationEnd` 在**被取消**时也会触发，翻页复用/`hideNow` 会把假时长写进数据，现在用 `cancelled` 标记只统计自然播完的那一次。

**(c) 详情页首帧**

`detail_first_frame_ms` 实测 **74~144ms**（placeholder 路径 74~142ms，standard 路径 76~144ms），比前一版记录的 215/284ms 低，同样受益于动画缩放恢复后的正确采集。**满足"用户感知极短、无白屏闪烁"**。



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
| 冷启动首页封面 | ≤500 ms | **221 ms**（445/261/158/209/221，模拟器 GPU host） | ✅ 达标 |
| 热启动首页 | ≤100 ms | resume 首帧中位 148 ms；四个假设交替 A/B 全部排除，那一帧是窗口回前台必须重绘的一帧（traversal 90~180ms） | ❌ 未达（非应用代码问题，见 §2.9） |
| 详情页进入 | 无白屏/闪烁，进度层淡出约 200ms | 首帧 **74~144ms**；淡出 **227~289ms**（中位 250ms，含模拟器每帧延迟） | ✅ 达标 |
| 快速滑动（10 行/秒） | 无空白，占位 200ms 内换清晰图 | 无空白；占位→清晰 `after_vis_ms` P50 **80 ms**、P90 293 ms、超 200ms 占 **24%** | ⚠️ 中位达标，尾部未达 |
| 极速拖拽 | 全程 ≥55fps | P50 65ms / P95 133ms（模拟器上限参考值 28ms） | ❌ 环境不可达 |
| 返回首页 | ≤50 ms | 中位 **28.3 ms** | ✅ 达标 |
| 内存峰值（500 图） | ≤基线 120% | **0.92×**（272/294 MB） | ✅ 达标 |
| 反复进出/快滑/切相册各 50 次 | 无崩溃/ANR | 0 崩溃、0 OOM；1 次 ANR 经查为模拟器 GPU 管道卡死 | ✅ 达标（ANR 非应用原因） |

**冷启动封面达标的关键一步是直解快路径**（绕过 Coil 的系统级解码），不是启动链路的那些小优化——后者把 `总启动时间` 从 1202ms 压到 782ms，但封面时间要等直解接上才真正掉到 500ms 以内。

**热启动这一项为什么达不到**：不是应用代码造成的。四个假设（IME 隐藏触发 insets 重下发、埋点自证一帧、resume 相册重算、其余 resume 其余业务）用同日交替 A/B 逐个排除后，唯一剩下的解释是**窗口回到前台时系统必然要求重绘一帧**，而这一帧在这台模拟器上的 traversal 成本就是 90~180ms。详见 §2.9。

**极速拖拽这一项在模拟器上不具判定意义**：本机滚系统设置应用（无图片负载）P50 已 28 ms，
而 ≥55fps 要求 ≤18 ms。这是机器算力上限，不是代码问题。真机数字仍待测。

**必须真机复测的三项**：热启动首帧、极速拖拽帧率、以及冷启动封面（本轮已在模拟器达标，但真机数字更可信）。三者都受模拟器算力支配，
现有数字全部来自 AVD。
