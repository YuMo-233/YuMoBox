# PhotoView (com.github.chrisbanes:PhotoView)

图片缩放/平移/双击缩放的 Android 图片查看库。本项目用于查看器页面的图片交互。

## 依赖坐标
```kotlin
// gradle/libs.versions.toml
photoView = { group = "com.github.chrisbanes", name = "PhotoView", version.ref = "photoView" }

// app/build.gradle.kts
implementation(libs.photo.view)
```

## 核心用法（本项目实际使用）

### 1. PhotoViewerActivity.kt (主查看器)
```kotlin
val photoView = findViewById<PhotoView>(R.id.photo_view)
photoView.setMaximumScale(3.0f)
photoView.setMinimumScale(0.5f)
photoView.setZoomTransitionDuration(300)
// 用 Glide/Coil 加载图片
Glide.with(this).load(uri).into(photoView)
```

### 2. EdgeSwipeFrameLayout.kt (边缘滑动关闭手势)
```kotlin
import com.github.chrisbanes.photoview.PhotoView
// 仅作类型引用，配合自定义手势
```

### 3. WatermarkPreviewActivity.kt (水印预览)
```kotlin
import com.github.chrisbanes.photoview.PhotoView
// 预览水印效果时复用 PhotoView 的缩放交互
```

## 关键 API
| 方法 | 说明 |
|------|------|
| `setMaximumScale(float)` | 最大缩放倍数（本项 3.0f） |
| `setMinimumScale(float)` | 最小缩放倍数（本项 0.5f） |
| `setZoomTransitionDuration(int)` | 缩放动画时长 ms（本项 300） |
| `setOnScaleChangeListener` | 监听缩放变化（本项目未使用） |
| `setOnPhotoTapListener` | 监听图片点击（本项目未使用） |

## 注意
- 项目查看器主逻辑在 `PhotoViewerActivity.kt`，已集成手势处理、双击缩放、边缘滑动关闭等
- 与 Glide/Coil 无缝配合，直接 `.into(photoView)`