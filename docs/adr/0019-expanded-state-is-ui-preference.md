# 0019 — 展开态属于 UI 偏好，不写入标签档案

## Context

标签抽屉展开后，子标签的名字要等很久才显示，期间界面挂着 `#42` 这样的 ID 占位；一级（根）标签却始终秒开。标签虚拟相册更慢。

实测（模拟器，174 个标签文件）抓到的关键证据：

```
01:38:18.017  TagFileManager: 写入标签数据：id=2, JSON 长度=52710, imageHashes 大小=281
```

点一次"展开"重写了整份 52KB 的标签档案——里面是 281 条哈希与地址映射，内容一个字节都没变。

链条如下：

1. `toggleTagExpanded` 为持久化展开态调用 `tagRepo.toggleTagExpanded()`，把 `isExpanded` 写进 `tag_<id>.json`；
2. `TagFileManager.writeTag` 落盘后 `emit tagChanges`；
3. ADR 0014 引入的统计订阅（`TagStatisticsManager`，`debounce(300)`）收到事件 → 清空全部统计缓存 → 重算全部可见标签（每个标签内部 2 次全目录扫描）；
4. 同一次事件让 `tagsFlow.drop(1)` 触发 `invalidateTagStructureCache()` → 子标签结构缓存整体失效；
5. 于是刚展开的 K 个子标签必然 cache miss，每个要付「1 次读文件 + 2 次全目录扫描」，且回写排在主线程那 N 轮统计重组之后 → 持续显示 `#ID`。

而 `TagData.isExpanded` 是**只写不读的死字段**：全工程 4 处命中（`TagRepository` 写入、`TagCrudManager` / `TagDataMigration` / 实体转换的透传）没有一处运行期读取。真正的展开态持久化在 `ConfigManager.readTagConfig().expandedTagIds`，而 `toggleTagExpanded` 的下一行本来就已经调用了它。

根标签不走这条链：名字来自 `tagsFlow` 已 emit 的列表（一次扫描拿到整棵树），所以"只有子标签慢"。

## Decision

1. **展开/收起只写 `tagConfig`，不得写 `tag_<id>.json`**。展开态是 UI 偏好，不是标签内容。
2. **删除 `TagRepository.toggleTagExpanded`（接口 + 两个实现）**。不留可被误用的写盘入口——留着它，下一次"这里怎么没写标签文件"的补丁就会把性能打回原形。
3. **展开态的落盘去抖 400ms 并切到 `Dispatchers.IO`**。原先它在默认主线程上做整份 `tagConfig` 的序列化与覆盖写，是点击瞬间顿挫的独立来源（与上面的事件风暴无关，需分别处理）。
4. **`tagChanges` 的语义收紧为"标签内容发生变化"**。统计缓存与结构缓存的失效都以它为准；今后任何"只影响界面偏好"的新写入都必须走 `tagConfig`。
5. **不采用兜底手段**：不靠给统计加更长的防抖、不靠给结构缓存加 TTL、不靠给子标签预取来"掩盖"这次失效。

## Considered Options

- **保留写盘但让它静默（不 emit `tagChanges`）**：拒绝。每次仍白写 52KB，且把"只写不读的死字段"继续留在数据里误导后人。
- **只把统计失效改成按 tagId 精确失效**：单独否决。事件本身是假的（内容是没变的），精确失效只是让错误变小一点，治不了根。
- **给子标签取名加预取/占位优化**：拒绝。会让"先显示 ID"这件事看起来更顺滑，但真正的成本一点没减。

## Consequences

- `tag_*.json` 中的 `isExpanded` 从此成为历史遗留字段：不再写入、也不读取。老文件里带着它不影响解析。
- 展开动作不再触发任何统计重算与结构缓存失效。ADR 0014「按需计算 + 事件驱动失效」第一次真正做到"只在内容变化时生效"。
- 展开态的持久化延迟 400ms；进程在这 400ms 内被杀会丢失最后一次展开状态。这是可接受的取舍——它是 UI 偏好，不是数据。
- 今后新增任何"纯界面偏好"的持久化，一律进 `tagConfig`，不进标签档案。
