# 关于 · 无人调试手册

> 模块范围：About 关于页面（静态信息页）。
> 基线：debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 源码核实 2026-11-09。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单
| 界面 | 类文件 | 入口 |
|---|---|---|
| About 关于 | `ui/screens/AboutScreen.kt:29` | 首页「更多」→ 文本「关于」→ `navigateToAbout()` |

### 1.2 锚点
- desc：`返回`
- 文本：`关于` `YuMoBox` `轻量本地图片管理` `最后更新：` `作者与项目` `简介` `隐私与数据` `声明` `鸣谢` `Bilibili` `Gitee 仓库` `LICENSE`
- 更多菜单中「关于」实测坐标 `[661,879][739,934]`（自动化现取 bounds）。

### 1.3 关键事实
- 纯静态 Compose 页，无状态、无副作用；`最后更新：` 的版本信息来自构建注入（`generateBuildStamp` 写 `assets/build_time.txt`）。
- 无可写的交互回调，收益低。

---

## 2. 测试框架 / Gradle task / 已有用例

### 2.1 相关已有测试
- **无**（静态页，`StableScreensScreenshotTest` 亦未纳入 About）。

### 2.2 缺口
About（#9）：**无测试**。TODO（低优先：静态文案，仅做冒烟断言即可）。

### 2.3 命令
```bash
# 若新增静态冒烟
./gradlew :app:testDebugUnitTest --tests "*About*"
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
1. 首页 tap desc `更多` → tap 文本 `关于`
2. 断言出现 `轻量本地图片管理` / `作者与项目` / `隐私与数据`（旧屏 `设置云端镜像` 消失）
3. 返回：tap desc `返回` → 断言回首页 `主要相册`

### 3.3 卡住判定
1. 连续 2 次 dump 一致且点击无效。
2. Crash：`$ADB logcat -d | grep -E "FATAL EXCEPTION|ANR in"`。

### 3.4 黑名单
- 无（页面只读）。外部链接（`Bilibili` / `Gitee 仓库` / `LICENSE`）会跳浏览器，自动化默认不点。
