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

# 三个基准（各 iterations=5）。模拟器上必须加 suppressErrors=EMULATOR，否则直接失败：
./gradlew :macrobenchmark:connectedBenchmarkAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.yumoflatimagemanager.macrobenchmark.StartupBenchmark \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR \
  -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true
# 同理 ScrollBenchmark / MemoryBenchmark / BackToHomeBenchmark
# 结果 JSON：macrobenchmark/build/outputs/connected_android_test_additional_output/benchmark/connected/*/…benchmarkData.json
```

`leaveApksInstalledAfterRun=true` 必须加：默认跑完会**卸载被测 app**，下次又得重新授权。

无 macrobenchmark 时的兜底（仅冷启动可采，指标口径不同）：`adb shell am start -W -n <pkg>/<act>` 取 `TotalTime`，5 次均值。

空白块量化：`python scripts/measure_blank_ratio.py <截图目录> --cols 4 --rows 6 --top 140 --bottom 150 --detail`，
判据「块内亮度 `pstdev < 12` 且 `mean > 180`」。**注意它会把纯色渐变测试图误判为空白**
（实测那些格子中心 RGB 如 `(189,230,102)`，是测试图本身的颜色），量化请在真实照片相册上做。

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

| 指标（macrobench 5 次均值） | 阶段1 基线 | 本轮图片性能改造后（2026-11-18） |
|---|---|---|
| **开屏→首屏封面 `yumo_snapshot_to_covers`** | 57 | **96.55ms**（目标 ≤500 ✓） |
| **后台→前台 resume 首帧** `yumo_resume_to_frame` | 未测（旧逻辑每次全量重扫≈700ms） | **中位 94.99ms**（85.31/94.99/218.48/2.25/156.39） |
| **返回首页** `yumo_back_to_home` | 未测 | **中位 9.40ms**（47.18/9.15/10.54/5.99/9.40） |
| 极速拖拽 frameDurationCpuMs | P50≈70 / P90≈164 / P95≈371 | **P50 54.68 / P90 67.69 / P95 82.61 / P99 152.24** |
| 内存 RssAnon（1000 图遍历中） | 294 MB | **183~190 MB**（0.63×） |
| 内存 VmHWM | 416 MB | **342 MB**（0.82×） |

> **resume 单轮波动大**（2.25~218ms，中位 95ms）：该 Trace 段只量「resume 回调 → 下一帧」，
> 主要是软渲染模拟器单帧绘制成本 + `withFrameNanos` 等下一帧，非图片加载逻辑。用户已确认接受。
>
> **极速拖拽未达标**：帧间隔口径整段 47.6fps / 滚动中 52.6fps（GPU host 模拟器，同机纯文本列表 57.8fps）。
> 缺口 2.4~7.4fps，同机纯文本列表证明该线可达。上表 54.68ms 是单帧渲染时长（swiftshader），
> 属另一个量，只作相对回归基线。详见 `perf-round-report.md` §2.6a。

**结论**：内存峰值**不升反降**（远低于"基线×1.2"红线）；「开屏→首屏封面」稳定在百毫秒级，满足 ≤500ms；
极速拖拽帧率受模拟器软渲染限制无法达标，真机数据见 ADR 0047（稳态**单帧渲染时长** 9~10ms，但 P95 仍有尖刺）。

**功能性验收（AVD 目视，非数字）**：
- 首页 184 张全部显示、封面正常；加载中为中性占位（无白块）。
- 相册内快滚瞬间整屏中性色占位（`0xFFE7E0EC`，实测 RGB (231,224,236)，**零纯白**）；停稳 300ms 后 0/24 空白块。
- 像素画仍最近邻锯齿（`FilterQuality.None` 未退化）；长条图几何正常。
- 极速滚动 HOLD 档整格降级为"缓存图或灰块"，停稳回落 LOAD 后完整格子（角标/手势/动画）全部恢复。
- 详情页进度圈 200ms 淡出，图片上屏不再硬切。
- 详情页放大到 3.8× / 8.2× 时，细网格线依旧锐利、无瓦片错位与空洞——区域解码按 `level=1`（原分辨率）
  只解可见 20~30 块叠在整幅打底上（`docs/debug_shots/tile_verify/zoom38.png`、`zoom82.png`）。

<!-- 真机 release 包复测后可在本表追加真机列 -->


