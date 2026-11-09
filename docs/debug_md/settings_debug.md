# 设置 · 无人调试手册

> 模块范围：Settings 设置页全部开关与分区（账户区标题除外，登录细节见 `login_debug.md`；云同步开关与上传按钮细节见 `cloud_sync_debug.md`，本文件只列界面锚点）。
> 基线：debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 实机 dump 核实 2026-11-09。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单
| 界面 | 类文件 | 入口 |
|---|---|---|
| Settings 设置 | `ui/screens/SettingsScreen.kt:62`（标题 `:82`、返回 `:75-77`） | 首页「更多」→ 文本「设置」 |
| 分区顺序 | `:97` `MicrosoftAuthSection` → `:99` `CloudSyncSection` → `:101` `ThemeSection` → `:103` `RandomSortConfigSection` → `:105` `PixelArtConfigSection` → `:107` `DeletionTtlSection` | — |

### 1.2 锚点（源码 + 实机 dump 核实，2026-11-09）
- desc：`返回` `当前主题` `用户头像` `展开` `收起`
- 分区文本：
  - 账户区：`连接到Microsoft` `使用微软账户登录` / 已登录 `Microsoft 存储` `登出`
  - 云同步区：`设置云端镜像` `自动同步` `上传设置到云端`（细节见 cloud_sync）
  - 外观主题：`外观主题`；主题名 `薰衣草梦` `薄荷奶糖` `蜜桃乌龙` `海盐焦糖` `奶油香草`；选中 desc `当前主题`
  - 随机排序：`随机排序` `随机模式` `完全随机` `时间相关性随机` `时间窗口（小时）` `新增图片位置` `顶部` `底部` `重新随机排序`
  - 像素画：`像素画兼容` `像素画判断阈值`（输入框 suffix `px`）
  - 标签回收站：`标签回收站` `图片哈希失效时间`；chips `立即` `1天` `3天` `7天` `30天`；debug 另加 `调试：失效时间（分钟，优先于天）` 与 `1分/5分/10分/30分`
- 实机 dump 确认（首屏）：`设置` `连接到Microsoft` `使用微软账户登录` `设置云端镜像` `自动同步` `上传设置到云端` `外观主题` `薰衣草梦/薄荷奶糖/蜜桃乌龙/海盐焦糖/奶油香草` `随机排序`；状态条 `设置 | 选中0 | 相册3`

### 1.3 主题定义
- `data/ThemeConfig.kt`：`ThemePreset`(:9-26)、5 个预设(:34/53/72/91/110)、`allPresets`(:127-133)、`selectedPresetId`(:140-142，默认 `lavender_dream`)。
- 切换写盘：`MainViewModel.kt:112-117` `changeThemePreset` → `ConfigManager.writeThemeConfig`。

### 1.4 持久化
- `data/PreferencesManager.kt`：SharedPreferences 包装（`PREFERENCES_NAME` :217）。
- `data/ConfigModels.kt`：`pixelArtThreshold`(:58，默认 256)、`randomConfig`(:56)、`deletionRecordTtlDays`(:88)、`deletionRecordTtlDebugMinutes`(:90)。

---

## 2. 测试框架 / Gradle task / 已有用例

### 2.1 相关已有测试（数据层，界面零覆盖）
| 测试类 | 用例数 | 层 | 测什么 |
|---|---|---|---|
| `data/ConfigManagerTest.kt` | 10 | Robolectric | 配置读写、防覆盖写、删除、云同步进度 |
| `data/PreferencesManagerTest.kt` | 15 | Robolectric | 排序/网格/自动同步/配额/账户缓存等键 |

### 2.2 缺口
Settings 界面（#8）：**无 Compose 测试**。各开关点击→偏好落盘的回调未验证。TODO。

### 2.3 命令
```bash
./gradlew :app:testDebugUnitTest --tests "*ConfigManager*" --tests "*PreferencesManager*"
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
$ADB shell cmd uimode night no
```

### 3.2 到达
1. 首页 tap desc `更多`（≈1003,224）→ tap 文本 `设置`（实测 `[661,747][739,802]`，现取 bounds）
2. 断言出现 `设置云端镜像` / `外观主题` / `随机排序`

### 3.3 观察-操作-再观察闭环
```
dump → 取节点 bounds 中心点 → tap → 重新 dump → 断言状态变化
```
- 开关类断言看 `Switch` 的 `checked` 属性或详情文案变化。

### 3.4 本模块常用路径
| 目标 | 命令序列 |
|---|---|
| 切换主题 | 设置页 tap 某主题卡 → 断言 desc `当前主题` 移到该卡 |
| 随机排序模式 | 设置页 `随机模式` → `完全随机`/`时间相关性随机` |
| 硬失效时间 | 设置页 chips `立即/1天/3天/7天/30天` |
| 返回首页 | tap desc `返回` |

### 3.5 卡住判定
1. 连续 2 次 dump 一致且点击无效。
2. Crash：`$ADB logcat -d | grep -E "FATAL EXCEPTION|ANR in"`。

### 3.6 黑名单
- 无（设置页全部可逆）。云同步上传按钮见 `cloud_sync_debug.md`。
