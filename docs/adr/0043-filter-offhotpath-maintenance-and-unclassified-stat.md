# 0043: 过滤热路径移出维护杂活 + 未分类统计改 HashSet

**Status: accepted**

## 背景

真机（vivo V2203A，媒体库 9934 张图 + 77 视频，182 个标签、2.1MB 标签档案）反馈：**标签过滤点一次卡 ~30 秒，次次卡**。同一份数据在 debug 版只要 ~1 秒。

排查确认两个独立的「每轮固定大开销」，都**不在过滤计算内部**，却骑在用户等的那条同步链上：

1. **云图补登记**（`CloudTagLinker.backfillKnownLocal`）：`FilterEngine.triggerFilterUpdate` 在过滤计算**之前**同步调用它。它对**整个媒体库逐张** `pathKeyOf`——每张 `content://` 走 `MediaAddressUtils.resolveFilePath` 触发一次 MediaStore `_data` 查询。9934 张 = 实测单轮 **28 秒**。
   - debug 版无登录、`downloadedLocations` 为空 → 首句即返回 0ms。**这就是 debug 快 release 慢的唯一真相**（与 R8、与标签数据量都无关；两者数据已核实逐字节相同）。
2. **未分类统计重算**（`TagStatisticsManager.calculateUntaggedStatistics`）：`allImagePaths.filter { !taggedPaths.contains(it) }`，而 `taggedPaths` 是 **List**。`List.contains` 是 O(n) 线性扫描，与 9934 张相乘 = 数千万次字符串比较，实测单次「未分类」重算 **239 秒**，霸占 IO 线程池拖垮后续所有过滤。

两者都**与标签内容、登录态无关，只与相册总张数 / 标签档案总量成正比**——正好解释「新标签数据全也慢」「退云也慢」。

## 决策

### 1. 维护杂活移出过滤热路径（先出图，后维护）

`triggerFilterUpdate` 里 `TagAddressReconciler.reconcileIfDue` 与 `CloudTagLinker.backfillKnownLocal` 从**过滤计算之前**移到 `onResult`（发布过滤结果、用户已看到图）**之后**后台执行。

理由：这两件都是「维护」（补地址槽 / 补 cloudId 槽），与「过滤出哪些图」无因果关系；不该让用户为维护买单。过滤本体 51ms 即可出图。

### 2. 云图补登记只遍历落点表 + 节流

`backfillKnownLocal` 不再对整个媒体库逐张归一，**只遍历 `downloadedLocations`**（remoteId → 本机落点，真机 165 条，落点是 `file://` → `pathKeyOf` 零查询）；用 `File.exists` 判落点是否仍在（165 次 stat，零 DB 查询）。加 **10 分钟进程内节流**（`lastBackfillAt`）。

理由：补登记本就是**罕见兜底**——上传成功时 `MediaCloudUploader` 已用权威 remoteId 直写 cloudId；过滤补登记只补「上传时登记失败（如应用被杀）」的漏网之鱼，不需要每轮跑。

> 用户拍板：治本不是把杂活做快，是让它**别挡出图 + 别每次都做**。这样无论云图涨到多少、相册多大，点标签永远秒出。

### 3. 未分类统计改 HashSet（O(n²) → O(n)）

`calculateUntaggedStatistics` 把 `taggedPaths` 转 `toHashSet()` 再做 membership。

## 后果

- **实测**（真机，同数据）：修复前 `T+28016ms 云图补登记完成`；修复后 `T+50ms 过滤计算完成 / T+67ms 后台维护完成`。第二次过滤补登记被节流跳过 → ~58ms。用户验收「秒出，很流畅」。
- 不改版本号以外的架构：这是**把放错位置的一件事挪对**（职责边界），不是重写。过滤计算本体（三段式、哈希、预筛）零改动，ADR 0015/0042 的判定语义不变。
- **残留**：地址校准（`reconcileIfDue`）也一并移到后台，但它本来就有 5 分钟节流且首次全量较重；若将来云图/标签规模继续涨，它可能仍是一个秒级后台尖峰（不挡出图，只影响后台）。留作观察项。
- R8/debug 差异**不是**性能变量，勿再往这个方向查（本次已排除：同数据 + 给 debug 开 R8，debug 仍快，因为它没有 `downloadedLocations`）。
