# 云同步 · 无人调试手册

> 模块范围：OneDrive 镜像上传（手动 `上传设置到云端`、自动同步 Worker、回前台补跑）、配额/状态展示。
> 基线：debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 源码核实 2026-11-09。
> 登录动作本身见 `login_debug.md`；本文件只管「同步」。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单
| 界面/组件 | 类文件 | 入口 |
|---|---|---|
| 云同步分区 | `ui/screens/SettingsScreen.kt:790-926`（`CloudSyncSection`） | 设置页第二分区 |
| `设置云端镜像` 标题+说明 | `SettingsScreen.kt:801` / `:807` | 设置页 |
| 自动同步开关 | `SettingsScreen.kt:820` / `Switch :830-837` | 设置页 |
| 手动上传按钮 | `SettingsScreen.kt:851`（`CloudUploader.start(force=false)`） | 点「上传设置到云端」 |
| 上传执行 | `sync/CloudUploader.kt`（`object` :36） | 按钮 / Worker |
| 自动同步 Worker | `sync/OneDriveSyncWorker.kt:25-71`（15 分钟周期 :50） | WorkManager |
| 回前台补跑 | `sync/CloudSyncForegroundTrigger.kt:22-51`（5 分钟节流 :25） | App 回前台 |

### 1.2 锚点（源码 + 实机 dump 核实）
- 标题：`设置云端镜像`
- 说明文本：`把本地标签、标签组、回收站、水印、核心配置上传到 OneDrive 的 YuMoBox/。本地始终是权威，云端只做镜像。`
- 开关：`自动同步`；说明 `约每 15 分钟自动上传一次，打开 App 时补跑。关闭后仍可手动上传。`
- 按钮：`上传设置到云端`
- 状态文案（源码 `SettingsScreen.kt`）：`准备中…`(:849) `上传中…`(:850) `正在连接 OneDrive…`(:866) `已自动同步…`(:895) `完成：本地 …`(:891) 超 4MB 提示(:902) 目录错误(:909)
- 实机 dump 确认（2026-11-09）：上述标题/说明/开关/按钮文案均出现。

### 1.3 关键事实（源码核实）
- `CloudUploader` 把本地 `YuMoBox/` 下 **tags、tag_groups、tags_recycle、watermarks、config 白名单**单向镜像到 OneDrive `YuMoBox/`；分批 + 断点续传；**不下载、不删除云端文件**。
- 目标清单 `sync/UploadTargets.kt`：`REMOTE_ROOT="YuMoBox"`(:34)、4MB 上限(:37)、5 个目标(:50-84)。
- **安全红线**：绝不递归整个 `YuMoBox/`（避免上传 `.<私密相册>/`）；config 仅白名单 `album.json/tag.json/theme.json/security.json`（`UploadTargets.kt:28-48,82`）。
- 上传路径 token 检查（非全局门禁）：
  - 手动：`CloudUploader.kt:140-145` 取不到 token → `Failed("请先登录 Microsoft 账户")`
  - 自动：`OneDriveSyncWorker.kt:31-34` 未登录静默 `Result.success()` 跳过
  - 回前台：`CloudSyncForegroundTrigger.kt:40-43` 未登录静默跳过且不占节流窗口
- 公开 API：`state: StateFlow<UploadState>`(:51)、`start(force,selfCheck)`(:95-101)、`runOnce(...)`(:112-136)、`shouldSkip`(:386-389)、`diffRemote`(:396-415)、`mergeSelfCheck`(:420-440)。

---

## 2. 测试框架 / Gradle task / 已有用例

### 2.1 相关已有测试
| 测试类 | 用例数 | 层 | 测什么 |
|---|---|---|---|
| `sync/CloudUploaderTest.kt` | 28 | 纯 JVM | `shouldSkip`(4)、`diffRemote`(6)、目标过滤(5)、`lookupRecord`(5)、`migrateLegacyRecord`(4) 等 |

> `CloudUploaderTest` 覆盖纯逻辑（跳过判定、差异比对、记录迁移），**不覆盖真实网络上传**（需 MSAL token + OneDrive）。

### 2.2 缺口
- 云同步分区界面（#8 的一部分）：无 Compose 测试。TODO。
- 真实端到端上传：需真实账号，**保留 TODO：依赖外部 OneDrive 与 MSAL，无法无人化**。

### 2.3 命令
```bash
./gradlew :app:testDebugUnitTest --tests "*CloudUploader*"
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

### 3.2 到达
1. 首页「更多」→「设置」→ 看到 `设置云端镜像` / `自动同步` / `上传设置到云端`

### 3.3 观察-操作-再观察闭环
```
dump → 取按钮 bounds 中心点 → tap → 轮询 dump 读状态文案 → 断言最终态
```
- 上传异步，状态会先 `准备中…`→`上传中…`→`正在连接 OneDrive…`→`完成：本地 …` 或错误提示；`sleep 2~5` 轮询。

### 3.4 受控边界
- **未登录态**：点「上传设置到云端」预期停在 `请先登录 Microsoft 账户`（不会真正上传）——这是最安全的自动化验证路径。
- **已登录态**：会真实向 OneDrive `YuMoBox/` 上传（只增不删，本地权威）。**属对外部系统写操作**，执行前需确认；自动化默认不触发。
- 自动同步开关：可安全切换（只取消/恢复 15 分钟周期任务，不即时上传）。

### 3.5 卡住判定
1. 连续 2 次 dump 一致且状态不变。
2. Crash：`$ADB logcat -d | grep -E "FATAL EXCEPTION|ANR in"`。
3. 长期停在 `正在连接 OneDrive…` → 网络/账号问题，暂停报告。

### 3.6 黑名单
- 已登录后点「上传设置到云端」触发真实外部写（默认不自动化）。
- 登录确认（见 `login_debug.md`）。
