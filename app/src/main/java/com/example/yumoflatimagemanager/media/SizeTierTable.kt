package com.example.yumoflatimagemanager.media

import android.content.Context
import android.content.res.Configuration
import android.util.DisplayMetrics
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * **全局尺寸档位表**（对应 性能规范 §5.7「尺寸档位体系」）。
 *
 * 设计意图：解码目标尺寸是"按屏幕实际像素算出来的"，不是写死的常数。
 * 同一个列数在 1080p 手机和 2K 平板上，格子实际像素宽相差一倍以上；用常数表会让
 * 高密度屏解析不足（发糊）或低密度屏解过大（白费内存与 CPU）。
 *
 * 生命周期：**启动期一次性算好，运行期只读**。所有档位在 [init] 里按 [DisplayMetrics]
 * 与 [Configuration] 推导，之后任何调用都是纯查表，无锁、无 IO、无系统调用。
 * 未初始化时回退到历史常数表（保持与旧实现完全一致的取值，测试/预览环境安全）。
 *
 * 为什么不用「同值不同号」（文档里刻意让两个场景共用一个数值但不同编号）：
 * 本项目目前只有"网格格宽"与"封面卡"两个场景，且都由列数/卡宽直接决定，
 * 没有跨场景共用的必要。等真有第二个场景需要同一像素值时才引入编号层，
 * 现在引入只会增加一层没有消费者的间接。
 */
object SizeTierTable {

    /**
     * 档位：一个具名槽位，只存"解码目标边长（px）"。
     *
     * 如果将来某槽位不该被当作解码目标使用（文档里"部分编号不带尺寸值、查询即抛异常"），
     * 就在此处加 `decodeTarget: Boolean = true` 并在 [requireDecodeTarget] 里拦截。
     * 现在没有这种误用面，故不加。
     */
    @JvmInline
    value class Tier(val px: Int)

    private var initialized = false

    /** 屏幕短边像素（横竖屏取小值），用于按比例推导各档位。 */
    private var screenShortPx: Int = 0

    /** 网格列数 → 档位。启动期一次性填满，运行期只读。 */
    private val gridTiers = HashMap<Int, Tier>(8)

    /** 首页相册卡封面的目标边长。 */
    private var albumCoverPx: Int = 0

    /** 详情页预览档（Coil 首图）。 */
    private var previewPx: Int = 0

    /** 上次计算档位时的屏幕尺寸。用于 [refresh] 判断是否真的需要重算。 */
    private var lastWidthPx: Int = 0
    private var lastHeightPx: Int = 0

    /**
     * 启动期调用一次。重复调用是幂等的（后续调用直接返回）。
     *
     * 用 [DisplayMetrics] 的 `widthPixels/heightPixels` 而非 `screenWidthDp`：
     * 解码目标是物理像素，dp 换算由 density 完成，直接用像素避免二次舍入误差。
     */
    fun init(context: Context) {
        if (initialized) return
        if (!applyScreen(context)) return // 极端情况下不初始化，调用方走常数表兜底
        initialized = true
    }

    /**
     * 屏幕尺寸变化后重算档位（横竖屏切换、分屏、折叠屏展开）。
     *
     * **为什么必须有它**：档位是按 `widthPixels` 算出来的。只在启动时算一次，横屏后
     * 网格从 4 列变成 7 列，用的还是竖屏那套宽度推导出的边长——横屏每格实际更宽，
     * 档位偏小 → 放大后发糊；折叠屏展开同理。这类退化不会崩、不会报错，只会让人觉得"糊"，
     * 是最难被发现的一类。
     *
     * 与 [init] 的区别：init 只跑一次且幂等；本方法每次屏幕变化都重算。
     * 返回是否真的发生了重算（尺寸没变则不写，避免无谓的缓存失效）。
     */
    fun refresh(context: Context): Boolean {
        if (!initialized) {
            init(context)
            return initialized
        }
        val dm = context.resources.displayMetrics
        if (dm.widthPixels == lastWidthPx && dm.heightPixels == lastHeightPx) return false
        applyScreen(context)
        return true
    }

    /** 按当前屏幕算一遍所有档位。返回 false 表示尺寸非法（不做任何写入）。 */
    private fun applyScreen(context: Context): Boolean {
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        if (w <= 0 || h <= 0) return false
        screenShortPx = minOf(w, h)
        lastWidthPx = w
        lastHeightPx = h

        // 网格格宽 = (屏宽 - 列间距总和) / 列数。间距与网格布局一致：4dp（Spacing.xs）。
        val spacingPx = (4 * dm.density).roundToInt()
        for (cols in 2..8) {
            val cellPx = (w - (cols - 1) * spacingPx).toFloat() / cols
            // 与历史实现一致的"留 30% 余量"：Crop 放大后短边仍清晰。
            // 历史常数 4 列=338 正是 1080p 下 cellPx≈261 的 1.30 倍，故 1.3 是行为等价系数。
            gridTiers[cols] = Tier(max(1, (cellPx * CROP_HEADROOM).roundToInt()))
        }

        // 首页封面卡：网格列数比相册网格少一档（默认 2 列），卡宽约为屏宽一半再留余量。
        albumCoverPx = max(1, ((w / 2f) * CROP_HEADROOM).roundToInt())
        // 详情页预览：Coil 首图档。历史实现用 1024/512，这里按屏宽两倍取并夹在合理区间，
        // 保证"屏上一整屏 + 一点缩放余量"够用，不必整幅重解。
        previewPx = (max(w, h) / 2).coerceIn(512, 2048)
        return true
    }

    /**
     * 网格某列数下的解码目标边长（px）。
     *
     * 已初始化时按真实屏幕算；未初始化或列数越界时回退到历史常数表，
     * 保证行为与旧实现逐值一致（2→540 / 3→405 / 4→338 / 5→270 / 6→240 / 7→218 / 8→203）。
     */
    fun gridPx(columnCount: Int): Int {
        if (initialized) {
            gridTiers[columnCount]?.let { return it.px }
        }
        return legacyGridPx(columnCount)
    }

    /** 首页相册卡封面目标边长（px）。未初始化时回退历史值 180×1.5≈270。 */
    fun albumCoverPx(): Int = if (initialized) albumCoverPx else LEGACY_ALBUM_COVER_PX

    /** 详情页首图预览目标边长（px）。未初始化时回退历史值 1024。 */
    fun previewPx(): Int = if (initialized) previewPx else LEGACY_PREVIEW_PX

    /** 仅供测试/诊断：是否已完成启动期初始化。 */
    fun isInitialized(): Boolean = initialized

    /**
     * 仅供测试：把表清回未初始化态。
     *
     * 对象是进程级单例，同一个测试类里的多个用例会共享同一份已填充的档位；
     * 要验证"不同屏幕尺寸算出不同档位"就必须能在用例之间重置。
     */
    @androidx.annotation.VisibleForTesting
    internal fun resetForTest() {
        initialized = false
        lastWidthPx = 0
        lastHeightPx = 0
        screenShortPx = 0
        gridTiers.clear()
        albumCoverPx = 0
        previewPx = 0
    }

    private fun legacyGridPx(columnCount: Int): Int = when (columnCount) {
        2 -> 540
        3 -> 405
        4 -> 338
        5 -> 270
        6 -> 240
        7 -> 218
        8 -> 203
        else -> 270
    }

    /** Crop 放大后短边仍清晰的余量系数：目标边长 = 格宽 × 该系数。 */
    private const val CROP_HEADROOM = 1.3f

    private const val LEGACY_ALBUM_COVER_PX = 270
    private const val LEGACY_PREVIEW_PX = 1024
}
