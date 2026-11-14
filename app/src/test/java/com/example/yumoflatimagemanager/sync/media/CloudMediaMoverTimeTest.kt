package com.example.yumoflatimagemanager.sync.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 移动后时间回写口径：`timesToRestoreAfterMove`。
 *
 * 背景：Graph move（PATCH parentReference）会把云端 `lastModifiedDateTime` 刷成"移动时刻"，
 * 需按缓存原值回写，否则"修改时间"失真（真机反馈）。
 *
 * **红线**：`captureTrusted=false` 时**绝不写 createdDateTime**——否则把"上传时刻"当成拍摄时间
 * 写进云端（旧 bug：下载后日期变上传时间）。
 */
class CloudMediaMoverTimeTest {

    @Test
    fun `修改时间总是回写（有值）`() {
        val t = CloudMediaMover.timesToRestoreAfterMove(
            captureMillis = 0, captureTrusted = false, lastModifiedMillis = 1_794_207_600_000L
        )
        assertThat(t.createdIso).isNull()
        assertThat(t.modifiedIso).isEqualTo("2026-11-09T07:00:00Z")
    }

    @Test
    fun `拍摄时间可信时也回写 createdDateTime`() {
        val t = CloudMediaMover.timesToRestoreAfterMove(
            captureMillis = 1_794_207_600_000L, captureTrusted = true, lastModifiedMillis = 0
        )
        assertThat(t.createdIso).isEqualTo("2026-11-09T07:00:00Z")
        assertThat(t.modifiedIso).isNull()
    }

    @Test
    fun `拍摄时间不可信时绝不写 createdDateTime（红线）`() {
        val t = CloudMediaMover.timesToRestoreAfterMove(
            captureMillis = 1_794_207_600_000L, captureTrusted = false, lastModifiedMillis = 0
        )
        assertThat(t.createdIso).isNull()
    }

    @Test
    fun `时间为 0 不回写`() {
        val t = CloudMediaMover.timesToRestoreAfterMove(
            captureMillis = 0, captureTrusted = true, lastModifiedMillis = 0
        )
        assertThat(t.createdIso).isNull()
        assertThat(t.modifiedIso).isNull()
    }

    @Test
    fun `两者都有值时都回写`() {
        val t = CloudMediaMover.timesToRestoreAfterMove(
            captureMillis = 1_794_207_600_000L, captureTrusted = true, lastModifiedMillis = 1_794_207_660_000L
        )
        assertThat(t.createdIso).isEqualTo("2026-11-09T07:00:00Z")
        assertThat(t.modifiedIso).isEqualTo("2026-11-09T07:01:00Z")
    }
}
