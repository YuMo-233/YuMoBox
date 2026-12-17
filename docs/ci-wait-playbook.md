# 等 CI 的行为约束（工人必读）

> 背景与实测数据：`docs/reports/ci-wait-bottleneck.md`。一次推送的代价：CI ≈ 5~9 分钟、Mutation ≈ 5~7 分钟（两者并行），
> 所以「推几次」直接就是「等几个 10 分钟」。

## 1. 等，只能用 watch，禁止轮询

```sh
gh pr checks <PR号> --watch --interval 20        # 有 PR 时首选：盯最新 head sha 的全部检查
gh run watch <run-id> --interval 20              # 只有一个 run 要看时
gh run list --branch <分支> --limit 5 --json databaseId,workflowName,event,status,headSha,createdAt  # 只看一眼状态，不循环
```

- **禁止** `while ...; do gh pr checks; sleep 30; done`、禁止 `sleep N` 后反复 `gh run list` 轮询、禁止一口气刷十几次 API。
- 要看日志用 `gh run view <run-id> --log-failed`，不用反复拉全量日志。

## 2. push 之后先确认「检查真的排上了」，再开始等

推完立刻查一次（不是循环）：

```sh
git rev-parse --short HEAD
gh run list --branch <分支> --limit 6 --json databaseId,workflowName,event,status,headSha
```

- 应能看到 `CI` 与 `Mutation` 两个 run，且 `headSha` = 刚推的提交。
- 两者现在都由 `push` 触发，**任意分支的每次 push 都会跑**，不再依赖 PR 是否已开 / PR 是否可合并。
- 若确认没有 run：先看这次提交有没有改坏 `.github/workflows/*.yml`（改坏了 GitHub 会直接不调度，页面无红叉），修好再推；别的仓库/临时工作流同理。
- 若 run 存在但 `status=queued` 超过 1~2 分钟：看是不是账号里并发 run 太多（多工人同时推、临时工作流没删），不是「你自己的 job 慢」。

## 3. 一次攒够再推

- 同一条分支的新 push 会**取消**正在跑的旧 run（`concurrency.cancel-in-progress`）。CI 跑着的时候补一个小修再推，前面等的时间全部作废，重新排队一个 10 分钟。
- 能在本地静态检查出来的问题（编译错误、明显的断言/字符串改动、Roborazzi 基线名对不上、mutation 目标写错）先自己过一遍，再一次推。
- 迭代类工作（录基线、调变异目标）别「改一行推一次」：一次改完所有能预见的错误。

## 4. 盯最新提交的检查；被取消的旧 run 不要去重跑

- `gh pr checks <PR号>` 里带 `cancelled` 的旧提交属正常（被后来的 push 取消），不要重跑、不要等它。
- 只看当前 `git rev-parse HEAD` 对应的 check；PR 还没开时 push 的 run 同样算数，不用为了触发检查先建 PR。

## 5. 结果怎么读

- `CI / build`：`assembleDebug` + `testDebugUnitTest`，是门禁。
- `CI / lint`：只出报告、不卡人（`continue-on-error`，与改前一致），红了不算失败，别为它重推。
- `Mutation`：作用域跑（分支相对 master 的改动），红 = 存活变异体 / invalid / rejected，门禁。
- 失败时先看 `gh run view <run-id> --log-failed` 定位到具体任务/测试类再动手，不要靠「推一个新猜测试试」。

## 6. 临时工作流

- 录视觉基线等临时工作流（`diag-visual.yml`、`record-*.yml`）只在需要时建，**用完当次删掉**；它们挂在分支 push 上，每次推送都会额外烧一个 6~9 分钟的 run。

## 7. 一句话清单（每推一次走一遍）

1. 本地把能查的都查了（编译错、测试断言、变异目标、基线名）——**攒够一次推**。
2. `git push`。
3. `gh run list --branch <分支> --limit 6` 确认 `CI` + `Mutation` 都排上、`headSha` 对得上。
4. `gh pr checks <PR号> --watch --interval 20`（或 `gh run watch <id> --interval 20`）等到出结果；不再轮询、不 Sleep。
5. 红了 → `gh run view <id> --log-failed` 定位 → 改完回到第 1 步（只推一次）。
