# 0005: 包体积裁剪：死依赖移除 + R8 仅收缩不混淆 + HanLP 词典精简 + 图标压缩

**Status: accepted**

## 背景

release APK 34.6MB / debug 47.6MB，两个 buildType 均 `isMinifyEnabled=false`（从未开启 R8）。解包分析体积构成：

- **DEX 合计 71.5MB**（6 个 dex，未做任何死代码剔除）：主要污染源是 `material-icons-extended`（aar 34MB，全量进 dex）、`microsoft-graph`（jar 10.89MB，全项目零调用）、`hanlp-portable`（jar 7.62MB，含词典）。
- **HanLP 词典资源 ~20MB**：`data/dictionary/*` 44 个文件随类打进 APK 根（分词 ngram 3.4MB、人名 1.6MB、地名 1.3MB、机构 1.3MB、同义词 0.87MB……），而本项目只调用 `convertToPinyinList`（拼音转换），分词/实体识别词典全部闲置。
- **应用图标 yumo.png 4.4MB**：4 个 mipmap density 目录存放**同一张 3000x3000 PNG**（各 1.13MB，MD5 一致），正常应每 density 不同尺寸、体积 <100KB。
- 已确证死依赖（源码零引用，仅 gradle 声明）：`retrofit`+`converter-moshi`、`coil-gif`、`javakam file.core/selector/compressor`×3、`glide okhttp3-integration`。

## 决定

1. **移除死依赖**：撤销 build.gradle 中 6 个死依赖声明（retrofit×2、coil-gif、javakam×3、okhttp3-integration）。`microsoft-graph` 保留声明（OneDrive 规划占位），但其类经 R8 收缩后不进入 APK。
2. **R8 仅收缩、不混淆**：release 开启 `isMinifyEnabled=true` + `isShrinkResources=true`，proguard 文件加 `-dontobfuscate`（类名全保留，崩溃堆栈/反射保持可读），仅做死代码与资源裁剪。配套 keep 规则：MSAL（反射入口）、Room、HanLP、Moshi 模型、BuildConfig、Compose 官方规则。
3. **HanLP 词典精简**：将 HanLP 词典裁剪至拼音转换所需的最小集（保留 pinyin 词典 + CharTable，去掉人/地/机构/分词/同义词/停用词词典），预计 20MB → ~3MB，`convertToPinyinList` 行为不变。实现方式：解包 `hanlp-portable-1.8.6.jar` → 删除闲置词典目录 → 重打包为本地瘦身 jar/jar 落 `app/libs` → PinyinUtils 加载路径不改（jar 内 classpath 原样）。验证策略：精简后 `initHanLpEngine` 预热样本（"重庆银行音乐重载"）及多音字用例转换结果与精简前一致。
4. **HanLP 授权处置（用户拍板：精简但注明授权）**：HanLP 代码 Apache 2.0；但词典数据官方明示"中文模型仅供研究与教学使用（非商用）"。裁剪并重打包词典进 APK 是对词典数据的修改再分发，接受"非商用"前提下进行：项目保留 HanLP 版权声明，文档目录新增第三方声明（词典数据源自 HanLP portable-1.8.6，授权仅供非商业研究使用，已裁剪闲置词典），不将本项目及 HanLP 词典用于商业分发。若未来商业化需移除 HanLP 词典或更换方案（纯 pinyin4j + 自研多音字表）。
5. **图标压缩**：yumo.png 按 density 重导出合理尺寸（108/162/216/324px 量级）并转 WebP/压缩 PNG，4.4MB → <150KB。

## 关键取舍

- **"只收缩不混淆"而非完整 R8**：混淆对用户价值低（本应用无对抗逆向诉求），却破坏崩溃堆栈可读性、放大第三方 keep 规则风险。`-dontobfuscate` 保留原名，收益（icons-extended 20MB+ 裁剪）与混淆版相同。
- **手删死依赖 + R8 双管齐下**：R8 本身就能剪掉零引用依赖的类，但保留声明仍会拖慢依赖解析与 dex 期；直接删声明让依赖树反映现实，二者不冲突。
- **ms.graph 保留声明但不进包**：用户选择保留（OneDrive SDK 规划后备），R8 收缩使其不占体积——保留零成本、删除有心理负担，故保留。
- **hanlp 保留 + 词典精简，而非换纯 pinyin4j**：拼音双引擎（HanLP 上下文消歧为主 + pinyin4j 兜底）是既有功能质量投资（"重庆"→chongqing 等多音字搜索），砍库是功能回退；精简词典保住功能同时回收 15MB。
- **不做 AAB/资源分包等结构性优化**：超出本次依赖裁剪范围，留作后续。

## 预期收益

- R8 收缩：icons-extended + ms.graph + hanlp 代码 → 预计 DEX 减少 20MB+
- HanLP 词典精简：~15MB
- 图标压缩：~4.3MB
- 合计：release 34.6MB → 预计 <12MB 量级（精确以后续构建实测为准）

## 验证清单

- [ ] release 构建通过，重新测量 APK 体积
- [ ] 标签拼音搜索（含多音字"重庆/银行"样本）功能一致
- [ ] MSAL OneDrive 登录/配额展示正常（反射入口已 keep）
- [ ] Room 数据库读写、水印、查看器大图/视频功能回归
- [ ] 未混淆：崩溃堆栈类名可读