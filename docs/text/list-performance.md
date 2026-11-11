# 网格性能（contentType / 分页）

> 关注点：补齐 contentType 与按需分页，降低大网格重组开销与首屏耗时。
> 优先级：P1　｜　依赖：无　｜　触架构：是（分页改造涉数据层）

## 问题

**最扎实的部分也有缺口**：主路径已有 `LazyVerticalGrid` + `key` + 缩略图预取（上下 1 屏，`AlbumDetailGrid.kt:560-615`）+ `ScrollPerformanceManager` 滚动档位 + 自研长条图 region-decode。缺口：

1. **`contentType` 仅 2 处**（`AlbumDetailGrid.kt:235,306`），其余网格**缺**。→ 混排「图片 + 视频 + 分组标题」时，Lazy 无法复用同类型项，重组开销大。
2. **Paging 仅 `AllMediaScreen.kt:30-39`**（`Pager(pageSize=60, prefetchDistance=30)`），**主相册网格走全量列表**，非分页。大相册（数千张）首屏可能偏慢。
3. 滚动帧率「1000 张 ≥ 55fps」无自动化度量。

## 期望

1. **补齐 `contentType`**：所有混排网格按「图片 / 视频 / 标题 / 占位」返回不同 `contentType`，让 Lazy 复用。
2. **（需确认）主网格分页**：评估主相册网格是否改为 `Paging`（涉及数据层 `MediaPagingSource` 复用），或维持全量 + 现有预取。**这是触架构项**。
3. **加性能度量**：用 Macrobenchmark 或 `FrameTimingMetric` 建立「1000 张滚动 fps」基线，让验收可判定。

## 边界与确认项

- **分页改造涉数据层**，非纯 UI → 若做，另立 ADR；若不做，本议题只做 contentType 补齐。
- 性能度量需要设备/模拟器，属新增基建；可先用 Robolectric/JVM 层做结构性断言（contentType 覆盖率）。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **混排网格都带 contentType**：
   ```bash
   rg -l 'LazyVerticalGrid' $PKG/ui/screens | while IFS= read -r f; do rg -q 'contentType' "$f" || echo "MISSING:$f"; done | wc -l
   ```
   期望：最终 `= 0`（当前 **6** 个文件缺：AlbumsScreen / SettingsScreen / TagSelectionGridScreen / AlbumGridScreen / AlbumEditScreen / SubTagAlbumScreen）
   > 注：`rg -l` 在 Windows 输出含反斜杠，遍历时须用 `while IFS= read -r`，否则路径被转义吃掉。
2. **contentType 数量上升**：
   ```bash
   rg -o 'contentType\s*=' $PKG/ui | wc -l
   ```
   期望：`≥ 6`（当前 2）
3. **（若做分页）主网格接入 Paging**：
   ```bash
   rg -c 'collectAsLazyPagingItems' $PKG/ui | rg -v ':0$' | wc -l
   ```
   期望：若纳入则 `≥ 2`（当前 1）；若不纳入，本项记为「不做」并说明
4. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
