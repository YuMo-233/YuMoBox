package com.example.yumoflatimagemanager.ui.performance

/**
 * **仅 CHROMA 验收构建**：胶囊/预热路径的程序化触发总线。
 *
 * 背景：adb `input swipe` 对胶囊 detectDragGestures 的 MOVE 流极稀疏（实测一次 600ms
 * swipe 只触发 3 次 onDrag），跟手协程（先备后滚）根本跑不起来，无法把「预热生效与否」
 * 从「手势接不住」里剥出来。这里给宿主一个注册点，调试浮层按钮直接调宿主回调，
 * 走与真实手势完全相同的代码路径。
 *
 * 正式构建不引用此文件（调用点都在 CHROMA 条件内），发布版零影响。
 */
object CapsuleDebugBus {

    /** 跟手滚到底：等价于手指按住胶囊拖到底（走 requestFollow 先备后滚循环）。 */
    @Volatile var followToEnd: (() -> Unit)? = null

    /** 预热瞬跳：走宿主 scrollToFraction（跳前 prewarmRowsBlocking）。 */
    @Volatile var jumpWithPrewarm: (() -> Unit)? = null

    /** 裸瞬跳：直接 lazyGridState.scrollToItem 末屏，不预热（对照组）。 */
    @Volatile var jumpNoPrewarm: (() -> Unit)? = null

    /** 清空低清缓存（thumbBitmapCache），排除缓存残留干扰。 */
    @Volatile var clearLowResCache: (() -> Unit)? = null
}
