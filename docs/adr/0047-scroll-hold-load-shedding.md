# ADR 0047：极速滚动档（HOLD）卸负载——不发起新解码 + 动画瞬时化 + 直入降档

- 状态：已采纳（2026-11-18）
- 相关：ADR 0046（图片加载体验优化的总体方案）

## 背景

用户要求「按住滚动条从开头拖到末尾」的极速滚动稳定 55~60fps、无单帧 >16ms、无空白、无 ANR/OOM。

真机基线（vivo V2203A / 骁龙 865 / Adreno 650 / 「所有」相册 10407 项，连续拖拽 2s，4 次）：
P50 13ms、P90 40ms、P95 117ms、卡顿率 8.4%。
`dumpsys gfxinfo` 分类：`Slow UI thread` 与 `Slow issue draw commands` 为主，
**`Slow bitmap uploads` 为 0** → 瓶颈不是位图上传、也不是解码器本身，而在 UI 线程的组合/动画开销。

已排除的方向：解码线程池饥饿、GC/Bitmap 频繁分配（6 次极速滚 GC 仅 1 次）、
列表布局（首页仅 6 卡也 57ms）、UI 线程显式阻塞（`Skipped frames` 0 条）。

确认的三个真实开销来源：
1. **HOLD 档仍在为未缓存格子发起新解码**：一屏 20 格全量组合，每格各自排队解码、
   解码回调再触发重组 → UI 线程被"加载完成→重组"的涟漪打断。
2. **每格带两个弹簧动画**（`animateFloatAsState` 选中态 alpha/scale）：一屏几十格每帧都要求值动画。
3. **进入 HOLD 有延迟**：速度用 EMA（α=0.45）平滑，极速拖拽头几帧仍判为 LOAD 档，
   那几帧照常发起大量解码 —— 表现为"刚拖的瞬间卡一下"，真机偶发 95th 97ms 尖刺。

## 决策

1. **HOLD 档不发起新解码**（`PixelArtImage.kt` 的 `allowNewDecode` 参数，`SimplifiedImageCard.kt`
   以 `allowNewDecode = interactive` 传入，`interactive = loadMode != ScrollLoadMode.HOLD`）：
   - 只拦"新解码"与"系统缩略图读取"，**已解码的同步缓存命中照常首帧直出** —— 高速掠过已浏览过的区域依旧有图。
   - 停稳回落 LOAD 档后 effect 自动重启，正常解出清晰图，**不跳过加载、画质与最终结果一致**。
   - 未缓存格子在 HOLD 期间显示已有的中性占位（ADR 0046 已铺 `MediaPlaceholder`），不是透明空盒。
2. **HOLD 档选中动画改瞬时**：两个 `animateFloatAsState` 共用 `selAnimSpec`
   （interactive → `spring()`，否则 `snap()`）。**只切 animationSpec、不分支式调用**——
   分支调用会改变 Composable 调用结构，导致状态错乱。
   理由：HOLD 期间格子高速掠过，不可能被选中/按下，瞬时取值观感无差别。
3. **单帧极速位移直入 HOLD**（`ScrollPerformanceManager.kt`）：
   新增 `ROWS_PER_SEC_INSTANT_HOLD = ROWS_PER_SEC_HOLD_MIN * 2f`（=28 行/秒）。
   瞬时（未平滑）位移速度超过它时，不等 EMA 直接进 HOLD 并清零 settleCount；
   取 2 倍阈值是为避免正常慢滚被误判。

## 后果

真机（同设备同相册，连续拖拽 2s，改后 5 次）：最好情况 P50 9-10ms / P90 16-24ms / P95 20-28ms /
卡顿 0.66-1.34%；仍有 2/5 次出现尖刺（P95 97-121ms、卡顿 11.6-16.7%），**P95 未稳定达标**。

- 达到：稳态帧时间大幅改善、慢滚滚入无空白（用户目视确认）。
- 未达到：P95 稳定 <16ms。尖刺来源疑为极速滚动时 LazyVerticalGrid 全量组合 + 图片解码量子化
  （一次滚过上千格，每个新格子都要走一次组合/测量/布局），非本次三个改动能消除。
  模拟器（GPU 转译）有固定开销：全缓存纯绘制 P50 仍 25-32ms，属环境物理上限，不能用于判定达标。
- 不变量：画质不降级（只是延后解码，不降分辨率、不跳加载）；内存不升（无新增缓存）。
