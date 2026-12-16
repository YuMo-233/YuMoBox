# 图标体系（别名并存 + 尺寸档）

> 关注点：统一图标的写法（只用一种 Material Icons 别名）与尺寸档（落在 4px 网格）。
> 优先级：P1　｜　依赖：tokens-spacing-radius　｜　触架构：否

## 问题

图标全部来自 Material Icons，方向本身是统一的（**零 `Outlined`、零 `Rounded`，面性 100%**），但存在两处不合群：

### 1. 两个别名混用（同一字形的两种写法）

实测：

| 写法 | 次数 |
|---|---|
| `Icons.Default.*` | 100 |
| `Icons.Filled.*` | 50 |
| `Icons.AutoMirrored.*` | 12 |
| `Icons.Outlined.*` | 0 |
| `Icons.Rounded.*` | 0 |

`Icons.Default` 与 `Icons.Filled` 是**同一字形的两个别名**，混用纯属风格噪声（如 `Icons.Default.ArrowBack` 与 `Icons.AutoMirrored.Filled.ArrowBack` 并存）。RTL 场景应统一用 `AutoMirrored`（箭头/返回/排序类目前只 coverage 12 处）。

### 2. 图标尺寸三档乱飞

`.size(N.dp)` 用于图标处：16dp(39) / 20dp(31) / 14dp(9) / 18dp(14) / 24dp(10) / 40dp(8) / 48dp(4) / 12dp(3) / 32dp(2) / 36dp(3) / 64dp(3)。

- 主力是 16 与 20，但 **18dp 出现 14 次**、**14dp 出现 9 次**，均不在 4px 网格（16/20/24 才在）。
- 同一文件内混用多档（`TagSelectionScreen.kt` 内 20/18/16/32 并存）。

## 期望

1. **统一别名**：全局只用 `Icons.Filled`（面性），删除 `Icons.Default` 写法；方向性图标（ArrowBack / Sort / KeyboardArrowRight / Reply 等）统一用 `Icons.AutoMirrored.Filled`。
2. **统一尺寸档**：图标只允许 4 档（在 Token 里定义为 `IconSize.S=16 / M=20 / L=24 / XL=32`）。18→16 或 20、14→16、12→16（依上下文取值），全部落 4px 网格。
3. 补齐 `contentDescription`（见 `accessibility-semantics.md`），本议题只处理视觉层。

## 边界与确认项

- 别名替换是纯机械替换（`Icons.Default.X` → `Icons.Filled.X`），**不改任何图标形状**。
- 尺寸归并会让部分图标视觉大小微调（18→16/20），属预期；需 Roborazzi 确认无对不齐。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **不再使用 `Icons.Default`**：
   ```bash
   rg -o 'Icons\.Default\.' $PKG | wc -l
   ```
   期望：`= 0`（当前 100）
2. **RTL 方向图标统一 AutoMirrored**：
   ```bash
   rg -o 'Icons\.Filled\.(ArrowBack|ArrowForward|Sort|Reply|KeyboardArrowRight|KeyboardArrowLeft)' $PKG | wc -l
   ```
   期望：`= 0`（这些应改用 `Icons.AutoMirrored.Filled.*`）
3. **图标尺寸散档清零**（非 {12,16,20,24,32,40,48} 的图标用 size）：
   ```bash
   rg --no-filename -o 'Icon\([^)]*\.size\(([0-9]+)\.dp' -r '$1' $PKG/ui \
     | rg -v '^(12|16|20|24|32|40|48)$' | wc -l
   ```
   期望：`= 0`（当前 18/14/36 等散值 17 处 → 0）
   > 若命令对多行 `Icon(...)` 不适配，退化为人工核对 `rg -n '\.size\((14|18|36)\.dp' $PKG/ui` → `= 0`
4. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
