package com.example.yumoflatimagemanager.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 提示节流（Item 357 验收第 1 条）：同版本提示过一次就不再弹，只有更新的版本号才可能再弹。
 */
class UpdateNoticePolicyTest {

    @Test
    fun `新版本且从未提示过则提示`() {
        assertTrue(UpdateNoticePolicy.shouldNotify("1.2.0", "1.1.7", null))
    }

    @Test
    fun `同版本已提示过就不再弹`() {
        assertFalse(UpdateNoticePolicy.shouldNotify("1.2.0", "1.1.7", "1.2.0"))
    }

    @Test
    fun `更新的版本号仍会提示`() {
        assertTrue(UpdateNoticePolicy.shouldNotify("1.3.0", "1.1.7", "1.2.0"))
    }

    @Test
    fun `比当前版本旧不提示`() {
        assertFalse(UpdateNoticePolicy.shouldNotify("1.1.7", "1.1.7", null))
        assertFalse(UpdateNoticePolicy.shouldNotify("1.1.6", "1.1.7", null))
    }

    @Test
    fun `已提示版本高于候选版本时不回退提示`() {
        assertFalse(UpdateNoticePolicy.shouldNotify("1.2.0", "1.1.7", "1.3.0"))
    }
}
