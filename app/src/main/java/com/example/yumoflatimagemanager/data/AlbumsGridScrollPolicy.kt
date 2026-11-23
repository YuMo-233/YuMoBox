package com.example.yumoflatimagemanager.data

/**
 * 主页相册网格滚动位的一次「观测 → 处置」纯判定（无 Android 依赖，可纯 JVM 测）。
 *
 * 处置分两路，**规则不同**：
 *  - **会话内存**：无条件记实时位置，**含 (0,0)**。同一会话里「从哪进相册、退回就回哪」
 *    以它为准（见 [AlbumsGridScrollMemory]）。从底部快速滚回顶部再点进相册时，离屏那一刻
 *    的真实位置正是 (0,0)，靠内存才能记住；这是缺陷 ① 的修复主体。
 *  - **磁盘**：只在通过两道守卫时写。
 *
 * 两道磁盘守卫都是**红线**（真机实测缺陷，见 ConfigMigrationContent 说明）：无配置启动时若把默认值
 * 连同新 mtime 写进 album.json，首轮同步会判「本地较新」，用空默认覆盖云端配置。
 *  - 无变化不写：首帧就会以相同位置触发一次；
 *  - (0,0) 不写：全新安装/无配置时磁盘里的"默认位置"不该被落盘。
 *
 * 注意：「无变化」把 `albumId` 也算进去——否则列表位置没动、只是顶部相册换了锚点时会漏写。
 */
object AlbumsGridScrollPolicy {

    /** 一次滚动位观测的处置结果。[remember] 恒定等于本次观测值；[writeToDisk] 才受守卫约束。 */
    data class SavePlan(val remember: ScrollPosition, val writeToDisk: Boolean)

    /**
     * [previous] 为磁盘上的旧值（无记录时 null），[next] 为本次观测到的实时位置。
     *
     * `remember = next` 是**无条件**的：即使磁盘守卫拒绝落盘（典型是滚回顶部 (0,0)），
     * 内存也必须记住，否则同一会话退回主页就会按磁盘旧值回弹。
     */
    fun planSave(previous: ScrollPosition?, next: ScrollPosition): SavePlan {
        val write = shouldWriteToDisk(previous, next)
        return SavePlan(remember = next, writeToDisk = write)
    }

    /** 返回 true 表示允许写盘。 */
    fun shouldWriteToDisk(previous: ScrollPosition?, next: ScrollPosition): Boolean {
        if (previous != null && previous.index == next.index && previous.offset == next.offset &&
            previous.albumId == next.albumId
        ) return false
        if (next.index == 0 && next.offset == 0) return false
        return true
    }

    /**
     * 把一次观测真正落到两侧：**内存无条件记**（含 (0,0)），磁盘只在守卫通过时调 [writeDisk]。
     *
     * 独立成函数是为了让接线本身可测：`MediaActionsImpl` 只是它的调用方，若有人日后删掉
     * 「先 remember 再判盘」的顺序（缺陷 ① 会直接复发：滚回顶部后退出→按磁盘旧值回弹），
     * 纯 JVM 用例会变红——这条接缝原本没有任何测试护栏（见 verifier 的验收报告）。
     *
     * @return 是否真的写了磁盘（供调用方需要时感知，当前实现未使用）。
     */
    fun applySave(
        memory: AlbumsGridScrollMemory,
        previous: ScrollPosition?,
        next: ScrollPosition,
        writeDisk: (ScrollPosition) -> Unit,
    ): Boolean {
        val plan = planSave(previous, next)
        memory.remember(plan.remember)
        if (!plan.writeToDisk) return false
        writeDisk(plan.remember)
        return true
    }

    /**
     * 冷启动清盘前的处置：**先作废会话记忆**，再告诉调用方磁盘上是否有东西要清。
     *
     * 顺序必须如此：先清磁盘再清内存的话，中间若发生恢复会读到旧内存位置，
     * 「冷启动从顶部开始」的语义就被上一会话的记忆顶掉。返回 false 时调用方**不许写盘**
     * （无记录就写，会造出 album.json 覆盖云端配置）。
     */
    fun prepareClear(memory: AlbumsGridScrollMemory, hadDiskEntry: Boolean): Boolean {
        memory.clear()
        return hadDiskEntry
    }

    /** 恢复时的取值：会话内存优先，无记忆才用磁盘值（见 [AlbumsGridScrollMemory.resolveForRestore]）。 */
    fun resolveRestore(memory: AlbumsGridScrollMemory, disk: ScrollPosition): ScrollPosition =
        memory.resolveForRestore(disk)
}