# 模拟器调试需求书 — 标签搜索「缩写精确命中」排序

**目标读者**：另一个具备 adb + uiautomator 无人调试能力的 AI agent。
**要求**：全部断言必须可自动判定（命令 + 确切期望值）。禁止用「看起来正常」这类形容词下结论。

---

## 0. 背景（读一次即可，不要据此改代码）

本次改动的核心是标签搜索评分器新增「缩写精确命中」档（800 分）：

- 判定条件：查询**整体等于**标签名的拼音首字母序列（`nl` == 南梁的首字母序列 `nl`）→ 800 分。
- 插入位置：在全拼「任意位置子串」判定（500 − 位置）**之前**，因此它压过跨字巧合子串。
- 对照问题：「分类」拼音 `fenlei` 里 `n|l` 是跨字碰巧连成的 `nl`，走全拼子串档得 `500 − 2 = 498`。

所以搜 `nl` 的正确画面是：**「南梁」在「分类」之上**。

预期分值（供你判断是否命中正确档位）：

| 标签 | 拼音 | 首字母序列 | 命中档 | 分数 |
|---|---|---|---|---|
| 南梁 | nanliang | `nl` | 缩写精确（整体相等） | 800 |
| 分类 | fenlei | `fl` | 全拼子串（位置 2） | 498 |

> 本需求书**不含任何代码事实**（分值、函数名、路径）作为验收依据 —— 验收只看界面排序。上面表格只帮你理解"为什么应该是这个顺序"。

---

## 1. 环境准备

### 1.1 硬前提

| 项 | 值 |
|---|---|
| 目标包 | `com.example.yumoflatimagemanager.debug`（debug 版，数据根目录带 `_Debug` 后缀） |
| 数据根目录 | `/sdcard/YuMoBox_Debug/` |
| 标签数据目录 | `/sdcard/YuMoBox_Debug/tags/`，单文件 `tag_<id>.json` |
| 主 Activity | `com.example.yumoflatimagemanager.MainActivity` |
| 启动方式 | `<ROOT>/run-tests.bat` 之外，用 `gradlew :app:assembleDebug` 出包；APK 在 `app/build/outputs/apk/debug/app-debug.apk` |

### 1.2 环境初始化（照抄，Windows bash 必须带第一行）

```bash
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'
ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
PKG=com.example.yumoflatimagemanager.debug
ACT=com.example.yumoflatimagemanager.MainActivity
ROOT=/sdcard/YuMoBox_Debug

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
$ADB shell appops get $PKG MANAGE_EXTERNAL_STORAGE      # 期望输出含 allow
$ADB shell settings put system accelerometer_rotation 0
$ADB shell settings put system user_rotation 0
$ADB shell cmd uimode night no
$ADB shell settings put global window_animation_scale 0
$ADB shell settings put global transition_animation_scale 0
$ADB shell settings put global animator_duration_scale 0
```

**模拟器必须用 `-gpu swiftshader_indirect` 启动**（默认 GPU 模式会自行退出，连带丢 appops 授权与 `/sdcard` 数据）。
**appops 授权不跨模拟器重启持久** —— 每次重启模拟器都要重跑 §1.2。

### 1.3 前置检查（不满足就停下报告，不要硬试）

```bash
# 1) 确认 debug 包已装
$ADB shell pm list packages | grep -x "package:$PKG"     # 期望：输出这一行

# 2) 记录现有标签 id，避免覆盖（重要，见 §2 风险）
$ADB shell ls $ROOT/tags 2>/dev/null || echo "(tags 目录尚不存在，属正常)"
```

---

## 2. 造测试数据

### 2.1 为什么不用 UI 创建

adb `input text` **无法输入中文**（会落进拼音组合区，详见 §5 坑位清单）。本项目没有 ADBKeyBoard 之类的注入方案。
`tags/` 下的 `tag_<id>.json` 是 UGC 数据（用户数据，不是代码），直接写入是项目认可的造数据方式。

### 2.2 标签 JSON 最小格式

```json
{"id":2,"name":"南梁"}
```

- `name` 是唯一必填字段。
- 省略 `parentId` 即为根标签（**搜索只匹配根标签**，必须省略）。
- **文件名里的数字必须与 JSON 里的 `id` 一致**，否则缓存键与对象 id 错位。

### 2.3 写入命令（id 示例用 2、3；请先按 §1.3 第 2 步确认这两个 id 未被占用）

```bash
$ADB shell "mkdir -p $ROOT/tags"
$ADB shell "printf '%s' '{\"id\":2,\"name\":\"南梁\"}' > $ROOT/tags/tag_2.json"
$ADB shell "printf '%s' '{\"id\":3,\"name\":\"分类\"}' > $ROOT/tags/tag_3.json"

# 回读校验（期望能原样打印出两段 JSON，name 是完整中文、无乱码）
$ADB shell "cat $ROOT/tags/tag_2.json; echo; cat $ROOT/tags/tag_3.json; echo"
```

**校验期望值**：上面 cat 的输出必须恰好是 `{"id":2,"name":"南梁"}` 与 `{"id":3,"name":"分类"}`。
若中文变成 `??` 或空，说明写入编码失败 —— 此时改用 `$ADB push`（本地写好文件再推），不要继续。

### 2.4 生效方式

标签数据是**进程启动时一次性加载进内存**，无文件监听、无 UI 刷新入口。改完磁盘必须冷启动：

```bash
$ADB shell am force-stop $PKG
$ADB shell am start -W -n $PKG/$ACT
sleep 6
```

### 2.5 风险（必须遵守）

- **不要写 id=1**（与默认标签组的约定 id 撞号，易混淆）。
- 写入前先 `ls`，**不要覆盖已有 `tag_*.json`**（那是用户标签数据，不可逆）。
- 收尾时必须清理：`$ADB shell rm -f $ROOT/tags/tag_2.json $ROOT/tags/tag_3.json`，然后再次 force-stop 冷启动，让应用回到造数据前的状态。

---

## 3. 观察-操作闭环（不可跳步）

### 3.1 打开标签抽屉

```bash
$ADB shell uiautomator dump /sdcard/ui.xml >/dev/null
$ADB shell cat /sdcard/ui.xml > /tmp/ui.xml
```

在 dump 中定位节点：`content-desc` 恰等于 **`标签抽屉`**（首页左下 FAB）。取该节点 `bounds` 中心点，执行 `input tap X Y`。

> 定位优先级：**先 content-desc，其次唯一中文文本**。全仓无 testTag，`resource-id` 恒空，不要用 `By.res`。

点击后重新 dump，断言抽屉已展开：

```bash
$ADB shell uiautomator dump /sdcard/ui.xml >/dev/null
$ADB shell cat /sdcard/ui.xml > /tmp/ui.xml
grep -c '搜索标签' /tmp/ui.xml      # 期望：>= 1（抽屉搜索框 placeholder 出现）
grep -c '标签管理' /tmp/ui.xml      # 期望：>= 1（抽屉标题出现）
```

### 3.2 输入查询词 `nl`

在 dump 中定位 placeholder 为 **`搜索标签…`** 的输入框节点，取其 `bounds` 中心点先 `tap`（聚焦），再输入：

```bash
$ADB shell input tap <搜索框中心X> <搜索框中心Y>
sleep 1
$ADB shell input text "nl"
$ADB shell input keyevent 66        # 提交（防拼音/组合区未提交）
sleep 1
```

`nl` 是纯 ASCII，无中文输入问题。

### 3.3 断言（本需求书的核心，唯一验收判据）

重新 dump，提取搜索结果区里所有**标签名节点**（抽屉中标签项文本 = 标签名；注意排除 `未分组`/`未分类`/`暂无标签`/`标签管理` 等固定 UI 文本），按其在屏幕上的**纵坐标（bounds top）升序**排列，得到可见顺序。

```bash
$ADB shell uiautomator dump /sdcard/ui.xml >/dev/null
$ADB shell cat /sdcard/ui.xml > /tmp/ui.xml
# 人工/AI 解析：找出 text=南梁 与 text=分类 两个节点，比较它们的 bounds top
```

**验收断言（必须同时满足，缺一即 FAIL）**：

| # | 断言 | 确切期望值 |
|---|---|---|
| A1 | 搜索结果里「南梁」可见 | 存在 `text="南梁"` 的节点 |
| A2 | 搜索结果里「分类」可见 | 存在 `text="分类"` 的节点 |
| A3 | **「南梁」的 bounds top < 「分类」的 bounds top** | 南梁在分类上方（同屏时必须同屏比较） |

补充硬要求：

- 若 A1、A2 无法**同屏**看到（结果列表过长），必须先把列表滚动到两项同时可见再比较；不允许用"先后出现"推断顺序。
- 若任一标签未出现在结果中（A1 或 A2 失败），判 **FAIL 并报告**，不要调整查询词反复试探。

### 3.4 反向对照（可选，但强烈建议做，用于排除"误打误撞对了"）

再输一次查询 `fl`（「分类」的首字母序列整体等于 `fl`，理论上「分类」应靠前），验证评分器对不同标签都在同一套规则下工作：

```bash
$ADB shell input tap <搜索框中心X> <搜索框中心Y>
$ADB shell input keyevent 123         # 光标移末尾（可选）
# 清空后输入 fl（若清空麻烦，直接 beforce-stop 冷启动重开抽屉更稳）
$ADB shell input text "fl"
$ADB shell input keyevent 66
```

期望：`fl` 结果中「分类」可见且排在「南梁」（若南梁也命中）之前。
**这条只是旁证，不是验收条件**；不影响主断言判定。

---

## 4. 判定与报告格式

产出**必须**包含以下结构化内容，不接受自由散文：

```
[步骤] 前置检查
  命令: pm list packages | grep yumoflat
  实际: package:com.example.yumoflatimagemanager.debug
  期望: package:com.example.yumoflatimagemanager.debug
  结果: PASS

[步骤] 写入标签
  命令: cat /sdcard/YuMoBox_Debug/tags/tag_2.json
  实际: {"id":2,"name":"南梁"}
  期望: {"id":2,"name":"南梁"}
  结果: PASS

[步骤] 搜索结果顺序
  实际: 南梁 top=1234 ; 分类 top=1456
  期望: 南梁 top < 分类 top
  结果: PASS / FAIL

[总判定] PASS / FAIL
[截图] docs/debug_shots/nl-search-ordering.png   （若 FAIL，必须附）
```

**截图要求**：所有截图一律放 `docs/debug_shots/`（该目录已 gitignore，不入库）。不要在仓库根或临时目录散落截图。截图命令用 `$ADB exec-out screencap -p > 文件`（**不要用 PowerShell 重定向，会损坏 PNG**）。

---

## 5. 坑位清单（实测踩过，逐条遵守）

1. **中文无法用 `input text`** → 本方案全程绕开：造数据写 JSON 文件，查询词用 ASCII `nl`。
2. **`input text` 后必须补 `keyevent 66`**，否则文本停在组合区未提交，输入框实际为空。
3. **软键盘遮挡**：输入后若对话框/按钮被顶起，先 `input keyevent 4` 收键盘，再 dump 取坐标。
4. **dump 可能 stale**：连续三次字节级一致要怀疑，用 `exec-out screencap` 看真实画面裁决。
5. **每次 tap 后必须重新 dump**：异步（Room 查询、相册扫描）建议 `sleep 1~3`。
6. **文本匹配用精确相等**：`排序`、`更多` 等词在多个区域出现，必须同时看 `bounds` 区分区域。
7. **不要 `adb root`**：root 后 `content query/delete` 报 `UID 0 has no associated package`，媒体库命令全废（需 `adb unroot` 恢复）。
8. **别用飞行模式命令**（会丢默认路由）；断网测试只用 `svc wifi disable/enable`。本任务不需要联网。

---

## 6. 卡住判定（命中任一 → 暂停并报告，不要硬试）

1. 连续 2 次 dump 完全一致（排除时间/坐标因素），且点击无效果。
2. 出现 ANR/Crash：`$ADB logcat -d | grep -E "FATAL EXCEPTION|ANR in|Force finishing"`。
3. 被弹回登录页 / 系统设置页 / 桌面：`$ADB shell dumpsys window | grep mCurrentFocus` 确认当前 Activity 是否为目标。
4. 搜索结果始终为空（连 `未分组`/`未分类` 都不可见）→ 抽屉未真正展开或标签未加载，回 §3.1 重新 dump 确认。

---

## 7. 黑名单动作（绝对不要点）

- 任何**删除**确认：`确认删除` → `删除`、标签左滑后的 `删除`、`清空全部`。
- **抽屉右上角 desc `重置标签状态`** —— 它是"重置筛选/展开态"，**直接执行不弹框**，会破坏当前场景。
- 关闭抽屉请点**右侧遮罩**（约 980,1200），不要点右上角。
- 系统权限弹窗「允许」、账号登录 / 注销 / 支付。
- 没有 content-desc 又不是唯一文本的图标 —— 宁可换路，不要猜坐标。

---

## 8. 交付物清单

1. §4 格式的断言报告（含 `[总判定]`）。
2. 若 FAIL：截图 + 完整 dump 原文（`/tmp/ui.xml` 内容）+ 相关 logcat 片段。
3. 若 PASS：一条主截图（证明同屏顺序）+ 已完成清理（§2.5 的 rm 与冷启动）的确认。
