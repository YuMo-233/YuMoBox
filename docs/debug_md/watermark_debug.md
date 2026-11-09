# 水印 · 无人调试手册

> 模块范围：选择水印预设、创建/编辑水印预设、WatermarkPreviewActivity 位置调整、选择保存方式、确认覆盖、处理中进度、完成提示。
> 基线：debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 源码核实 2026-11-09。
> 图片选择器 ImagePicker 属媒体模块（见 `media_debug.md`），本文件只提其入口。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单
| 界面 | 类文件 | 入口 | exported |
|---|---|---|---|
| 选择水印预设 | `ui/components/WatermarkPresetDialog.kt:20` | 详情多选 →「更多」→「添加水印」 | Compose |
| 创建/编辑水印预设 | `ui/components/WatermarkEditorDialog.kt:40` | 预设对话框「创建新预设」/「编辑」 | Compose |
| WatermarkPreviewActivity 位置调整 | `ui/components/WatermarkPreviewActivity.kt:29`（`start` :64） | 选中预设后跳转（`MainActivity.kt:857`） | false |
| 选择保存方式 | `ui/components/WatermarkSaveOptionDialog.kt:13` | WatermarkPreview「应用到所有选中图片」 | Compose |
| 确认覆盖 | `ui/components/WatermarkSaveOptionDialog.kt:22` | 保存方式选「覆盖原图」→「下一步」 | Compose |
| 处理中进度 | `ui/components/OperationProgressDialog.kt:22` | 批量水印（≥50 张才来得及截到）；不可点外关闭 | Compose |
| 图片选择器 | `ui/components/ImagePickerActivity.kt:32` | 编辑器「图片」类型 → desc「选择水印图片」 | false |

### 1.2 锚点
**选择水印预设**：`选择水印预设` `取消` `导入` `创建新预设`；预设行=名称+`文字: © 2025`；desc `分享水印包` `编辑` `删除`
**创建/编辑水印预设**：`创建水印预设`/`编辑水印预设` `预设名称` `水印类型` `文字` `图片` `水印文字` `加粗` `初始位置（锚点）` 九宫格 `左上…右下` `效果预览（示意底图）` `取消` `保存`；desc `水印效果预览`
**WatermarkPreviewActivity（XML，有 resource-id）**：文本 `调整水印位置` `同步` `1/N` `应用到所有选中图片`；resource-id `photo_view` `watermark_overlay` `sync_button` `prev_button` `image_counter` `next_button` `close_button` `confirm_button`
**选择保存方式**：`选择保存方式` `将为 N 张图片添加水印` `创建新文件` `覆盖原图` `取消` `下一步`
**确认覆盖**：`确认覆盖` `此操作不可撤销！`
**处理中进度**：`处理中…` `N / M` `取消`
**完成提示**：Snackbar `成功创建 N 张带水印的新图片`

### 1.3 关键事实（源码核实）
- WatermarkPreview `exported=false`（`AndroidManifest.xml:121-126`），只能点 UI 进。
- 比例口径见 ADR 0012（尺寸百分比/锚点）。
- 实现在 `feature/watermark/`（`WatermarkManager.kt`、`WatermarkOperations.kt`、`WatermarkStore.kt`）与 `media/WatermarkUtils.kt`。

---

## 2. 测试框架 / Gradle task / 已有用例

### 2.1 相关已有测试
| 测试类 | 用例数 | 层 | 测什么 |
|---|---|---|---|
| `data/local/WatermarkDaoTest.kt` | 7 | Robolectric + Room | 预设插入往返、百分比字段、排序、删除、`replaceAllPresets` 整体替换、Flow 重发射 |

### 2.2 缺口（界面级全无覆盖）
- 选择水印预设（#42）、创建/编辑预设（#43）、WatermarkPreview（#3）、选择保存方式（#44）、确认覆盖（#45）、处理中进度（#27）：**无 Compose/Espresso 测试**。
- `WatermarkManager`/`WatermarkOperations`：无单测。TODO。

### 2.3 命令
```bash
./gradlew :app:testDebugUnitTest --tests "*Watermark*"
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
首页 FAB desc「生成测试相册」→ 选 `50 张` → 等 8–12s（≥50 张才来得及看到处理中进度）。

### 3.3 观察-操作-再观察闭环
```
dump → 取节点 bounds 中心点 → tap → 重新 dump → 断言旧锚点消失 且 新锚点出现
```
- 水印生成异步，`sleep 1~3`；进度对话框不可点外关闭。

### 3.4 本模块常用路径
| 目标 | 命令序列 |
|---|---|
| 选择水印预设 | 详情→`选择`→点图→`更多`→`添加水印` |
| 创建预设 | 预设对话框 → `创建新预设` → 填名称（空名「保存」不可用） |
| WatermarkPreview | 创建预设→填名称→`保存`→点新预设行（需选中≥1 张图） |
| 选择保存方式 | WatermarkPreview → `应用到所有选中图片` |
| 确认覆盖 | 保存方式选 `覆盖原图` → `下一步`（**不可撤销**） |

### 3.5 卡住判定
1. 连续 2 次 dump 一致且点击无效。
2. Crash/ANR：`$ADB logcat -d | grep -E "FATAL EXCEPTION|ANR in"`。
3. 停在 `处理中…` 不动 → 记录进度文本，暂停报告。

### 3.6 本模块专属坑
- **预设名称为空时「保存」不可用** → 输入用 ASCII（如 `wmtestd`）并 `keyevent 66` 提交（拼音坑）。
- **需选中 ≥1 张图**才能进 WatermarkPreview。
- **确认覆盖不可撤销**（改原图）。

### 3.7 黑名单
- `确认覆盖` 的最终确认（不可撤销地改原图）——自动化不要点最后一个「确认覆盖」。
