package com.example.yumoflatimagemanager.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.SimpleImageEngine
import com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CloudPreviewGridTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `方格完整显示云图的头尾并保留宽高比`() {
        val uri = CloudUri.of("portrait-grid")
        val photo = ImageItem("portrait", uri, albumId = "cloud", cloudState = CloudState.CLOUD_ONLY)
        val preview = Bitmap.createBitmap(150, 300, Bitmap.Config.ARGB_8888)
        Canvas(preview).apply {
            drawColor(Color.GREEN)
            drawRect(0f, 0f, 150f, 60f, Paint().apply { color = Color.RED })
            drawRect(0f, 240f, 150f, 300f, Paint().apply { color = Color.BLUE })
        }
        putLowResThumbnailCache(uri, SimpleImageEngine.getGridImageSize(4), preview)
        try {
            lateinit var host: android.view.View
            compose.setContent {
                host = LocalView.current
                Box(Modifier.width(180.dp).testTag("cell")) {
                    SimplifiedImageCard(photo, {}, {}, false, false, loadMode = ScrollLoadMode.HOLD)
                }
            }
            val bounds = compose.onNodeWithTag("cell").fetchSemanticsNode().boundsInRoot
            val cell = Bitmap.createBitmap(bounds.width.toInt(), bounds.height.toInt(), Bitmap.Config.ARGB_8888)
            compose.runOnIdle {
                val canvas = Canvas(cell)
                canvas.translate(-bounds.left, -bounds.top)
                host.draw(canvas)
            }
            val x = cell.width / 2
            assertEquals(Color.RED, cell.getPixel(x, cell.height / 10))
            assertEquals(Color.BLUE, cell.getPixel(x, cell.height * 9 / 10))
            val width = (0 until cell.width).count { cell.getPixel(it, cell.height / 2) == Color.GREEN }
            assertEquals(cell.height / 2.0, width.toDouble(), 2.0)
        } finally {
            invalidateImageCachesFor(uri)
        }
    }
}
