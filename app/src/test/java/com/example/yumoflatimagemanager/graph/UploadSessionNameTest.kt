package com.example.yumoflatimagemanager.graph

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * createUploadSession 的 body.name 口径：**必须取自远端路径末段**，不能取本地 `file.name`。
 *
 * 真机 bug：>4MB 图走 content:// 时先落成临时文件 `upload_core_<id>.tmp`，若 body.name 用 `file.name`
 * 就与路径末段（真实图名）不符 → Graph 400 invalidRequest「Name from path does not match name from body」。
 * 小图（直传）body 不带 name，故只有大文件触发（真机只有最大那张失败）。
 */
class UploadSessionNameTest {

    @Test
    fun `取路径末段作为文件名`() {
        assertThat(GraphClientManager.fileNameOfRemotePath("YuMoBox/album/毕设/Image_1.png"))
            .isEqualTo("Image_1.png")
    }

    @Test
    fun `无斜杠时返回原串`() {
        assertThat(GraphClientManager.fileNameOfRemotePath("Image_1.png")).isEqualTo("Image_1.png")
    }

    @Test
    fun `含中文目录也能取到末段`() {
        assertThat(GraphClientManager.fileNameOfRemotePath("YuMoBox/album/布兰利rambley_raccoon/a b.jpg"))
            .isEqualTo("a b.jpg")
    }

    @Test
    fun `末段为空时回退整串`() {
        // 尾部带斜杠属于非法输入，回退整串（不抛错）
        assertThat(GraphClientManager.fileNameOfRemotePath("a/b/")).isEqualTo("a/b/")
    }

    @Test
    fun `JSON 转义反斜杠与双引号`() {
        assertThat(GraphClientManager.jsonEscape("a\"b\\c")).isEqualTo("a\\\"b\\\\c")
    }

    @Test
    fun `普通文件名不被改动`() {
        assertThat(GraphClientManager.jsonEscape("Image_1.png")).isEqualTo("Image_1.png")
    }
}
