# YuMoBox 1.1.7 发版报告

## 1. 版本号提交（master）
- 基线 master 头：`e7173b32feb3cff180b11632cf15dbeafb94a561`（Item 340 已合入），`AndroidManifest.xml` 原为 versionCode=58 / versionName=1.1.6。
- 本地检出在 `dv6` 分支且有未提交改动，未触碰；改用临时工作树 `D:/app/YuMoBox-master-wt` 基于 `YuMoBox/master` 操作。
- 改动仅 `app/src/main/AndroidManifest.xml` 两个字段：versionCode 58→59，versionName 1.1.6→1.1.7。
- 提交：`410203488cfb607496b83c13e71d5eec4442d8ee`「升版本号到 1.1.7（versionCode 59）」，已推送 `YuMoBox/master`（`e7173b3..4102034`）。

## 2. master CI
- 最新（版本提交）CI：run `49837499465`，headSha `4102034`，status=completed，conclusion=success。
- 上一版本 master 头 CI：run `49739784108`，headSha `e7173b3`，conclusion=success。

## 3. Release 构建
- 触发：`gh workflow run release.yml -R YuMo-233/YuMoBox --ref master`；run `49839980239`（Release APK）。
- 结果：status=completed，conclusion=success；日志含 `BUILD SUCCESSFUL in 5m`（job `apk` / `assemble-release`），无失败退出码。
- 产物为 unsigned：`app-release-unsigned.apk`，9963705 字节。

## 4. 下载
- `gh run download 49839980239 -D D:/app/YuMoBox-release/dl`
- 路径：`D:/app/YuMoBox-release/dl/release-apk/app-release-unsigned.apk`，9963705 字节。

## 5. 本机签名（zipalign + apksigner，未起 JVM/Gradle）
- 使用模板 `/c/Users/Administrator/.orca/bots/bot/tmp/sign15.sh`：`zipalign -p -f 4` → `apksigner sign --ks /d/app/YuMoBox/.secrets/yumobox.keystore --ks-key-alias <alias> --ks-pass env:KS_PASS --key-pass env:KEY_PASS` → `apksigner verify --print-certs`。
- 密码由 `keystore.properties` 经 awk 读入环境变量，未打印、未落盘；`keystore_present=yes`。
- 签名包：`C:/Users/Administrator/.orca/bots/bot/tmp/rel15/app-release.apk`，10023454 字节。

## 6. 签名包核验（实测）
- `aapt2 dump badging`：`application-label:'YuMoBox'`；`versionCode='59'`；`versionName='1.1.7'`。
- `apksigner verify --print-certs`：`Signer #1 certificate SHA-256 digest: da41edabff0e5c0fe9e20bfa2ff4a1f070b371acc4171e242cdee43e76c37bac`（与要求/旧发行版一致），verify 退出码 0。
- 包体字节数：10023454；`sha256sum`：`6173ba197c56fa73fc204c9b86a89909dbc88d435392a74bf87e2a5e84fdfe64`。

## 7. GitHub 发行版
- `gh release create v1.1.7 ... --title 'YuMoBox 1.1.7' --notes-file notes-1.1.7.md`
- 链接：https://github.com/YuMo-233/YuMoBox/releases/tag/v1.1.7
- 资产：`app-release.apk`，size=10023454，digest=`sha256:6173ba197c56fa73fc204c9b86a89909dbc88d435392a74bf87e2a5e84fdfe64`。
- notes：本次改动 = 标签选择页（Item 340）搜索框确定清空搜索 + 已选标签条点选取消；1.1.6 已发功能不重复。

## 8. 桌面副本
- `D:/桌面/YuMoBox-1.1.7.apk`：10023454 字节，sha256 同上。
- 另按任务字面路径 `D:/桌面YuMoBox-1.1.7.apk`：10023454 字节（同一份）。

## 约束确认
- 本机未运行 Gradle/JVM；仅执行 zipalign/apksigner 签名与校验。
- 除版本号提交外未直推 master 其他内容；keystore.properties 中的密码未出现在任何命令回显、报告或提交中。