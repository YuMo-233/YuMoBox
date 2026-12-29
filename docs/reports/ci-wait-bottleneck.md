# CI 等待瓶颈调研与修复（改前量化 / 病根 / 改动）

> 数据源：GitHub Actions API（`gh`），时间窗 2026-11-17 ~ 2026-12-17（仓库全历史，41 个 PR、269 个 workflow run）。
> 口径：排序 = run `created_at → run_started_at`；实际跑 = `run_started_at → updated_at`；
> 步骤耗时 = `/actions/runs/<id>/jobs`；PR 到绿 = PR 首个提交的 committer 时间 → 最终 head sha 的 `CI` 与 `Mutation` 双 success 中较晚的 `completed_at`。
> 改前基线：master@`ed0f7ed`（PR #40 合并点）。

## 1. 量化（改前）

### 1.1 各 workflow 排队 / 实际跑 / 总时长（分钟）

| workflow | run 数 | 排队 中位/p90/最长 | 实际跑 中位/p90/最长 | 总时长 中位/p90/最长 |
|---|---:|---|---|---|
| CI (`ci.yml`) | 159 | 0.0 / 0.0 / **9.8** | 8.7 / 11.1 / 12.4（成功 run 中位 **9.8**） | 8.8 / 11.2 / 18.5 |
| Mutation (`mutation.yml`) | 102 | 0.0 / 0.0 / **11.2** | 6.8 / 11.3 / 17.9（成功 run 中位 **7.0**） | 7.0 / 11.7 / 21.0 |
| DiagVisual（临时，仅 PR#40 分支） | 5 | 0.0 / 0.0 / 0.0 | 6.6 / 9.2 / 9.2 | 6.6 / 9.2 / 9.2 |
| Release APK (`release.yml`) | 8 | 0.0 / 0.0 / 0.0 | 5.4 / 6.5 / 6.5 | 5.4 / 6.5 / 6.5 |

排队中位 / p90 都是 0：**runner 排队不是主因**，只有 4 个 run 真排了 7~11 分钟（见 §2 P2）。主因是「每次 push 固定要等 ~10 分钟」+「推了很多次」+「有些 push 压根没触发检查」。

最长 5 例 CI：`49902603907` 18.5（排队 7.3，跑 11.2，12-16 20:55）、`49633500981` 18.4（排队 9.8，12-15 19:57）、`49932839522` 12.4、`49664538907` 12.4、`49913523726` 12.3。
最长 5 例 Mutation：`49463112024` 21.0（排队 11.2，12-15 04:26）、`49564012454` 17.9（schedule）、`49226956764` 17.6、`49215227853` 17.4、`49442986411` 17.4（排队 11.0，12-15 01:59）。

一次成功 CI 的 9m37s 花在哪（run `49966120740`，`/jobs` 步骤）：

| 阶段 | 起止 | 耗时 |
|---|---|---|
| gradle wrapper 下载（tencent 镜像 gradle-8.13-all.zip） | 03:15:55 → 03:16:04 | 8s |
| Gradle daemon 启动 + 计算任务图（无缓存配置，冷拉依赖） | 03:16:04 → 03:18:09 | **2m03s** |
| 编译 / KSP / dex / 单测（build-and-test 合计） | 03:15:55 → 03:23:04 | **7m09s** |
| lint（独立 gradle 调用，串在 build 后） | 03:23:04 → 03:25:22 | **2m18s** |
| upload-artifact / 收尾 | 03:25:22 → 03:25:28 | 6s |

同型数字：`49967751811` build-and-test 7m51s + lint 2m37s（总 10m36s）；`49932839522` build-and-test 9m29s + lint 2m44s（总 12m23s）。
Mutation（`49966120748`）：唯一跑任务 `run-mutation-scoped` 6m21s（`assembleDebug` + `mutation_test.py --changed`），其余步骤 <1s。

### 1.2 PR 从首次提交到双绿

- 41 个 PR（39 已合并）；27 个 PR 的最终 head sha 走完了 CI+Mutation 双绿：**中位 25.3 分钟**。
- 最长 5 例：

| PR | 首提交→双绿 | 提交数 | run 数（CI+M）+失败 | 最后卡在哪 |
|---|---:|---:|---|---|
| #40 | **222.8 min** | 23 | 34（17+17）、17 失败 | CI |
| #33 | 152.7 min | 14 | 16（8+8）、9 失败 | CI |
| #21 | 115.3 min | 3 | 6、1 失败 | CI |
| #22 | 98.9 min | 5 | 10、4 失败 | Mutation |
| #32 | 90.8 min | 6 | 8、4 失败 | CI |

- 12 个早期 PR（#1~#12，12-13~12-15）的最终 head 没有完整的 CI+Mutation 记录（当时 `mutation.yml` 还没挂 PR 触发，PR #14 才引入作用域跑）。
- 5 次以上迭代的 PR：#40 17 次 push、#33 8 次、#30/#22 各 5 次、#19/#26 各 4 次——每次 push 都是「重新等 ~10 分钟」。

### 1.3 白等（推了提交但检查没被触发）

144 个 PR 提交里：**39 个提交没有任何 CI run、56 个没有任何 Mutation run**。

1. **PR 打开之前推的提交完全不触发**（改前 `ci.yml:4-7`、`mutation.yml:14-15` 只有 `pull_request` + `master` push）：27 个。例：PR#40 前 4 个提交 23:42–23:59（PR 23:59:38 才开）、PR#39 7 个提交 23:11–23:40、PR#33 3 个提交 21:09–21:57、PR#30 2 个 20:40–20:46。
2. **PR 打开后推的提交也不触发**：12 次。PR#40 `69249fe1` 02:37:43、`3c6b798d` 02:48:43；PR#37 `59087380` 23:54:08、`4e0c0aae` 00:21:34；PR#30 `864e05de` 21:17:47；以及早期 PR#18/#4/#2/#1（当时触发条件还没成型）。
   - 证据：`69249fe1` 只有 DiagVisual(push) run `49960886458`（02:37:48 建），CI/Mutation 一个 run 都没建；02:25 的 `a48a8378`、03:06 的 `424668f2` 两个都建了。`pull_request` 工作流只在 GitHub 能为 PR 生成 merge ref 时投递，PR 没开 / 暂时不可合并时事件根本不落地，工人却以为「在排队」。
3. **过时 run 占队列**：没有 `concurrency`，PR#40 一天内堆出 34 个 run；账号并发饱和时出现 4 次 7~11 分钟排队：CI `49902603907` 排队 7.3、`49633500981` 9.8；Mutation `49463112024` 11.2、`49442986411` 11.0。

## 2. 病根清单

| # | 病根（证据） | 影响 |
|---|---|---|
| P1 | **触发条件只挂 `pull_request`**：`ci.yml:4-7`、`mutation.yml:14-15`。分支 push（PR 未开）不跑、PR 不可合并时 pull_request 不投递（§1.3 的 1、2） | 39 个提交 0 检查、12 次推了不跑；每次白等 10 分钟起，直到重推/合 master |
| P2 | **无 `concurrency`**：`ci.yml`/`mutation.yml` 全文件无该键 | 过时 run 不取消，PR#40 34 个 run、17 失败；4 个 run 排队 7~11 分钟 |
| P3 | **无 Gradle 缓存**：`ci.yml:16-19`、`mutation.yml:27-31`、`release.yml:15-18` 的 `setup-java` 没 `cache`；run `49966120740` 03:15:55 下 wrapper、03:16:06→03:18:09「no cached configuration」= 2m03s 冷启动 | 每次 CI 约 -1.5 分钟、每次 Mutation 约 -1.5 分钟（各自冷跑一次） |
| P4 | **lint 串在 build 后面**：`ci.yml:39-41`；run `49966120740` lint 2m18s、`49967751811` 2m37s、`49932839522` 2m44s | 每次 CI 多等 2.3~2.8 分钟 |
| P5 | **CI 单 fork 跑测试**：`app/build.gradle.kts:171-175` `autoForks=(cpu/4).coerceIn(1,4)`，runner 4 核 → 1；run `49966120740` 测试段 03:21:04→03:23:03 ≈ 2 分钟纯串行 | 每次 CI 约 -0.8 分钟 |
| P6 | **CI / Mutation 各编译一次 `assembleDebug`**：`ci.yml:34-35`、`mutation.yml:67-69` | 两者并行，不占关键路径；靠缓存降本，不强行共享产物 |
| P7 | **工人行为无约束**：PR#40 17 次 push（「补版本比较用例」「修正变异目标」「变异目标修正」「重录提示条基线」逐次试错），每次 ~10 分钟 → 222.8 分钟；无任何 playbook 规定怎么等、推前要核对什么 | 见 §3 的 `docs/ci-wait-playbook.md` |

## 3. 改动清单

| 文件 | 改了什么 | 预期省 | 风险 |
|---|---|---|---|
| `.github/workflows/ci.yml` | ① `on` 改为 `push: branches: ['**']` + `workflow_dispatch`（去掉 `pull_request`）；② 加 `concurrency`（`ci-${{ github.ref }}`，`cancel-in-progress`，master 不取消）；③ `setup-java` 加 `cache: gradle`（build / lint 两个 job）；④ `build-and-test` 设 `YUMO_TEST_FORKS=2`；⑤ lint 拆成独立并行 job（仍 `continue-on-error`，判据不变）；⑥ artifact 拆 `test-reports` / `lint-report` | 每次 CI 成功 run：9.8 → 约 **5~5.5 分钟**（缓存 ~1.5 + lint 并行 ~2.3 + 2 fork ~0.8）；白等 0；过时 run 不再占队列 | push 触发依赖分支 push（本仓 PR 全是同仓分支，全部满足；以后若有 fork PR 需补回 `pull_request` 触发并配 concurrency 去重）；lint 独立 job 冷编译约 5~6 分钟，仍短于 build；2 fork 万一 OOM 就退回不设 `YUMO_TEST_FORKS` |
| `.github/workflows/mutation.yml` | ① `on` 改 `push: branches-ignore: [master]`（保留 `schedule` / `workflow_dispatch`，去掉 `pull_request`）；② 加 `concurrency`（`mutation-${{ github.ref }}`）；③ `setup-java` 加 `cache: gradle`；④ `resolve-scoped-base` 增加 `push` 分支：`BASE=origin/master`（`fetch-depth: 0` 已有） | 成功 run 7.0 → 约 **5~5.5 分钟**；白等 0；过时 run 不再占队列 | 作用域基准从 PR base sha 换成 `origin/master`：diff 是整条分支相对 master 的改动（等价或更宽，不会漏 targets）；`schedule` / 手动 `base_ref` 路径原样 |
| `.github/workflows/release.yml` | `setup-java` 加 `cache: gradle` | 5.4 → 约 4 分钟 | 低 |
| `docs/ci-wait-playbook.md` | 新增：一律 `gh pr checks <n> --watch --interval 20` / `gh run watch <id> --interval 20`，禁止 `while`+`sleep` 轮询；push 后先 `gh run list --branch` 核对 run 排上且 `headSha` 对得上；一次攒够再推（新 push 会取消旧 run）；被 cancel 的旧 run 不重跑；临时工作流用完即删 | 直接消掉 PR#40 式「推 17 次、每次 10 分钟」的试错等待 | 文档约束，无代码风险 |
| `docs/reports/ci-wait-bottleneck.md` | 本报告 | — | — |

**没做（及原因）**：
- 单测分片（多个 job 按 `--tests` 分区）：CI 测试段只有 ~2 分钟，分片最多省 1 分钟且要维护分区清单 → 不做。
- CI 与 Mutation 共享编译产物：两者本来并行，共享不省关键路径 → 不做，只加缓存。
- 放宽/删除任何门禁（lint 硬门、测试、变异判据）：不做，`continue-on-error` 语义与改前完全一致。
- Robolectric 依赖源（`aliyun`）改官方：runner 上当前测试能通过，本次不动，后续看日志再说。

## 4. 改后怎么验证

1. 本 PR 自身的 `CI` / `Mutation` run：对比改前中位（CI 9.8、Mutation 7.0）。首跑 Gradle cache 冷，第二次起看是否到 CI ≤6 分钟、Mutation ≤5.5 分钟。
2. setup-java 的 cache 步骤日志出现 restore 命中。
3. 同分支连续推两次：前一个 run 变 `cancelled`、后一个继续 → concurrency 生效。
4. 未开 PR 的分支 push：`gh run list --branch <分支>` 同时出现 `CI` 与 `Mutation`（改前只有 pull_request 才跑）→ 白等归零。
5. 高峰期再看 §1.1 的排队统计：期望 ≤1 分钟（4 个 7~11 分钟排队样本不再出现）。

## 5. 给主管的跨仓库备注（只报告，没跨仓库改）

- worldbox：1024 档 GameTest 单次 21~40 分钟，若同样按 push 全量触发且无 concurrency/cache，等待形态与本节一致，建议另派一个同样的调研。
- yumoai：同样缺 `concurrency` 与 Gradle 缓存，可按本次改法照搬。

## 6. 改后验证记录（本 PR #42，首跑 = 缓存冷启动）

- push `b9c27966`（未开 PR 时推）即生成 CI `49976739393`(push) 与 Mutation `49976739320`(push) 两个 run，改前这一步不会触发任何检查。
- CI：`build` 8m51s、`lint` 6m49s 并行；总等待 8m51s（改前同型 9m37s）。日志显示首次 `gradle cache is not found`，属冷启动；build-and-test 内测试段 04:42:16→04:43:09 = **53s**（改前 ~2 分钟，`YUMO_TEST_FORKS=2` 生效）；lint 的 2m18s 已不在关键路径上。
- Mutation：6m51s（改前成功 run 中位 7.0m）。
- 热缓存收益（第 2 次 push 起）在 PR 评论里补实测；预期 build 再省 ~1.5m（冷配置 2m03s）。
