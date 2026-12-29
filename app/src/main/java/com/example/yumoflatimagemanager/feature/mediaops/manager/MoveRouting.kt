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
/**
 * 移动的**逐张**收尾判定（纯函数，无 IO，便于单测/变异测试）。
 *
 * 两次「按图 vs 按批」的判定都在这里锁死，禁止散落在协程里：
 *
 * 1. [localMoveSubset]：本地搬成功的子集。只有它才允许收尾云端——
 *    本地没搬成功的那张若也去删云端源，就是**本地没了、云端也没了**（丢图红线）。
 *    旧实现在 `OperationResult.success` 时把**整批**交给云端，只要一张搬成功就整批删源。
 * 2. [splitResolvableCloudItems]：拿不到云端句柄的项。云端定位只认「图自带 remoteId」与
 *    「落点表按磁盘路径精确命中」两级；按文件名回查会**猜着删**（同名文件必错一个），已删除。
 *    私密相册同理：相册名不带 `.`，只有本地落点目录才带（`.名`），故绝不按路径段拼 `album/.名` 去猜。
 */

/**
 * 本地搬成功后**真正允许收尾云端**的项：只取 [finalNames]（= 真正搬成功、并给出落地文件名的那些）里的。
 * 重名改名的项 key 仍是原 image.id，天然包含在内；本地失败的项不在 [finalNames] 里，一律不碰云端。
 * @param localImages 参与本地搬的项（已云图落地后）。
 * @param finalNames 本地搬结果的操作级映射：key = 原 image.id，value = 最终文件名。
 */
fun localMoveSubset(localImages: List<ImageItem>, finalNames: Map<String, String>): List<ImageItem> =
    localImages.filter { it.id in finalNames }

/**
 * 云端收尾前**统计拿不到云端句柄**的项数：这些项云端不会被删/移（源云端保留），要如实告诉用户。
 * 「拿得到」= 图自带非空 remoteId（与 [resolveCloudItems] 的解析口径一致）；落点表命中项自带 remoteId 为 null
 * 时会被这里算作待定，但解析阶段仍能按路径精确命中，故最终提示以实际未解析数为准。
 * @return (能定位的项, 定位不到的项)
 */
fun splitResolvableCloudItems(images: List<ImageItem>): Pair<List<ImageItem>, List<ImageItem>> {
    val resolvable = ArrayList<ImageItem>()
    val unresolved = ArrayList<ImageItem>()
    for (img in images) {
        if (img.remoteId.isNullOrBlank()) unresolved.add(img) else resolvable.add(img)
    }
    return resolvable to unresolved
}
