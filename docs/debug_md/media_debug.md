# 媒体浏览与图片操作 · 无人调试手册

> 模块范围：AlbumDetail 内的大图查看器 PhotoViewerActivity、图片信息面板、媒体移动/复制、图片时间更新、安全模式/私密相册（媒体侧）、ImagePickerActivity。
> 基线：探索采样自 debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 源码核实 2026-11-09。
> 通用方法（环境准备 / 观察闭环 / 卡住判定 / 输入坑）见 `common_debug.md`。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单（只记最短路径）

| 界面 | 入口 |
|---|---|
| PhotoViewerActivity 大图/视频 | 详情**非多选**点图片 |
| 图片信息面板 | PhotoViewer 内 desc「图片信息」 |
| 图片选择器 ImagePickerActivity | 水印编辑器 desc「选择水印图片」 |
| AlbumSelectionScreen 选择目标相册 | 详情多选 →「添加到」 |
| MoveCopyDialog 移动/复制 | AlbumSelectionScreen 选相册后 |
| 更新图片时间对话框 | 详情多选 →「更多」→「设为当前时间」 |

### 1.2 锚点（实机 dump 核实）

**PhotoViewerActivity（XML，有真 resource-id）**
- desc：`图片信息`
- resource-id：`pager` `image_counter`（文本 `1/50`）`btn_info` `info_overlay` `info_panel_container` `info_panel`
- 信息面板内 id：`row_name/value_name` `row_time/value_time` `row_size/value_size` `row_path/value_path` `histogram_title`（如 `等效35mm胶片焦距`）
- 视频页：`player_view` `fullscreen_button`（desc `切换全屏`）`cancel_indicator`
- debug 缩放替身：右侧面板文本 `＋` `－` `1.0×…`（仅 debug，会污染截图）

**AlbumSelectionScreen**：desc `返回`；文本 `选择目标相册` `没有可选择的相册` `N 个项目`
**MoveCopyDialog**：`选择操作` `将 N 个项目添加到「X」` `移动` `复制` `取消`
**ImagePickerActivity**：文本 `主要相册` `我的相册` `所有`、`N 个项目`、3 列图片网格
**更新图片时间**：`更新图片时间` `将选中 N 张图片的修改时间…` `确定` `取消`

### 1.3 关键行为（流程级）
- 三屏 `exported=false`，**不能用 adb 直接拉起**，必须点 UI 进。
- PhotoViewer 图片列表走进程内静态 `pendingImageUris`，Intent 只传起始位置（防 TransactionTooLarge）。
- 媒体操作底层会**真实移动/删除文件**，写错会丢数据（对应黑名单见 §3.5）。

---

## 2. 测试覆盖与缺口

### 2.1 缺口（界面级全无覆盖）
- PhotoViewerActivity、WatermarkPreview、ImagePicker：**无 Espresso 测试**（依赖已声明但零使用）。
- 图片信息面板、AlbumSelectionScreen、MoveCopyDialog、更新图片时间：**无测试**。
- `DeleteOperations` / `CopyMoveOperations` / `AlbumPrivacyManager` / `SecureModeManager` / `MediaContentManager`：**零覆盖**（P0 缺口，写错会丢数据）。

（测试命令与框架见 `test_framework_debug.md`。）

---

## 3. 无人调试 SOP（仅本模块）

### 3.1 前置
见 `common_debug.md` §2.1。

### 3.2 造数据
首页 FAB desc「生成测试相册」→ 选 `50 张` → 等 8–12s。

### 3.3 本模块常用路径
| 目标 | 命令序列 |
|---|---|
| AlbumDetail | 首页点相册卡（y≈1291） |
| PhotoViewer | 详情**非多选**点图（首次弹系统「全屏模式」→ 点 `知道了`） |
| 图片信息面板 | PhotoViewer tap desc `图片信息` |
| 详情多选 | 详情 tap desc `选择` → 点图 |
| AlbumSelection | 详情多选 → `添加到` |
| MoveCopyDialog | AlbumSelection → 点相册 |
| 更新图片时间 | 详情多选 → `更多` → `设为当前时间` |
| ImagePicker | 详情多选 → `更多` → `添加水印` → `创建新预设` → `图片` → `选择水印图片` |

### 3.4 卡住判定（命中即暂停报告）
见 `common_debug.md` §5。

### 3.5 本模块专属坑
- **首次进 PhotoViewer 弹系统「目前处于全屏模式」** → 先点 `知道了`（≈849,702，实测坐标），否则挡住「图片信息」。
- **详情多选需要图片真实存在**，空相册进不去。
- 大图左右滑用 `input swipe`，视频页有 `切换全屏` / `cancel_indicator`。

### 3.6 黑名单
- `删除`→`删除` 确认（丢数据）。
- 「设为私密」移动文件相关确认（会移动文件，写错会丢；自动化默认不点最终确认）。

### 3.7 缺陷验收：全部相册拼图封面按真实排序（2026-11-15 修）

**背景**：首页「所有」卡片的 2×2 拼图封面，原先是按 MediaStore「添加时间」倒序取前 4 张，
与点进「所有」相册后看到的网格顺序（默认「修改时间」倒序）**不是同一套排序**——用户改了排序、
网格变了、封面没变。现已改为封面与网格**同源**（读同一份排序配置 `sortConfigs["all"]`）。

**前置数据**：`§3.2 造数据`（50 张）后，进入「所有」相册，点顶栏「排序」把「所有」**显式改成**
一个易分辨的序（如「按名称」「升序」），返回首页。

**AI 可自动判定的步骤**：
1. `adb logcat -c` 清日志；`adb logcat -s AllAlbumCover > /tmp/cover.log &`。
2. 从首页点进「所有」相册（进网格），再返回首页——拼图封面重算时会打一行
   `cover=[a.jpg, b.jpg, ...]`。
3. 对照网格：进「所有」相册，dump 首屏前 4 张的文件名（或截图看左上→右上→左下→右下）。
4. 抓日志：`adb logcat -d -s AllAlbumCover | tail -1`。

**期望值（确切）**：日志 `cover=[...]` 里的 4 个文件名，**顺序与网格首屏前 4 张完全一致**（左→右、上→下）。
改了相册排序后再走一遍，封面顺序应随之变化。

**注意**：logcat tag 只在 **debug 包**有（release 被 R8 删除）；首页顶栏那个「排序」菜单改的是
**相册卡片的排列**，与本缺陷无关，别点错。

**实测（2026-11-15，debug 0.7.1/code46，环境非纯本地——设备已登录云、混有私密图 `.xp/`、BigTest 大图、多个历史 DebugAlbum）**：
- 关掉所有标签过滤后，封面 `cover=[ae4e…jpeg, bbd18a7f….jpeg, big_12.png, big_15.png]`，网格首屏前 2 张为 `ae4e…jpeg, bbd18a7f….jpeg`——**前 2 张一致**。
- 未给干净结论：环境含云占位/私密图/大图/私密图特殊整行布局（私密图首行只占 2 格），网格"首屏前 4"存在歧义，无法可靠逐张对齐。**要拿到可信结论须先满足前置：纯本地、单一 50 张相册、不接云、不释放空间**。
- **关键坑**：验收前**务必确认标签过滤已关**——`adb logcat -s MainViewModel | grep 标签筛选开始` 若有 `筛选=[N]` 输出，说明有标签在过滤，此时网格是过滤后的子集，与全量封面必然对不上（本次排查曾因此误判）。

---

### 3.8 缺陷验收：视频全屏后隐藏菜单（2026-11-15 修）

**背景**：视频点「切换全屏」进横屏沉浸后，原实现只藏了底部计数器，右上角「图片信息」圆钮与底部
「分享/标签」栏仍显示。现已改为：全屏时隐藏**全部菜单**（信息钮 + 底部分享/标签栏 + 底部计数器），
**保留**右下角「退出全屏」按钮（否则退不出）。退出全屏后全部恢复。

**前置数据**：相册里要有**视频**（造数据或自行导入）。进入视频页。

**AI 可自动判定的步骤**：
1. 点右下角 `切换全屏`（desc）→ 等横屏转过来。
2. `adb shell uiautomator dump` 后检索 dump 里的这三个节点是否消失（`visible="false"` 或整节点不在树里）：
   `btn_info`（desc「图片信息」）、`viewer_bottom_bar`（含「分享」）、`image_counter`（形如 `1/N`）。
3. 再点 `切换全屏`（此时图标为「退出全屏」）退出 → 重新 dump。

**期望值（确切）**：
- 全屏态：`btn_info` / `viewer_bottom_bar` / `image_counter` **均不可见**；`fullscreen_button`（desc `切换全屏`）**仍可见**。
- 退出态：上述三项**全部恢复可见**。

**注意**：若进入视频页时信息面板是开着的，点全屏会**自动收起**面板（避免面板浮在全屏视频上）。

**实测基线（2026-11-15，debug 0.7.1/code46）**：推 `Downloads/*.mp4` 到 `DCIM/Camera/` + `MEDIA_SCANNER_SCAN_FILE` 广播即入媒体库（设备无 ffmpeg，用现成 mp4，不必 screenrecord）。全屏态三节点**全部不在 uiautomator 树里**、`fullscreen_button` 仍在（bounds 已转置横屏）；退出态三项**全部恢复**。**PASS**。

---

### 3.8.1 缺陷验收：「所有」拼图封面与视频/云图兼容（2026-11-15 修）

**背景**：两个真机缺陷，都是"渲染层静默失败"——不崩不报错，只有人眼能看出。
1. **云图被跳过**：首页「所有」卡片的 2×2 拼图封面，取图时**不含云图**（只吃本地三表），
   而点进「所有」后的网格**含云图**。纯云/云图多的用户封面永远出不来云照片。
   现已让封面与网格**共用** `AllAlbumCover.mergeCandidates`（本地三表 + 云图，按名隐藏同名云占位）。
2. **视频格显示空气（透明空块）**：拼图/网格里选到视频时，用了只认图片的加载器或
   `MediaMetadataRetriever` 去解 `yumocloud://` 合成 uri，必失败 → 透明空块。
   现按 `MediaThumbPolicy` 三态分派：云图/云视频走 Coil 的 Graph 缩略图、本地视频抽首帧、
   本地图直接解码；拼图格底层铺 `MediaPlaceholder`，失败也不再透明。

**前置数据**：
- 云端要**有图**（登录态 + 云端 album 目录非空）。要验"云视频格"，需云端相册里放一个视频文件。
- 造云端视频：把任意 `.mp4` 拷到 PC 镜像目录
  `REDACTED_USER\OneDrive\YuMoBox_Debug\album\<相册名>\`，等 OneDrive 上传完成
  （属性变 ReparsePoint 表示已转云端），再重启 App 拉到清单。**用完删除**（别留在云端）。
- 本地要有**视频**（`DCIM/Camera/*.mp4`，见 §3.8）。

**AI 可自动判定的步骤（封面含云图）**：
1. `adb logcat -c`；重启 App 回首页 → `adb logcat -d -s AllAlbumCover | tail -1`。
2. 读日志 `cover=[...]` 的 4 个名字，与云清单
   `/sdcard/YuMoBox_Debug/config/media_sync_state.json` 里的云端文件名对照。

**期望值（确切）**：云图文件名**能出现在封面候选里**（当云图修改时间足够新时会进前 4）；
不再出现"云端只有图、封面全是本地"的固定现象。纯云端环境下封面应全是云图。

**AI 可自动判定的步骤（云视频格出图）**：
1. 云清单里确认视频存在：`grep -c '"isVideo":true' media_sync_state.json` ≥ 1。
2. 进该云相册，`uiautomator dump` 找 `content-desc="<视频名>.mp4"` 节点。
3. 截图看该格是**真实画面**而非"灰底 + 红色视频图标"。

**期望值（确切）**：云视频格 `content-desc` 在树里，截图为真实首帧/海报。
`adb logcat -d | grep -c "could not access yumocloud"` = **0**（旧路径失败不应再出现）。

**实测基线（2026-11-15，emulator-5554，debug 包，已登录云）**：
- 造一个云端视频 `cloudvid_probe.mp4`（OneDrive 镜像目录 → 上传 → 探针 `listAlbum` 确认
  `album=DebugAlbum_50_1794402949 files=51 first=cloudvid_probe.mp4`），App 清单出现 `"isVideo":true` ×1。
- **修复后**：进该云相册，第一格（bounds `[0,338][262,600]`，`content-desc="cloudvid_probe.mp4"`）
  显示 testvid 真实画面 + 云角标；`grep -c "could not access yumocloud"` = 0。**PASS**。
- **对照（临时关掉修复分支 `if (false && ...)` 重装）**：同一格变成**灰底 + 红色视频图标**空白，
  日志明确报 `IllegalArgumentException: could not access yumocloud://...sac7f5...`
  `获取视频缩略图失败`，`MediaMetadataRetriever.setDataSource` 失败栈。→ 证明修复前的空白就是这条路径。
- 云图封面：`cover=[testvid.mp4, DebugAlbum_50_..._0.jpg, ...]`（该环境本地图修改时间新于云图，
  云图排在后面属正常；云图渲染已在网格中验证——xp 相册纯云图格正常显示）。
  **要验"云图进封面前 4"须造云图时间更新的环境**（纯云端相册最直接）。

**注意**：
- `AllAlbumCover` / 云缩略图日志仅 **debug 包**有。
- 云图需**联网 + 登录**；离线或未登录时云缩略图拉不到，属预期（非缺陷）。
- 本次遇到的 Graph `406 NotAcceptable`（`ImageProcessingFailure`）是云端对个别图片缩略图的
  服务端限制，与本缺陷无关，不要误判成代码问题。

---

### 3.8.2 缺陷验收：详情页时间跟随排序 / 虚拟相册封面 / 删除后重现 / 角标残留（2026-11-17 修）

四个关联缺陷，判定锚点都是可 grep 的文本或节点，AI 可自动跑。

**① 详情页时间行跟随相册排序**
- 修复前：信息面板「时间」行写死显示拍摄时间，与相册排序口径不一致。
- 锚点：进某相册 → 顶栏「排序」设为「按修改时间」→ 点任一图进大图 → 点右上「图片信息」圆钮 →
  面板时间行的**标签**显示「修改时间」（值=该文件 mtime）。改成「按拍摄时间」后标签变「拍摄时间」。
- `uiautomator dump` 检索 `text="修改时间"` / `text="拍摄时间"` 即可判定。
- 注意：时间行三种标签文案在 `strings.xml`（`label_time_capture/modify/create`）。

**② "视频"等虚拟相册封面**
- 修复前：视频卡走只认图片的加载器，抽帧失败退回视频 uri → 解不出 → 黑屏。
- 锚点：首页「视频」卡封面节点 `content-desc="testvid.mp4"`（= 走 MediaThumb，带 image.name），
  截图为真实画面。修复前该卡走 PixelArtAsyncImage，无此 desc。

**③ 删除后图片重现**
- 修复前：删除倒计时结束后只重扫本地，云端清单未清，下轮同步把图拉回。
- 锚点：进相册删一张 → 等倒计时结束（**debug 包 30 秒** / release 4 秒，见 `NoticeDurations`）→
  `uiautomator dump` 中该文件名出现次数应为 **0**；`/sdcard/YuMoBox_Debug/config/media_sync_state.json`
  的 `deletedMedia` 出现 `"相册名/文件名"` 墓碑；`adb logcat -s MediaCloudActions` 有「删除：云端 … 删了 N 个」。
- 关键：墓碑是「绝不回拉」的证据（ADR 0045），删的是纯云图也适用（`_x.jpg` 云端删、本机无文件）。

**④ 多选角标残留**
- 修复前：选中集合存在顶层 ViewModel 单例，退后台/离开相册不清，回来角标还在。
- 锚点：相册里长按选图（出现 `content-desc="已选择"`）→ 按 Home 回桌面（或返回首页）→ 再进该相册 →
  `dump` 中 `content-desc="已选择"` 数量应为 **0**、`selected="true"` 节点数为 **0**。
- 实现：`RefreshManager.refreshSelectionMode()` 改无条件清空；`MainActivity.onStop` 调
  `clearTransientViewStateForLeave()`；网格勾渲染加 `isSelectionMode` 门（兜底）。

**⑤ 编辑标签后保留多选**
- 修复前：底栏「标签」加/改标签确认后退出多选、清选中。
- 锚点：相册长按选 1 张 → 底栏「标签」→ 选标签 → 点「确定」→ `dump` 仍为 `已选择 1 项`、
  `content-desc="已选择"` 仍在（多选与选中项都保留）。

**实测（2026-11-17，emulator-5554，debug 包）**：①②③④⑤ 全 PASS，证据见 `docs/debug_shots/`（gitignore）。
未见回归。

**⑥ 搜索联想（emoji 拼音）** —— 输入 `xingxing`/`xx` 命中 ⭐ 类标签：
- ⚠️ `adb shell input text` 打不出 emoji（Android 12+ 抛 `NullPointerException: length of null array`）。
  实机验法：先用文件注入一个名字含 ⭐ 的标签（`/sdcard/YuMoBox_Debug/tags/tag_<id>.json`，
  `name` 填 `⭐`；**注意 `migrationStatus` 必须是 `COMPLETED` 等枚举值，写 `DONE` 会让 App 启动即崩**），
  再在标签抽屉搜索框输 ASCII `xingxing` / `xx` → `uiautomator dump` 里出现 `text="⭐"` 即通过。
- 本机实测：`xingxing` 与 `xx` 均过滤出 ⭐ 标签（`text="⭐"`）。修复前两者都搜不到。

**⑦ 云相册封面按排序（6a）** —— 排序=修改时间时封面==最新修改那张：
- 取纯云相册（如 `DebugAlbum_50_1794394023`，38 张 CLOUD_ONLY）。进相册看网格首张文件名（dump
  `content-desc`），回首页看卡片封面缩略图上的数字/图案，二者应同图。
- 本机实测：按修改时间倒序首张 = `DebugAlbum_50_1794394023_3.jpg`（其生效修改时间最大），
  卡片封面显示「3」→ **封面 == 网格首张**。改成按名称后网格首张变 `_49`（云端冷相册封面需重进刷新）。

**⑧ 标签虚拟相册封面按排序（6b）** —— 封面==列表第一张、且随排序变：
- 标签封面卡只出现在**子标签相册页**（父标签有子标签时才出卡，`SubTagAlbumCard`）。
  验法：造一个含 3 张本地图的标签挂成某父标签的**子标签**（写 tag json 的 `referencedTags` /
  `parentReferences`，字段 `childTagId` / `parentTagId`），进父标签 ⊞ 子标签相册页看卡封面，
  进该卡网格看首张，二者应同图；再切换卡网格排序（如按大小 升↔降），卡封面应随之变。
- 本机实测：封面卡「41」↔ 改按大小降序后「43」，均 == 对应排序下网格首张。**封面随排序、且等于第一张**。

> 环境坑：模拟器混合库里标签命中的多为私密图/未下载云图，标签网格常"暂无图片"；要验封面必须用
> **真实本地图**造标签（不能只写假 uri 的 tag json——App 靠 MediaStore 地址匹配，假 uri 渲染不出）。


---

### 3.9 给其他 agent 的启动真机调试提示词（可直接复制）

```
你是 YuMoBox 的真机调试 agent。本轮只做**实机验证**，不改业务代码。
先读 docs/debug_md/INDEX.md 与 docs/debug_md/common_debug.md 摸清环境，再读 media_debug.md §3.7/§3.8。

环境：
- 仓库工作目录见你被启动时的 cwd（worktree）；不要在别的目录乱跑。
- JDK 21；跑测试用 `CI=1 ./run-tests.bat`（无头，勿漏 CI=1，否则会卡在 pause）。
- 设备：`adb devices` 确认已连（模拟器或真机）。截图存 docs/debug_shots/（已 gitignore）。

要验收的两个缺陷（判定口径见 media_debug.md §3.7 / §3.8）：
1) 首页「所有」拼图封面顺序 == 进「所有」相册后网格首屏顺序。
   自动化锚点：debug 包日志 `adb logcat -s AllAlbumCover` 打印 `cover=[...]`；与网格前 4 张比对。
2) 视频点「切换全屏」后：信息钮 / 底部分享标签栏 / 底部计数器均不可见，右下角「退出全屏」仍可见；
   退出全屏后全部恢复。判定用 uiautomator dump 检索节点可见性。

产出：
- 逐条给 PASS/FAIL + 证据（日志原文 / dump 片段 / 截图路径）。
- 若 FAIL，给出最小复现步骤与观察到的实际值，不要顺手改代码。
- 真机若为 release 包，注意调试日志不存在（§3.7 的 logcat 锚点仅 debug 包可用），需装 debug 包复验。
```

