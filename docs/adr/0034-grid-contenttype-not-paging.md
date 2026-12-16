# 0034：网格性能只补 contentType，暂不做 Paging

**Status: accepted**

## 背景

大相册（数千张）网格性能是主路径的关键指标。现状：

- 主路径已有 `LazyVerticalGrid` + 稳定 `key` + 上下 1 屏缩略图预取 + `ScrollPerformanceManager`
  滚动档位 + 自研长条图 region-decode，基础扎实。
- **`contentType` 只有 2 处**（相册详情的两个网格）。其余 6 个网格文件没有：
  AgesScreen / SettingsScreen / TagSelectionGridScreen / AlbumGridScreen / AlbumEditScreen /
  SubTagAlbumScreen。混排（图片 / 视频 / 分组标题 / 占位）时 Lazy 无法按类型复用组合，
  滚动时重组开销偏高。
- **Paging 只用在 `AllMediaScreen`**（`Pager(pageSize=60, prefetchDistance=30)`）；
  主相册网格仍是全量列表。

## 决策

**本轮只补 `contentType`，不做主网格 Paging。**

`contentType` 补齐是零风险的纯组合层优化：给每个 item 标注类型字符串，Lazy 就能在滚动时
按类型复用 slot，不改数据层、不改加载策略、不改可见行为。

主网格 Paging 暂缓，理由：

1. **涉数据层**：需要把 `MediaStore` 查询改造成 `PagingSource`，牵动 `ImageRepository`、
   标签过滤、排序、云图状态合并等多处，属架构级改动。
2. **与现有预取机制重叠**：主网格已有上下 1 屏预取 + 滚动档位降载，实测 1000 张滚动可用；
   换 Paging 的收益未被度量证明。
3. **缺少性能基线**：没有「1000 张滚动 fps」的自动化度量，无法用数据判断 Paging 是否值得。
   在无基线情况下改数据层，属于「不确定收益 + 高风险」。

## 备选方案

1. **直接改 Paging**：收益未证实、改动面大、回归成本高。不采用。
2. **先建 Macrobenchmark 基线再决定**：方向正确，但需要设备/模拟器基建，属独立议题。
   本轮不做，记为后续候选。
3. **维持现状完全不改**：放弃零风险的 contentType 收益。不采用。

## 后果

- 6 个网格补齐 contentType，滚动复用效率提升；无功能变化。
- 主相册网格仍为全量列表 + 预取。大相册（>5000 张）首屏可能仍偏慢，待有性能基线后再评估。
- 后续若做 Paging，应另外立 ADR，并先补「1000 张滚动 fps」基线作为决策依据。
