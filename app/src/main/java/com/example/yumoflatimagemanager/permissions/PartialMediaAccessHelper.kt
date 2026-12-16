package com.example.yumoflatimagemanager.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Android 14(34)+「仅可访问所选照片」（部分授权）检测。
 *
 * 为什么单独一个 helper、而不塞进 [PermissionsManager]：该文件是权限申请的唯一出口（红线不改），
 * 本类只做**只读探测**，不申请任何权限、不碰 XXPermissions，对外语义零侵入。
 *
 * 判定口径（与官方文档一致、顺序敏感，先查全量）：
 * - SDK < 34：不存在该语义，恒 false（≤32 走 READ_EXTERNAL_STORAGE，33 只有全量 READ_MEDIA_*）。
 * - 全量成立 = READ_MEDIA_IMAGES 或 READ_MEDIA_VIDEO 任一已授予。
 * - 部分授权 = SDK >= 34，且全量**不成立**，且 READ_MEDIA_VISUAL_USER_SELECTED 已授予。
 *
 * 部分授权下 MediaStore 用同一套 projection/selection，系统只返回被用户勾选的那些条目，
 * 所以扫描结果"看起来"就是本机相册的一小部分——不报错、也不全。本类用于让 UI 能识别这种状态，
 * 给出「管理/重新选择照片」入口，而不是让用户以为照片丢了。
 */
object PartialMediaAccessHelper {

    /** READ_MEDIA_VISUAL_USER_SELECTED 是 API 34 才有的权限常量，这里用字符串以兼容低版本编译期引用。 */
    private const val PERMISSION_READ_MEDIA_VISUAL_USER_SELECTED =
        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"

    /**
     * 纯函数判定（不依赖 Context / SDK，便于纯 JVM 单测）：给定 SDK 与三个授权位，返回是否处于部分授权。
     */
    fun isPartialAccess(
        sdkInt: Int,
        fullImagesGranted: Boolean,
        fullVideoGranted: Boolean,
        visualUserSelectedGranted: Boolean
    ): Boolean {
        if (sdkInt < 34) return false
        if (fullImagesGranted || fullVideoGranted) return false
        return visualUserSelectedGranted
    }

    /** 读真实权限状态判定当前是否部分授权。 */
    fun isPartialAccess(context: Context): Boolean = isPartialAccess(
        sdkInt = Build.VERSION.SDK_INT,
        fullImagesGranted = isGranted(context, Manifest.permission.READ_MEDIA_IMAGES),
        fullVideoGranted = isGranted(context, Manifest.permission.READ_MEDIA_VIDEO),
        visualUserSelectedGranted = isGranted(context, PERMISSION_READ_MEDIA_VISUAL_USER_SELECTED)
    )

    private fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
