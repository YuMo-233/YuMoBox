# 分类相册编辑 · 无人调试手册

> 模块范围：AlbumEdit 分类相册编辑页、放弃更改确认。
> 基线：debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 源码核实 2026-11-09。
> 相册首页/详情见 `albums_debug.md`，本文件只讲「分类相册编辑」。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单
| 界面 | 类文件 | 入口 |
|---|---|---|
| AlbumEdit 分类相册编辑 | `ui/screens/AlbumEditScreen.kt:37` | 首页点「分类相册」卡（≈668,631）→ `navigateToAlbumEdit()`；或多选分类相册→「编辑相册」 |
| 放弃更改？对话框 | `ui/screens/AlbumEditScreen.kt:150` | AlbumEdit 有改动时点返回 |

### 1.2 锚点
**AlbumEdit**
- desc：`返回` `已选中`
- 文本：`编辑分类相册` `保存` `没有可选择的相册`；卡片文本 `所有` `视频` `N 张`
- 已有默认选择，直接点返回会弹「放弃更改」。

**放弃更改**
- `放弃更改？` `已修改的选项将被丢弃。` `继续编辑` `放弃`

### 1.3 关键事实
- **分类相册为空时点「分类相册」卡会进 AlbumEdit**（`SelectionActionsImpl` 预期行为，别误判为 bug）。
- AlbumEdit 的保存会写 `ConfigManager` 的 album 配置（分类相册归属）。

---

## 2. 测试框架 / Gradle task / 已有用例

### 2.1 相关已有测试
- 数据层：`feature/album/manager/AlbumLoadManagerTest.kt`(5)、`ConfigManagerTest.kt`(10) 间接覆盖分类配置读写。

### 2.2 缺口
AlbumEdit（#10）、放弃更改（#40）：**界面零覆盖**。TODO。

### 2.3 命令
```bash
./gradlew :app:testDebugUnitTest --tests "*AlbumLoadManager*" --tests "*ConfigManager*"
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
```

### 3.2 到达与断言
1. 首页 tap「分类相册」卡（≈668,631）
2. 断言出现 `编辑分类相册` / `保存` / `N 张`
3. 改一个选择 → tap desc `返回` → 断言 `放弃更改？` 出现
4. `继续编辑` 留在页内；`放弃` 回首页

### 3.3 卡住判定
1. 连续 2 次 dump 一致且点击无效。
2. Crash：`$ADB logcat -d | grep -E "FATAL EXCEPTION|ANR in"`。

### 3.4 黑名单
- 无删除；但 `保存` 会改分类相册配置，验证后建议恢复或不保存（用「放弃」退出）。
