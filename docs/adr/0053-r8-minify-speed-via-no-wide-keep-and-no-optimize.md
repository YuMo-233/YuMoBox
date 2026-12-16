# 0053: R8 单任务提速——去整库 keep + 关闭优化阶段

**Status: accepted**

## 背景

`minifyReleaseWithR8` 在干净环境（停模拟器、停 daemon、内存充足）单独耗时约 **96s**，成为 release 构建最长的单项。

R8 自带阶段计时（`-Dcom.android.tools.r8.printtimes=true` 加到 `org.gradle.jvmargs`，结果在 `~/.gradle/daemon/8.13/daemon-*.out.log` 搜 `Recorded timings`）给出的分布：

| 阶段 | 耗时 | 占比 |
|---|---|---|
| Run center tasks | 45986ms | **55%** |
| └ Create IR | 38778ms | **46%** |
| Strip unused code | 10553ms | 12% |
| DexApplication.write | 7008ms | 8% |
| Run postlude | 5657ms | 6% |
| Post optimization code stripping | 4582ms | 5% |
| LIR->IR->DEX | 4569ms | 5% |

即：**优化阶段给每个存活方法建中间表示（Create IR）是最大单项**。

另一条独立证据：`app/proguard-rules.pro` 里 4 条整库宽 keep 把大量本可裁掉的类锁成存活。喂给 R8 的 seeds 计数 88065 条，其中 `-keep class com.google.android.exoplayer2.** { *; }` 锁住 29887 个类、`com.hankcs.hanlp.** { *; }` 8245 个、`kotlinx.coroutines.** { *; }` 数千、`com.squareup.moshi.** { *; }` 1021 个。而 usage.txt 显示 material-icons 一类按引用收缩本是正常工作的。

## 决定

1. **删除 4 条整库宽 keep**（`app/proguard-rules.pro`）：exoplayer2 / kotlinx.coroutines / moshi / hankcs.hanlp。
   依据：这四个库**都自带官方 consumer 规则**（逐个解包核实过 aar/jar 内的 `proguard.txt` 或 `META-INF/proguard/*.pro`），整库 keep 属于冗余且有害——它把本可裁掉的死类锁成存活，直接喂大 graph 与 Create IR。
   保留 `-keep class coil.** { *; }`：coil 无自带 consumer 规则。
2. **release 与 benchmark 两个 buildType 的 proguardFiles 改用 `proguard-android.txt`**（`app/build.gradle.kts`）。
   该文件与 optimize 版的 diff 仅 `-allowaccessmodification` ↔ `-dontoptimize`，即**官方默认模板本就默认关优化**。关掉整个优化阶段 → Create IR 整段消失；**shrink（死代码/资源删除）不受影响**。

两处缺一不达标（实测：只删宽 keep → 69s；只关优化 → 91s；两者叠加 → 48~54s）。

## 实测

| 配置（干净环境，冷 daemon） | R8 单任务 |
|---|---|
| 基线 | 96.15s |
| 只删 4 条宽 keep | 69.37s |
| 只关优化阶段 | 91.62s |
| **两者叠加** | **47.77s / 54.05s** |

seeds 计数：88065 → **41440**。

## 代价

dex 体积约 **+18%**（APK 9.06MB→9.83MB，dex 14.4MB→17.0MB）。原因：优化阶段的内联/类合并不再做，新增约 7895 个合成类/外部库 lambda。
本决策以构建耗时优先于体积；若后续对体积有硬约束，只需把 proguardFiles 换回 `proguard-android-optimize.txt`（保留删宽 keep 这一半收益）。

## 功能无损验证

- 单测：`CI=1 ./run-tests.bat` → 820 tests / 0 failures（注：单测跑 debug 变体、不经 R8，不能单独证明 release 裁剪安全）。
- release 包真机（模拟器 emulator-5554）：首页渲染、1076 项相册缩略图正常；视频进 PhotoViewer 点「播放」后连续截图帧字节不同 = ExoPlayer 真解码，无 ExoPlaybackException/NoClassDefFound。
- HanLP 多音字消歧（临时探针，验证后已移除）：release 包内 `isHanLpReady=true`、`debugFullPinyin("重庆")=chongqing`、`debugFullPinyin("音乐")=yinyue` —— 上下文消歧在裁剪后完全正常，非 pinyin4j 兜底路径。
- 悬空引用（dexdump 全量）：hankcs / microsoft.identity / exoplayer2 / moshi / kotlinx.coroutines 五个包 **missing=0**；全应用域仅剩 `com.google.crypto.tink.subtle.Ed25519Sign|Ed25519Verify` 与 `org/json/*`，二者在基线 APK 中同样缺失（tink 可选依赖已有 `-dontwarn`、org.json 由框架提供），未引入新悬空。
- 危险类键存活性：`com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory` 在新 APK 中存在；HanLP 词典资源（`data/dictionary/pinyin/*` 等）与基线 assets 完全一致。

## 不可行/无收益（勿重试）

- `Xmx8192m` + `android.r8.threadPoolSize=32`：1m15s，比不加更慢。R8 默认线程池 20 核下为 18 线程，加线程无益。
- `android.enableR8.fullMode=false`：几乎无变化（fullMode 默认已 true）。
- 阶段计时的测量口径：**必须干净环境**（停模拟器 + `./gradlew --stop` + 系统可用内存充足）。本机可用内存掉到 1.3GB 时同配置测得 81~171s（R8 大量换页），完全不可信；`/proc/loadavg` 在 Windows 下恒 0，不能作为负载判据，应查 `Win32_OperatingSystem.FreePhysicalMemory`。

## 相关

- ADR 0005（R8 只收缩不混淆）：本决策延续「不优化只收缩」方向。注意 0005 描述的 R8 基线配置仍是 optimize 模板，本 ADR 进一步关掉优化阶段。
- ADR 0009（Moshi codegen）、ADR 0018（BuildConfig 时间戳打碎 R8 缓存）、ADR 0021 / 0040（拼音搜索分档与首字母缩写）。
