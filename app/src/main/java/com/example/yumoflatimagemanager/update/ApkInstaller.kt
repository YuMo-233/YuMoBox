package com.example.yumoflatimagemanager.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

/**
 * 系统安装入口：FileProvider 出 content:// + ACTION_VIEW；缺「安装未知应用」权限时先引导去授权。
 * FileProvider 复用 AndroidManifest 已有的 `${applicationId}.fileprovider`（外部 files-path 已覆盖）。
 */
object ApkInstaller {

    private const val TAG = "ApkInstaller"
    private const val MIME_APK = "application/vnd.android.package-archive"

    fun canInstall(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.packageManager.canRequestPackageInstalls() else true

    /** 打开本应用的「安装未知应用」授权页。 */
    fun openUnknownSourcesSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { Log.w(TAG, "打开未知来源授权页失败: ${it.message}") }
    }

    /** @return true 已拉起系统安装器；false 缺权限（已引导授权）或拉起失败。 */
    fun install(context: Context, apk: File): Boolean {
        if (!apk.exists() || apk.length() <= 0L) {
            Log.w(TAG, "APK 文件不存在或为空，无法安装")
            return false
        }
        if (!canInstall(context)) {
            openUnknownSourcesSettings(context)
            return false
        }
        return runCatching {
            val uri: Uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", apk)
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, MIME_APK)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrElse {
            Log.w(TAG, "拉起安装器失败: ${it.message}")
            false
        }
    }
}
