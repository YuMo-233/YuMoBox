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
