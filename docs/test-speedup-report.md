# 测试套件提速报告（单测 + 变异测试）

> 目标：全量单测、全量变异测试各自执行时间 ≤ 120s；通过率 100%、变异得分不降、覆盖率不降。
> 环境：Windows 11 / 20 逻辑核 / 16GB 物理内存 / JDK 21 / Gradle 8.13。
> 日期：2026-11-16。

## 一句话结论

- **单测：达标**。全量 651 用例从 ~37s 降到 **~20s**（默认并行），通过率 100%，无损。
- **变异：大幅提速但未稳定压到 120s**。串行 244s → 并行 **热态 ~110–125s / 冷首次 ~130–155s**，
  变异得分 99.2%（132 杀死 / 1 已知渲染层盲区）与优化前**完全一致**。
  根本瓶颈是「每批固定税 × 批次下界」，单机 16GB 无法再稳定压到 120s 以内，详见「为什么卡在 120s 附近」。

## 改了什么

### 1. 单测并行（`app/build.gradle.kts`）

```kotlin
val cpu = Runtime.getRuntime().availableProcessors()
val autoForks = (cpu / 4).coerceIn(1, 4)          // 20 核 → 4
val testForks = (System.getenv("YUMO_TEST_FORKS") ?: autoForks.toString())
    .toIntOrNull()?.coerceAtLeast(1) ?: autoForks
testOptions { unitTests { all { it.maxParallelForks = testForks /* ... */ } } }
```

把测试类分摊到多个测试 JVM 并行。**Scale-out 友好**：fork 数按 CPU 自适应，加更多测试只是每个 fork
多跑几个类，墙钟≈类数/fork 数。`YUMO_TEST_FORKS=1` 可回退纯串行。不改断言、不改编译产物 → 覆盖率不变。

### 2. 变异并行池（`scripts/mutation_test.py`）

新增 `--workers N`（默认 `auto = min(3, 核数/6)`）：

- 每个 worker 一个**持久 git worktree**（`.mutation_worktrees/w{i}`，已 git-ignore）。
- 每 worker 传**不同 `-Dorg.gradle.jvmargs` 签名**（含 `-Dmut.worker=i`）→ 各自独立 Gradle daemon
  （签名相同会被 Gradle 塞进同一个 daemon 串行化，这是并行的关键坑）。
- worktree **跨运行持久化**：首次冷建后 daemon/缓存保持热，重复运行更快；每次 `git reset --hard <主仓HEAD>`
  跟随新提交，并镜像主仓未提交改动（`--changed` 才正确）；worktree 内 `core.autocrlf=false` 消除 CRLF 假脏。
- **正确性零妥协**：worker 复用同一个 `run_batch()`——同变异串、同串扰安全分包（12 批下界不变）、
  同 JUnit XML 逐类判定、同 finally 还原+字节校验。`--workers` 只改「批在哪跑」，不改「怎么判」。

## 前后对比

| 指标 | 优化前 | 优化后 | 说明 |
|---|---|---|---|
| 全量单测 | ~37s | **~20s**（19–26s） | 默认并行 fork=4 |
| 全量变异（串行） | ~244s | — | 保留 `--workers 1` |
| 全量变异（并行热态） | — | **~110–125s** | `--workers 3` 复用池 |
| 全量变异（并行冷首次） | — | ~130–155s | 首次建池 |
| 单测通过率 | 100%（651） | **100%（651）** | 未改任何测试 |
| 变异得分 | 132 killed / 1 survived（99.2%） | **132 killed / 1 survived（99.2%）** | 逐条一致 |
| 代码覆盖率 | 基线 | **不变** | 测试文件零改动 |

三次连续运行（全新池，含建池）：**155s / 124s / 130s**，分数均 99.2%；池复用后稳态 ~110–125s。
单测三次：19s / 21s / 21s。

## 为什么变异卡在 120s 附近（诚实说明）

经 40+ 次实测，变异测试的耗时结构是：

- **真实测试执行极短**：43 个测试类的纯执行时间合计仅 ~4s。
- **每批固定开销 ~15s**：KSP 注解处理（Room/Moshi，模块级全量，改任何源文件都重跑，约 8s）
  + Kotlin 增量编译（约 3s）+ 新起测试 JVM 并加载 Robolectric 框架（约 5s）。
- **批次下界 = 12**：受三条不冲突约束（同源文件 / 同测试类 / 无串扰）逼出的图着色下界。
  badge、CloudMediaMover 各有 8 个同源变异必须独占 8 批；串扰约束再加 85 条边推到 12 色
  （实测精确 import 匹配仍是 12，说明不是误判，是真实依赖）。放松串扰会引入「假杀死」，违背正确性，不做。

于是 **12 批 × ~15s = ~180s 是单机串行硬底**。并行是唯一降本手段，但：

- 3 路并行受 16GB 内存/IO 争抢，每批从 15s 膨胀到 ~20–28s，且 worktree 首批冷启动 ~40–60s。
- 4 路争抢更凶（实测 134–160s），2 路并行度不足（~146s）。**3 路是这台机器的甜点**。

### 想真正稳定 <120s 的后续建议

1. **加内存到 32GB** → 可开 4–5 路而不争抢，预计热态 ~80–95s。
2. **消除 KSP 税**（最大单点）：把 KSP 生成的 Room/Moshi 产物单独缓存、对纯逻辑变异跳过 KSP 重跑
   （需动 Gradle task 输入，有维护风险，本次未做）。
3. **CI 用更大机器或分片到多机**：批次天然可分片，横向扩展即可线性降墙钟。
4. **调低批次下界**：需更强的串扰分析（当前 12 已是精确值，除非改测试结构降低符号耦合）。

## 交付物

- `app/build.gradle.kts`：单测 `maxParallelForks`（自适应 + `YUMO_TEST_FORKS` 覆盖）。
- `scripts/mutation_test.py`：`--workers N`（默认 auto）/ `--workers 1` / `--clean` 并行池。
- `.gitignore`：忽略 `.mutation_worktrees/`。
- `CLAUDE.md`、`scripts/README.md`：用法与瓶颈说明。
