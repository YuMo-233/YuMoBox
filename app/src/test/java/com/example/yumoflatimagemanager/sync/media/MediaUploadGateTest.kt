package com.example.yumoflatimagemanager.sync.media

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * 上传通道互斥契约：持有时 [MediaUploadGate.tryAcquire] 必返回 false（后台同步据此让路、不阻塞）。
 *
 * 关键：`tryAcquire` **绝不能**改成阻塞 `lock`——否则后台 15 分钟同步会被接入卡死等下去。
 */
class MediaUploadGateTest {

    @Test
    fun `空置时 tryAcquire 成功 占用后再次失败`() = runBlocking {
        assertThat(MediaUploadGate.tryAcquire()).isTrue()
        try {
            // 已持有：第二个再 try 必失败（后台同步据此让路）
            assertThat(MediaUploadGate.tryAcquire()).isFalse()
        } finally {
            MediaUploadGate.release()
        }
        // 释放后又能拿到
        assertThat(MediaUploadGate.tryAcquire()).isTrue()
        MediaUploadGate.release()
    }
}
