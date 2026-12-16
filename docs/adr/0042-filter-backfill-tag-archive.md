# 0042: 过滤热路径分级回填标签档案（哈希 > 大小 > 地址）

**Status: accepted**

## 背景

用户反馈：**完全无云相册**环境下，新建一个标签、给两张图打标签、启用标签过滤，**过滤特别慢**。
不是数据迁移/计算导致的慢，怀疑某次改动破坏了「文件字节大小 + 路径」的高速通道。

排查 `feature/filter/manager/FilterEngine.kt` 的三段式判定（ADR 0015）：
① 地址命中 + 大小复核（B 快车道）→ ② 大小预筛 `SizeGate`（E）→ ③ 内容哈希 `identityOrNull`
（整图解码 SHA-256 ≈2.5 秒/张）。慢的传导链有三环：

1. **② 会整门作废**：`collectCandidateSizes` 从标签档案身份取 size；当集合内**一条完整身份都没有**
   时 `SizeGate(complete=false)` → `canSkip` 恒 false → 全库每张图掉进 ③（ADR 0010 已放宽"任一残缺即作废"，
   但"一条完整都没有"仍作废）。
2. **③ 不回填**：`identityOrNull` 只写 `ImageHashCache`，**从不写回档案**；`TagAddressReconciler`
   与过滤热路径**各算各的**（过滤时算出的哈希不喂给校准）→ ② 下次仍作废 → 再次全库 ③。
3. **③ 本身偏慢**：内存 LRU 上限 1000，未命中即查 Preferences（每 key 3 次磁盘 IO）。

**核心**：该记的没记（档案缺 size/地址不回填）、该小的没小，所以每次都从头疼。真机数据佐证
（ADR 0025）：7941 条身份里 7939 条只有媒体 ID，size/path 两槽几乎空。

## 决策

### 1. 分级回填：哈希 > 大小 > 地址，单向

- **哈希是唯一身份码**：只有哈希**已确认**属于某身份（`tagData.images[hash]` 存在）才允许回填；
- 哈希级证据可回填 **size + 地址槽**；
- 大小证据可回填地址槽，但**不得**改哈希 key；
- **地址绝不回填哈希**（地址会频繁变化：换机、安全模式、content:// 重编号）。

落点为 `feature/tag/manager/TagIdentityBackfill.kt`：`backfillConfirmed(tagData, hash, size, address)`，
幂等、复用 `TagData.addImageHash`/`recordAddress` 的槽位分发。**红线**：绝不 `getOrPut` 造新身份卡。

### 2. 过滤热路径就地回填，只补当前筛选涉及的标签

`FilterStats` 携带 `scopeTagIds`（本轮 filters/excludes 涉及的标签；含"未分类"哨兵时不回填，避免变全库写）。
两个判定函数（`isUriInTagSet` / `matchesTagPath`）在算出哈希后调 `recordBackfill`——
**只要哈希在档案里存在就补 size + 当前地址，不受大小护栏限制**。

> 为什么跳过大小护栏：若把回填挂在 `identityHitsTag`（视频含"档案大小≠实际就当非成员"护栏）之后，
> 视频被改写导致大小失真时，哈希算对了也判不命中 → 坏大小永远修不好 → 下次照旧漏。用户拍板
> "走到哈希这一步，覆盖大小/地址更准确"。判定仍用护栏（保守，防 dHash 碰撞）；修档案不受护栏约束。

回填在**过滤末尾统一写盘**（`dirtyTags` 非空才写），数据完整时零写盘，不干扰高频切标签。

### 3. `AddressVerdict` 五档取代 `Boolean?`

`addressHitVerdictPure` 返回枚举：`CONFIRMED`（地址+大小命中，B）/`CLOUD_CONFIRMED`（云图直通，C）/
`NO_SIZE`（地址命中但档案缺大小，D 改造）/`SIZE_MISMATCH`（地址易主疑似）/`MISS`（未命中）。

`NO_SIZE` 原实现 `?: return true` **直接放行、永不补大小**——导致该身份大小永远补不上，若一标签全是
这种身份则预筛永久作废。现改为：**仍是成员，但当场算哈希把大小补回档案**（首次慢一次，之后走 B）。

### 4. 预筛判否前先 `peekHash` 复核，防"坏大小误踢"

地址未命中 + 大小不在候选集 → 本会直接判否（E）。但"地址变（换机/安全模式）+ 档案大小坏"时，
真成员会被坏大小当非成员踢掉，连哈希都不算 → 永远修不好、永远搜不到（预筛假阴性）。

修复：判否前先 `identityPeek`（只查 `ImageHashCache`、不解码，**打过标签的图哈希必在缓存**）。
命中且属于该集合 → 不预筛，走身份定夺并回填。**不做全库现算**（会 OOM，违 ADR 0010），只查缓存。

## 后果

- 首次过滤：成员地址+大小命中走 B（零哈希）；缺 size 的成员走 NO_SIZE 当场补一次。非成员被 E 预筛踢掉。
- 二次过滤：档案已补 size/地址 → 成员走 B、非成员走 E，**零哈希、零回填、零写盘**。
- 踩过的坑：`AddressVerdict` 若定义在 companion 内，测试用 `FilterEngine.AddressVerdict` 解析不到，
  已提到类体顶层。
- 不做：`ImageHashCache` 容量/IO 优化（若实机 logcat 显示预筛已生效但仍慢，再单独议）。
- 未修（设计性，靠回填自愈覆盖）：`addTagToMedia` 在哈希失败时回退 `mediaPaths`（完全不带 size）；
  `fileSizeOf` 三级兜底仍可能返回 -1。静态审计 `mergeLegacy`/`normalizeAfterParse`/`Reconciler`
  均**不会抹掉**已有 size，非本次慢的根因。
