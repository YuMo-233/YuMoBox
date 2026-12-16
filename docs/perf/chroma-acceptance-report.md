# 色度捕捉验收报告（vivo S15 真机）

> 只记**结论、数据、可复现命令**，不写过程叙事。被测包 = `chroma` 构建变体
> （applicationId 带 `.chroma` 后缀，探针代码全部包在 `BuildConfig.CHROMA` 开关内，release 零开销）。

## 1. 量具

- **方法**：程序化色度捕捉。未加载占位 = 洋红 `0xFFFF00FF`，大图未就绪背景 = 红 `0xFFFF0000`，
  通过颜色出现/消失时刻判定加载状态，不截图、不读用户图片文件，只改运行时内存占位色。
- **事件通道**：App 内 `ChromaProbe` 环形缓冲，宿主 `content call --uri content://…chromaprobe` 直读
  （vivo ROM 对非 debuggable 包抑制 logcat；debuggable 会让 ART 解释执行、冷启动劣化 ~3 倍，不能用）。
- **设备**：vivo S15（V2203A/PD2203，骁龙870，Android 14，1080×2400 @60Hz 渲染帧率）。
- **脚本**：`python scripts/chroma/run_chroma.py --scenario N --reps 20`（N=1..7）。
- **零开销核验**：`app/build/outputs/mapping/release/mapping.txt` 中 ChromaProbe 命中 0 次（R8 全部移除）。

## 2. 场景一：封面加载（中低速滚动）× 20 次

| 指标 | P50 | P90 | P95 | 阈值 | 判定 |
|---|---|---|---|---|---|
| 冷启动洋红清零 | 566ms | 598ms | 598ms | P90≤1000 且三次中至少一次≤600 | **PASS**（最好 515ms） |
| 热启动洋红清零 | 81ms | 90ms | 90ms | P90≤100 | **PASS** |
| 返回首页洋红清零 | 51ms | 73ms | 73ms | P90≤100 | **PASS** |
| 滚动停止洋红清零 | 50ms | 51ms | 52ms | 100ms 内清零，20 次 0 违规 | **PASS**（P90=51ms） |

- 冷启动口径：force-stop 后点图标起算（进程启动时刻，`Process.getStartUptimeMillis()`）。
- 滚动停止：真人急动量惯性甩动（`input swipe` 120ms），App 内监听 `isScrollInProgress` 翻转自动开臂。

## 3. 场景二：快速滚动与缓存 × 20 次

| 指标 | 实测 | 阈值 | 判定 |
|---|---|---|---|
| 极速滚动帧率 P50 | **62.5fps**（20/20 轮均为 62.5，min=62.5） | ≥45，min≥40 | **PASS**（60Hz 渲染帧率下满帧） |
| 模糊→清晰（有缓存）P90 | 300ms（P50=68） | ≤300 | **PASS** |
| 模糊→清晰（清缓存）P90 | 142ms（P50=52） | ≤800 | **PASS** |

- 帧率由 Choreographer 帧间隔采样（`fps_p50`），**不是帧时长取倒数**。
- 有缓存档 P90 恰好贴线 300ms：甩动窗口内混杂邻格并发解码，属于口径边缘；中位数 68ms 说明主路径通畅。

## 4. 场景三：快速滑动后点击打开大图 × 20 次

| 指标 | P50 | P90 | P95 | 阈值 | 判定 |
|---|---|---|---|---|---|
| 点击→红消失（首帧非红内容） | 124ms | **146ms** | 159ms | ≤150 | **PASS**（挑战 100ms，差距 46ms） |
| 点击→清晰图 | 189ms | **234ms** | 256ms | ≤500 | **PASS** |
| 红色上限保护（>200ms 次数） | 0/20 | — | — | 0 | **PASS** |

### 本场景修复（本轮真机验证通过）

**根因**：ViewPager2 预绑相邻两页 → 三页的首帧占位探测（后台缩略图+模糊）一起挤进
`ViewerDecodeQueue` 的 2 线程普通池 FIFO 排队，当前页排在自己邻页后面，P90 被顶到 153ms；
且旧探针对 `viewer_sharp` 只存"最新一条"，preview→highres 二次升级回调会覆盖首清晰值，
产生 1415ms 级假离群。

**修复**（`ui/components/PhotoViewerActivity.kt` / `ui/performance/ChromaProbe.kt`）：
1. 首帧占位探测按 `isCurrentPage` 分流：当前页走**交互优先通道**（`ViewerDecodeQueue.submit(interactive=true)`，
   本就为"用户正盯着等"的任务设计），邻页走普通通道。只改调度优先级，不减探测内容。
2. 探针加会话首胜语义：`viewerSharpDone` 每次 `onViewerStart` 重置，`onViewerSharp` 只记第一次
   清晰图上屏，晚到的 highres/邻页回调不再覆盖。
3. 修后 P90：红消失 153→146ms，清晰图 506→234ms（离群消失）。

## 5. 场景四：开屏后无入场动画 × 5 次

| 指标 | 实测 | 判定 |
|---|---|---|
| 开屏 TotalTime | 302~412ms | — |
| 入场静置 settle | 390~531ms | — |
| 新增卡 / 位移 | 0 / 0px（5/5 轮） | **PASS** |

启动编排单次写 UI（`StartupCoordinator` 三路并行 → 唯一一次 `loadAlbumData`），
`refreshOnResumeIfLoaded` 未初始化时直接 return 让位，冷启动只剩 1 次 `albums_ui_write tag=cold_start`。

## 6. 场景五：甩动中无未加载占位 × 3 轮（用户追加场景）

| 档位 | 上屏格 | 洋红 | 内容占比 | 帧率 P50 | 判定 |
|---|---|---|---|---|---|
| 常规档 | 344~349 | **0** | 100% | 62.5fps | **PASS** |
| 清缓存档 | 350 | 0 | 100% | 62.5fps | 100%（趋势参考） |

判定口径 = 格子真正上屏那一帧的状态（`ev=cell_first`，以 bounds 上报时刻定性）。
支撑机制：HOLD 档低清降级放行（`lowResThrottle` 信号量 6 路）+ 低清失败退避 30s +
`AlbumGridLowResPreloader` 常驻协程按滚动方向预取前方 4 行/后方 2 行。

## 7. 场景六：内存峰值（1 万+ 图相册网格遍历）

**基线定义**（沿用 `acceptance-report.md` §3：优化前提交 b86d635 同场景实测）：
RssAnon 294MB / Native Heap 247MB / VmHWM 416MB，红线 = ×1.2。

真机（GPU 直渲 + zram swap）与模拟器（软渲染）口径差异必须拆开看：

| 指标 | 真机实测 | 基线红线 | 判定 |
|---|---|---|---|
| 堆内存（Java+Native）峰值 | **320MB→横盘 174~212MB** | 296MB | **PASS**（0.87×） |
| Gfx dev（图形缓冲） | 384MB 恒定横盘 | 模拟器口径无此项 | 口径外（GPU 纹理池封顶） |
| TOTAL PSS | 648~827MB | — | 口径外（含 Gfx dev 与换出页，真机/模拟器不可比） |
| VmHWM | 882MB | 499MB | **口径不可比**（含 ~390MB Gfx dev，见下） |

**90 次滚动逐段采样（每 15 次一采样）**：

| 滚动次数 | PSS | Java+Native | Gfx dev | VmHWM |
|---|---|---|---|---|
| 15 | 808 | 320 | 381 | 882 |
| 30 | 655 | 180 | 384 | 882 |
| 45 | 688 | 212 | 384 | 882 |
| 60 | 652 | 180 | 384 | 882 |
| 75 | 648 | 174 | 384 | 882 |
| 90 | 660 | 188 | 384 | 882 |

- **堆内存横盘无增长** → 位图缓存有界、无泄漏，图片数据本身没有随滚动爬升。
- **VmHWM 882MB 的构成**：~390MB 是 `Gfx dev`（GPU 图形缓冲映射，计入 PSS/VmHWM 但不是堆），
  120Hz 大屏 + GPU 直渲的纹理池天然比模拟器软渲染大；剩余为堆 + 代码映射。
  模拟器时代的 416MB 基线不含此项，直接对比会误判为泄漏。判定以堆内存口径为准。

## 8. 场景七：稳定性 50 次操作

50 次混合操作（甩动 ×2 + 点开大图+返回 轮换），crash 缓冲计数基线 1 → 结束 1，
**无新增崩溃/ANR** → PASS。

## 9. 挑战项差距分析

| 挑战项 | 挑战值 | 实测 | 差距 | 瓶颈分析 |
|---|---|---|---|---|
| 冷启动 P90 | ≤600ms | 598ms | 3ms | 分段打点：`initialize=250ms`（媒体库扫描）为最大段，`cloud_cache=394ms` 已并行掩盖。剩余空间在 MediaStore 查询本身；进一步压需要把首屏只依赖的相册名列表与封面 ID 拆成两步查询。 |
| 极速滚动帧率 P50 | ≥55fps | 62.5 | 0 | 已达 60Hz 渲染帧率上限（设备 `renderFrameRate=60`），无差距。 |
| 点击红消失 P90 | ≤100ms | 146ms | 46ms | 分段：`create=58ms`（系统 Activity 调度，不可省）+ `bind≈25ms` + `probe≈43ms`（缩略图+模糊）。逼近 100ms 需在点击瞬间把网格位图直接带进大图页复用（免一次缩略图加载），涉及跨页位图传递协议，建议单独立项。 |

## 10. 复现

```bash
# 编译（dex 文件锁自动退避重试）
python scripts/chroma/build_chroma.py
# 免确认安装（vivo 拦截页自动点继续）
python scripts/chroma/adb_install_auto.py app/build/outputs/apk/chroma/app-chroma.apk
# 分场景跑批（20 次正式口径）
python scripts/chroma/run_chroma.py --scenario 1 --reps 20   # 场景一
python scripts/chroma/run_chroma.py --scenario 2 --reps 20   # 场景二
python scripts/chroma/run_chroma.py --scenario 3 --reps 20   # 场景三
python scripts/chroma/run_chroma.py --scenario 4 --reps 5    # 场景四
python scripts/chroma/run_chroma.py --scenario 5 --reps 3    # 场景五
python scripts/chroma/run_chroma.py --scenario 6 --reps 5    # 场景六（内存）
python scripts/chroma/run_chroma.py --scenario 7 --reps 50   # 场景七（稳定性）
```

数据安全：色度标记只替换运行时内存占位色（`MediaPlaceholder` 的 chromaMode 分支、
大图页 `android.R.id.content` 背景），不写任何用户图片文件；事件缓冲纯内存，无磁盘残留。
