# 0036：删除标签排序双胞胎与零调用的重复筛选实现

**Status: accepted**

## 背景

标签排序与标签筛选在迁移期各存在两套并行实现（ADR 0022 Q6 明确「迁移期不合并，收敛留待独立清理批次」）：

- **排序**：`TagSortOperations`（`AppScope` 级，服务 `MainViewModel` → UI）与
  `TagSortManager`（服务 `TagViewModelNew`）。查证结果：`TagSortManager` 的唯一持有者是
  `TagViewModelNew` 的 `private val sortManager`，而它的全部出口（`moveTag`/`moveTagInGroup`/
  `moveChildTag`/`checkAndFixAllSortOrders`）在 `app/src` 内零外部调用。UI 的所有拖拽排序
  （`TagListContent`、`TagItemComponents`、`ReferenceTagSortDialog`）都走
  `MainViewModel.tagSortOps`。整条链是死代码。
- **筛选**：`TagFilterManager` 里另有一份 `computeFilteredImages`/`getFilteredImages`
  （连同自建缓存），只有 `TagViewModelNew` 的三个包装方法在调，而那三个包装同样零调用。
  真正的三段式匹配在 `FilterEngine`（ADR 0015）。

同时确认几处整文件零引用：`ui/selection/PictureSelectorStyleDragHandler.kt`（唯一定义↔引用都在
同文件的未被调用扩展函数内）、`ui/selection/SlideSelectionDemo.kt`；以及 `data/repo/TagRepository.kt`
里基于 Room 的 `TagRepositoryImpl`（`app/src/test`、`app/src/debug` 均零引用，生产全程用
`FileTagRepositoryImpl`）。

## 决策

删除以下内容：

1. `feature/tag/manager/TagSortManager.kt`（整文件）。
2. `TagViewModelNew` 中：`sortManager` 字段、4 个转发方法、`TagSortManager` import。
3. `TagFilterManager` 的 `computeFilteredImages`/`getFilteredImages`/`getTagMediaPaths`/
   `clearTagExclusions`，连同自建缓存字段；`TagViewModelNew` 对应的包装方法；
   `TagActions` 接口与 `TagActionsImpl` 中 `clearTagExclusions`/`getTagMediaPaths` 两条契约。
4. `TagRepositoryImpl`（Room 版，整类）。
5. `PictureSelectorStyleDragHandler.kt`、`SlideSelectionDemo.kt`（整文件）。

保留下来的：`TagSortOperations`（唯一排序实现）、`FilterEngine`（唯一三段式匹配）、
`TagFilterManager` 的 `toggleTagFilter`/`toggleTagExclusion`/`clearTagFilters`、
`FileTagRepositoryImpl`。

## 备选方案

1. **继续并行保留**（维持 ADR 0022 Q6 的迁移期状态）：代价是同一套排序/筛选逻辑两份实现，
   改一处忘另一处会造成只改对一半。查证已确认死的那份没有任何入口，保留只增加认知负担。
2. **只删实现、保留接口契约**（`TagActions` 留空实现）：接口会承诺一个没人调用也没有真实实现
   的能力，是更差的状态。
3. **删除干净（采纳）**：死代码整链移除，只留唯一实现。

## 后果

- 标签排序与筛选各自只剩一份实现（`TagSortOperations` / `FilterEngine`），改一处即全部生效。
- 编译期即验证：被删方法若仍有外部调用，编译会直接失败（本轮已全绿）。
- `TagSortOperationsTest`（15 例）继续作为排序数学的回归网；新增变异目标 `sort_ops`
  （步长、末位边界、中值判据、固定步长 4 条），4/4 被杀死。
- 引用：ADR 0022 Q6（并行迁移期约定已兑现，收敛完成）、ADR 0015（三段式匹配的唯一实现）。
