# 看图层重写为 Compose（候选 · 待定）

> 关注点：把 XML + 独立 Activity 的全屏看图页重写为 Compose，统一到全站技术栈。
> 优先级：P3（候选，待定）　｜　依赖：photoviewer-incremental　｜　触架构：**是**（架构级重写）

## 背景

全屏看图页 `ui/components/PhotoViewerActivity.kt` 是 **AppCompat + XML** 的独立 Activity（约 2200 行，`ViewPager2` 翻页 + PhotoView 缩放 + ExoPlayer 视频 + Glide 遗留 + 自研 `FilterCrossfadeBitmapDrawable`），与全站 Compose 是两套东西。

重写后才能用的能力：
- `HorizontalPager`（Compose 版左右翻页）
- `transformable`/`detectTransformGestures`（Compose 缩放）
- 共享元素转场（网格缩略图 → 全屏，跨屏元素接力）
- 统一主题色（当前 View 侧硬编码色，如 `PhotoViewerActivity.kt` 3 处 `Color(0x...)`）
- 统一手势（drag-to-dismiss）

## 为什么标 P3 待定

1. **工作量大**：2200 行含视频播放、缩放、滤镜交叉淡入、region-decode 等复杂逻辑，重写风险高。
2. **回归面广**：看图是高频核心路径，任何回归都直接影响体验。
3. **增量议题已能覆盖痛点**：`photoviewer-incremental.md` 用低成本加顶底栏 + 下滑关 + 渐显，**先满足「操作可达 + 手势顺」**。
4. 依赖 `photoviewer-incremental` 的经验判断哪些逻辑值得迁移。

## 期望（若最终决定重写）

1. **分阶段**：先抽离纯逻辑（解码/缩放算法/滤镜）为可复用层 → 再写 Compose UI → 最后替换 Activity。
2. **保功能等价**：缩放、双击循环、视频播放、滤镜淡入、信息面板必须等价迁移。
3. **接入 Compose 手势**：`HorizontalPager` + `transformable` + drag-to-dismiss + 共享元素。
4. **单独立 ADR**：记录「为什么重写、为什么不保留 View」。

## 边界与确认项

- **优先级最低、可长期不动**。若 `photoviewer-incremental` 已够用，本议题可一直挂起。
- 重写前必须有一次完整的看图功能回归清单（缩放/翻页/视频/滤镜/分享/删除/信息面板）。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **决策留痕**：ADR 存在（若决定重写）：
   ```bash
   rg -l '看图层|PhotoViewer.*重写|Compose.*看' docs/adr/ | wc -l
   ```
   期望：决定重写时 `≥ 1`；决定不重写时，本议题标注「已挂起」并记录理由
2. **（若重写）Compose 版含 Pager 与缩放**：
   ```bash
   rg -c 'HorizontalPager|transformable' $PKG/ui/components/PhotoViewer*.kt
   ```
   期望：重写后 `≥ 2`（当前 0）
3. **（若重写）View 版已下线**：
   ```bash
   rg -l 'class PhotoViewerActivity' $PKG | wc -l
   ```
   期望：重写完成后 `= 0`
4. **功能等价回归**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`

## 结论（2026-11-11）：已挂起，不重写

**决策**：按用户拍板「默认范围」，本议题挂起，本轮不重写看图层。

**理由**：
1. `photoviewer-incremental` 已补齐顶/底操作栏与下滑关闭，增量方案满足本轮 UI 收口目标。
2. 看图层是约 2700 行的 View/XML 实现，内含 ViewPager2 翻页、PhotoView 缩放、
   ExoPlayer 视频、Glide、FilterCrossfadeBitmapDrawable 交叉淡入、像素风 region-decode 等，
   重写需完整复刻这些能力并做全功能回归（缩放/翻页/视频/滤镜/分享/删除/信息面板）。
3. 收益不明确（现有增量已够用），风险高（重写期间看图功能可能回退）。

**未做的事（验收项据此判定为「挂起」而非「通过」）**：
- 验收 2（Compose Pager/缩放）：不做，计数保持 0。
- 验收 3（View 版下线）：不做，`PhotoViewerActivity` 保留。
- 验收 1：未立重写 ADR（因不重写）；本结论即留痕。

若日后要重写，建议先写一份「看图功能等价回归清单」，再按清单逐项迁移。
