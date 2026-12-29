package com.example.yumoflatimagemanager.ui.components

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.request.ErrorResult
import coil.result
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.feature.viewer.ViewerDecodeQueue
import com.example.yumoflatimagemanager.media.SizeTierTable
import com.example.yumoflatimagemanager.sync.media.CloudViewUriMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class ViewerEntryTest {
    private val images = (1..3).map { Uri.parse("content://viewer.test/images/media/$it") }

    private fun open(items: List<Uri> = images, position: Int = 1) =
        Robolectric.buildActivity(Activity::class.java).create().let { launcher ->
            PhotoViewerActivity.start(launcher.get(), items, position)
            val intent = shadowOf(launcher.get()).nextStartedActivity
            launcher.destroy()
            Robolectric.buildActivity(PhotoViewerActivity::class.java, intent).create()
        }

    private val PhotoViewerActivity.pages
        get() = findViewById<ViewPager2>(R.id.pager).adapter as PhotoViewerActivity.PhotoPagerAdapter

    @Test
    fun firstLayoutDoesNotWaitForBusyMediaProvider() {
        val provider = BusyProvider()
        ShadowContentResolver.registerProviderInternal("viewer.test", provider)
        val viewer = open()
        try {
            val adapter = viewer.get().pages
            val start = System.nanoTime()
            for (index in listOf(1, 0, 2)) adapter.getItemViewType(index)
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            assertEquals("首屏被媒体查询阻塞 ${elapsed}ms", 0, provider.mainThreadCalls)
        } finally {
            provider.release.countDown()
            viewer.destroy()
        }
    }

    @Test
    fun lateDestroyDoesNotCancelNewlyBoundPage() {
        val previous = open()
        val next = open()
        val pager = next.get().findViewById<ViewPager2>(R.id.pager)
        val adapter = next.get().pages
        val holder = adapter.createViewHolder(pager, adapter.getItemViewType(1))
            as PhotoViewerActivity.PhotoPagerAdapter.PhotoViewHolder
        adapter.bindViewHolder(holder, 1)
        previous.destroy()
        try {
            assertFalse("新页面等待中的解码被旧页面取消", holder.decodeToken.isCancelled())
        } finally {
            next.destroy()
        }
        assertTrue(holder.decodeToken.isCancelled())
    }

    @Test
    fun currentPageShowsGridBitmapBeforeProviderResponds() {
        val provider = BusyProvider()
        ShadowContentResolver.registerProviderInternal("viewer.test", provider)
        val preview = Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888)
        putLowResThumbnailCache(images[1], SizeTierTable.gridPx(5), preview)
        val viewer = open()
        try {
            val pager = viewer.get().findViewById<ViewPager2>(R.id.pager)
            val adapter = viewer.get().pages
            val holder = adapter.createViewHolder(pager, adapter.getItemViewType(1))
                as PhotoViewerActivity.PhotoPagerAdapter.PhotoViewHolder
            adapter.bindViewHolder(holder, 1)
            assertSame(preview, (holder.photoView.drawable as? BitmapDrawable)?.bitmap)
            val first = holder.decodeToken
            adapter.onViewRecycled(holder)
            assertTrue(first.isCancelled())
            adapter.onBindViewHolder(holder, 0)
            assertFalse(holder.decodeToken.isCancelled())
            assertNotSame(preview, (holder.photoView.drawable as? BitmapDrawable)?.bitmap)
            assertFalse(preview.isRecycled)
        } finally {
            provider.release.countDown()
            viewer.destroy()
            clearLowResThumbnailCache()
        }
    }

    @Test
    fun knownVideosAndGifFilesChooseTheirPlayerWithoutProbing() {
        val viewer = open()
        try {
            val activity = viewer.get()
            val adapter = activity.PhotoPagerAdapter(listOf(
                Uri.parse("content://media/external/video/media/7"),
                Uri.parse("file:///Pictures/a.GIF"),
            ), 0)
            val pager = activity.findViewById<ViewPager2>(R.id.pager)
            assertTrue(adapter.createViewHolder(pager, adapter.getItemViewType(0))
                is PhotoViewerActivity.PhotoPagerAdapter.VideoViewHolder)
            assertTrue(adapter.createViewHolder(pager, adapter.getItemViewType(1))
                is PhotoViewerActivity.GifViewHolder)
        } finally {
            viewer.destroy()
        }
    }

    @Test
    fun unknownContentResolvesToGifWithoutBlockingLayout() {
        val provider = BusyProvider("image/gif")
        ShadowContentResolver.registerProviderInternal("viewer.test", provider)
        val viewer = open()
        try {
            val pager = viewer.get().findViewById<ViewPager2>(R.id.pager)
            val adapter = viewer.get().pages
            val holder = adapter.createViewHolder(pager, adapter.getItemViewType(1))
                as PhotoViewerActivity.PhotoPagerAdapter.PhotoViewHolder
            adapter.bindViewHolder(holder, 1)
            assertEquals(0, provider.mainThreadCalls)
            provider.release.countDown()
            // 单线程交互队列中的后续任务开始，意味着该页的探测结果已经发给主线程。
            val posted = CountDownLatch(1)
            ViewerDecodeQueue.submit(holder.decodeToken, interactive = true, onResult = {}) {
                posted.countDown()
            }
            assertTrue(posted.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(adapter.createViewHolder(pager, adapter.getItemViewType(1))
                is PhotoViewerActivity.GifViewHolder)
            assertEquals(0, provider.mainThreadCalls)
        } finally {
            provider.release.countDown()
            viewer.destroy()
        }
    }

    @Test
    @Config(sdk = [33])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun originalIsShownWhileSystemThumbnailIsBlocked() {
        withTestImage { provider, photo ->
            awaitFrame("原图仍在等待缩略图") {
                photo.drawable?.intrinsicWidth == 320 && provider.requested.count == 0L
            }
        }
    }

    @Test
    @Config(sdk = [33])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun failedOriginalKeepsThumbnailThatArrivedDuringRequest() {
        withTestImage(failOriginal = true) { provider, photo ->
            awaitFrame("读取原图时未显示系统缩略图") {
                provider.loading.count == 0L && photo.drawable is FilterCrossfadeBitmapDrawable
            }
            val thumbnail = photo.drawable
            provider.release.countDown()
            awaitFrame("原图请求没有结束") { photo.result is ErrorResult }
            assertSame("读取原图失败后丢失了缩略图", thumbnail, photo.drawable)
        }
    }

    @Test
    @Config(sdk = [33], qualifiers = "w411dp-h891dp-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun delayedCloudOriginalKeepsLatestGesture() = checkDelayedCloudOriginal(switchPage = false)

    @Test
    @Config(sdk = [33], qualifiers = "w411dp-h891dp-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun delayedCloudOriginalCannotMoveAnotherPage() = checkDelayedCloudOriginal(switchPage = true)

    private fun checkDelayedCloudOriginal(switchPage: Boolean) {
        val cache = org.robolectric.RuntimeEnvironment.getApplication().cacheDir
        fun picture(w: Int, h: Int): File {
            val file = File.createTempFile("zoom", ".png", cache)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            return file
        }
        val preview = picture(150, 300)
        val original = picture(602, 1200)
        val other = picture(420, 360)
        // Windows 下 Uri.fromFile 会把盘符当作主机名。让测试中的文件按安卓的读流方式打开。
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val resolver = shadowOf(context.contentResolver)
        resolver.registerInputStreamSupplier(Uri.fromFile(original)) { original.inputStream() }
        fun previewUri(file: File): Uri {
            val address = Uri.parse("content://viewer.preview/${file.name}")
            resolver.registerInputStreamSupplier(address) { file.inputStream() }
            return address
        }
        val uri = previewUri(preview)
        CloudViewUriMap.register(uri.toString(), preview.name)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val previous = PhotoViewerActivity.cloudOriginalResolver
        PhotoViewerActivity.cloudOriginalResolver = { request ->
            if (request == uri) {
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
                original
            } else null
        }
        val viewer = open(listOf(uri, previewUri(other)), 0)
        try {
            viewer.start().resume().visible()
            val pager = viewer.get().findViewById<ViewPager2>(R.id.pager)
            val recycler = pager.getChildAt(0) as RecyclerView
            fun page(index: Int) = (recycler.findViewHolderForAdapterPosition(index)
                as? PhotoViewerActivity.PhotoPagerAdapter.PhotoViewHolder)?.photoView
            awaitFrame("云预览未就绪") {
                val view = page(0) ?: return@awaitFrame false
                (view.result as? ErrorResult)?.let { throw AssertionError("缩略图读取异常 $uri", it.throwable) }
                view.result is coil.request.SuccessResult
            }
            assertTrue("预览类型为 ${page(0)?.drawable}", page(0)?.drawable is FilterCrossfadeBitmapDrawable)
            val first = checkNotNull(page(0))
            first.setScale(first.maximumScale, first.width * 0.28f, first.height * 0.7f, false)
            awaitFrame("没有触发云原图请求") { started.count == 0L }
            if (switchPage) {
                pager.setCurrentItem(1, false)
                awaitFrame("相邻页未就绪") { page(1)?.result is coil.request.SuccessResult }
                assertEquals(1f, first.scale, 0.001f)
            }
            val current = checkNotNull(page(pager.currentItem))
            current.setScale(3f, current.width * 0.68f, current.height * 0.38f, false)
            val bar = viewer.get().findViewById<android.view.View>(R.id.viewer_bottom_bar)
            assertEquals("放大后底栏应隐藏", android.view.View.GONE, bar.visibility)
            val before = android.graphics.RectF(current.displayRect!!)
            val x = current.width / 2f
            val y = current.height / 2f
            val u = (x - before.left) / before.width()
            val v = (y - before.top) / before.height()
            release.countDown()
            awaitFrame("原图未完成替换") {
                (first.drawable as? FilterCrossfadeBitmapDrawable)?.bitmapWidth == 602
            }
            assertEquals("后台页面的原图不能改变当前页底栏", android.view.View.GONE, bar.visibility)
            repeat(3) {
                current.requestLayout()
                shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
                val after = current.displayRect!!
                assertEquals(3f, current.scale, 0.001f)
                assertEquals(x, after.left + u * after.width(), 0.5f)
                assertEquals(y, after.top + v * after.height(), 0.5f)
            }
            if (switchPage) assertEquals(1f, first.scale, 0.001f)
        } finally {
            release.countDown()
            PhotoViewerActivity.cloudOriginalResolver = previous
            viewer.pause().stop().destroy()
            listOf(preview, original, other).forEach { it.delete() }
        }
    }

    @Test fun rebindingSamePageKeepsZoomUntilRecycled() {
        val viewer = open()
        val adapter = viewer.get().pages
        val pager = viewer.get().findViewById<ViewPager2>(R.id.pager)
        val holder = adapter.createViewHolder(pager, adapter.getItemViewType(1))
            as PhotoViewerActivity.PhotoPagerAdapter.PhotoViewHolder
        try {
            adapter.bindViewHolder(holder, 1)
            val photo = holder.photoView
            photo.layout(0, 0, 1080, 1920)
            photo.setImageBitmap(Bitmap.createBitmap(150, 300, Bitmap.Config.ARGB_8888))
            photo.setScale(3f, 420f, 1400f, false)
            val first = holder.decodeToken
            adapter.onBindViewHolder(holder, 1)
            assertEquals(3f, photo.scale, 0.001f)
            assertSame(first, holder.decodeToken)
            adapter.onViewRecycled(holder)
            adapter.onBindViewHolder(holder, 1)
            assertNotSame(first, holder.decodeToken)
            assertEquals(1f, photo.scale, 0.001f)
            photo.setScale(2f, false)
            adapter.onBindViewHolder(holder, 0)
            assertEquals(1f, photo.scale, 0.001f)
        } finally {
            viewer.destroy()
        }
    }

    @Test
    @Config(sdk = [33])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun successfulLoadKeepsZoomOnEarlyThumbnail() {
        withTestImage(delayOriginal = true) { provider, view ->
            val photo = view as com.github.chrisbanes.photoview.PhotoView
            awaitFrame("缩略图需先于原图显示") {
                provider.loading.count == 0L && photo.drawable is FilterCrossfadeBitmapDrawable
            }
            photo.setScale(2f, photo.width * 0.32f, photo.height * 0.55f, false)
            val before = android.graphics.RectF(photo.displayRect!!)
            provider.release.countDown()
            awaitFrame("原图没有到达") { photo.result is coil.request.SuccessResult }
            shadowOf(Looper.getMainLooper()).idleFor(350, TimeUnit.MILLISECONDS)
            assertEquals(2f, photo.scale, 0.001f)
            assertEquals(before.left, photo.displayRect!!.left, 0.5f)
            assertEquals(before.top, photo.displayRect!!.top, 0.5f)
        }
    }

    private fun awaitFrame(message: String, condition: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < until) {
            main.idleFor(32, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError(message)
    }

    private fun withTestImage(
        failOriginal: Boolean = false,
        delayOriginal: Boolean = false,
        check: (SlowThumbnailProvider, android.widget.ImageView) -> Unit,
    ) {
        val provider = Robolectric.buildContentProvider(SlowThumbnailProvider::class.java)
            .create("viewer.slow").get()
        provider.delayOriginal = delayOriginal
        provider.failOriginal = failOriginal
        val original = File.createTempFile("viewer-original", ".png", provider.context!!.cacheDir)
        provider.original = original
        original.outputStream().use { out ->
            val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.RED)
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        // 每次使用独立地址，避免前一次成功请求的内存缓存绕过实际读取。
        val viewer = open(listOf(Uri.parse("content://viewer.slow/images/${original.name}")), 0)
        try {
            viewer.start().resume().visible()
            shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
            check(provider, viewer.get().findViewById(R.id.photo_view))
        } finally {
            provider.release.countDown()
            viewer.pause().stop().destroy()
            original.delete()
        }
    }

    class SlowThumbnailProvider : BusyProvider() {
        lateinit var original: File
        val requested = CountDownLatch(1)
        override fun getType(uri: Uri) = "image/png"

        var delayOriginal = false
        var failOriginal = false
        private val opens = java.util.concurrent.atomic.AtomicInteger()
        val loading = CountDownLatch(1)

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            // 第一次打开供文件头探测，等缩略图已显示再让原图请求结束。
            if ((failOriginal || delayOriginal) && opens.incrementAndGet() > 1) {
                loading.countDown()
                release.await(10, TimeUnit.SECONDS)
                if (failOriginal) throw java.io.FileNotFoundException(uri.toString())
            }
            return ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor? {
            if (opts?.containsKey(ContentResolver.EXTRA_SIZE) == true) {
                requested.countDown()
                if (failOriginal || delayOriginal) {
                    val fd = ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_ONLY)
                    return AssetFileDescriptor(fd, 0, original.length())
                }
                release.await(10, TimeUnit.SECONDS)
                return null
            }
            return super.openTypedAssetFile(uri, mimeTypeFilter, opts)
        }
    }

    open class BusyProvider(private val mime: String = "image/jpeg") : ContentProvider() {
        val release = CountDownLatch(1)
        var mainThreadCalls = 0

        override fun getType(uri: Uri): String {
            if (Looper.myLooper() === Looper.getMainLooper()) mainThreadCalls++
            release.await(100, TimeUnit.MILLISECONDS)
            return mime
        }

        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
                            selectionArgs: Array<out String>?) = 0
    }
}
