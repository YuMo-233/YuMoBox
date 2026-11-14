package com.example.yumoflatimagemanager.feature.mediaops.manager

import com.example.yumoflatimagemanager.data.ImageItem

/**
 * 移动操作的**路由纯函数**（无 IO，便于单测/变异测试）。
 *
 * 背景：移动一张图，本机视角有三种处理方式——纯云图且目标是云相册时**直接云端 move**
 * （Graph PATCH parentReference，不下载不落本地）；纯云图但目标是纯本地相册时**先下载再搬**
 * （目标没有云端目录，只能落本地）；本地已存在的图**本地搬文件**（云端那份由
 * [com.example.yumoflatimagemanager.sync.media.CloudMediaMover] 收尾）。
 *
 * 抽成纯函数是为了把"哪种图走哪条路"这条判定从 [CopyMoveOperations] 的协程里拎出来锁死。
 */
enum class MoveRoute {
    /** 纯云图 + 目标是云相册：直接云端 move，跳过下载与本地搬文件。 */
    CLOUD_ONLY_VIA_CLOUD,
    /** 纯云图 + 目标是纯本地相册：先下载到本地再搬（目标没有云端目录）。 */
    DOWNLOAD_THEN_LOCAL,
    /** 本地已有文件：本地搬文件（云端那份由 CloudMediaMover 收尾）。 */
    LOCAL_MOVE
}

/**
 * 判定单张图该怎么移动。
 * @param isCloudOnly 该图是否纯云（本机无文件）。**必须**是纯云且目标云相册才走云端直连——
 *        若误把本地图也走云端 move，会丢掉本地副本。
 * @param targetCloudLinked 目标相册是否云相册（纯云相册，或已接入云端的本地相册）。
 */
fun routeMoveItem(isCloudOnly: Boolean, targetCloudLinked: Boolean): MoveRoute = when {
    !isCloudOnly -> MoveRoute.LOCAL_MOVE
    targetCloudLinked -> MoveRoute.CLOUD_ONLY_VIA_CLOUD
    else -> MoveRoute.DOWNLOAD_THEN_LOCAL
}

/**
 * 把移动快照拆成「纯云图」与「其余（本地图）」两组。
 * 纯云图里目标为云相册的那部分可直接云端 move，其余（本地图 + 目标非云时的纯云图）走下载/本地搬。
 * @return Pair(纯云图, 本地图)
 */
fun splitMoveSnapshot(snapshot: List<ImageItem>): Pair<List<ImageItem>, List<ImageItem>> {
    val cloudOnly = ArrayList<ImageItem>()
    val local = ArrayList<ImageItem>()
    for (img in snapshot) {
        if (img.isCloudOnly) cloudOnly.add(img) else local.add(img)
    }
    return cloudOnly to local
}
