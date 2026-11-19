package com.example.yumoflatimagemanager.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 详情页列表归属令牌。
 *
 * 这里把 `PhotoViewerActivity` 里那段 synchronized 判定原样搬出来当纯逻辑测：
 * 它要防的是「前一个实例的 onDestroy 抹掉后一次 start() 刚写的列表」，
 * 而这个交错在 UI 上表现为计数器 "5/0"——用户只会以为应用坏了。
 */
class ViewerPendingTokenTest {

    /** 与 `clearPendingImageUris(ownerToken)` 同构：返回是否应该清空。 */
    private class Pending {
        var uris: List<String>? = null
        var token: Int = 0

        fun start(list: List<String>): Int = synchronized(this) {
            token += 1
            uris = list
            token
        }

        fun clear(ownerToken: Int): Boolean = synchronized(this) {
            if (ownerToken != token) return@synchronized false
            uris = null
            true
        }
    }

    @Test
    fun olderInstanceCannotClearNewerList() {
        val p = Pending()
        val first = p.start(listOf("a"))
        val second = p.start(listOf("b"))
        assertFalse("第一个实例退出不得抹掉第二个实例的列表", p.clear(first))
        assertEquals(listOf("b"), p.uris)
        // 第二个实例自己退出时才清
        assertTrue(p.clear(second))
        assertEquals(null, p.uris)
    }

    @Test
    fun onlyOwnerClears() {
        val p = Pending()
        val t = p.start(listOf("a"))
        assertTrue(p.clear(t))
        assertEquals(null, p.uris)
    }

    @Test
    fun staleTokenAfterClearIsNoop() {
        val p = Pending()
        val t1 = p.start(listOf("a"))
        p.clear(t1)
        val t2 = p.start(listOf("b"))
        assertFalse("旧令牌再清一次不得影响新列表", p.clear(t1))
        assertEquals(listOf("b"), p.uris)
        assertEquals(t2, p.token)
    }

    @Test
    fun tokensAreMonotonic() {
        val p = Pending()
        val seen = (1..5).map { p.start(listOf("x$it")) }
        assertEquals(listOf(1, 2, 3, 4, 5), seen)
    }

    @Test
    fun threeWayInterleave() {
        val p = Pending()
        val a = p.start(listOf("a"))
        val b = p.start(listOf("b"))
        val c = p.start(listOf("c"))
        assertFalse(p.clear(a))
        assertFalse(p.clear(b))
        assertEquals(listOf("c"), p.uris)
        assertTrue(p.clear(c))
        assertEquals(null, p.uris)
    }
}
