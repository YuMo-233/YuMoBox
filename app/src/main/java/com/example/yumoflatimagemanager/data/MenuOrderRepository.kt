package com.example.yumoflatimagemanager.data

import android.content.Context

/**
 * 多选底部菜单 DIY 顺序的持久化仓库（基于 [PreferencesManager]）。
 *
 * 只做「读→合并默认」与「写」两件事，排序合法性全部交给 [MenuOrderLogic] 纯函数，
 * 便于 JVM 单测覆盖边界（缺项、重复、超 4、脏数据）。
 */
class MenuOrderRepository private constructor(context: Context) {

    private val prefs = PreferencesManager.getInstance(context.applicationContext)

    /** 读取某页面布局；无保存/脏数据时退回默认（=改造前现状），保证零变化。 */
    fun load(pageKey: String): MenuOrderLogic.MenuLayout {
        val raw = prefs.getString(pageKey, "")
        return MenuOrderLogic.parse(raw, MenuOrderLogic.defaultLayout(pageKey))
    }

    /** 同步落盘，防止拖完菜单立即杀进程丢序。 */
    fun save(pageKey: String, layout: MenuOrderLogic.MenuLayout) {
        prefs.putStringSync(pageKey, MenuOrderLogic.serialize(layout))
    }

    companion object {
        @Volatile
        private var INSTANCE: MenuOrderRepository? = null

        fun getInstance(context: Context): MenuOrderRepository {
            val tmp = INSTANCE
            if (tmp != null) return tmp
            synchronized(this) {
                val created = MenuOrderRepository(context)
                INSTANCE = created
                return created
            }
        }

        /** 测试专用：丢弃单例，让下个用例拿到指向干净 SharedPreferences 的新实例。 */
        @androidx.annotation.VisibleForTesting
        internal fun resetForTest() {
            INSTANCE = null
        }
    }
}
