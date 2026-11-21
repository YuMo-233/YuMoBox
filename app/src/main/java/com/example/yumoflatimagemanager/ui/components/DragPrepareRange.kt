package com.example.yumoflatimagemanager.ui.components

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * 拖动跟手一帧要「先备后滚」的索引区间。纯函数，便于单测。
 *
 * **行数背离零取整**是本函数的全部意义：步长 -4.4 行若截断成 -4 行，
 * 每步都欠 0.4 行没备到，最后一步的缺口无人补，落地帧露洋红
 *（实测恒 3 格 = 恰好一行少 1 格）。向上取整/向下取整把小数行盖住，
 * 宁多备几格也不留缝。
 *
 * @param step 本帧位移像素（正=内容向上滚，即用户向下翻）
 * @param rowH 行高像素
 * @param firstIdx 可见区首格
 * @param lastIdx 可见区末格
 * @param columnCount 列数
 * @param maxRows 单帧最多备的行数（越界钳制，防瞬跳一次备几万格）
 * @return 需要预取的索引区间；位移过小或无需预备时为 null
 */
internal fun dragPrepareRange(
    step: Float,
    rowH: Float,
    firstIdx: Int,
    lastIdx: Int,
    columnCount: Int,
    maxRows: Int = 12
): IntRange? {
    if (rowH <= 0f || abs(step) <= 0.5f) return null
    val rawRows = step / rowH
    val rowDelta = (if (rawRows > 0) ceil(rawRows) else floor(rawRows))
        .toInt().coerceIn(-maxRows, maxRows)
    if (rowDelta == 0) return null
    return if (rowDelta > 0) {
        // 向下滚：末格之后的那一段
        (lastIdx + 1)..(lastIdx + rowDelta * columnCount)
    } else {
        // 向上滚：首格之前的那一段
        (firstIdx + rowDelta * columnCount)..(firstIdx - 1)
    }.takeIf { it.first <= it.last }
}
