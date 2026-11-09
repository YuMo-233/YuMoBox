# YuMoBox 调试手册索引

入口：做任何界面调试前，先读 `common_debug.md`（环境准备 + 观察闭环 + 卡住判定），再打开对应 `{模块}_debug.md`。

> 范围说明：本索引只收录**调试手册**（12 个）。`docs/` 下其余文档经判定不在「流程级调试信息」范围内，不参与清洗：
> `docs/adr/*.md`（30 篇，架构决策，无 file:line 代码级引用）、`docs/MIGRATIONS.md`（迁移待清理清单）、
> `docs/onedrive-sync-research.md`（方案调研，不构成代码）、`docs/THIRD_PARTY_NOTICES.md`（法务授权声明）。

## 跨模块

- [无人调试通用方法](common_debug.md) — 环境准备、MCP→adb 映射、观察闭环、卡住判定、黑名单
- [测试框架与运行方式](test_framework_debug.md) — 三层测试入口、无头模式、已知坑、覆盖缺口

## 业务模块

- [关于页](about_debug.md) — 静态只读页，锚点与冒烟断言，低优先
- [分类相册编辑](album_edit_debug.md) — AlbumEdit 入口与「放弃更改」确认
- [相册首页与详情](albums_debug.md) — 首页/详情、排序更多菜单、多选态
- [云同步与 OneDrive 镜像](cloud_sync_debug.md) — 手动上传、自动同步、配额
- [登录注册与鉴权](login_debug.md) — MSAL 登录登出；项目无登录门禁
- [媒体浏览与图片操作](media_debug.md) — 大图查看、移动复制、更新图片时间
- [设置页与主题偏好](settings_debug.md) — 设置分区、主题切换、偏好落盘
- [标签增删改查](tag_debug.md) — 标签抽屉、引用/子标签、标签组管理
- [水印预设与位置调整](watermark_debug.md) — 水印预设、位置调整、保存方式

共 11 个文件（9 业务模块 + 2 跨模块）。
