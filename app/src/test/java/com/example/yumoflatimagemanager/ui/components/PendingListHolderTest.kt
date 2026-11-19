package com.example.yumoflatimagemanager.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 进程内列表的归属令牌（直接测 [PendingListHolder]，不另写一份同构逻辑）。
 *
 * 它要防的缺陷在 UI 上表现为计数器 `5/0`：前一个详情页实例的 onDestroy 抹掉了
 * 后一次 `start()` 刚写入的列表，后一个实例拿到空列表却带着自己的 position。
 */
class PendingListHolderTest {

    @Test
    fun olderInstanceCannotClearNewerList() {
        val h = PendingListHolder<String>()
        val first = h.publish(listOf("a"))
        val second = h.publish(listOf("b"))

        assertFalse("第一个实例退出不得抹掉第二个实例的列表", h.release(first))
        assertEquals(listOf("b"), h.peek())
        assertTrue(h.release(second))
        assertEquals(emptyList<String>(), h.peek())
    }

    @Test
    fun ownerCanClearItsOwnList() {
        val h = PendingListHolder<String>()
        val t = h.publish(listOf("a"))
        assertTrue(h.release(t))
        assertEquals(emptyList<String>(), h.peek())
    }

    @Test
    fun staleTokenAfterRepublishIsNoop() {
        val h = PendingListHolder<String>()
        val t1 = h.publish(listOf("a"))
        h.release(t1)
        val t2 = h.publish(listOf("b"))
        assertFalse("旧令牌再清一次不得影响新列表", h.release(t1))
        assertEquals(listOf("b"), h.peek())
        assertEquals(t2, h.currentToken())
    }

    @Test
    fun tokensAreMonotonicFromOne() {
        val h = PendingListHolder<String>()
        assertEquals(listOf(1, 2, 3), (1..3).map { h.publish(listOf("x$it")) })
    }

    @Test
    fun threeWayInterleaveKeepsNewest() {
        val h = PendingListHolder<String>()
        val a = h.publish(listOf("a"))
        val b = h.publish(listOf("b"))
        val c = h.publish(listOf("c"))

        assertFalse(h.release(a))
        assertFalse(h.release(b))
        assertEquals(listOf("c"), h.peek())
        assertTrue(h.release(c))
        assertEquals(emptyList<String>(), h.peek())
    }

    /** 冷恢复（进程被杀）时没人 publish，peek 必须是空列表而不是抛异常。 */
    @Test
    fun peekIsEmptyBeforeAnyPublish() {
        assertEquals(emptyList<String>(), PendingListHolder<String>().peek())
    }
}
