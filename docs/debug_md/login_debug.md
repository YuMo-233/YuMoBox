# 登录注册与鉴权 · 无人调试手册

> 模块范围：MSAL Microsoft 账户登录/登出、账户卡片、静默取 token、头像缓存（仅鉴权相关）。
> 基线：debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 源码核实 2026-11-09。
> **本项目无注册、无应用级登录门禁。** 登录只用于 OneDrive 云同步，不阻断任何本地功能。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单

| 界面 | 类文件 | 入口 |
|---|---|---|
| Microsoft 账户分区 | `ui/screens/SettingsScreen.kt:473-782`（`MicrosoftAuthSection`） | 设置页顶部 |
| 登录动作 | `SettingsScreen.kt:617` 按钮「使用微软账户登录」→ `MsalAuthManager.signIn(activity)` | 点击按钮 |
| 已登录账户卡 | `SettingsScreen.kt:629-779`（配额进度条 `:749`、`登出` `/776`） | 登录成功后 |
| 头像缓存判定 | `auth`/`sync`：`AvatarCache.shouldCache`（`SettingsScreen.kt:565`） | 账户卡加载 |

### 1.2 锚点（源码 + 实机设置页 dump 核实）

- content-desc：`返回` `当前主题` `用户头像` `展开` `收起`
- 文本（未登录态）：`连接到Microsoft` `登录以访问您的Microsoft存储和账户功能` `使用微软账户登录`
- 文本（已登录态）：`Microsoft 存储`、配额进度、`登出`
- 实机 dump 确认（2026-11-09，未登录）：出现 `连接到Microsoft` / `使用微软账户登录` / `登录以访问您的Microsoft存储和账户功能`

> 注：头像 desc「用户头像」与「当前主题」「展开/收起」同属 Settings 页面，见 `settings_debug.md`（设置细节不在本文件展开）。

### 1.3 关键事实（源码核实）
- 登录走 `auth/MsalAuthManager.kt`：`object MsalAuthManager`(:19)，scopes `User.Read` + `Files.ReadWrite.All`(:27-30)，单账户模式(:56-88)，`signIn`:113、`signOut`:166、`getCurrentAccount`:187、`acquireTokenSilent`:210、`acquireTokenSilentSuspend`:101。
- **无应用级门禁**：`MainActivity` 无任何 MSAL 引用；启动与导航不检查登录态；除云同步外全部功能可用。
- 取 token 失败只影响**上传路径**（`CloudUploader.kt:140-145` 置 `Failed("请先登录 Microsoft 账户")`），不阻断页面。
- 头像缓存边界：`sync/AvatarCache.kt:13` `shouldCache(size) = size in 1..256*1024`。

---

## 2. 测试框架 / Gradle task / 已有用例

### 2.1 相关已有测试
| 测试类 | 用例数 | 层 | 测什么 |
|---|---|---|---|
| `sync/AvatarCacheTest.kt` | 3 | 纯 JVM | 头像大小 1..256KB 允许、超限/0 拒绝 |
| `data/PreferencesManagerTest.kt`（部分） | — | Robolectric | 账户缓存：显示名、头像 base64、配额缓存、清除账户缓存 |

### 2.2 缺口
- MSAL `signIn/signOut/acquireTokenSilent` 无单测（依赖真实网络 + MSAL SDK，单测成本高，建议以手动 SOP 覆盖）。
- Settings 账户分区界面零覆盖（见 `settings_debug.md`）。
- instrumentation 无真实用例（Mail 登录需真实账号，不宜自动化，**保留 TODO：需真实 Microsoft 账号，无法无人化**）。

### 2.3 命令
```bash
./gradlew :app:testDebugUnitTest --tests "*AvatarCache*" --tests "*PreferencesManager*"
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

### 3.2 到达账户分区
1. 首页 tap desc `更多` → tap 文本 `设置`
2. 断言：出现 `连接到Microsoft`（未登录）或 `Microsoft 存储`（已登录）
3. 未登录态断言：`使用微软账户登录` 存在。

### 3.3 观察-操作-再观察闭环
```
dump → 取节点 bounds 中心点 → tap → 重新 dump → 断言旧锚点消失 且 新锚点出现
```

### 3.4 登录 / 登出的受控边界
- **登录**会拉起 MSAL WebView/系统账户页，涉及真实账号与密码 → **黑名单，不自动化**。若要验证，只验证「点按钮后前台 Activity 变为登录 Activity」即可，不输入凭据。
- **登出**：tap `登出` 会清 token + `clearCloudAccountCache`，可断言回未登录卡片；属可逆（重新登录即可），但**会改动账户状态**，执行前确认。
- 无账号时：所有界面照常可达，可用「无登录态」跑遍除云同步外全部路径。

### 3.5 卡住判定
1. 连续 2 次 dump 一致且点击无效。
2. 登录页停留不动（网络/账号问题）→ 记录 `$ADB shell dumpsys window | grep mCurrentFocus`，暂停报告。
3. Crash：`$ADB logcat -d | grep -E "FATAL EXCEPTION|ANR in"`。

### 3.6 黑名单
- 输入账号/密码、点最终「登录」确认、支付/授权确认。
- 登出（会改账户状态，非数据丢失但需确认）。
