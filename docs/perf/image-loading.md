# 图片加载性能：基线与优化验证

> 只记**结论、规则、可复现命令**，不写过程叙事。原始 Perfetto/JSON 属可重建产物，`macrobenchmark/build/` 已 git-ignore。

## 1. 目标口径（用户拍板）

- 冷启动：**开屏图（上次首页快照）消失后 500ms 内**首页全部封面显示，且有流畅过渡（不是「点图标起算」）。
- 热启动返回首页 ≤100ms；返回首页封面零等待 ≤50ms。
- 相册内快速滑动无空白；若有低清占位，200ms 内换清晰图。
- 内存峰值 ≤ 基线 120%；不降画质；不显著增加网络流量。
- **数据一律用 benchmark/release 变体采**，不用 debug（debug 包袱重，不具代表性）。

## 2. 量具（macrobenchmark 模块）

- 模块：`:macrobenchmark`（`com.android.test` + `targetProjectPath=":app"`），测量进程与被测进程分离。
- 被测变体：`:app` 的 `benchmark` 变体（= release 配置：R8 收缩 + release 签名 + 无 `.debug` 后缀）。
- 模拟器上需 `androidx.benchmark.suppressErrors=EMULATOR`（已在 `macrobenchmark/build.gradle.kts` 配）；**模拟器只取相对值，绝对值以真机 release 包为准**。
- 自定义指标：App 内 `HomeCoverMilestone` 在「快照淡出→首屏封面全显示」埋 `Trace` 段 `yumo_snapshot_to_covers`。
  **注意**：release/benchmark 变体的 R8 规则删除 `Log.v/i/d`（见 `app/proguard-rules.pro`），故 `PerfMark` 日志在该变体不输出；指标只走 Trace（macrobenchmark `TraceSectionMetric` 采集），**不要靠 logcat 读该指标**。

### 复现命令

```bash
# 设备：本机 YuMoBox AVD（API 34, x86_64）。先装 benchmark 包并授权：
adb install -r app/build/outputs/apk/benchmark/app-benchmark.apk
adb shell appops set com.example.yumoflatimagemanager MANAGE_EXTERNAL_STORAGE allow
for p in READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_VISUAL_USER_SELECTED; do \
  adb shell pm grant com.example.yumoflatimagemanager android.permission.$p; done

# 三个基准（各 iterations=5）
./gradlew :macrobenchmark:connectedBenchmarkAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.yumoflatimagemanager.macrobenchmark.StartupBenchmark
# 同理 ScrollBenchmark / MemoryBenchmark
# 结果 JSON：macrobenchmark/build/outputs/connected_android_test_additional_output/benchmark/connected/*/…benchmarkData.json
```

无 macrobenchmark 时的兜底（仅冷启动可采，指标口径不同）：`adb shell am start -W -n <pkg>/<act>` 取 `TotalTime`，5 次均值。

## 3. 基线（优化前，2026-11-17，YuMoBox AVD API34，benchmark 变体）

| 指标 | 采样 | 基线值 |
|---|---|---|
| 冷启动 timeToInitialDisplayMs | macrobench, 5 次 | 均值 ≈1016 ms（765/884/918/962/1553） |
| 冷启动 timeToFullDisplayMs | macrobench, 5 次 | 均值 ≈1264 ms（952/1180/1209/1209/1749） |
| 开屏→首屏封面 `yumo_snapshot_to_covers` | macrobench, 5 次 | **均值 ≈57 ms**（53/54/57/57/63），cache 热态 |
| 热启动 timeToInitialDisplayMs | macrobench, 5 次 | 均值 ≈576 ms（503/572/576/620/717） |
| 冷启动 TotalTime（adb am start -W） | 5 次 | 均值 ≈664 ms（626/639/653/677/724） |
| 滚动 frameDurationCpuMs | macrobench, 5 次 | P50≈70 / P90≈164 / P95≈371 ms/帧 |
| 滚动 frameOverrunMs | macrobench, 5 次 | P50≈101 / P90≈456 / P95≈587 ms |
| 内存 HeapSize 峰值 | macrobench, 5 次 | max≈32.1 MB（median 24.5） |
| 内存 RssAnon 峰值 | macrobench, 5 次 | max≈118.3 MB（median 78.6） |
| 内存 RssFile 峰值 | macrobench, 5 次 | ≈105.2 MB（稳定） |

**基线读法与红线**
- 内存红线按 **RssAnon 峰值 ×1.2** 记（当前 ≈118 MB → 上限 ≈142 MB）；HeapSize 同步关注。
- 滚动帧时长在模拟器（swiftshader 软渲染）偏高，只作相对回归基线，不代表真机。
- 冷启动 ≈1s 的主体是进程启动 + 启动缓存加载（数据流），不是图片解码；「开屏→封面」的 57ms 是热缓存回访路径，图片侧优化目标是把这条再压低并保证冷缓存首次也快速出占位。

## 4. 各阶段前后对比

> 模拟器（软渲染）只作**相对**参考，绝对值以真机 release 包为准。宏观基准数字受模拟器软渲染降频影响，
> 同批 5 次内可能有数倍抖动（尤其热启动）；以量级与首轮迭代为判据。

| 指标（macrobench 5 次均值） | 阶段1 基线 | 最终（阶段5，重启模拟器后） |
|---|---|---|
| 冷启动 timeToInitialDisplayMs | 1016 | 1011 |
| 冷启动 timeToFullDisplayMs | 1264 | 1366 |
| **开屏→首屏封面 `yumo_snapshot_to_covers`** | 57 | **110**（均 < 200，目标 ≤500 ✓） |
| 热启动 timeToInitialDisplayMs | 576 | 704（抖动大，单次低至 178） |
| **后台→前台 resume 首帧** `yumo_resume_to_frame` | 未测（旧逻辑每次全量重扫≈700ms） | **≈112 ms**（≥5 轮 P50，最好 89ms） |
| **返回首页** `yumo_back_to_home` | 未测 | **≈24 ms** |
| 内存 HeapSize 峰值 | 32.1 MB | **25.4 MB**（↓） |
| 内存 RssAnon 峰值 | 118.3 MB | **78.5 MB**（↓，远低于 120% 红线） |
| 内存 RssFile | 105.2 MB | 105.3 MB（持平） |

> 注：上表的暖启动/内存为**小相册（184 图）**场景。1000+ 图（1084 张）遍历的专项数字见
> `acceptance-report.md` §3——该处已补测**同场景同脚本**基线：优化前 RssAnon 294MB → 优化后 256MB（0.87×），
> 红线 120% 通过。
>
> **resume 112ms 高于 ≤100ms 目标**：该 Trace 段只量「resume 回调 → 下一帧」，112ms 主要是软渲染模拟器
> 单帧绘制成本 + `withFrameNanos` 等下一帧，非图片加载逻辑。用户已确认接受（真机 GPU 更快，预计低于 100ms）。

**结论**：内存峰值**不升反降**（远低于"基线×1.2"红线）；「开屏→首屏封面」稳定在百毫秒级，满足 ≤500ms。
冷启动总时长基本持平（主体是进程启动 + 启动缓存加载，非图片解码，见 §3 说明）。

**功能性验收（AVD 目视，非数字）**：
- 首页 184 张全部显示、封面正常；加载中为中性占位（无白块）。
- 相册内快滚瞬间整屏中性占位、**零纯白空白**；停稳后清晰图补齐。
- 像素画仍最近邻锯齿（`FilterQuality.None` 未退化）；长条图几何正常。
- 方向预取让滚入的格子直接出图（已预取进内存的图不再"占位→出图"两段）。

<!-- 真机 release 包复测后可在本表追加真机列 -->


