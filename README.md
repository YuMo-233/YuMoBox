

# YuMoBox - 智能图片与视频管理应用

## 项目简介

YuMoBox (原名 YuMoFlatImageManager) 是一款功能强大的 Android 图片与视频管理应用，采用现代 Kotlin 语言和 Jetpack Compose 框架开发。应用提供了丰富的图片组织、标签管理、水印添加、安全隐私等功能，帮助用户高效管理手机中的媒体文件。

## 主要功能

### 📁 相册管理
- **智能相册分类**：自动扫描设备中的图片和视频，按文件夹组织
- **自定义相册**：支持创建、重命名、删除自定义相册
- **多种排序方式**：按拍摄时间、修改时间、创建时间、名称、大小等排序
- **网格布局自定义**：支持调整网格列数，适应不同屏幕
- **批量操作**：移动、复制、删除批量媒体文件

### 🏷️ 标签系统
- **层级标签管理**：支持创建多级嵌套标签结构
- **标签引用**：允许一个标签引用其他标签，实现灵活的分类体系
- **标签过滤**：通过标签筛选图片，支持正向过滤和排除过滤
- **标签排序**：自定义标签排序，支持拖拽排序
- **标签组管理**：将标签分组管理，如"未分组"、"旅行"等
- **批量标签操作**：批量为图片添加或移除标签

### 🔒 隐私安全
- **私密相册**：将相册标记为私密，通过 `.nomedia` 文件保护
- **安全模式**：一键切换安全模式，保护隐私内容
- **权限管理**：细粒度的存储权限管理

### 🎨 水印功能
- **文字水印**：添加自定义文字水印，支持字体大小、颜色、透明度
- **图片水印**：添加图片水印，支持缩放和定位
- **预设管理**：保存和加载水印预设，提高效率
- **位置调整**：通过锚点系统精确定位水印位置
- **批量水印**：批量为多张图片添加水印

### 🖼️ 图片查看
- **高清图片浏览**：支持双指缩放、平移、长图显示
- **视频播放**：内置视频播放器，支持小窗和全屏
- **GIF 支持**：流畅播放 GIF 动画
- **图片预览**：快速预览图片信息

### ✨ 高级功能
- **拖拽选择**：支持滑动选择多张图片
- **时间元数据**：查看和修改图片的拍摄时间、修改时间
- **磁盘缓存**：智能图片预加载和缓存
- **配置迁移**：从旧版本平滑迁移配置

## 技术架构

### 核心技术栈
- **语言**：Kotlin
- **UI 框架**：Jetpack Compose
- **架构模式**：MVVM + Clean Architecture
- **异步处理**：Kotlin Coroutines + Flow
- **本地存储**：Room Database
- **依赖注入**：手动管理（轻量级）

### 项目结构

```
app/src/main/java/com/example/yumoflatimagemanager/
├── data/                    # 数据层
│   ├── local/              # Room 数据库相关
│   ├── model/              # 数据模型
│   ├── repo/               # 数据仓库
│   ├── paging/             # 分页加载
│   └── ConfigModels.kt     # 配置模型
├── domain/                  # 领域层
│   └── usecase/            # 用例
├── feature/                # 功能模块
│   └── tag/               # 标签功能
├── media/                  # 媒体处理
│   ├── MediaManager.kt    # 媒体扫描
│   ├── MediaContentManager.kt  # 媒体内容管理
│   ├── FileOperationManager.kt # 文件操作
│   └── WatermarkUtils.kt  # 水印工具
├── ui/                     # 界面层
│   ├── components/        # 可组合组件
│   ├── screens/           # 屏幕组件
│   ├── drawer/            # 侧边栏
│   ├── selection/         # 选择处理
│   ├── theme/             # 主题
│   └── performance/       # 性能优化
├── secure/                 # 安全模块
├── permissions/            # 权限管理
├── startup/                # 启动配置
└── common/                 # 公共工具
```

## 快速开始

### 环境要求
- Android Studio Hedgehog (2023.1.1) 或更高版本
- JDK 21（编译目标仍是 Java 11，但单元测试用的 Robolectric 跑 Android SDK 36 需要 JDK 21；
  路径写在 `gradle.properties` 的 `org.gradle.java.home`，换机器时按需修改）
- Android SDK 26+ (目标 SDK 34)
- Gradle 8.4+

### 构建项目

1. 克隆项目：
```bash
git clone https://github.com/YuMo-233/YuMoBox.git
cd YuMoBox
```

2. 使用 Gradle 构建：
```bash
# Linux/macOS
./gradlew assembleDebug

# Windows
gradlew.bat assembleDebug
```

3. 运行应用：
将生成的 APK 文件安装到 Android 设备上运行。

### 运行测试

项目有三层测试（见 ADR 0029）：纯 JVM 单测、Robolectric 宿主测试（Room/文件/MediaStore/Compose）、
以及 Roborazzi 回归基线截图。统一用一条命令跑（Windows）：

```bat
run-tests.bat                                              :: 跑全部单元测试（手动双击用，结束有响铃+弹窗）
run-tests.bat -Filter TagFileManagerTest                   :: 只跑匹配的测试类
set ROBORAZZI_RECORD=true && run-tests.bat                 :: 录制/更新截图基线
set CI=1 && run-tests.bat                                  :: 无头模式（AI / CI 用，无响铃弹窗、直接退出）
set CI=1 && run-tests.bat -Filter FooTest -Summary         :: 失败时直接列出挂掉的用例
```

或直接用 Gradle：

```bash
./gradlew :app:testDebugUnitTest
```

说明：
- 首次运行会下载 Robolectric 的 Android 框架包（约 100MB，走阿里云镜像），之后走缓存。
- 测试报告在 `app/build/reports/tests/testDebugUnitTest/index.html`。
- 截图基线在 `app/src/test/roborazzi-baselines/`（目录名不可改为 screenshots/，会被 `.gitignore` 吞掉）。
- **Robolectric 不能替代 release 冒烟**：它跑在 JVM、不走 R8，抓不到 R8 收缩/混淆导致的行为差异
  （见 ADR 0009/0029）。发布前仍需按老流程手动冒烟 release 包。

### 签名配置
签名密钥不入库。需要构建发布/benchmark/chroma 变体时：
1. 复制根目录 `keystore.properties.example` 为 `keystore.properties`（该文件已在 `.gitignore` 排除）；
2. 填入密钥库绝对路径（建议放在仓库外的私有目录）、密码与别名；
3. 缺该配置时仅 debug 变体可用，其余变体产物未签名。

开发调试使用默认 debug 签名，无需任何配置。

## 模块说明

### 媒体管理模块 (`media/`)
负责扫描和管理设备中的图片和视频文件，支持实时监听媒体库变化。

### 标签模块 (`feature/tag/`)
提供完整的标签 CRUD 操作，支持标签引用、过滤、排序等功能。

### 水印模块 (`media/WatermarkUtils.kt`, `feature/watermark/`)
实现水印的添加、预览和批量处理功能。

### 安全模块 (`secure/`)
处理私密相册和安全模式的切换，保护用户隐私。

### UI 模块 (`ui/`)
包含所有 Jetpack Compose 界面组件，采用 Material 3 设计规范。

## 配置说明

### 存储权限
应用需要以下权限：
- `READ_EXTERNAL_STORAGE`：读取媒体文件
- `WRITE_EXTERNAL_STORAGE`（Android 10 以下）：写入媒体文件
- `READ_MEDIA_IMAGES`：读取图片（Android 13+）
- `READ_MEDIA_VIDEO`：读取视频（Android 13+）
- `MANAGE_EXTERNAL_STORAGE`：管理所有文件（Android 11+ 需要）

### 数据存储
- **数据库**：Room 数据库存储标签、标签引用、媒体关联等信息
- **配置**：JSON 格式的配置文件存储应用设置
- **缓存**：启动缓存和图片缓存提升性能

## 贡献指南

欢迎贡献代码或提出建议！请通过 GitHub 的 Issue 或 Pull Request 参与项目。

## 许可证

本项目采用 Apache License 2.0 许可证。

## 更新日志

### 最新版本
- 优化图片加载性能
- 改进标签系统的响应式更新
- 新增批量水印功能
- 修复已知问题

## 联系方式

- 项目地址：https://github.com/YuMo-233/YuMoBox
- 问题反馈：请在 GitHub Issues 中提交

---

*YuMoBox - 让图片管理更智能、更安全*