# 0047: 快滚胶囊常驻做成正式用户设置，而非调试开关

**Status: accepted**

`DragScrollThumb` 在 release 构建下只在滚动后 2.5s 内可见，静止即淡出。这带来两类需求：用户希望长列表随时能拖（不想先滚一下"唤醒"胶囊）；自动化（adb / 性能测量）需要一个位置稳定、可 dump 抓取的拖动把手。

决定：新增**用户可见设置项「滚动条常驻」**（设置 → 外观主题下方 Switch，默认关），存 `ThemeConfig.persistentScrollThumb`（`theme.json`，随云同步），打开后胶囊进页面即显示、停止滚动不淡出。

关键取舍：

- **不做成 debug-only 测试开关**。曾试过用 `adb` 驱动 release 胶囊：`input motionevent DOWN/MOVE/UP` 因每条命令是独立进程、不共享按下态而完全无效；`input swipe` 起点落在内容区时不会接管胶囊，起点在胶囊内又受 2.5s 淡出窗口挤压（dump→取坐标→swipe 极易超时）。结论是「靠 adb 抢淡出窗口」不可靠，改成让胶囊本身可预期地存在。用户同样受益，故升格为正式功能而非隐藏测试钩子。
- **常驻只改可见性，不改外观**。尺寸仍 26×60dp、不加 `快滚胶囊` 无障碍描述、不放大——那些是 debug 构建的红利，混进 release 会污染正式观感并让「release vs debug」的判定失去唯一依据。
- **即时生效，不重启**。组件内 `LaunchedEffect(alwaysVisible)` 响应开/关：打开立即落位显示，关闭且非拖动时立即淡出。避免"改设置要重进页面"这类反直觉。
- **存 `theme.json` 而非 SharedPreferences**。`theme.json` 已在云同步白名单（`album/tag/theme/security`）内，跨设备一致零成本；偏好类设置与主题同属外观，归属一致。
- 实现上把原 `if (debugMode) return`（禁淡出）抽成 `alwaysVisible = debugMode || persistent`，debug 行为零变化。

弃选的替代：给胶囊加一个"调试可见"的隐藏 manifest flag —— 需要另造一套开关通道，且不解决用户痛点；仅在 debug 提供常驻 —— 无法用于 release 验收，与"发行版胶囊才是要测的对象"的前提冲突。
