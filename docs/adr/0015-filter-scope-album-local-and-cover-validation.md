# ADR 0015: 筛选范围回归相册本地 + 封面 URI 成员校验

日期：2026-10-17
状态：已接受（修订 ADR 0011 决策 2）

## 背景

ADR 0011 决策 2 让主网格筛选在安全模式下把**全量** `allPrivateImages` 并入过滤基础列表。上线后暴露两个问题：

1. **筛选越界**：在任何相册（包括非隐私相册，如 Camera）里启用标签过滤，都会把所有隐私相册的图片筛出来。用户期望是"怎么样都只过滤本相册的图片"。根因：`triggerFilterUpdate` 的并入是无条件的，与当前相册无关——`current`（当前相册列表）之外的内容不该有被筛到的资格。
2. **虚拟相册封面纯白**：安全模式改名目录（`Twitter` → `.Twitter`）+ `.nomedia` 后，album.json `tagCoverUris` 里持久化的旧封面 URI 失效（`content://` 被 MediaStore 逐出、`file://` 旧路径消失）。封面卡片（SubTagAlbumScreen / TagSelectionGridScreen）此前**无条件信任持久化值**（`if (persistedUri != null) return`），重算逻辑永远不执行 → 加载失败 → 纯白。

## 决策

1. **筛选名单回归相册本地**：`triggerFilterUpdate` 不再并入私密图，过滤基础列表恒等于当前相册已显示的列表 `current`。合理性："所有"等聚合相册的列表本身已含私密图（`getImagesByAlbumId("all")` 无条件拼 `allPrivateImages`），私密相册的列表只含本相册私密图，普通相册则完全不含——`current` 就是隐私边界的正确表达，无需额外并入。过滤状态键随之去掉安全模式后缀（相册列表本身已随安全模式变化）。
2. **封面 URI 成员校验**：新增 `MainViewModel.isTagCoverUriValid(uri)`——持久化封面 URI 必须仍存在于当前媒体池（allImages + allVideos + allPrivateImages，字符串等值）才被信任；失效则走既有 `getFirstMediaUriForTag` 重算（封面池已并入私密图），并通过 `queueTagCoverPersist` 把新封面自愈写回 album.json。SubTagAlbumScreen 补上与 TagSelectionGridScreen 一致的回写持久化。

## 后果

- 正面：安全模式下任何相册筛标签都只出本相册的图；失效封面在进入标签相册列表页时自动重算并落盘，白封面自愈。
- 代价：持久化封面校验是逐卡片一次媒体池线性扫描（字符串比较，IO 线程）；媒体池列表本就在内存中，成本可忽略。
- 边界重申：**标签虚拟相册**（`getTagAlbumImages`）的名单仍并入私密图——它是跨相册的聚合视图，这是它的产品语义，不属于"在某个相册里筛选"的范畴（ADR 0011 决策 1 维持不变）。
- 废止：ADR 0011 决策 2（主网格筛选并入私密图）。
