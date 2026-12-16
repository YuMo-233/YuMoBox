# FileOperator (com.github.javakam:file.core)

Android 文件操作库，处理文件目录、路径、MimeType、文件大小、移动/重命名/删除等。本项目用于媒体文件操作与隐私相册管理。

## 依赖坐标
```kotlin
// app/build.gradle.kts
implementation("com.github.javakam:file.core:3.9.0@aar")
// 初始化（Application 中）
FileOperator.init(this, BuildConfig.DEBUG)
```

## 核心用法（本项目实际使用）

### 1. FileOperationManager.kt（媒体文件移动/复制/删除）
```kotlin
import ando.file.core.FileUtils

// 移动文件（renameTo 失败时回退到 copyFile，保留元数据）
val copyResult = FileUtils.copyFile(sourceFile, targetFile.parent ?: "", targetFile.name)
FileUtils.deleteFile(sourceFile)
```

### 2. FileRenameManager.kt（文件重命名）
```kotlin
import ando.file.core.FileLogger
import ando.file.core.FileUri
import ando.file.core.FileUtils

// 获取 Uri / 文件名 / 后缀 / 重命名
FileUri.getUriByFile(file)
FileUtils.getFileNameFromUri(uri)
FileUtils.getExtension(uri)
```

### 3. AlbumPrivacyManager.kt（隐私相册管理）
```kotlin
import ando.file.core.FileLogger
// 日志记录 + 目录操作
FileLogger.i("message")
```

## 常用方法速查

| 方法 | 说明 |
|------|------|
| `FileUtils.copyFile(src, dir, name)` | 按路径复制文件，保留元数据 |
| `FileUtils.deleteFile(file)` | 删除文件或目录 |
| `FileUtils.getFileNameFromUri(uri)` | 从 Uri 取文件名 |
| `FileUtils.getExtension(uri)` | 取文件后缀（不含点号） |
| `FileUtils.getExtensionFull(uri)` | 取完整后缀（含点号） |
| `FileUtils.getFileSize(file)` | 文件大小字节数 |
| `FileUtils.getFileOrDirSizeFormatted(path)` | 格式化大小字符串 |
| `FileUtils.getMediaShotTime(uri)` | 取媒体拍摄时间 |
| `FileUri.getUriByFile(file)` | File 转 FileProvider Uri |
| `FileUri.getPathByUri(uri)` | Uri 转文件路径（兼容 API 26） |
| `FileLogger.i/w/e(msg)` | 统一日志 |

## 注意
- 无需混淆，未使用反射
- 可直接 `CV` 需要的单个文件，静态方法为主