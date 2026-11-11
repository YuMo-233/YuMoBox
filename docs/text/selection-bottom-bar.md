# 多选操作栏溢出（5 → ≤4）

> 关注点：多选时底部操作栏主按钮不超过 4 个，超出的收进「更多」。
> 优先级：P1　｜　依赖：tokens-spacing-radius　｜　触架构：否

## 问题

`ui/components/SelectionBottomBar.kt` 多选栏：

- **相册详情页**（`SelectionPageType.ALBUM_DETAIL`，`:140-177`）：分享 + 添加到 + 删除 + 编辑标签 + 更多 = **5 个**（运行时可见，违反 ≤4）。
- **相册列表页**（`ALBUM_LIST`，`:77-138`）：删除 + 重命名/编辑相册 + **私密（三选一分支，只显示 1 个）** + 更多 = 运行时 **4 个**（已达标）。

> 统计口径注意：`ALBUM_LIST` 分支的隐私按钮是一个 `when(privacyButtonState)`，有 SET_TO_PRIVATE / REMOVE_PRIVATE / DISABLED 三分支，**运行时互斥只显示 1 个**。所以静态计数（7）≠ 运行时（4）。本议题真正的违规点是 **ALBUM_DETAIL 的 5 个**。

「更多」浮层（`SelectionMoreOverlay.kt`）已存在，具备收纳能力。

## 期望

1. **主栏固定 ≤4 个按钮**（含「更多」）。相册详情页把「编辑标签」或「添加到」其一收进「更多」。
2. **按使用频率排序**：最常用（删除/分享）在外，低频收进更多。
3. 保持 `SelectionActionButton` 的统一样式（已有整块可点修复，见该文件注释）。

## 边界与确认项

- **收哪个进「更多」需郁酱定**（推荐：相册详情把「添加到」收进更多；相册列表把「设为私密」收进更多）。
- 不改任何操作的实际行为，只改按钮位置。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **相册详情主栏 ≤4 个按钮**（含更多）：
   ```bash
   awk '/ALBUM_DETAIL ->/{f=1} /private fun MoreToggleButton/{f=0} f' $PKG/ui/components/SelectionBottomBar.kt \
     | rg -c 'SelectionActionButton\(|MoreToggleButton\('
   ```
   期望：`≤ 4`（当前 **5**：4 按钮 + 更多）
2. **相册列表主栏运行时 ≤4**（静态 7，含隐私三选一 when）：
   ```bash
   awk '/ALBUM_LIST ->/{f=1} /ALBUM_DETAIL ->/{f=0} f' $PKG/ui/components/SelectionBottomBar.kt \
     | rg -c 'SelectionActionButton\('
   ```
   期望：静态 `= 6`（3 常驻 + 3 隐私分支）→ 运行时 = 3 + 1(隐私) + 1(更多) = **4**，已达标；若日后收紧再改。**这一项的判定以「隐私 when 仍只有 3 个互斥分支」为准**：`rg -c 'privacyButtonState' $PKG/ui/components/SelectionBottomBar.kt` → `≥ 1`。
3. **「更多」浮层能承载被收纳项**（`SelectionMoreOverlay` 有对应入口）：
   ```bash
   rg -c 'onClick' $PKG/ui/components/SelectionMoreOverlay.kt
   ```
   期望：`≥ 1`
4. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`

## 执行结论（2026-11-11）：已完成（分享移入「更多」，主页列表栏不动）

**用户决策**：「转发移入更多，主页不动」。即只把相册详情的「分享」收进「更多」浮层，
主页相册列表的多选栏保持不变（你判断其中按钮均为高频）。

**改动**：
- `SelectionBottomBar` 的 `ALBUM_DETAIL` 分支移除「分享」按钮 → 主栏 5 → 4
- `SelectionSecondaryBottomBar`（「更多」浮层）新增「分享」按钮，调用同一 `shareSelectedImages`
- `ALBUM_LIST` 分支未动

**验收（按原文命令）**：
- 验收 1（ALBUM_DETAIL 主栏按钮数）：**4**（期望 ≤4）✅
- 验收 2（ALBUM_LIST 静态 6 / 运行时 4）：静态 6（3 常驻 + 3 隐私互斥分支），
  `privacyButtonState` 命中 2（≥1）✅，运行时为 4
- 验收 3（`SelectionMoreOverlay` onClick）：1（≥1）✅
- 回归：CI=1 ./run-tests.bat 退出码 0
