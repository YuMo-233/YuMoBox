package com.example.yumoflatimagemanager.testutil

import java.io.File

/**
 * Roborazzi 录制/校验模式开关（ADR 0029）。
 *
 * 刻意**不用 Roborazzi 的 Gradle 插件**：那会给 unit test task 注入 systemProperty，
 * 触碰 ADR 0017/0018 的配置缓存红线。这里改由测试侧读环境变量决定模式，
 * Gradle 侧零新增配置项。
 *
 * - 设 `ROBORAZZI_RECORD=true` → 录制模式（生成/更新基线）
 * - 未设 → 校验模式（与基线比对，缺失即失败）
 *
 * 基线目录固定 `app/src/test/roborazzi-baselines/`，不命名为 screenshots 目录：
 * 仓库 .gitignore 的 `screenshot*` 会把它吞掉，导致基线不入库、比对恒失败。
 * 同理，截图测试类所在的包用 `visual` 而非 `screenshot`（否则整个包被忽略、测试类不入库）。
 *
 * 输出路径用显式 [File]（见 [baselineFile]），不依赖 Roborazzi 的 output.dir 系统属性
 * （那个在类初始化时就被读取，测试里再设已太晚，文件会落到工作目录）。
 */
object RoborazziMode {

    /** 相对模块目录的基线目录名。 */
    const val BASELINE_DIR_NAME = "roborazzi-baselines"

    /** 是否处于录制模式。 */
    val isRecording: Boolean = System.getenv("ROBORAZZI_RECORD") == "true"

    init {
        // 必须在任何 captureRoboImage 之前完成，所以测试类在首个属性位置引用本对象触发初始化
        if (isRecording) {
            System.setProperty("roborazzi.test.record", "true")
        } else {
            System.setProperty("roborazzi.test.verify", "true")
        }
    }

    /** 基线图的绝对路径；录制与校验都指向同一处。 */
    fun baselineFile(imageName: String): File {
        val dir = File("src/test/$BASELINE_DIR_NAME")
        if (isRecording) dir.mkdirs()
        return File(dir, imageName)
    }
}
