package com.example.yumoflatimagemanager.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** 系统虚拟相册判定（相机/截图/录屏不参与云接入，阶段二 P0 规格：按目录名收口）。 */
class AlbumProjectionTest {

    @Test
    fun `相机相册被识别为系统虚拟相册`() {
        assertThat(AlbumProjection.isSystemVirtualAlbum("相机")).isTrue()
        assertThat(AlbumProjection.isSystemVirtualAlbum("Camera")).isTrue()
        assertThat(AlbumProjection.isSystemVirtualAlbum("DCIM/Camera")).isTrue()
    }

    @Test
    fun `截图相册被识别`() {
        assertThat(AlbumProjection.isSystemVirtualAlbum("截图")).isTrue()
        assertThat(AlbumProjection.isSystemVirtualAlbum("Screenshots")).isTrue()
    }

    @Test
    fun `录屏相册被识别`() {
        assertThat(AlbumProjection.isSystemVirtualAlbum("录屏")).isTrue()
        assertThat(AlbumProjection.isSystemVirtualAlbum("ScreenRecordings")).isTrue()
    }

    @Test
    fun `普通相册不被误判`() {
        assertThat(AlbumProjection.isSystemVirtualAlbum("旅行")).isFalse()
        assertThat(AlbumProjection.isSystemVirtualAlbum("我的相册")).isFalse()
        assertThat(AlbumProjection.isSystemVirtualAlbum("DebugAlbum_50")).isFalse()
    }
}

// select-tests package scope evidence: only media package test changed
