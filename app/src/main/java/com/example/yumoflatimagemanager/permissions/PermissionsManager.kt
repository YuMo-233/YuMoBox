package com.example.yumoflatimagemanager.permissions

import android.content.Context
import android.os.Build
import androidx.fragment.app.FragmentActivity
import com.example.yumoflatimagemanager.AppApplication
import com.hjq.permissions.OnPermissionCallback
import com.hjq.permissions.XXPermissions
import com.hjq.permissions.permission.PermissionLists
import com.hjq.permissions.permission.base.IPermission

/**
 * 权限管理器：底层改为 XXPermissions 28.3。
 *
 * - 媒体读取权限（READ_MEDIA_IMAGES/VIDEO，框架按 SDK 自动降级为 READ_EXTERNAL_STORAGE、
 *   或 Android 10 以下的 READ+WRITE）。
 * - 特殊权限 MANAGE_EXTERNAL_STORAGE（框架内部处理 Android 11+ → Environment.isExternalStorageManager，
 *   Android 10 → legacy storage，Android 10 以下自动换 READ+WRITE）。
 *
 * 框架硬约束：MANAGE_EXTERNAL_STORAGE 不能与媒体类权限（READ_MEDIA_*、READ_EXTERNAL_STORAGE、
 * WRITE_EXTERNAL_STORAGE）同批请求（checkSelfByRequestPermissions 会抛 IllegalArgumentException），故分两批。
 *
 * 宿主 Activity 必须是 FragmentActivity（AppCompatActivity 即其子类），否则框架会走系统
 * app.Fragment 分支（有 AbstractMethodError 历史问题）。
 */
object PermissionsManager {

    /** 媒体读取权限。 */
    private fun mediaPermissions(): List<IPermission> = listOf(
        PermissionLists.getReadMediaImagesPermission(),
        PermissionLists.getReadMediaVideoPermission()
    )

    /** MANAGE_EXTERNAL_STORAGE 特殊权限。 */
    private fun manageAllFilesPermissions(): List<IPermission> = listOf(
        PermissionLists.getManageExternalStoragePermission()
    )

    fun hasRequiredPermissions(context: Context): Boolean {
        return XXPermissions.isGrantedPermissions(context, mediaPermissions())
    }

    fun needsManageAllFilesPermission(context: Context): Boolean {
        // R+ 才有 MANAGE_EXTERNAL_STORAGE 语义；低版本框架自身会降级为普通存储权限，不需要走设置页
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return !XXPermissions.isGrantedPermissions(context, manageAllFilesPermissions())
    }

    fun isManageAllFilesGranted(): Boolean {
        return XXPermissions.isGrantedPermissions(
            AppApplication.appContext,
            manageAllFilesPermissions()
        )
    }

    /** 跳转系统「管理所有文件」设置页（框架按机型选择 intent）。 */
    fun openManageAllFilesPermissionSettings(context: Context) {
        XXPermissions.startPermissionActivity(context, manageAllFilesPermissions())
    }

    /** 跳转媒体权限设置页（框架按机型组装权限页 intent）。 */
    fun openMediaPermissionSettings(activity: FragmentActivity) {
        XXPermissions.startPermissionActivity(activity, mediaPermissions())
    }

    /**
     * 用框架发起媒体读取权限请求。
     *
     * never（永久拒绝）判定必须由框架发起请求后再判：框架内部有
     * AlreadyRequestPermissionsManager 记录本次运行已申请过该权限，
     * 否则 shouldShowRequestPermissionRationale 恒 false 会导致误判。
     */
    fun requestMediaPermissions(
        activity: FragmentActivity,
        onResult: (granted: Boolean, never: Boolean) -> Unit
    ) {
        XXPermissions.with(activity)
            .permissions(mediaPermissions())
            .request(object : OnPermissionCallback {
                override fun onPermissionResult(
                    grantedList: MutableList<IPermission>,
                    deniedList: MutableList<out IPermission>
                ) {
                    if (deniedList.isEmpty()) {
                        onResult(true, false)
                    } else {
                        val never = XXPermissions.isDoNotAskAgainPermissions(activity, deniedList)
                        onResult(false, never)
                    }
                }
            })
    }

    /**
     * 用框架发起 MANAGE_EXTERNAL_STORAGE 请求：框架会跳到系统设置页，用户返回后回调结果。
     * 注意：不可与媒体权限同批请求。
     */
    fun requestManageAllFilesPermission(
        activity: FragmentActivity,
        onResult: (granted: Boolean, never: Boolean) -> Unit
    ) {
        XXPermissions.with(activity)
            .permissions(manageAllFilesPermissions())
            .request(object : OnPermissionCallback {
                override fun onPermissionResult(
                    grantedList: MutableList<IPermission>,
                    deniedList: MutableList<out IPermission>
                ) {
                    onResult(deniedList.isEmpty(), false)
                }
            })
    }

}
