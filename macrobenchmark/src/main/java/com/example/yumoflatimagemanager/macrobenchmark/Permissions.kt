package com.example.yumoflatimagemanager.macrobenchmark

import android.os.ParcelFileDescriptor
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import java.io.ByteArrayOutputStream

/**
 * 测量前的两道保险：补媒体权限、确认界面上真有图。
 *
 * **为什么必须有**：macrobenchmark 每轮都会重装被测 APK，而重装会把
 * `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO` / `READ_MEDIA_VISUAL_USER_SELECTED`
 * 与 `MANAGE_EXTERNAL_STORAGE` 全部打回未授权，且**不报任何错**。
 * 结果是 App 正常启动、不崩，但首页 0 个相册、网格 0 张图——于是
 * 冷启动、滚动帧时长、内存峰值测的全是"空网格"，数字好看且完全无意义。
 *
 * 这在实际工作中反复踩到：手测觉得良好，跑完 benchmark 再看就"坏了"；
 * 或者反过来把空网格的低帧时长当成优化成果。
 *
 * 放在 `setupBlock` 里（不计入测量），每次迭代前重授一次，幂等。
 */
internal fun MacrobenchmarkScope.grantMediaPermissions() {
    // appops 与 pm grant 是两套：MANAGE_EXTERNAL_STORAGE 走 appops，其余三个走 pm grant。
    shell("appops set ${Targets.PACKAGE} MANAGE_EXTERNAL_STORAGE allow")
    shell("pm grant ${Targets.PACKAGE} android.permission.READ_MEDIA_IMAGES")
    shell("pm grant ${Targets.PACKAGE} android.permission.READ_MEDIA_VIDEO")
    shell("pm grant ${Targets.PACKAGE} android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
}

/**
 * 打开「所有」大相册。
 *
 * 三个坑都在这里：
 * 1. **卡片标题是普通 `TextView`，`clickable=false`**。`UiObject2.click()` 只会打一行
 *    `Clicking on non-clickable object` 然后什么都不做，后续步骤就全落在首页上，
 *    测出来是一张静止的首页而不是滚动的网格。改为取控件矩形中心按坐标点。
 * 2. **重装后首次启动要重新扫 MediaStore**，首页先是空的。所以先等卡片出现再点。
 * 3. **不能用「屏幕上有几张嘴形图」判断是否已进相册**：首页的相册封面同样带
 *    `content-desc="xxx.jpg"`，一点进去就"看到图"了，实际还在首页。
 *    网格一屏有十几到几十张，用数量门槛区分。
 */
internal fun MacrobenchmarkScope.openAllAlbum(timeoutMs: Long = 30_000) {
    val deadline = System.currentTimeMillis() + timeoutMs
    var clicked = false
    while (System.currentTimeMillis() < deadline) {
        if (!clicked) {
            val card = device.findObject(By.text(Targets.ALL_ALBUM_LABEL))
            if (card != null) {
                val b = card.visibleBounds
                device.click(b.centerX(), b.centerY())
                clicked = true
            }
        } else if (visibleImageCount() >= GRID_MIN_TILES) {
            return
        }
        Thread.sleep(300)
    }
    error(
        "进不去「${Targets.ALL_ALBUM_LABEL}」相册（clicked=$clicked，可见图 ${visibleImageCount()} 张）。" +
            "若是 0 张且首页也没相册，多半是媒体权限没授上。"
    )
}

/** 网格一屏至少这么多张图才算进去了（首页相册卡片的封面也算图，只有 6~9 张）。 */
private const val GRID_MIN_TILES = 12

/**
 * 断言网格里真的有图，否则整轮测量无意义——让测量自己失败，而不是产出一个漂亮的假数字。
 */
internal fun MacrobenchmarkScope.requireImagesLoaded(minImages: Int = 1, timeoutMs: Long = 20_000) {
    val deadline = System.currentTimeMillis() + timeoutMs
    var count = 0
    while (System.currentTimeMillis() < deadline) {
        count = visibleImageCount()
        if (count >= minImages) return
        Thread.sleep(500)
    }
    check(count >= minImages) {
        "界面上只有 $count 张图（期望 ≥$minImages，等了 ${timeoutMs}ms）。" +
            "多半是媒体权限没授上——整轮测量会得到无意义的漂亮数字。"
    }
}

/**
 * 当前屏幕上带文件名的图（图片/视频格子的 `content-desc`）。
 * 用 UiAutomator 的对象查询而非 `uiautomator dump`：后者写到固定文件，
 * 连续两次快速调用时第二次可能返回上一次的旧内容，导致"明明在相册里却判成 0 张"。
 */
internal fun MacrobenchmarkScope.visibleImageCount(): Int =
    MEDIA_NAME_SUFFIXES.sumOf { suffix ->
        device.findObjects(By.descContains(suffix)).size
    }

private val MEDIA_NAME_SUFFIXES = listOf(".jpg", ".jpeg", ".png", ".webp", ".mp4")

private fun shell(cmd: String): String {
    val automation = androidx.test.platform.app.InstrumentationRegistry
        .getInstrumentation()
        .uiAutomation
    ParcelFileDescriptor.AutoCloseInputStream(
        automation.executeShellCommand(cmd)
    ).use { input ->
        val buf = ByteArrayOutputStream()
        input.copyTo(buf)
        return buf.toString("UTF-8")
    }
}
