# 第三方组件授权声明（THIRD PARTY NOTICES）

本文件记录 YuMoBox 中经过**修改/裁剪**再分发的第三方组件及其授权情况。普通未修改的依赖（Apache 2.0 / MIT 等）不在此列，以各库自带许可为准。

## HanLP portable 词典数据（已裁剪重打包）

- **原组件**：`com.hankcs:hanlp:portable-1.8.6`（Java 版 HanLP，[https://github.com/hankcs/HanLP](https://github.com/hankcs/HanLP)）
- **代码授权**：Apache License 2.0（允许使用、修改、再分发，需保留版权声明与许可副本）
- **词典数据授权（重要）**：HanLP 官方声明——中文模型/词典数据授权为**仅供研究与教学使用（非商用）**，多语种模型沿用 CC BY-NC-SA 4.0（[PyPI 官方说明](https://pypi.org/project/hanlp/)）。本项目采用"仅拼音转换、非商业分发"前提
- **本项目修改**：将原 jar 内 `data/dictionary/` 从约 20MB 裁剪至约 3MB，仅保留 `pinyin/`（拼音词库+多音字词条）与 `other/`（CharTable 字符归一）两个目录；删除 `custom/`、`organization/`、`person/`、`place/`、`synonym/`、`tc/`、`CoreNature*` 分词/实体/简繁词典。代码类未改动
- **裁剪后产物**：`app/libs/hanlp-portable-slim-1.8.6.jar`（本地文件依赖，未发布到任何仓库）
- **修改通知**：按 Apache 2.0 第 4(c) 条，本文件即修改声明
- **约定**：本项目及裁剪后词典**不用于任何商业分发**。若未来商业化，须先行移除 HanLP 词典数据或更换为自有拼音方案

### 保留的原始版权与许可信息（来自原 jar）

- 原 jar META-INF 中保留 MANIFEST.MF 与 maven 元数据；Apache 2.0 许可全文见原组件 maven 仓库（`com.hankcs:hanlp:portable-1.8.6` / [hanlp.com](https://hanlp.hankcs.com/)）