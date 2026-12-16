# 间距/圆角/尺寸 Token 层

> 关注点：把散落在各处的间距与圆角收口到统一的 Token 常量，作为全部下游议题的唯一来源。
> 优先级：P0　｜　依赖：无　｜　触架构：否

## 问题

项目**没有任何** Spacing / Dimens / Shape 常量文件（`ui/theme/` 下只有 `Color.kt`、`Theme.kt`、`Type.kt`）。
所有间距、尺寸、圆角都是就地写死的字面量，导致同一语义在不同文件取了不同值。

**重要区分**：`N.dp` 字面量分两类，不能混为一谈——
- **间距**（`padding(...)` / `spacedBy(...)` / `PaddingValues(...)`）：本轮收口对象。
- **组件尺寸**（`.size(320.dp)` 抽屉宽、`.height(120.dp)` 等）：**不是间距**，属个别组件的固有尺寸，**本轮不动**。

实测基线（2026-11-10，口径见下）：

| 类别 | 口径 | 档位内 | 非档位散值 |
|---|---|---|---|
| 间距 | `rg -o '(padding\|spacedBy\|PaddingValues)\([^)]*' \| rg -o 'N.dp'` | 4/8/12/16/24/32 = **237** | 0(1) 2(10) 3(5) 6(20) 10(8) 50(1) 120(2) = **47** |
| 圆角 | `rg -o 'RoundedCornerShape\(N.dp'` | 4/8/12/16/20 = **45** | 6(3) 10(2) 14(3) = **8** |

典型污染文件：`ui/screens/SettingsScreen.kt`、`ui/screens/TagSelectionScreen.kt`、`ui/drawer/components/TagGroupNavigationBar.kt`。

## 期望

新增 Token 文件（建议 `ui/theme/Dimens.kt`），把**已成气候的档位固定下来**，散值映射到最近档位：

```
object Spacing  // 4 / 8 / 12 / 16 / 20 / 24 / 32
object Radius   // 4 / 8 / 12 / 16 / 20 / full
```

- **只抽象，不改视觉**：每个 Token 的值 = 现有高频档位原值。禁止顺手改间距大小。
- 散值映射**逐个确认归属**，不搞一刀切：
  - 间距 `2`→4、`3`→4、`6`→4 或 8、`10`→8 或 12（依上下文）。
  - 圆角 `6`→4 或 8、`10`→8 或 12、`14`→12 或 16。
- 采纳顺序：先建 Token 文件（纯新增、零风险）→ 再按文件分批替换，每批单独验证。
- 组件固有尺寸（`.size/.width/.height` 的大值）**不进 Token、不改动**。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。全部命令**可直接复制执行**。

1. **Token 文件存在**：
   ```bash
   test -f $PKG/ui/theme/Dimens.kt; echo $?
   ```
   期望：`0`

2. **Token 覆盖约定档位**（间距与圆角各有定义）：
   ```bash
   rg -o 'val [A-Za-z]+ = [0-9]+\.dp' $PKG/ui/theme/Dimens.kt | wc -l
   ```
   期望：`≥ 10`

3. **非档位「间距」散值下降**（分批阶段逐步收紧；最终目标）：
   ```bash
   rg --no-filename -o '(padding|spacedBy|PaddingValues)\([^)]*' $PKG/ui \
     | rg -o '[0-9.]+\.dp' | rg -v '^(4|8|12|16|20|24|32)\.dp$' | wc -l
   ```
   期望：最终 `= 0`（当前基线 47 → 每批降低）

4. **非档位「圆角」散值下降**：
   ```bash
   rg --no-filename -o 'RoundedCornerShape\(([0-9]+)\.dp' -r '$1' $PKG/ui \
     | rg -v '^(4|8|12|16|20)$' | wc -l
   ```
   期望：最终 `= 0`（当前基线 8 → 每批降低）

5. **未改业务行为**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`

6. **视觉未被破坏**（Roborazzi 快照无差异）：
   ```bash
   ./gradlew testDebugUnitTest --tests '*Roborazzi*'; echo $?
   ```
   期望：`0`

> 说明：验收 3/4 的期望在每个批次先设「≤ 上一批基线」，最后一批设 `= 0`。`0.dp` 是合法值，已理解为无需归并（若作间距使用则并入 4）。
