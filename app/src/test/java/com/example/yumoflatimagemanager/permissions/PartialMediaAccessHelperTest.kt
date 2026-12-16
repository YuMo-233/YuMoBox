package com.example.yumoflatimagemanager.permissions

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Android 14 部分授权检测纯逻辑单测（无 Android 依赖，直接 JVM 跑）。
 *
 * 判定口径（坑2）：先查全量（READ_MEDIA_IMAGES/VIDEO），全量不成立时
 * 才在 SDK>=34 且 READ_MEDIA_VISUAL_USER_SELECTED 授予时判定为「部分授权」。
 */
class PartialMediaAccessHelperTest {

    // SDK<34 永远不是部分授权（无该语义），即便 VISUAL_USER_SELECTED 授予。
    @Test
    fun `低于34不判部分授权`() {
        assertThat(
            PartialMediaAccessHelper.isPartialAccess(
                sdkInt = 33,
                fullImagesGranted = false,
                fullVideoGranted = false,
                visualUserSelectedGranted = true
            )
        ).isFalse()
    }

    // 全量（图片）成立时，即便 VISUAL_USER_SELECTED 也授予，仍按全量算，不算部分授权。
    @Test
    fun `全量图片授予不算部分授权`() {
        assertThat(
            PartialMediaAccessHelper.isPartialAccess(
                sdkInt = 34,
                fullImagesGranted = true,
                fullVideoGranted = false,
                visualUserSelectedGranted = true
            )
        ).isFalse()
    }

    // 全量（视频）成立时同理不算部分授权。
    @Test
    fun `全量视频授予不算部分授权`() {
        assertThat(
            PartialMediaAccessHelper.isPartialAccess(
                sdkInt = 34,
                fullImagesGranted = false,
                fullVideoGranted = true,
                visualUserSelectedGranted = true
            )
        ).isFalse()
    }

    // 核心场景：全量不成立 + SDK>=34 + VISUAL_USER_SELECTED 授予 → 部分授权。
    @Test
    fun `34且仅选照片授权判为部分授权`() {
        assertThat(
            PartialMediaAccessHelper.isPartialAccess(
                sdkInt = 34,
                fullImagesGranted = false,
                fullVideoGranted = false,
                visualUserSelectedGranted = true
            )
        ).isTrue()
    }

    // 三者都未授予（完全不授权）→ 不是「部分授权」，是「无授权」（由主流程走申请/拒绝提示）。
    @Test
    fun `完全未授权不算部分授权`() {
        assertThat(
            PartialMediaAccessHelper.isPartialAccess(
                sdkInt = 34,
                fullImagesGranted = false,
                fullVideoGranted = false,
                visualUserSelectedGranted = false
            )
        ).isFalse()
    }
}
