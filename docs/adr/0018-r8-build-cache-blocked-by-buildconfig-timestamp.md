# 0018. 移除 BuildConfig.BUILD_TIME，让 R8 的构建缓存真正生效

**Status: accepted**（2026-10-18）
**取代** ADR 0017 决定 3（保留 `buildConfigField("BUILD_TIME")` 兜底）与该文"遗留观察"第三条。

## 背景

用户提问："R8 有可能让它缓存结果，如何加快构建速度？"

ADR 0017 记录的 release 全量耗时是 6m27s，其中 R8 独占 186.3s，是 release 链上最大的单项任务（比 `compileReleaseKotlin` 的 133.9s 还大）。当时判断"release 非常规动作，包体积优先"，未处理其耗时。

本次先做测量，再决定是否动手。

## 实测数据

测试环境：Gradle 8.13 + AGP 8.13.2 + Kotlin 2.0.21 + KSP，`org.gradle.caching=true`、`org.gradle.configuration-cache=true` 均已开启。

### 改造前

| 场景 | 耗时 | 任务状态 |
|---|---|---|
| 首次 `assembleRelease`（命令行带 `--no-configuration-cache`） | 2m10s | `minifyReleaseWithR8` 执行 |
| 第二次 `assembleRelease`（配置缓存 key 变化） | 2m03s | `minifyReleaseWithR8` 再次执行 |
| 第三次 `assembleRelease`（配置缓存命中，稳态） | **3s** | `minifyReleaseWithR8` UP-TO-DATE |
| **`clean` + `assembleRelease`** | **3m23s** | `minifyReleaseWithR8` **执行**；同链路 `optimizeReleaseResources` 却 **FROM-CACHE** |

最后一行是关键反差：同一条 release 链路上，资源任务能从缓存捞回结果，R8 却每次重算两三分钟。

### 任务是否允许缓存（排除"R8 不支持缓存"这一假设）

AGP 8.13.2 的 `com/android/build/gradle/internal/tasks/R8Task.class` 内含 `Lorg/gradle/api/tasks/CacheableTask;` 注解，且不含 `DisableCachingByDefault`。**R8 任务本身完全允许进入 Gradle build cache**，无需任何额外配置。

### 根因

R8 的输入是**全部编译后的 class 文件**。而 `buildConfigField("String", "BUILD_TIME", ...)` 在配置阶段求值 `Date()`：

```
配置缓存 key 含命令行任务组合
  → `clean assembleRelease` 与 `assembleRelease` 是不同 key
  → 配置阶段重跑 → Date() 重新求值
  → BuildConfig.java 内容变化
  → compileReleaseKotlin 产出变化
  → minifyReleaseWithR8 的输入指纹变化
  → 缓存必然 miss
```

即：**时间戳不是"多花 1~2 秒"，它把整条编译链 + R8 的缓存全部打碎。** ADR 0017 只测了 assets 时间戳的代价（1~2 秒，正确），但把 `buildConfigField` 这条线的代价低估了——它只在"切换构建命令"时触发，而切换命令恰好是 clean 前最常见的第一步。

## 决定

1. **移除 `buildConfigField("String", "BUILD_TIME", ...)`** 及其 `val buildTime` 变量。
2. `AboutScreen` 读不到 `assets/build_time.txt` 时回退为固定文案 `"未知"`，不再依赖任何编译期常量。
3. 真实构建时间仍由 `generateBuildStamp` 任务在执行阶段写入 `assets/build_time.txt`（该机制不变，代价仍是 1~2 秒）。

## 验证

改造后重跑同一对照实验：

| 轮次 | 命令 | 耗时 | 任务状态 |
|---|---|---|---|
| 第 1 轮 | `assembleRelease --build-cache` | 1m53s | `compileReleaseKotlin` 执行、`minifyReleaseWithR8` 执行（源码确已改动，符合预期） |
| 第 2 轮 | `clean assembleRelease --build-cache` | **13s** | `compileReleaseKotlin` **FROM-CACHE**、`minifyReleaseWithR8` **FROM-CACHE**（23 from cache / 26 executed） |

**clean 后重建：3m23s → 13s**。R8 与 Kotlin 编译均从构建缓存恢复。

## 关键取舍

- **为什么直接移除而不是"换成固定占位串"**：ADR 0017 的建议是换固定串。但固定串与移除对缓存的效果完全一致，而移除顺带消灭了"配置缓存会把它冻在首次时刻"的第二个坑——About 页本来就优先读 assets，兜底值几乎永不触发，没有保留一个永不正确的常量的理由。
- **为什么不顺便 `buildFeatures.buildConfig = false`**：ADR 0017 已论证它需要把 `DebugEnv.isDebug` 从编译期常量改为运行时 `ApplicationInfo.FLAG_DEBUGGABLE`，引入初始化时机风险。本次改动后 `BuildConfig` 里已无时间戳这类易变字段，剩余字段（`DEBUG` / `BUILD_TYPE` 等）只在切换 buildType 时变化，不值得再冒该风险。
- **R8 的 186s 本身没有变快**：只要代码真的改了，R8 作为全程序分析就必须全量重跑，这是它的固有特性，无法增量。本次优化的是"没改代码却重算"的浪费。若确实要缩短单次 R8 耗时，方向是释放构建机内存（ADR 0017 遗留观察：构建时模拟器占 1.78GB、Edge 占 1.1GB，可用内存仅 1.2~3.1GB），而非调 R8 参数。

## 后续约束

- **不要**再往 `buildConfigField` 里放任何"每次构建都不同"的值（时间戳、commit hash、随机数）。它会连带打穿 Kotlin 编译与 R8 的缓存，代价是分钟级而非秒级。
- 需要构建期元信息时，一律走 `generateBuildStamp` 这类"执行阶段写 assets"的路径，其代价被限制在 `mergeAssets → package → compressAssets`（1~2 秒）。
- 判断 R8 缓存是否生效的最快手段：`clean` 后构建，看 `minifyReleaseWithR8` 是否标 `FROM-CACHE`。若为 `executed`，先查有没有新的易变输入进入 `BuildConfig`。
