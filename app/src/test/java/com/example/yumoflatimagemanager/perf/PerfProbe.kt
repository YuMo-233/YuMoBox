package com.example.yumoflatimagemanager.perf

import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * 云端性能探针的结果记录器（Item 352）。
 *
 * 一行一个读数写 ndjson：用例名、迭代次数、轮数、每轮每迭代耗时、堆增量。
 * 刻意不引第三方基准框架（不用 JMH）：一个 object 加字符串拼接就够，零新依赖。
 *
 * 输出文件路径取环境变量 PERF_OUT，默认相对 Gradle 测试工作目录（app/）写 perf-out.ndjson；
 * `.github/workflows/perf-probe.yml` 把它当 artifact 收集，并在日志里逐行打印。
 */
object PerfProbe {

    private val counter = AtomicInteger(0)
    private val lock = Any()

    private fun num(d: Double): String = String.format(Locale.US, "%.3f", d)

    private fun outFile(): File {
        val raw = System.getenv("PERF_OUT") ?: "perf-out.ndjson"
        return File(raw).absoluteFile
    }

    private fun append(json: String) {
        synchronized(lock) {
            val f = outFile()
            f.parentFile?.mkdirs()
            f.appendText(json + "\n")
            counter.incrementAndGet()
        }
    }

    /** 多轮计时用例：perIterMs 每项是一轮里「单次迭代」的平均耗时 */
    fun record(name: String, iters: Int, rounds: Int, perIterMs: List<Double>, heapDeltaBytes: Long) {
        val sorted = perIterMs.sorted()
        val median = if (sorted.isEmpty()) 0.0 else sorted[sorted.size / 2]
        val best = if (sorted.isEmpty()) 0.0 else sorted[0]
        val roundsJson = perIterMs.joinToString(",") { num(it) }
        append(
            "{\"kind\":\"timing\",\"case\":\"" + name + "\",\"iters\":" + iters + ",\"rounds\":" + rounds +
                ",\"per_iter_ms\":[" + roundsJson + "],\"median_ms\":" + num(median) +
                ",\"min_ms\":" + num(best) + ",\"heap_delta_bytes\":" + heapDeltaBytes + "}"
        )
    }

    /** 一次性读数（不可重复的整批操作，例如整库写入） */
    fun recordOnce(name: String, iters: Int, elapsedMs: Double, heapDeltaBytes: Long, extra: Map<String, Long>) {
        val tail = if (extra.isEmpty()) "" else "," + extra.entries.joinToString(",") { it.key + ":" + it.value }
        append(
            "{\"kind\":\"timing\",\"case\":\"" + name + "\",\"iters\":" + iters + ",\"rounds\":1" +
                ",\"per_iter_ms\":[" + num(elapsedMs) + "],\"median_ms\":" + num(elapsedMs) +
                ",\"min_ms\":" + num(elapsedMs) + ",\"heap_delta_bytes\":" + heapDeltaBytes + tail + "}"
        )
    }

    /** 非时间读数：调用次数、EXPLAIN 计划、跳过原因 */
    fun note(name: String, value: String) {
        val safe = value.filter { it != '"' && it.code != 10 && it.code != 13 }
        append("{\"kind\":\"note\",\"case\":\"" + name + "\",\"value\":\"" + safe + "\"}")
    }

    fun count(): Int = counter.get()

    fun dumpToLog() {
        val f = outFile()
        val lines = if (f.exists()) f.readLines() else emptyList()
        println("PERF-RESULT-START " + lines.size + " " + f.absolutePath)
        lines.forEach { println("PERF-RESULT " + it) }
        println("PERF-RESULT-END")
    }
}
