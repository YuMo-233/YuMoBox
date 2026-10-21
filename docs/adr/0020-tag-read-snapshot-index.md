# 0020 — 标签读取走一次性全量快照 + 索引

## Context

ADR 0019 修掉"展开即写盘"之后，标签读取本身仍有结构性浪费。实测与代码核算（174 个标签文件、单文件可达 52KB）：

- `TagFileManager.getAllTags()` 每次调用都 `listFiles` + `sortedBy` + 逐文件查缓存，而一次操作里经常连扫多遍（统计、引用、父子关系各一遍）。
- 引用子标签是"一节点一次调用"：`getTagWithChildrenForUi` 内部 `getTagsByParentId` 与 `getTagReferences` 各扫一遍全目录，K 个子标签就是 **2K 次扫描**；根标签只要 1 次。
- 循环里大量 `allTags.find { it.id == ... }`：`getDescendantTagIds` 每层 BFS 都对全量列表 filter 一遍，是 O(n²)；`getTagStatistics` 还要对每个子孙再 find 一次。
- `getRootTagsWithChildren` 建了 `tagMap` 却没用，子标签仍用 `allTags.filter {}`。
- `getAllTagsPaged` 批量解析时只写 `tagCache`，不写 `cacheUpdateTimes`；而 `readTag` 要求时间戳非空且 30 秒内才算命中——于是刚批量读过的标签，首次 `readTag` 仍会重读重解析整份 JSON。
- 统计批量更新用 `chunked(5) + delay(100)`，174 个标签光排队就 3.4 秒，且每个标签算完就整表替换一次 `tagStatistics`，触发 N 轮抽屉重组。

以上没有一条是"必须付的成本"，全部是重复劳动。

## Decision

1. **标签目录的读取收敛为一份全量快照**：`TagFileManager` 维护 `tagsSnapshot`、`tagsByIdSnapshot`、`tagsByParentSnapshot`，由内容版本号（`AtomicLong`）驱动失效。
2. **任何写/删/清缓存都 bump 内容版本**，下一次读取重建一次快照；`TagData` 实例是缓存里的同一个对象，原地修改无需重建。
3. **批量扫描补登记时间戳**，与 `readTag` 的缓存语义对齐，消除"批量读过还要逐个重解析"。
4. **递归遍历改用索引**：父子索引 + id 索引把 `getDescendantTagIds` 等从 O(n²) 降到 O(n+e)。
5. **统计批量改为顺序计算 + 一次合并写回**，删除 `chunked(5) + delay(100)` 的人为节流。
6. **封面成员校验改用媒体池 URI 集合**（`MediaContentManager.mediaUriSet`），从"每张卡片遍历全部媒体"变成 O(1) 命中；**子标签相册的子项取数改为并行**（原先串行 `map {}`，卡越多越像卡死）。

## Considered Options

- **只加一层 LRU 缓存包住 `getTagWithChildrenForUi`**：拒绝。它会把"缓存过期"变成新的正确性来源（ADR 0014 已经踩过双缓存互踩的坑），而根因是"同一份数据被反复重新读取"。
- **给每个子标签单独做预取队列**：拒绝。队列只改变等待的形状，不减少扫描次数。
- **把子标签名字冗余进引用关系（`TagReferenceEntity.name`）**：暂缓。它能消掉 `#ID` 闪烁，但改数据模型与迁移的成本高于本次收益；快照索引到位后，取名字已经是一次 O(1) 内存查找。

## Consequences

- 快照只对"经由 `writeTag` / `deleteTag` / `clearCache` 的改动"敏感。若将来支持在文件管理器里直接编辑标签目录（不经 App），需要重新引入目录 mtime 校验——目前不成立，标签目录由 App 独占。
- 内部缓存（`tagCache`）仍然没有容量上限，但快照层让"重复列举"消失，内存占用不随调用次数增长。
- 统计批量不再有人为延迟，冷启动时会一次跑完全部可见标签；代价是那几秒 IO 更集中，收益是总时长从"标签数 × 100ms"降为实际计算时间。
- 子标签相册的并行取数提高了瞬时并发；由于取数已退化为内存查找，不存在打爆 IO 的风险。
