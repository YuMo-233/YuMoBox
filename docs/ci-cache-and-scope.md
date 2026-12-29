# CI：缓存与测试范围裁剪（Item 473）

## 目标

同一份代码，跑得快，但不牺牲可信度：

- **跑过的就别重跑**：依赖下载、Gradle 编译产物跨 run 复用。
- **改的东西没被覆盖到的，就别跑**：只动文档时不必跑单测；只动一个包时不必全量。
- **判据不变**：该跑的测试一个都不能少，不放宽任何门禁。

## 缓存：一条缓存条目覆盖「依赖 + 编译产物」

`.github/workflows/ci.yml` 用显式 `actions/cache@v4`，路径：

- `~/.gradle/caches`：依赖包，以及 `build-cache-1`（`org.gradle.caching=true` 已开，`assembleDebug` 的编译产物落在这里，跨 run 复用）。
- `~/.gradle/wrapper`：wrapper 发行版（省约 8s 下载）。
- `~/.android/build-cache`：AGP/Android 侧构建缓存。
- `app/build/{intermediates,generated,kotlin,tmp}`：已编译产物。

键 = `runner.os - gradle - v1 - hashFiles(**/*.gradle*, **/libs.versions.toml, gradle/wrapper/gradle-wrapper.properties)`，`restore-keys` 带前缀回退，依赖文件没变就命中。

### 三个刻意的排除

1. **不收 `app/build/test-results` 和 `app/build/reports`**：把上一次的测试输出还原回来，`testDebugUnitTest` 的输出看起来齐全，有被判为「无需执行」的风险——那等于拿绿色掩盖「没跑测试」，直接违背「不改判据」。
2. **不收 `app/src/test/roborazzi-baselines`**：截图基线必须来自仓库，缓存只读、不允许被旧 run 污染。
3. **去掉 `setup-java` 的 `cache: gradle`**：它和显式 `actions/cache` 覆盖同一批路径，两条缓存叠在一起会互相覆盖出混合状态，还各自占一份仓库缓存额度（仓库上限 10 GB）。统一交给这一个缓存条目。

## 测试范围：改了哪类文件，就跑哪一档

`scripts/ci/select-tests.py` 读 `git diff --name-only <before> <sha>`，判定顺序写死：

| 顺序 | 改动集 | 行为 |
| --- | --- | --- |
| 1 | 空 / 全为 `*.md`、`docs/**` | **skip**：只 `assembleDebug`，不跑测试 |
| 2 | 只改版本号（`app/src/main/AndroidManifest.xml` 的 `versionCode`/`versionName`），且同 `headSha` 上一轮 CI 绿 | **skip**：只 `assembleDebug` |
| 3 | 命中公共基础层（构建脚本 / `gradle.properties` / `utils/**` / `data/model/**` / `data/local/**` / `.github/**` / `scripts/**`） | **full**：全量测试 |
| 4 | 其余 | **packages**：按改动文件所在包生成 `--tests com.example.yumoflatimagemanager.<pkg>.*`，多包取并集 |
| 5 | 推导不到包（顶层文件、无同名测试包的目录、测试公用设施） | **full**：回退全量，并写明原因 |

版本号豁免排在「公共基础层」之前：`app/build.gradle.kts` 曾是版本号的存放处且属于公共基础层，不前置的话这条豁免永远不可达。仓库现按 ADR 0017 把版本号放在 `AndroidManifest.xml`，两个位置都认。

「同 `headSha` 上一轮 CI 绿」用 `gh run list --branch <branch> --limit 20 --json headSha,conclusion` 查。查不到或未绿就**不豁免**，跑全量——宁可慢，不冒险少跑。

每次判定都在 job summary 打印：改动文件数、命中分支、原因、实际执行的命令，便于核对。

## 为什么 lint 不做裁剪

`lintDebug` 约 3m40s，但它与 `build` 并行，不在关键路径上；且 lint 的覆盖面本来就依赖全量源码，按包裁剪收益不明、误判风险高。`lint` 的 `continue-on-error: true` 与改动前一致（仓库当前有 12 处历史 lint 错误），没有放宽任何门禁。

## 验证方式

本机不起 JVM、不跑 gradle，全部验收走云端：往分支上依次 push 三类改动，各产生一次 run，从 `gh run view` 的日志核对判定分支与实际命令。详见 PR 描述中的 run 链接。
