package com.example.yumoflatimagemanager.ui.components

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Test

/**
 * **源码守卫，非行为测试**。
 *
 * 守的是 `SelectionActionGrid` 里 `graphicsLayer{}` Draw lambda 的一条不变量：
 * **任何一条执行路径都必须读到让位动画的进度快照状态**。
 *
 * 为什么不能靠行为测试：这条不变量失效时，几何计算完全正确、单测全绿，只是图层不登记
 * 失效依赖 —— 动画每帧推进不会触发重绘，表现为「让位消失」。此类缺陷只在真实绘制管线里
 * 可见，Robolectric 的合成绘制不保证复现，故此处退化为源码守卫；行为层的等价不变量
 * （`yieldFrameProgress` 无条件读）已由 `MenuDragLogicTest` 覆盖。
 *
 * 历史：把读取挪到 `if (rect == null) return@graphicsLayer` 之后，正是「按钮拖进另一个容器后
 * 下次让位静默失效」的根因形态，故这里显式禁止 `return@graphicsLayer`。
 */
class SelectionActionGridYieldDrawOrderTest {

    @Test
    fun `源码守卫_绘制阶段不得有提前返回`() {
        // 只查代码、不查注释：注释里正写着「不能 return@graphicsLayer」的告诫。
        val code = stripLineComments(readSource(SOURCE))

        assertThat(code).doesNotContain("return@graphicsLayer")
    }

    @Test
    fun `源码守卫_布局未就绪与被拖两条路径都要登记让位依赖`() {
        val src = readSource(SOURCE)
        val draw = drawLambdaBody(src)

        // rect == null（首帧未量出位置）与 isDragging（跟手拖动）都不需要让位值，
        // 但两者都必须读一次进度，否则本图层整帧不登记依赖。
        val nullBranch = blockAfter(draw, "if (rect == null) {")
        assertThat(nullBranch).contains("yieldTransition.touchForDraw()")
        assertThat(nullBranch).contains("yieldFade.touchForDraw()")

        val dragBranch = blockAfter(draw, "} else if (isDragging) {")
        assertThat(dragBranch).contains("yieldTransition.touchForDraw()")
        assertThat(dragBranch).contains("yieldFade.touchForDraw()")
    }

    @Test
    fun `源码守卫_进度只能经无条件读的封装取_不得条件读`() {
        // 只查代码、不查注释：注释里正写着原缺陷形态以供后来者对照。
        val code = stripLineComments(readSource(SOURCE))

        // 原缺陷形态：`if (running) progress.value else 0f`。running 置 true 之前那一帧不读状态，
        // 于是不登记失效依赖。这里禁得比原形态更宽：任何 `if (running)` 条件都不许出现在
        // 进度读取路径上（哪怕条件里只是包住了封装调用，那一帧照样不读状态）。
        assertThat(code).doesNotContain("if (running)")
    }

    @Test
    fun `源码守卫_让位分支必须真的取用动画值`() {
        val src = readSource(SOURCE)
        val draw = drawLambdaBody(src)

        // 只剩「登记依赖」而没有真正把值写进图层变换，等于让位永远停在原点。
        assertThat(draw).contains("yieldTransition.offsets()[id]")
        assertThat(draw).contains("yieldFade.alphaOf(id)")
        // 取到值还不够，必须真的喂给图层变换（否则 x/y 其一漏写都是让位只走一半）。
        assertThat(draw).contains("translationX = yieldOffset")
        assertThat(draw).contains("translationY = yieldOffset")
    }

    /** 去掉 `//` 行注释（本项目没有块注释跨行包裹这些关键读取，够用）。 */
    private fun stripLineComments(src: String): String =
        src.lineSequence()
            .map { line ->
                val idx = line.indexOf("//")
                if (idx >= 0) line.substring(0, idx) else line
            }
            .joinToString("\n")

    /** 截出 `Modifier.graphicsLayer {` 那一层的函数体文本（按大括号配平）。 */
    private fun drawLambdaBody(src: String): String {
        val start = src.indexOf("Modifier.graphicsLayer {")
        if (start < 0) throw AssertionError("找不到 graphicsLayer 块，源码结构已变，请同步本守卫")
        var depth = 0
        var i = src.indexOf('{', start)
        val from = i
        while (i < src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return src.substring(from, i + 1)
                }
            }
            i++
        }
        throw AssertionError("graphicsLayer 块的大括号不配平，请同步本守卫")
    }

    /** 取 `marker` 之后第一对大括号内的文本（marker 所在分支体）。 */
    private fun blockAfter(text: String, marker: String): String {
        val at = text.indexOf(marker)
        if (at < 0) throw AssertionError("找不到分支 `$marker`，源码结构已变，请同步本守卫")
        var depth = 0
        var i = text.indexOf('{', at)
        val from = i
        while (i < text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(from, i + 1)
                }
            }
            i++
        }
        throw AssertionError("分支 `$marker` 的大括号不配平，请同步本守卫")
    }

    /**
     * 读源码文本。
     *
     * Robolectric 测试进程的 cwd 可能是**模块目录**（`app`）也可能是**仓库根**，不同环境不同，
     * 故两种相对路径都试；找不到就抛 `AssertionError` 并打印 cwd 自证——**不静默跳过**
     * （静默跳过等于假绿）。
     */
    private fun readSource(repoRelative: String): String {
        val candidates = listOf(
            File(repoRelative.removePrefix("app/")),
            File(repoRelative),
        )
        val hit = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError(
                "找不到源码 $repoRelative。cwd=${File("").absolutePath}，"
                    + "已试：${candidates.joinToString { it.path }}"
            )
        return hit.readText()
    }

    private companion object {
        const val SOURCE =
            "app/src/main/java/com/example/yumoflatimagemanager/ui/components/SelectionActionGrid.kt"
    }
}