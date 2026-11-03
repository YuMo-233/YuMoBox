# 0025 — rename 成功后不删源 MediaStore 登记，靠 FUSE 跟随

## Context

ADR 0024 的决定 3 把移动流程统一成「**先删源记录 → 再扫描新文件**」，并把删除从「按 `DISPLAY_NAME + SIZE` 模糊删」改成「按源 `uri` 精确删」。这个决定在 Android 11+ 上是**错的**，会导致移动后磁盘文件被真删除。用户实测：把图片从 A 相册移到 B 后，图片从「全部相册」、目标相册、以及系统文件管理器里同时消失。

被忽略的平台行为（有 AOSP 源码佐证）：

1. **`ContentResolver.delete` 会连磁盘文件一起删。** `MediaProvider.deleteInternal` 取该行 `DATA` 后 `new File(data).delete()`，不是只删数据库行。
2. **`File.renameTo` 在 Android 11+ 经 FUSE 会把登记跟到新位置。** `MediaProvider.renameForFuse` → `updateDatabaseForFuseRename` 用**同一个 `_ID`** 把 `DATA`/`RELATIVE_PATH` 改到新路径。因此 rename 成功后，源 `uri` 指向的已是**刚搬过去的新文件**。
3. 两者相乘：rename 成功后按源 `uri` 删除 = 把新文件删掉。

**旧代码为什么没炸**：`removeFromMediaStore` 用 `DISPLAY_NAME = ? AND SIZE = ?`，而 rename 后旧路径上 `file.length()` 读成 **0**，条件是「名字对得上、大小等于 0」，**永远匹配不上**，等于空转。所以旧版不是做对了，是碰巧没删成。ADR 0024 里「现在没炸只是因为 `scanFile` 异步、纯属时序侥幸」的归因**不准确**——真实原因是删除条件失效。

**修复时机**：`0d01036` 换成精确删后，空转变成了命中。

## Decision

**`moveFileWithMetadata` 方法1（`renameTo` 成功分支）在 Q+ 上不调用 `removeSourceMediaRecord`。**

- Q+（≥29）：rename 后登记已由 FUSE 跟到新位置，那条登记就是新记录；随后 `updateMediaStore` 的 `MediaScannerConnection.scanFile(新路径)` 命中**同一行**（身份按 `_data` 路径 + media type，非 inode），只刷新时间戳，**不产生重复**。
- ≤P（26-28，无 FUSE 跟随）：旧记录仍指向旧路径，`scanFile` 会另插新行 → 不删就在「全部相册」留幽灵。故 **≤P 保留删除**（删的是指向已消失旧路径的悬空行，安全）。用 `Build.VERSION.SDK_INT < Q` 做 gate。

方法2（copy + delete）、方法3（字节流复制 + delete）**保留删除**：它们是「复制到目标、删除源文件」语义，源文件本就该消失，删源登记必要且安全（否则留悬空记录）。

这与成熟做法一致：`anggrayudi/SimpleStorage` 的 `File.moveTo` 就是 `renameTo` 后**不做任何删登记/扫描**，靠系统同步；本项目的 bug 正是「比成熟库多做了那一步」。

同时把「乐观更新」从 `performMoveOperation` 里的 `withContext(IO){ getAlbumPhysicalPath(...) }` 之后挪到之前：目标目录名由相册名折叠得到（新增 `AlbumMembership.targetFolderNameOf`，与 `folderNameOf(getAlbumPhysicalPath(...))` 恒等），乐观更新不再等待一次 MediaStore 查询，消除「顿一下」。

## Considered Options

- **删前先核对登记是否仍指向旧路径（防御式）**：拒绝。用户明确要「流程里不再有删登记」，而非「先删再检查有没有删错」。把危险动作留在流程里再补一层判断，不如直接消除它。
- **不 rename，改 `update(RELATIVE_PATH)` 让系统搬文件**（Aves 等做法）：暂不采用。改动面大（目录白名单、`RecoverableSecurityException`/权限弹框、旧版本适配），本次以最小改动堵住数据事故。
- **引入 `SimpleStorage` 重写移动**：拒绝。其正确性来源就是「不删登记」这一点；换成自己去掉那一步即可，无需承担多挂依赖与重写路径解析/私密/视频/重名的回归面。
- **rename 后不 scan，只靠 observer**：拒绝。`scanFile` 仍用于补正 `DATE_MODIFIED`/`DATE_ADDED`/`DATE_TAKEN`。

## Consequences

- 迁移/低版本：≤P 分支保留删除，无法在真机实测（本项目 minSdk 26，实测机为 Android 14），靠 SDK 分支 + 代码审阅保证。
- 「登记跟随」是 Q+ 的 FUSE 行为；若目标机型在「管理所有文件」权限下 `renameTo` 绕过了 FUSE（旧行留在旧路径），会出现「同文件两行」——端到端验证以「MediaStore 该文件仅 1 行且 `_data` 指向新目录」为硬指标；若不满足则改用 `update(RELATIVE_PATH)` 方案再议。
- ADR 0024 的决定 3 被本 ADR 取代；其「时序侥幸」归因被订正。ADR 0024 的决定 1、2、4（成员关系、原地保留、角标最终名）继续有效。
- `AlbumMembership.targetFolderNameOf` 与 `FileOperationManager.getAlbumPhysicalPath` 的系统名映射必须保持一致，已在两处加注释互指。
