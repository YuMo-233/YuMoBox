# 媒体浏览与图片操作 · 无人调试手册

> 模块范围：AlbumDetail 内的大图查看器 PhotoViewerActivity、图片信息面板、媒体移动/复制、图片时间更新、安全模式/私密相册（媒体侧）、ImagePickerActivity。
> 基线：debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 源码核实 2026-11-09。
> 相册列表/详情本身见 `albums_debug.md`；标签相关操作见 `tag_debug.md`；水印见 `watermark_debug.md`。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单
| 界面 | 类文件 | 入口 | exported |
|---|---|---|---|
| PhotoViewerActivity 大图/视频 | `ui/components/PhotoViewerActivity.kt:102` | 详情**非多选**点图片（`PhotoViewerActivity.start` :167） | false |
| 图片信息面板 | `res/layout/info_panel_layout.xml` | PhotoViewer 内 desc「图片信息」(`btn_info` :215) | — |
| 图片选择器 ImagePickerActivity | `ui/components/ImagePickerActivity.kt:32` | 水印编辑器 desc「选择水印图片」(`ImagePickerHelper.kt:74` → `WatermarkEditorDialog.kt:61`) | false |
| AlbumSelectionScreen 选择目标相册 | `ui/screens/AlbumSelectionScreen.kt:42` | 详情多选→「添加到」(zIndex 300) | Compose |
| MoveCopyDialog 移动/复制 | `ui/components/MoveCopyDialog.kt:29` | AlbumSelectionScreen 选相册后 | Compose |
| 更新图片时间对话框 | `ui/components/SelectionSecondaryBottomBar.kt:85` | 详情多选→「更多」→「设为当前时间」 | Compose |

### 1.2 锚点
**PhotoViewerActivity（XML，有真 resource-id）**
- desc：`图片信息`
- resource-id：`pager` `image_counter`（文本 `1/50`）`btn_info` `info_overlay` `info_panel_container` `info_panel`
- 信息面板内 id：`row_name/value_name` `row_time/value_time` `row_size/value_size` `row_path/value_path` `histogram_title`（如 `等效35mm胶片焦距`）
- 视频页：`player_view` `fullscreen_button`（desc `切换全屏`）`cancel_indicator`
- debug 缩放替身：右侧面板文本 `＋` `－` `1.0×…`（仅 debug，会污染截图）

**WatermarkPreview 见 watermark_debug；本模块不展开。**

**AlbumSelectionScreen**：desc `返回`；文本 `选择目标相册` `没有可选择的相册` `N 个项目`
**MoveCopyDialog**：`选择操作` `将 N 个项目添加到「X」` `移动` `复制` `取消`

**ImagePickerActivity**：文本 `主要相册` `我的相册` `所有`、`N 个项目`、3 列图片网格

**更新图片时间**：`更新图片时间` `将选中 N 张图片的修改时间…` `确定` `取消`

### 1.3 关键事实（源码核实）
- 三屏 `exported=false`（`AndroidManifest.xml:113-118/121-126/129-133`），**不能用 adb 直接拉起**，必须点 UI 进。
- PhotoViewer 图片列表走进程内静态 `pendingImageUris`(:159)，Intent 只传起始位置（防 TransactionTooLarge）。
- 媒体操作底层：`feature/mediaops/manager/DeleteOperations.kt:22`、`CopyMoveOperations.kt:35`、`feature/secure/manager/AlbumPrivacyManager.kt:34`、`media/MediaContentManager.kt:24`、`secure/SecureModeManager.kt:35`、`media/MediaManager.kt:23`、`feature/album/manager/AlbumLoadManager.kt:34`。

---

## 2. 测试框架 / Gradle task / 已有用例

### 2.1 相关已有测试
| 测试类 | 用例数 | 层 | 测什么 |
|---|---|---|---|
| `media/AlbumMembershipTest.kt` | 18 | 纯 JVM | 移动后归属（含私密/截图/标签虚拟相册） |
| `media/MediaManagerQueryTest.kt` | 10 | Robolectric | MediaStore 查询、私密文件夹扫描、排序 |
| `utils/MediaStoreCompatTest.kt` | 3 | Robolectric | Q+ 路径拼装、DATA 列优先 |

### 2.2 缺口（界面级全无覆盖）
- PhotoViewerActivity（#2）、WatermarkPreview（#3，见 watermark）、ImagePicker（#4）：**无 Espresso 测试**（依赖已声明但零使用）。
- 图片信息面板（#21）、AlbumSelectionScreen（#14）、MoveCopyDialog（#26）、更新图片时间（#41）：**无测试**。
- `DeleteOperations` / `CopyMoveOperations` / `AlbumPrivacyManager` / `SecureModeManager` / `MediaContentManager`：**零覆盖**（P0 缺口，写错会丢数据）。

### 2.3 命令
```bash
./gradlew :app:testDebugUnitTest --tests "*AlbumMembership*" --tests "*MediaManagerQuery*" --tests "*MediaStoreCompat*"
CI=1 ./run-tests.bat
```

---

## 3. 无人调试 SOP（仅本模块）

### 3.1 前置
```bash
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'
ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
PKG=com.example.yumoflatimagemanager.debug
$ADB shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow
for p in READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_VISUAL_USER_SELECTED; do
  $ADB shell pm grant $PKG android.permission.$p
done
$ADB shell settings put system accelerometer_rotation 0
$ADB shell cmd uimode night no
```

### 3.2 造数据
首页 FAB desc「生成测试相册」→ 选 `50 张` → 等 8–12s。

### 3.3 观察-操作-再观察闭环
```
dump → 取 desc/text/资源-id 节点 bounds 中心点 → tap → 重新 dump → 断言
```
- 每次 tap 后重新 dump，`sleep 1~3`（MediaStore 查询异步）。

### 3.4 本模块常用路径
| 目标 | 命令序列 |
|---|---|
| AlbumDetail | 首页点相册卡（y≈1291） |
| PhotoViewer | 详情**非多选**点图（首次弹系统「全屏模式」→ 点 `知道了`） |
| 图片信息面板 | PhotoViewer tap desc `图片信息` |
| 详情多选 | 详情 tap desc `选择` → 点图 |
| AlbumSelection | 详情多选 → `添加到` |
| MoveCopyDialog | AlbumSelection → 点相册 |
| 更新图片时间 | 详情多选 → `更多` → `设为当前时间` |
| ImagePicker | 详情多选→`更多`→`添加水印`→`创建新预设`→`图片`→`选择水印图片` |

### 3.5 卡住判定
1. 连续 2 次 dump 一致且点击无效。
2. Crash/ANR：`$ADB logcat -d | grep -E "FATAL EXCEPTION|ANR in"`。
3. 前台不是目标：`$ADB shell dumpsys window | grep mCurrentFocus`。
4. 回桌面/系统页 → 重授权。

### 3.6 本模块专属坑
- **首次进 PhotoViewer 弹系统「目前处于全屏模式」** → 先点 `知道了`（≈849,702），否则挡住「图片信息」。
- **详情多选需要图片真实存在**，空相册进不去。
- 大图左右滑用 `input swipe`，视频页有 `切换全屏` / `cancel_indicator`。

### 3.7 黑名单
- `删除`→`删除` 确认（丢数据）。
- 「设为私密」移动文件相关确认（`AlbumPrivacyManager` 会移动文件，写错会丢；自动化默认不点最终确认）。
