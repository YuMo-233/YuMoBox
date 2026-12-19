# ADR 0054：相册分区三态过滤、详情页信息钮固定、多选跨大图保留

- 状态：已采纳（2026-11-22）
- 相关：ADR 0032（云端接入与相册归属）、ADR 0049（详情页解码）、ADR 0052（加载缺陷修复）

## 背景

三处用户反馈，表面是三个功能点，实际都指向同一个模式：**某个状态被放在了错误的生命周期或错误的作用域里**。

1. 「我的相册」分区同时混着本地相册和云相册，数量多了以后找起来费劲，需要在标题处切换只看本地 / 只看云。
2. 图片详情页放大看细节时，右上角「详细信息」按钮跟着底部栏一起隐藏，想查信息必须先缩回去。
3. 多选模式下点缩略图打开大图，返回后多选被自动退出、勾选全丢。

## 决策

### 1. 三态过滤放在 UI 层的纯函数里，判定口径必须与角标一致

`CustomAlbumFilter`（ALL / LOCAL / CLOUD）+ `filterCustomAlbums`、`nextCustomAlbumFilter`、`toPersisted`/`fromPersisted` 全是不依赖 Android 的纯函数，放 `ui/screens/AlbumCustomFilter.kt`，单测直接覆盖。

**云相册判定复用 `mediaContentManager.isCloudLinked(album) || album.type == AlbumType.CLOUD`，与 `AlbumsScreen.badgeFor` 的 linked 口径逐字一致。** 混合相册（本地目录 + 已接入云盘）算云，一张卡只归一边。不共用这套口径的话，会出现「卡片角标显示云、但过滤器把它当本地」的自相矛盾。

作用域限定：只过滤 `customAlbums`（「我的相册」分区），不动上方「主要相册」——后者是 `所有 / 相机 / 视频 / 分类相册 / 截图 / 录屏` 这套系统聚合入口，本来就不分本地云。

边界：**没有任何云相册时**，标题回落到原静态单段样式（`onSurfaceVariant` 灰）、整行不可点；且当云相册被删光或取消接入，`LaunchedEffect(hasCloudAlbum)` 把状态回落 ALL——否则会停在 CLOUD 态看一个空网格，且没有入口切回去。

状态持久化到 `PreferencesManager` 的 `albums_custom_filter_state`，非法值回落 ALL（枚举改名、降级安装都不会崩）。

视觉上，**启用段用 `onSurface`，关闭段用 `onSurfaceVariant`，并用缩放区分远近**。都开启时两段 1.0；只开一个时该段 1.16、另一段 0.82，配 `spring(dampingRatio = MediumBouncy, stiffness = MediumLow)` 做「启用段贴近屏幕、关闭段远离」的景深感。缩放走 `graphicsLayer` 而不是改 `fontSize`——后者会改变文字占位，切换时两段会左右跳。代价是 `graphicsLayer` 不参与布局，放大后字形会压到相邻段，所以额外按缩放量补等量横向 padding 让邻居让位。

### 2. 信息钮的可见性从「chrome 整体」里拆出来

原来 `btn_info` 和底部栏、计数器一起由 `shouldHideChrome(isFullscreen, scale)` 控制。放大看细节时确实该收起底栏，但**信息钮恰恰是放大时才最想用的**（这个细节是什么尺寸、什么时间拍的）。所以新增独立的 `shouldHideInfoButton(isVideoFullscreen)`：只有视频全屏才隐藏。

实现上有一处必须注意：`refreshChromeVisibility` 里有早退守卫 `if (hide == chromeHidden) return`，`btn_info` 的赋值必须放在守卫**之前**。否则「底部已经隐藏、只有信息钮要变」的场景会被直接跳过——这是拆分 chrome 时最容易漏的地方。

### 3. 多选不是「仅当前视图有效」的瞬态状态

`MainActivity.onStop` 调 `clearTransientViewStateForLeave()`，原本在里面 `exitSelectionMode()` 并清「已移动」角标。问题在于**打开独立大图 `PhotoViewerActivity` 时宿主也会走 `onStop`**，于是「长按进多选 → 点开大图 → 返回」必然丢勾选。

修法不是给 `onStop` 加「是不是打开大图」的特判（特判会随着新的全屏页不断加），而是承认判错了：**多选是用户的显式意图，不是视图的临时装饰**。所以该方法只保留 `clearMovedImages()`，多选只由用户显式退出（顶部栏取消 / 返回键退出多选），生命周期回调不代做决定。

`RefreshManager.refreshSelectionMode` 仍无条件退出多选——它服务「离开相册回首页」这条导航路径，语义正确。两者口径就此分化，注释里互相标注，避免后人"顺手统一"回来。

代价：「退到后台再回来多选还在」是刻意的。用户判断「留着总比清掉好」——重新长按再选一遍的代价，高于偶尔看到一个残留的多选态。

## 验证

- 单测：`AlbumCustomFilterTest`(11)、`ViewerChromePolicyTest`(+2)、`MainViewModelLeaveSelectionTest`(1 核心回归 + 反向)。全量 `:app:testDebugUnitTest` 862 用例通过。
- 变异：`scripts/mutation_test.py --changed` → 3 target / 12 mutant **全部 KILLED（100%）**。变异串刻意选了最容易被"顺手改回去"的写法：过滤反向、循环跳过 LOCAL、无云相册仍切态、信息钮恒隐/恒显、把 `exitSelectionMode` 塞回离开清理。
- 模拟器（emulator-5554 / API 34）端到端：三态切换与卡片显隐、放大到 2.2x 后信息钮仍在、多选 2 项进大图再返回勾选保留（单击退出与系统返回键两条路径都验）。

## 不做

- 不给三态加「记住上次位置」以外的排序/分组能力，也不把过滤下沉到 ViewModel——纯 UI 展示偏好，没必要进领域层。
- 不在过滤态下改网格列数或卡片尺寸，切换时只做显隐不做重排动画以外的处理。
- 不给 `onStop` 加页面类型特判来"精确"决定清什么，理由见决策 3。

## 相关

- ADR 0032：云相册归属与 `isCloudLinked` 的语义来源。
- ADR 0052：「某个优化只在一条路径上生效」是同一类缺陷，本 ADR 决策 2 的早退守卫是它的又一个实例。
