package com.example.yumoflatimagemanager.data

/**
 * 相册类型枚举
 */
enum class AlbumType {
    /**
     * 主要相册（如全部图片、视频、相机、截图等）
     */
    MAIN,
    
    /**
     * 自定义相册
     */
    CUSTOM,
    
    /**
     * 系统相册（由系统创建和管理的相册）
     */
    SYSTEM,

    /**
     * 分类相册（由用户配置包含多个子相册内容的聚合相册）
     */
    GROUPED
}