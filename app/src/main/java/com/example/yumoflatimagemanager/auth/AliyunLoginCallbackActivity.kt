package com.example.yumoflatimagemanager.auth

import android.app.Activity
import android.os.Bundle

/**
 * 系统浏览器登录回跳入口（Item 469 任务一，对齐 OneDrive 的 BrowserTabActivity）。
 *
 * 官方 OAuth 授权页完成后，浏览器按自定义 scheme（aliyunlogin://oauth/callback?code=...）
 * 拉起本 Activity；这里只把回调地址发布到 [AliyunLoginRedirectBus]，登录页订阅后完成换码，
 * 不在这里做任何网络或落库动作，也不记录明文令牌。
 */
class AliyunLoginCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.dataString?.let { AliyunLoginRedirectBus.publish(it) }
        finish()
    }
}
