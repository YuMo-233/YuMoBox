# 字体排版统一（字族 / 缺失层级 / 自造字号）

> 关注点：让全应用文字只用 `Type.kt` 定义的层级，消除字体族混用与绕过体系的硬编码字号。
> 优先级：P1　｜　依赖：tokens-spacing-radius　｜　触架构：否

## 问题

`ui/theme/Type.kt` 定义了 12 个层级，但存在三处「不合群」：

### 1. 字体族混用（视觉割裂）

| 层级 | 字体族 | 字号 |
|---|---|---|
| headlineLarge / Medium / Small | **Monospace** | 32 / 28 / 20 |
| titleSmall | **Monospace** | 14，letterSpacing = **2.sp**（异常大） |
| titleLarge / titleMedium | Default | 22 / 16 |
| body* / label* | Default | 16 / 14 / 12 / 14 / 12 / 11 |

同一界面里标题用等宽、正文用默认字体，风格割裂。`titleSmall` 的 `letterSpacing = 2.sp` 也明显超出同族其它值。

### 2. 缺失层级

`displayLarge / displayMedium / displaySmall` **完全未定义**（`Type.kt` 零命中），这三级走 M3 默认风格，与全局不一致。

### 3. 硬编码字号绕过体系

业务代码里 `fontSize = N.sp` 共 **82 处**，其中存在 `Type.kt` 体系里根本不存在的字号：

| 字号 | 硬编码次数 | 是否在 Type.kt 体系 |
|---|---|---|
| 12.sp | 26 | 是（bodySmall/labelMedium） |
| 14.sp | 27 | 是 |
| 18.sp | **7** | **否** |
| 13.sp | **5** | **否** |
| 11 / 16 / 20 / 22 / 28 / 32 | 各 1-6 | 部分 |

18.sp 与 13.sp 是「凭感觉写」的散值，无法对应到任何语义层级。

## 期望

1. **统一字体族**：headline*/title* 是否保留 Monospace **需先确认**——它可能是刻意的数字/标题视觉语言。若保留，则明确「哪些层级用等宽」并写进注释；若不保留，统一为 Default。
2. **补齐 display 三级**：在 `Type.kt` 定义 displayLarge/Medium/Small，风格与既有层级一致。
3. **业务字号收口**：82 处 `fontSize = N.sp` 逐步替换为 `MaterialTheme.typography.*`；18/13 等散值映射到最近层级（18→titleMedium 16 或 bodyLarge 16；13→bodySmall 12 或 bodyMedium 14）。
4. **修正 `titleSmall` letterSpacing**：2.sp → 与同族仅（0.1~0.5.sp）对齐。

## 边界与确认项

- **Monospace 去留需郁酱确认**：它是标题/数字的刻意风格，还是随手写的？确认前不动 headline/titleSmall 的字体族。
- 字号替换会轻微改变文字大小（散值归并），**属预期效果**，但需 Roborazzi 快照确认无意外换行/截断。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **display 三级已定义**：
   ```bash
   rg -c 'displayLarge|displayMedium|displaySmall' $PKG/ui/theme/Type.kt
   ```
   期望：`3`

2. **业务硬编码字号散值清零**（18/13 等非层级值）：
   ```bash
   rg --no-filename -o 'fontSize\s*=\s*([0-9.]+)\.sp' -r '$1' $PKG/ui --glob '!**/theme/**' \
     | rg -v '^(10|11|12|14|16|20|22|28|32)$' | wc -l
   ```
   期望：`= 0`

   > **口径修正（2026-11-11 实测）**：原命令未排除 `--glob '!**/theme/**'`，
   > 会把 `ui/theme/Type.kt` **定义层**的字号算进来，而定义层必须保留 `N.sp`，
   > 所以原口径永远无法归零。验收口径应为「业务代码」硬编码字号，故排除 theme 定义层。

3. **业务硬编码字号总量下降**：
   ```bash
   rg -o 'fontSize\s*=\s*[0-9.]+\.sp' $PKG/ui --glob '!**/theme/**' | wc -l
   ```
   期望：`= 0`（当前基线 69 → 分批降低；全换 `MaterialTheme.typography.*.fontSize`）

   > 同上：`--glob '!**/theme/**'` 排除定义层（定义层 15 处 `fontSize = N.sp` 必须保留）。
   > 实现方式：只把字号来源换成 `MaterialTheme.typography.<tier>.fontSize`，
   > 不动字族/字重/颜色，视觉零变化；仅无对应档位的散值按预期归并（13→bodyMedium 14、18→titleMedium 16）。

4. **titleSmall letterSpacing 不再是 2.sp**：
   ```bash
   rg -A6 'titleSmall' $PKG/ui/theme/Type.kt | rg -c 'letterSpacing = 2\.sp'
   ```
   期望：`0`
5. **不破功能 + 视觉不回退**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
