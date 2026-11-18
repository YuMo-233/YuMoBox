package com.example.yumoflatimagemanager.feature.viewer

/**
 * 收到系统内存回收通知时该丢多少（性能规范 §5.13）。
 *
 * **背景**：规范描述的是"收到内存回收通知时立刻回收当前屏幕的毫影并置空"。
 * 本项目的详情页没有独立的毫影层（直接持有 Bitmap），等价的动作是**释放缓存与解码器**。
 *
 * **为什么分级而不是一律清空**：`onTrimMemory` 的等级从"仍在运行但内存偏低"到"即将被杀"
 * 跨度很大。一收到提示就把用户正在看的图全扔掉，会出现"明明还有内存却要重新解码、画面闪一下"。
 * 分级的目标是交还那些**重建代价低、占用量大**的东西（区域解码器、瓦片缓存、图片库内存缓存），
 * 用户当前正看着的那张整幅位图**任何档位都不扔**——扔掉它等于把画面清空，属于功能退化。
 */
object ViewerTrimPolicy {

    /** 只清区域解码器与瓦片缓存（图片仍完整可见，只是放大后要重解瓦片）。 */
    const val LEVEL_RELEASE_TILES = 1

    /** 在上者基础上再清图片库的内存缓存（当前这张继续显示，其余图下次重新解码）。 */
    const val LEVEL_RELEASE_ALL = 2

    // 与 ComponentCallbacks2 的常量值对应（这里用裸值以免引入 android 依赖，便于单测）。
    // RUNNING_MODERATE=5 / RUNNING_LOW=10 / RUNNING_CRITICAL=15 / UI_HIDDEN=20 /
    // BACKGROUND=40 / MODERATE=60 / COMPLETE=80
    private const val RUNNING_CRITICAL = 15

    /**
     * @param trimLevel `onTrimMemory` 传入的等级。
     * @return 0 = 什么都不做；[LEVEL_RELEASE_TILES] = 只丢缓存；[LEVEL_RELEASE_ALL] = 连内存缓存一起丢。
     *
     * 分档理由：`RUNNING_CRITICAL` 及以上（含 UI_HIDDEN / BACKGROUND / MODERATE / COMPLETE）
     * 都意味着"用户此刻看不到别的图，或者系统已经在为存活发愁"，内存缓存留着没有收益；
     * 更低的档位只交还解码器与瓦片，保留图片库缓存供即将到来的翻页继续命中。
     */
    fun releaseLevelFor(trimLevel: Int): Int = when {
        trimLevel <= 0 -> 0
        trimLevel >= RUNNING_CRITICAL -> LEVEL_RELEASE_ALL
        else -> LEVEL_RELEASE_TILES
    }
}
