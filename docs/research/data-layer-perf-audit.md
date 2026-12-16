# 数据层性能与内存体检（安全模式 / 标签系统优先）

> 结论在前，行号证据在后。每个热点归类为**算法/数据结构**、**线程**、**缓存**或**真语言问题**；只有最后一类改 Rust 才有意义，其余改 Kotlin 策略即可。
> 云端数字来自 GitHub Actions（x86 Linux + Robolectric），非本机估算；本机零 JVM 零 Gradle。

## 0. 一句话结论

「上万张图点一下特别卡」主因不在语言，在**三处策略**：

1. **安全模式**每点一次切换，把整个相册文件清单从 MediaStore 拉**3 遍**，每一遍还对**每一行文件**做一次 `File.exists()`；真正只需「这个相册的目录路径」——几行改动（早返回 + `LIMIT 1`）即可把 O(文件数) 降到 O(1)。
2. **标签系统**「给 N 张图加标签」不是批量，而是 **N 次「读整个标签 JSON → 改 → 整个重写」**，字节量 O(N²)；N=5000 且标签已含 5000 哈希时，单次要重写约 25 GB 级 JSON。
3. **标签统计**每次刷新把磁盘上**所有标签文件全读一遍并 JSON 解析**（`getAllTagsById()`），再做子孙哈希并集；标签一多，每次勾选后的统计刷新都是全盘 IO。

三条都是**算法/数据结构与缓存策略**问题，与 Kotlin/JVM 无关；**改 Rust 一条都解决不了**（见 §4）。

## 1. 热点总表

| # | 热点 | 归类 | 证据（文件:行） | 根因 | 改法 | 收益 | 改动量 |
|---|------|------|----------------|------|------|------|--------|
| A | 安全模式每次切换把相册清单从 MediaStore 拉 3 遍、每行一次 stat | 算法 | `AlbumPrivacyManager.kt:52/164/280`、`AlbumPathManager.kt:46/73` | 每相册 `findAlbumRealPath`×2 + `moveToPrivate`×1 各扫一次全相册；查询无 LIMIT、无去重，逐行 `File.exists()` | 一次查询取第一条（早返回 + LIMIT 1），按相册缓存目录路径 | O(文件数)→O(1) 每相册 | ~5 行 |
| B | 给 N 张图加标签 = N 次全量 JSON 重写 | 算法/数据结构 | `TagRepository.kt:310`、`TagViewModelNew.kt:432` | 每张图 `readTag`→改→`writeTag`（`TagFileManager.kt:232` 整文件 `AtomicFile.writeText`） | 读一次、内存批量追加、最后写一次 | O(N²)→O(N) | ~20 行 |
| C | 标签统计每次都读全部标签文件 | 缓存 | `TagRepository.kt:918`、`TagFileManager.kt:330/353` | `getTagStatistics`→`getAllTagsById()`→`getAllTags()` 把所有 `tag_*.json` 全读+解析 | 内存快照 + 写时失效 | 标签多时从全盘 IO 到 O(1) | ~10 行 |
| D | `chunked(20)` 无分批落库语义 | 算法（假批量） | `TagViewModelNew.kt:438/492` | 只切迭代，无事务/分批写盘 | 要么真批量，要么删伪分块 | 无（可读性） | 0~5 行 |
| E | `areAllMediaTagged` 串行逐张 SHA-256 | 线程 | `TagRepository.kt:550`、`ImageHashCache.kt:81` | 全选未命中时 N 次文件读取+哈希，无并行 | 有界并发 + 批量预取哈希 | 线性加速 | ~10 行 |
| F | `ImageHashCache` 用 SharedPreferences 存 3 个键/图 | 缓存 | `ImageHashCache.kt:28/81`、`MainActivity.kt:248` | 1 万图=3 万 SP 条目挤一个 XML，启动全量反序列化 | 换 Room 表或独立 KV | 启动与 StrictMode 隐患 | ~30 行 |
| G | `tags` 表 `parentId` 无索引 | 索引 | `TagDao.kt:25/206`、`TagEntities.kt` | `getTagsByParentId`/`getChildrenIds` 全表扫 | tags 表小，优先级低 | 低 | 1 行 |
| H | `countMediaWithTag` 用 `IN (:mediaPaths)` 塞全部路径 | 算法/资源上限 | `TagDao.kt:190`、`TagRepository.kt:56` | 传 1 万参数，撞 `SQLITE_MAX_VARIABLE_NUMBER`（旧 999/新 32766） | 改 JOIN 子查询或分批 | 防崩 | ~10 行 |
| I | 抽屉每行按 `chunked` 重建 | 算法（渲染） | `SelectionActionGrid.kt:613`、`MenuDragLogic.kt:255` | 每次重组整表 `chunked` | 稳定 key + 记忆化行 | 交互掉帧 | ~15 行 |
| J | 主线程读大 SharedPreferences | 线程 | `MainActivity.kt:248`、`CloudSyncForegroundTrigger.kt:32` | 首次读大 XML 阻塞主线程数百 ms | 已注释标为已知；按需迁文件 | 首帧抖动 | 背景 |

> **排除项（原猜测已否）**：`TagData.imageHashes` 是 `Set<String>`，`identityHitsTag`（`FilterEngine.kt:681`）成员判定 O(1)，**不是** O(N×M) 线性扫描；`media_tag_cross_ref` 有 PK `(mediaPath, tagId)` + `tagId` 索引，按 mediaPath / tagId 查都走索引，**不是** N+1。

## 2. 安全模式链路（点一下卡在哪）

入口：`MainViewModel.kt:483` → `AlbumPrivacyManager.toggleSelectedAlbumsPrivacy()`（`AlbumPrivacyManager.kt:52`）。

`collectTargets()`（`:88`）把待切换相册分成 allPrivate / allPublic 两组。转私密 `moveToPrivate()`（`:164`）每个相册：

1. `smartFindAlbumPath()`（`:280`）先 `findAlbumRealPath(albumId)`（注入的 `AlbumPathManager::getAlbumRealPath` → `getAllAlbumRealPathsForQ` `AlbumPathManager.kt:73`）；miss 再试 `findAlbumRealPath(".$albumId")`；miss 再走存储根 `File(...).exists()`——只 2 次，O(1)，**「按名字遍历存储根」的猜测被排除**；
2. 对返回路径逐个 `SecureModeManager.containsMediaFiles()`（`:134`）/`containsSubFolders()`（`:163`），每次都是 `exists()` + `listFiles()`；
3. `moveToPrivate` 里**再调一次** `AlbumPathManager.getAllAlbumRealPaths`。

**关键浪费在 `getAllAlbumRealPathsForQ`（`AlbumPathManager.kt:73`）**：

- 查 MediaStore `Files`，`selection = BUCKET_DISPLAY_NAME = ?`，**没有 LIMIT、没有 DISTINCT**；
- 游标每移动一行就拼 `externalDir/relativePath` 并 `File(fullPath).exists()` ——**相册里每一张文件一行，就做 N 次 stat**，最后才由 `MutableSet` 去重成目录；
- 而调用方 `getAlbumRealPathForQ` 只要 `.firstOrNull()` ——**只需要一个目录路径，却为它把整个相册文件清单 stat 了一遍**。

结论：1 万张图的相册点一次切换 ≈ 3 个全量游标 + 约 3 万次 `File.exists()`，且全在 `Dispatchers.IO` 上同步跑完才给结果。这就是「点一下特别特别卡」。

切回前台的「安全模式同化检查」：`SecureModeManager.requestAssimilation`（`:361`）有 `ASSIMILATION_DEBOUNCE_MS = 30_000L`（`:42`）防抖，30 秒一次，跑在后台；大库上单次耗时不小，但**不直接卡主线程**。

## 3. 标签系统链路

**存储形态**：标签主要在 JSON 文件（`TagFileManager`），Room 只是镜像/同步；`allTagDataSnapshot` 读的是 `TagFileManager`。

1. **勾选/取消全量重算而非增量**（§1-B/D）：`batchAddTagToMedia`（`TagViewModelNew.kt:432`）对每张图循环 `tagRepo.addTagToMedia(uri, tagId)`；`addTagToMedia`（`TagRepository.kt:310`）每次 `readTag(tagId)`（`TagFileManager.kt:182`）→ 算 SHA-256（`ImageHashCache.getOrComputeHash`，未命中要读文件）→ `addImageHash` → `writeTag`（`TagFileManager.kt:232` 整文件 `AtomicFile.writeText`）。加 N 张图 = N 次全量重写，字节量 O(N²)。`chunked(20)`（`:438`）只切迭代、无事务，是**假批量**。
2. **标签计数每次全表统计**（§1-C）：`getTagStatistics`（`TagRepository.kt:918`）→ `getAllTagsById()`（`TagFileManager.kt:353`）→ `getAllTags()`（`:330`）把磁盘上**所有** `tag_*.json` 全读一遍并 JSON 解析，再做子孙哈希并集。
3. **查询是否走索引**：交叉表走索引（非 N+1）；`tags.parentId` 无索引，`getTagsByParentId`/`getChildrenIds` 全表扫（表小，次要）；`getTagsByImageHash` 用 `json_each(t.imageHashes)` 在**大 TEXT 列**上全表扫 + JSON 解析（`TagEntities.kt:23`），tags 多时是潜在热点。
4. **过滤组装**：`identityHitsTag`（`FilterEngine.kt:681`）成员判定 O(1)；但 `getMediaPathsByAnyTag`（`TagRepository.kt:585`）每次 `TagFileManager.getAllTags()` 全量读，再对每个 tagId `find { it.id == tagId }` 线性扫 → O(标签数²)。

## 4. 改 Rust 能不能解决（逐热点）

全部是**算法/数据结构/缓存策略/线程**问题，换 Rust 无意义：

- **A**（MediaStore 3 遍 + 逐行 stat）：平台 API 与游标成本，Rust 拿不到更便宜的访问；改法在查询裁剪。
- **B**（N 次全量重写）：数据结构选择（读一次写一次），与语言无关。
- **C**（统计全读盘）：缓存策略，与语言无关。
- **E**（串行 SHA-256）：协程调度，Rust 也得自己写并发；Kotlin 的 `Dispatchers.IO` 已够。
- **F**（SP 存 3 万键）：存储选型，与语言无关。

结论：**安全模式与标签系统不值得、也不能靠 Rust 解决**；值得改的是 A/B/C，纯 Kotlin 策略改动，收益最大、改动最小。

## 5. 值不值得改

| 热点 | 值得改 | 理由 |
|------|--------|------|
| A 安全模式相册枚举 | **强烈建议** | 主人点名痛点；小改动把 O(文件数) 降到 O(1) |
| B 标签批量写 | **强烈建议** | 上万图加标签卡顿主因；改动局部 |
| C 标签统计全读盘 | 建议 | 标签多时明显；需内存快照 |
| E 串行哈希 | 可选 | 仅未命中场景；并发即可 |
| F 图片哈希 SP | 可选 | 启动隐患；改存储要迁移 |
| G parentId 索引 | 低优 | tags 表小 |
| H IN 参数上限 | 建议 | 防崩，改动小 |
| I 抽屉渲染 | 可选 | 仅交互掉帧 |

## 6. 复现与诚实边界

- 度量入口：`app/src/test/java/com/example/yumoflatimagemanager/perf/`（`PerfProbe.kt` + `DataLayerPerfProbeTest.kt`），1000 次循环 + `System.nanoTime()` + `Runtime.totalMemory-freeMemory` 差，3 轮取中位数，ndjson 落 `app/perf-out.ndjson`。
- 触发：`.github/workflows/perf-probe.yml`。**注意**：GitHub 要求 `workflow_dispatch` 的 workflow 必须存在于默认分支；默认分支 `master` 冻结不可动，故本探针改为「仅 `YuMo-233/cory` 分支 push 触发 + 留 workflow_dispatch 待合入 master 后可用」，不碰 `ci.yml`（ci 只在 master/PR 跑）。
- **测不了的（诚实标注）**：runner 是 x86 Linux、无 Android GPU；真机闪存随机 IO、真实 GC 停顿、真机网速、真机 MediaStore 实况、Compose 合成与掉帧都测不了。本报告的云端数字是**算法复杂度与 IO 次数**的可复现证据，不是真机帧率。

## 7. 云端读数

<!-- PERF-RESULTS -->