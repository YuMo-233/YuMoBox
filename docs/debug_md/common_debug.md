# 无人调试通用方法（跨模块） · 无人调试手册

> 模块范围：不属于单一业务的全局调试方法 —— 环境准备、MCP→adb 映射、观察闭环、卡住判定、通用坑、黑名单。
> 基线：探索采样自 debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 实机核实 2026-11-09。
> 测试入口与框架全景见 `test_framework_debug.md`；各业务模块专属路径见对应 `*_debug.md`。

---

## 1. 定位策略（决定自动化怎么写）

本模块没有独立业务界面：它的「入口」是 adb 命令，「锚点」是每次 dump 出的三元组。

### 1.1 全局前提

| 事实 | 后果 |
|---|---|
| 纯 Compose，单 Activity + 自研状态机，无 Navigation/NavGraph/deep link | 没有「路由字符串」可跳，跳屏只能点 UI，或对少数 XML Activity 用 `am start` |
| 全仓无 `testTag` / `testTagsAsResourceId` | 不能用 `By.res` / testTag 定位 Compose 节点 |
| Compose 语义会进 `uiautomator dump`（`text` / `content-desc`，`resource-id` 恒空） | 定位：**优先 content-desc，其次唯一中文文本**，取 `bounds` 中心点 |
| 只有 PhotoViewer / WatermarkPreview / ImagePicker 是 XML 屏、有真 `R.id.*` | 那几屏可直接用 resource-id 定位 |
| 无登录门禁 / onboarding / splash | 绝大多数界面无需登录态 |
| `MANAGE_EXTERNAL_STORAGE` 缺失时，MainActivity 每次 RESUMED 会跳系统设置页 | **必须 appops 静默授权**（见 §2.1） |
| appops 不跨模拟器重启持久 | 每次重启重跑 §2.1 |
| **重装/重启后授权晚于启动 → 首页停在「0 个项目」，且 app 不会自动重扫** | 授权必须**在 app 冷启动前**：`am force-stop` → `appops set` + `pm grant` → 再 `am start`。授权晚了要再 force-stop 重启一次（权限生效前的启动不会触发刷新）；见 §2.1 |
| debug 包名带 `.debug`，Activity canonical name 不带 | `am start -n <pkg>/com.example.yumoflatimagemanager.MainActivity` |

### 1.2 锚点取法
- dump：`adb shell uiautomator dump /sdcard/ui.xml && adb shell cat /sdcard/ui.xml`
- 每个节点取 `text=` / `content-desc=` / `bounds=` 三元组，点击用 bounds 中心点。
- **图标按钮点 `content-desc` 节点**：像"接入云端/下载/添加水印"这类底栏按钮是竖排"图标 + 文字标签"，
  dump 里图标节点带 `content-desc`、文字标签是另一个节点且在下方。
  > **2026-11-10 已修复应用缺陷**：`SelectionActionButton` 的点击语义原先只挂在 `IconButton`（仅图标），
  > 点文字不触发（真人手指也常落在字上）。已改为整块 `Column` 可点（`clickable` +
  > `semantics(mergeDescendants)`），实测文字节点 bounds 完全落于 `content-desc` 节点内。
  > 取 `content-desc` 节点中心点击即可（仍是稳妥做法）；**别按文字行去估坐标**。
- 各模块文档里的实测坐标（如 `≈980,1200`）是 0.6.4 采样值，可直接用**加快测试**；换版本或布局变了就按 dump 现取。
- debug 底部状态条是全局上下文锚点：`页面 | 选中N | 相册M | 覆盖层`。

---

## 2. 环境准备（所有模块共用）

### 2.1 最小可跑集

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
$ADB shell settings put global window_animation_scale 1
$ADB shell settings put global transition_animation_scale 1
$ADB shell settings put global animator_duration_scale 1
$ADB shell am force-stop $PKG
$ADB shell am start -W -n $PKG/$ACT
```

- **测性能必须用 GPU 加速，动画倍率必须为 1**，两条都是量具的一部分，不是可选优化：
  - GPU：AVD 里 `hw.gpu.enabled=yes` + `hw.gpu.mode=host`，并在宿主注册表
    `HKCU\Software\Microsoft\DirectX\UserGpuPreferences` 给 `emulator.exe`/`qemu*.exe` 设 `GpuPreference=2;`
    （不加这条会出现"模拟器自行退出/黑屏"）。验证：`dumpsys SurfaceFlinger` 里出现 `GLES: Google (NVIDIA …)`。
    **软件渲染（`-gpu swiftshader_indirect`，即旧快捷方式 `REDACTED_SHORTCUT`）下的帧时间读数会把
    纯绘制开销算成 25~32ms/帧，比 GPU 加速高数倍，拿它当"应用能达到的帧率"会得出完全错误的结论。**
    只有 GPU 起不来时才退回软渲染，且此时只能做功能验证，不能测帧率/启动耗时。
  - 动画倍率设 0 会让 `ValueAnimator` 时长压成 0，进度层淡出、转场这类指标会记下几毫秒的假值。
    Compose 的 `animate*` 由帧时钟驱动不受影响，所以"Compose 动画看着正常"不能证明倍率是对的。
- **测启动/帧率前必须重启模拟器**：连续运行数小时、做过几十轮压测后，同一份包的冷启动端到端会从 687ms 退化到 4145ms（6 倍），
  首帧 `am start -W` 从 503~802ms 变成 1756~2547ms。**代码没变，是模拟器变慢**——不要据此怀疑代码退化，也不要在老模拟器上测绝对数字。
  重启：`adb emu kill` → 等 8s → `rm -rf ~/.android/avd/YuMoBox.avd/multiinstance.lock ~/.android/avd/YuMoBox.avd/hardware-qemu.ini.lock`（后者是目录，必须 `-rf`）→ 再启动，约 30s 可用。
  跨批次、跨小时的绝对值不可比，只有同批次内交替 A/B 有意义（实测数据见 `docs/perf/perf-round-report.md` §2.8d）。
- **宿主负载是同等级变量**：模拟器刚重启也一样，宿主 `/proc/loadavg` 1 分钟值 5.11 时冷启动端到端中位 1173ms，降到 0.00 后同批立刻变 871ms。做启动/帧率对比前先看这个值，不为 0 就别下结论。
- 造数据（debug 内置）：首页 FAB desc「生成测试相册」→ 选 `50 张` → 等 8–12s。清理：`$ADB shell rm -rf /sdcard/Pictures/DebugAlbum_*` + 重启 app。
- **模拟断网/恢复：只用 wifi 开关** `$ADB shell svc wifi disable` / `enable`，**不要用飞行模式命令**（会丢默认路由、wifi 显示已连接却上不了网）。
- **连通性判据用 TCP 或 DNS，不要用 ping**：模拟器 slirp NAT 本就屏蔽 ICMP。`$ADB shell 'echo | nc -w 5 8.8.8.8 53'` 或 `$ADB shell ping -c1 graph.microsoft.com`（能解析出 IP 即 DNS 通）。
- **模拟器要访问外网（云端冒烟必读）**：模拟器 slirp NAT 常缺默认路由与 DNS 上游，表现为 `ping 10.0.2.2`（宿主）通、`ping 8.8.8.8` 全丢包。修法走宿主代理：
  1. 取宿主 HTTP 代理端口（本机 `env | grep -i _proxy` → `http://<宿主>:<代理端口>`；**注意别误用 REDACTED_PORT，那是 Web 控制台不是代理**）。
  2. `$ADB shell settings put global http_proxy 10.0.2.2:REDACTED_PORT`（`10.0.2.2` 是模拟器里的宿主别名）。
  3. 验证：`curl -x http://<宿主>:<代理端口> -o /dev/null -w '%{http_code}' https://graph.microsoft.com/v1.0/` 应回 200。
  4. 用完 `$ADB shell settings put global http_proxy :0` 清掉。
  - 判据看 App 日志 `MsalAuthManager: 静默获取令牌成功`（出现=网络+登录都通；`前台补跑跳过：未登录`=还不通）。
  - **别用 `adb root`**：root 后 `content query/delete` 会报 `UID 0 has no associated package`，媒体库命令全废，需 `adb unroot` 恢复。
  - 大相册接入（50 张）走代理上传可能极慢/疑似卡住（本项目实测 12 分钟无进度）；冒烟用小相册（1 个文件）更快。

---

## 3. MCP 语义工具 → adb 等价命令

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
| type_text | `adb shell input text "abc"`（中文有坑，见 §4.3） |

---

## 4. 观察-操作-再观察闭环（不可跳步）

```
dump → 选一个带 content-desc 的节点 → 取 bounds 中心点 → tap
     → 重新 dump → 断言：预期唯一文本/desc 出现（或旧锚点消失）
     → 成功才进下一步；失败先看 logcat
```

硬规则：
1. **每次 tap 后必须重新 dump**；异步（相册扫描 / 水印生成 / Room 查询）建议 `sleep 1~3`。
2. 点击目标用 **dump 的 bounds 中心点**，不要目测截图。
3. 文本匹配用**精确相等**：`排序` 既是顶栏 desc 又是菜单标题；`更多` 顶栏和底栏都有。同时看 bounds 区分区域。
4. 页面真变了 = 旧屏唯一锚点消失 **且** 新屏唯一锚点出现。

### 4.3 输入类坑（实测踩过）
- **拼音劫持**：`input text "demodir"` 会进 Gboard 拼音组合区，未提交时 EditText 为空 → 直接点「确定」得空名 / `n`。可靠：`input text` 后补 **`input keyevent 66`** 提交，再点「确定」。备选：长按空格切 Alphabet/QWERTY，或只用 ASCII。
- **软键盘遮挡**：对话框底部按钮被顶上去 → 先 `input keyevent 4` 收键盘，再 dump 取坐标。
- **dump 可能 stale**：连续三次字节级一致要怀疑，用 `exec-out screencap` 看真实画面裁决。

---

## 5. 卡住判定（命中任一 → 暂停报告，不要硬试）

1. 连续 2 次 dump 完全一致（排除时间/坐标），且点击无效果。
2. ANR/Crash：`adb logcat -d | grep -E "FATAL EXCEPTION|ANR in|Force finishing"`。
3. 被弹回登录页 / 系统设置页 / 桌面（权限或环境被重置）→ 回 §2.1 重授权。
4. 当前 Activity 不是目标：`dumpsys window | grep mCurrentFocus`。

---

## 6. debug 版观测红利（善用）

| 设施 | 用法 |
|---|---|
| 底部状态条 | 读 `页面 \| 选中N \| 相册M \| 覆盖层` 判当前上下文 |
| 触摸坐标红圈 | 截图核对落点 |
| 快滚胶囊 | 详情页右侧：debug 有 desc `快滚胶囊`；release 只有 `向上`/`向下`，需先开「滚动条常驻」。配方见 `scroll_thumb_debug.md` |
| 测试相册生成器 | 首页 FAB `AI` 一键造数据 |
| Snackbar 常驻 | 删除 / 标签操作后不自动消失，方便读文案 |
| 动画 0ms | 截图总是最终态 |

---

## 7. 黑名单动作（绝对不要点）

- 任何**删除**确认按钮：`确认删除`→`删除`、左滑标签 `删除`、`清空全部`。
- `确认覆盖`（不可撤销改原图）。
- 系统权限弹窗「允许」、账号登录 / 注销 / 支付。
- 抽屉右上角 desc `重置标签状态`（**直接执行不弹框**）。
- 没有 content-desc 又不是唯一文本的图标（宁可换路，别猜坐标）。

---

## 8. 什么时候写测试、什么时候手动

| 现象 | 优先手段 |
|---|---|
| 纯函数算错（排序 / 筛选 / 拼音 / JSON） | 纯 JVM 单测 |
| Room 迁移、文件持久化 | Robolectric |
| 单个对话框 / 小部件交互与状态 | Compose Test + Robolectric |
| 跨屏流程（列表→详情→多选→移动） | 手动无人调试（§4） |
| 涉及真实 MediaStore / 权限 / 系统弹窗 | 手动无人调试 |
| 视觉回归 | Roborazzi（限内容确定的叶子组件） |

> 测试入口与框架见 `test_framework_debug.md`。

---

## 9. 冷启动冒烟脚本（可直接跑）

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

---

## 9.5 反馈与状态（跨模块硬规则 + 可自动判定）

规则正文见项目 `CLAUDE.md`「反馈与状态」。AI 可自动判定口径（`$PKG=app/src/main/java/com/example/yumoflatimagemanager`）：

1. **只有一套提示条**（标签模块也含在内，曾残留 4 处 Material3 Snackbar）：
   ```bash
   rg -n 'SnackbarHostState|showSnackbar|SnackbarHost\(|SnackbarDuration' $PKG | wc -l   # 期望 0（仅 AppMessageBus.kt 注释可命中）
   rg -l 'AppNoticeBarHost' $PKG/ui/components/AppNoticeBar.kt $PKG/MainActivity.kt      # 仅声明+唯一渲染点
   ```
2. **不新增裸 Toast**：`rg -o 'Toast\.makeText' $PKG --glob '!**/AppMessageBus.kt' | wc -l` 应恒为 0（注释自命中豁免）。
3. **提示条存活时长 = 撤回窗口**：单一事实源 `ui/components/NoticeDurations.kt`（**debug 30s / release 4s**）。
   - 提示条与删除撤回（`DeleteOperations` 延迟真删、`TagCrudManager` 撤回消息）都读它；改一处两边同步变。
   - 无业务进度的提示画**倒计时白条**（还剩多久消失）；有业务进度（接入/下载）才画业务进度。
   - **不要**再写 `if (DebugEnv.isDebug) return` 短路自动消失——时长差异由 NoticeDurations 承担。
   - `AppNoticeBarHost` 根 `zIndex` 必须是 **2000f**（高于标签全屏页 300f / 相册编辑 1000f），否则标签页里的提示被盖住看不见。
4. **删除=两端都删，且都能撤回**：本地图与**纯云图**共用同一延迟窗口（`DeleteOperations.pendingDelete`）：窗口内点"撤回"→ 云端与本机文件都不动；窗口到期才提交。文案口径由 `DeleteOperations.deletedMessage` 统一（整批纯云图说"云图"，否则说"图片"）。
5. **云同步每个操作按钮都有反馈**：接入/继续接入/取消接入/删除云端备份/固定/取消固定/释放空间/立即同步，至少满足其一 —— 弹统一提示条，或按钮态切换。
   - 取消接入：点下**立即**"取消中…"+ 提示条；≤10 秒内回落"继续接入 X/Y"。
   - 设置页删除云端备份：确认后该项**立刻**"删除中…"+ 提示条，成功后当场消失（无需重启）。
6. **标签文件读写要容错并发删除**：`TagFileManager` 的 `listFiles` 快照与 `FileInputStream` 打开之间有 TOCTOU 窗口，删标签协程会与 `_tagChanges` 触发的重列撞上 → 打开失败必须跳过（当该标签不存在），**不得让 FileNotFoundException 冒泡击穿协程导致闪退**。

## 10. 环境基线

> 本手册事实的采样基线。**版本升级后需重采**。

| 项 | 值 |
|---|---|
| APK | `app/build/outputs/apk/debug/app-debug.apk` |
| 探索时的设备/APK | versionCode / versionName **44 / 0.6.4**（源码 `AndroidManifest.xml` 已升到 45 / 0.6.5） |
| AVD | `YuMoBox`，`system-images/android-34/google_apis/x86_64`，1080×2340 @440dpi |
| 探索日期 | 2026-11-09 |
| 数据 | 1 个测试相册 `DebugAlbum_50_<ts>`（50 张）；2 个标签 `taga`(根) + `childA`(引用) |

> ⚠️ **版本漂移**：源码已是 0.6.5/45，本手册锚点采样自 0.6.4/44 实机 dump。锚点/坐标若与新版不符，以新版实机 dump 为准。

> 截图：历史探索的 45 张截图已丢失（`docs/debug_shots/` 未入 git 且内容被清空）。锚点事实以**实机 dump 为准**，不依赖截图；如需视觉证据请按 §4 重新拍摄。
