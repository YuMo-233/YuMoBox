# 无人调试通用 SOP（跨模块） · 无人调试手册

> 模块范围：不归属单一业务的全局调试方法 —— 环境准备、MCP→adb 映射、观察闭环、卡住判定、通用坑、黑名单。
> 基线：debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 实机核实 2026-11-09。
> 各业务模块的专属路径见对应 `*_debug.md`。

---

## 1. 界面入口与锚点元素

本模块是**跨模块调试方法**，没有独立业务界面。它的“入口”是 adb 命令，“锚点”是每次 dump 的三元组。

### 1.1 全局前提（决定怎么做自动化）

| 事实 | 后果 |
|---|---|
| 纯 Compose，单 Activity + 自研状态机，无 Navigation/NavGraph/deep link | 没有「路由字符串」可跳，跳屏只能点 UI 或对 3 个 XML Activity 用 `am start` |
| 全仓 0 处 `testTag`、0 处 `testTagsAsResourceId` | 不能用 `By.res`/testTag 定位 Compose 节点 |
| Compose 语义会进 `uiautomator dump`（`text`/`content-desc`，`resource-id` 恒空） | 定位：**优先 content-desc，其次唯一中文文本**，取 `bounds` 中心点 |
| 只有 PhotoViewer/WatermarkPreview/ImagePicker 有真 `R.id.*` | 那几屏可用 resource-id |
| 无登录门禁/onboarding/splash | 绝大多数界面无需登录态 |
| `MANAGE_EXTERNAL_STORAGE` 缺失时 MainActivity 每次 RESUMED 跳系统设置页 | **必须 appops 静默授权** |
| appops 不跨模拟器重启持久 | 每次重启重跑 §3.1 |
| debug 包名带 `.debug`，Activity canonical name 不带 | `am start -n <pkg>/com.example.yumoflatimagemanager.MainActivity` |

### 1.2 锚点取法
- dump 命令：`adb shell uiautomator dump /sdcard/ui.xml && adb shell cat /sdcard/ui.xml`
- 每个节点取 `text=` / `content-desc=` / `bounds=` 三元组，点击用 bounds 中心点。
- debug 底部状态条是全局上下文锚点：`页面 | 选中N | 相册M | 覆盖层`。

---

## 2. 相关测试框架 / Gradle task / 已有用例路径

本模块本身不含用例，测试框架全景见 `test_framework_debug.md`。与本 SOP 直接相关的最小命令：

| 用途 | 命令 |
|---|---|
| 无头跑全量单测 | `CI=1 ./run-tests.bat` |
| 只跑某类 | `./gradlew :app:testDebugUnitTest --tests "*Tag*"` |
| 只编译测试查语法 | `./gradlew :app:compileDebugUnitTestKotlin` |
| 报告位置 | `app/build/reports/tests/testDebugUnitTest/index.html` |
| 测试源码根 | `app/src/test/java/com/example/yumoflatimagemanager/` |

---

## 3. 无人调试 SOP

### 3.1 环境准备（最小可跑集）

```bash
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'
ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
PKG=com.example.yumoflatimagemanager.debug
ACT=com.example.yumoflatimagemanager.MainActivity

$ADB wait-for-device
for i in $(seq 1 30); do
  [ "$($ADB shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break
  sleep 5
done
$ADB install -r app/build/outputs/apk/debug/app-debug.apk
$ADB shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow     # 必须
for p in READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_VISUAL_USER_SELECTED; do
  $ADB shell pm grant $PKG android.permission.$p
done
$ADB shell appops get $PKG MANAGE_EXTERNAL_STORAGE            # 校验期望 allow
$ADB shell settings put system accelerometer_rotation 0      # 锁竖屏
$ADB shell settings put system user_rotation 0
$ADB shell cmd uimode night no                               # 浅色
$ADB shell settings put global window_animation_scale 0
$ADB shell settings put global transition_animation_scale 0
$ADB shell settings put global animator_duration_scale 0
$ADB shell am force-stop $PKG
$ADB shell am start -W -n $PKG/$ACT
```

- 模拟器**必须用 `-gpu swiftshader_indirect`**（`REDACTED_SHORTCUT`）。默认 GPU 模式会自行退出，连带丢 appops 与 /sdcard 数据。
- 造数据（debug 内置）：首页 FAB desc「生成测试相册」→ 选 `50 张` → 等 8–12s。清理：`$ADB shell rm -rf /sdcard/Pictures/DebugAlbum_*` + 重启 app。

### 3.2 MCP 语义工具 → adb 等价命令

| MCP 动作 | adb 命令 |
|---|---|
| screenshot | `adb exec-out screencap -p > shot.png`（**别用 PowerShell `>`，会损坏 PNG**） |
| describe_ui / dump_ui | `adb shell uiautomator dump /sdcard/ui.xml && adb shell cat /sdcard/ui.xml` |
| get_app_state | `adb shell dumpsys window \| grep mCurrentFocus`（+ `dumpsys activity activities \| grep -m1 mResumedActivity`） |
| logcat | `adb logcat -d -t 200`；崩溃 `\| grep -E "FATAL\|ANR in"` |
| list_elements_on_screen | 解析 dump：取 `text=` / `content-desc=` / `bounds=` 三元组 |
| click | `adb shell input tap X Y`（X,Y = bounds 中心点） |
| swipe | `adb shell input swipe X1 Y1 X2 Y2 300` |
| launch_app | `adb shell am start -W -n $PKG/com.example.yumoflatimagemanager.MainActivity` |
| terminate_app | `adb shell am force-stop $PKG` |
| press_key | `adb shell input keyevent <KEYCODE>`（BACK=4, ENTER=66, HOME=3） |
| type_text | `adb shell input text "abc"`（中文有坑，见 §3.4） |

### 3.3 观察-操作-再观察闭环（不可跳步）

```
dump → 选一个带 content-desc 的节点 → 取 bounds 中心点 → tap
     → 重新 dump → 断言：预期唯一文本/desc 出现（或旧锚点消失）
     → 成功才进下一步；失败先看 logcat
```
硬规则：
1. **每次 tap 后必须重新 dump**；异步（相册扫描/水印生成/Room 查询）建议 `sleep 1~3`。
2. 点击目标用 **dump 的 bounds 中心点**，不要目测截图。
3. 文本匹配用**精确相等**：`排序` 既是顶栏 desc 又是菜单标题；`更多` 顶栏和底栏都有。同时看 bounds 区分区域。
4. 页面真变了 = 旧屏唯一锚点消失 **且** 新屏唯一锚点出现。

### 3.4 输入类坑（实测踩过）
- **拼音劫持**：`input text "demodir"` 会进 Gboard 拼音组合区，未提交时 EditText 为空 → 直接点「确定」得空名/`n`。可靠：`input text` 后补 **`input keyevent 66`** 提交，再点「确定」。备选：长按空格切 Alphabet/QWERTY，或只用 ASCII。
- **软键盘遮挡**：对话框底部按钮被顶上去 → 先 `input keyevent 4` 收键盘再 dump 取坐标。
- **dump 可能 stale**：连续三次字节级一致要怀疑，用 `exec-out screencap` 看真实画面裁决。

### 3.5 卡住判定（命中任一 → 暂停报告，不要硬试）

1. 连续 2 次 dump 完全一致（排除时间/坐标），且点击无效果。
2. ANR/Crash：`adb logcat -d | grep -E "FATAL EXCEPTION|ANR in|Force finishing"`。
3. 被弹回登录页/系统设置页/桌面（权限或环境被重置）→ 回 §3.1 重授权。
4. 当前 Activity 不是目标：`dumpsys window | grep mCurrentFocus`。

### 3.6 debug 版观测红利（善用）
| 设施 | 用法 |
|---|---|
| 底部状态条 | 读 `页面 \| 选中N \| 相册M \| 覆盖层` 判当前上下文 |
| 触摸坐标红圈 | 截图核对落点 |
| 快滚胶囊 | 详情页右侧 desc `快滚胶囊`，拖它滚长列表 |
| 测试相册生成器 | 首页 FAB `AI` 一键造数据 |
| Snackbar 常驻 | 删除/标签操作后不自动消失，方便读文案 |
| 动画 0ms | 截图总是最终态 |

### 3.7 黑名单动作（绝对不要点）
- 任何**删除**确认按钮：`确认删除`→`删除`、左滑标签 `删除`、`清空全部`。
- `确认覆盖`（不可撤销改原图）。
- 系统权限弹窗「允许」、账号登录/注销/支付。
- 抽屉右上角 desc `重置标签状态`（**直接执行不弹框**）。
- 没有 content-desc 又不是唯一文本的图标（宁可换路，别猜坐标）。

### 3.8 什么时候该写测试、什么时候该手动
| 现象 | 优先手段 |
|---|---|
| 纯函数算错（排序/筛选/拼音/JSON） | 纯 JVM 单测 |
| Room 迁移、文件持久化 | Robolectric |
| 单个对话框/小部件交互与状态 | Compose Test + Robolectric |
| 跨屏流程（列表→详情→多选→移动） | 手动无人调试（§3.3） |
| 涉及真实 MediaStore/权限/系统弹窗 | 手动无人调试 |
| 视觉回归 | Roborazzi（限内容确定的叶子组件） |

> 测试入口与框架见 `test_framework_debug.md`。

---

## 4. 冷启动冒烟脚本（可直接跑）

```bash
#!/usr/bin/env bash
set -u
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'
ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
PKG=com.example.yumoflatimagemanager.debug
ACT=com.example.yumoflatimagemanager.MainActivity

$ADB wait-for-device
for i in $(seq 1 30); do
  [ "$($ADB shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break
  sleep 5
done

$ADB install -r app/build/outputs/apk/debug/app-debug.apk
$ADB shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow
for p in READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_VISUAL_USER_SELECTED; do
  $ADB shell pm grant $PKG android.permission.$p
done
$ADB shell settings put system accelerometer_rotation 0
$ADB shell settings put system user_rotation 0
$ADB shell cmd uimode night no

$ADB shell am force-stop $PKG
$ADB shell am start -W -n $PKG/$ACT
sleep 6

$ADB shell uiautomator dump /sdcard/ui.xml >/dev/null
$ADB shell cat /sdcard/ui.xml | grep -o 'YuMoBox' | head -1 \
  && echo "✅ 首页已就绪" || echo "❌ 未到首页，检查权限/崩溃日志"
```

## 5. 证据基线

> 本手册事实的采样基线。**版本升级后需重采**。

| 项 | 值 |
|---|---|
| APK | `app/build/outputs/apk/debug/app-debug.apk` |
| versionCode / versionName | 探索时的设备/APK：**44 / 0.6.4**；源码 `AndroidManifest.xml` 已升到 **45 / 0.6.5** |
| applicationId | `com.example.yumoflatimagemanager.debug`（release 无后缀） |
| namespace | `com.example.yumoflatimagemanager` |
| compileSdk / minSdk / targetSdk | 36 / 26 / 36 |
| AVD | `YuMoBox`，`system-images/android-34/google_apis/x86_64`，1080×2340 @440dpi |
| 探索日期 | 2026-11-09 |
| 数据 | 1 个测试相册 `DebugAlbum_50_<ts>`（50 张）；2 个标签 `taga`(根)+`childA`(引用) |

> ⚠️ **版本漂移**：源码已是 0.6.5/45，本手册锚点采样自 0.6.4/44 的实机 dump。锚点/坐标若与新版不符，以新版实机 dump 为准。

> 截图：历史探索的 45 张截图已丢失（`docs/debug_shots/` 目录未入 git 且内容被清空）。锚点事实以**实机 dump 为准**，不依赖截图；如需视觉证据请按 §3.3 重新拍摄。
