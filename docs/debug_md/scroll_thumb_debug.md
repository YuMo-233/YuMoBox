# 滚动胶囊（拖拽快滚） · 无人调试手册

> 模块范围：长列表右侧的拖拽快滚胶囊（`DragScrollThumb`）——如何用 adb 稳定抓到它、按住拖到列表两端。
> 基线：release 0.7.6 (versionCode 47) ｜ AVD API 34 1080×2340 @440dpi ｜ 实机 dump 核实 2026-11-18。
> 通用方法（环境准备 / 观察闭环 / 卡住判定）见 `common_debug.md`。

---

## 1. 它是谁、什么时候在

胶囊是**自绘**控件，不是 RecyclerView scrollbar，也不可 clickable。

| 构建 | 尺寸 | 何时可见 | dump 里能看到什么 |
|---|---|---|---|
| release | 26×60dp | **仅滚动后 2.5s 内**；停止滚动即淡出 | 两个 `ImageView`：`content-desc="向上"` / `"向下"` |
| release + 常驻开关 | 26×60dp | **一直可见** | 同上 |
| debug | 36×80dp | 一直可见 | 上面两个 **加** 外层 `View` `content-desc="快滚胶囊"` |

**判定构建类型的唯一可靠依据**：dump 里有 `快滚胶囊` = debug；只有 `向上`/`向下` = release。

---

## 2. 先开「滚动条常驻」（release 必做）

release 默认胶囊会淡出，2.5s 窗口内做 dump→取坐标→swipe 极易超时。**调试前先打开常驻**，之后胶囊坐标随滚动稳定变化，随时可 dump。

**入口**：首页 `更多`（desc）→ 文本 `设置` → 滚到「外观主题」下方 → `滚动条常驻` 右侧 Switch。

```
adb shell input tap 967 <switch_y>          # 开关坐标按 dump 现取，别写死
adb shell cat /sdcard/YuMoBox/config/theme.json
# 期望：{"selectedPresetId":"...","persistentScrollThumb":true}
```

- 即时生效，**不用重启/重进页面**。
- debug 版构建下胶囊本来就常驻，此开关无额外效果（尺寸仍是 debug 的大号）。
- 该字段存在 `theme.json`，随云同步跨设备一致。

> debug 包与 release 包的配置目录分别是 `YuMoBox_Debug` / `YuMoBox`，互不读写。

---

## 3. 抓取与定位

胶囊位置**随滚动量在轨道上移动**，每次操作后必须重新 dump 取坐标。

```bash
export MSYS_NO_PATHCONV=1
adb shell uiautomator dump /sdcard/x.xml >/dev/null 2>&1
adb exec-out cat /sdcard/x.xml > local.xml
# 取 向上 的 bounds，中心点即 x=1033（1080 宽屏下恒为 1033 左右，仍建议现算）
```

实测（1080×2340、4 列网格、BigAlbum 975 张）：
- 胶囊 x 恒在 `[1008,1058]`，中心 **x=1033**
- `向上` 图标中心 y 即胶囊中心，轨道 **y ∈ [约 390, 约 2051]**
- 顶部极限 ≈ 390（= 顶栏高度 + 半胶囊），底部极限 ≈ 2051（距屏幕底再内缩 64dp）

**注意**：release 下 `向上`/`向下` 两个 ImageView 是**全仓唯一**的该描述，可放心用它做锚点。

---

## 4. 按住拖动：可用配方

### 4.1 一条命令就够

```bash
# 起点必须是胶囊本身（x=1033, y=当前胶囊中心），终点要越过屏幕底边
adb shell input swipe 1033 <胶囊y> 1033 2340 600
sleep 3
```

- **起点落在胶囊 bounds 内是硬条件**：已对照验证——起点 x=800（内容区）竖直滑，胶囊 y 纹丝不动；换 x=1033（胶囊上）同样手势，胶囊从 2051 移到 802。
- **终点写 2340（屏幕底外）而不是 2051**：胶囊轨道底端约 2051，终点写端点时位移余量不足，容易停在 92%~99%。
- 时长 **600~800ms**；实测 300/500/800ms 都能驱动胶囊搬动大段距离，差异在落点精度，靠 §4.2 的校验循环兜住。
- **滑完等 3s 再 dump**：`uiautomator dump` 会抓到跟手/收尾动画的中间态，早看会误判"没到"。

### 4.2 单次不保证到位 → 必须带校验循环

组件的内容跟随是**每帧追赶**（单帧上限约 0.8 屏）再叠加松手后的 `settleToFraction` 动画，所以单次 swipe 的落点不保证等于终点。**不要假设一次就到底**，按下面的循环写脚本：

```
for attempt in 1..3:
    dump → 取 向上 中心 y
    if y >= 2045: break            # 已到底
    swipe 1033 y 1033 2340 600
    sleep 3
```

拖到顶同理，终点写 `380`（略高于顶部极限 390），循环到 `y <= 460`。

### 4.3 校验"真的到底了"

胶囊 y≈2051 **不等于**内容到底（可能差一两行）。判据：

```bash
# 到真底后，再让内容自己往上滑一次，首图不再变化
adb shell input swipe 540 1700 540 300 60
# 重新 dump，首张图片 desc 与上一次相同 → 真底
```

BigAlbum（975 张 / 4 列）实测基准：真顶首图 `seed_0885.jpg`（或 `0889`/`0897` 视初始排序），真底首图 **`seed_0051.jpg`**。

---

## 5. 绝对不能用的方式（踩过的坑）

| 方式 | 结果 | 原因 |
|---|---|---|
| `adb shell input motionevent DOWN/MOVE/UP` | 完全无效 | 每条命令是独立进程，不共享按下态，组不成一次手势 |
| `input swipe` 起点落在内容区再划过胶囊 | 胶囊不动 | 手势由起点命中决定，划过去不会"接管"胶囊 |
| `input swipe` 终点写 2051 | 落点偏浅 | 没越过端点，位移余量不足 |
| swipe 后立刻 dump | 误判不到位 | dump 抓到的是动画中间帧 |

**唯一有效**：单条 `input swipe`，起点在胶囊 bounds 内，终点越过屏幕边缘，600~800ms，等 3s，再按 §4.2 校验。

---

## 6. 用于性能测量的用法

胶囊的价值是**用一次手势跨越大列表**，测量对象仍是内容渲染：

```bash
# 标准动作：先收敛到顶 → 从胶囊拖到底（按 §4.2 校验到位）→ 观察渲染
adb shell input swipe 1033 <顶时胶囊y> 1033 2340 600
sleep 3
export MSYS_NO_PATHCONV=1
adb shell screencap -p /sdcard/frame.png
adb exec-out cat /sdcard/frame.png > frame.png
```

- 做「极速滚动空白率」这类测量时，**用胶囊做定位、用截图做判据**，不要用 capsule 的 y 当滚动量。
- 空块判据与切块方式沿用 `docs/perf/acceptance-report.md` 与 `scripts/measure_blank_ratio.py`，胶囊不改变判据。

---

## 7. 卡住判定（命中即暂停报告）

除 `common_debug.md` §5 外，本模块特有：

1. dump 里**完全没有** `向上`/`向下`，且已确认在长列表页 → 常驻开关没开（或列表不足一屏/不足两行，胶囊按设计不渲染）。
2. 连续 swipe 后胶囊 y 完全不动 → 起点 x/y 没落在胶囊 bounds 内，重新 dump 取坐标。
3. 打开常驻后等 10s 胶囊仍在但档位不写 `persistentScrollThumb:true` → 配置写盘失败，查 `theme.json` 与存储权限。

---

## 8. 缺口

- 无自动化测试覆盖胶囊手势（Compose 侧尚未建测试）；本手册结论来自 adb 实机采样。
- 胶囊终点精度受 `settleToFraction` 动画影响，未做逐帧定位验证。
