#!/usr/bin/env python3
"""Mutation testing harness for this Android/Kotlin project.

Why this exists: a green test run only proves "no compile error, no existing
case broke". It does NOT prove the assertions can catch a real regression.
This script injects one small change at a time into a source file, runs a
targeted test class, and reports whether the tests caught it.

It is NOT a general-purpose mutation engine. It is deliberately small:
- pure Python, no new Gradle plugin, no Kotlin 2.0 compatibility risk
- works with Robolectric and pure-JVM tests (both go through testDebugUnitTest)
- always restores the original file, even on crash/ctrl-c

Usage (repo root):
    python scripts/mutation_test.py --list
    python scripts/mutation_test.py --target all
    python scripts/mutation_test.py --target badge --limit 5

Exit code: 0 if every applied mutant was killed (or nullified by compile
error), 1 if any mutant survived, 2 on usage/environment error.
"""

import argparse
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PKG = "app/src/main/java/com/example/yumoflatimagemanager"
TEST_PKG = "app/src/test/java/com/example/yumoflatimagemanager"

# ---------------------------------------------------------------------------
# Targets: one entry per source file under test.
# `mutations` are hand-written, high-value changes (literal -> replacement).
# `auto` enables basic operator mutations generated from the source text.
# ---------------------------------------------------------------------------
TARGETS = {
    "badge": {
        "source": f"{PKG}/ui/components/CloudStatusBadge.kt",
        "test_class": "*CloudStatusBadgeTest*",
        "description": "云状态角标判定（badgeForImage / badgeForAlbum）",
        "mutations": [
            # 传输态优先级：失败应优先于纯云图
            ("if (failed) return MediaCloudBadge.ERROR",
             "if (failed) return MediaCloudBadge.CLOUD_ONLY",
             "失败态降级为仅联机，应被『传输态优先』抓住"),
            # 纯云图判定
            ("if (image.isCloudOnly) return MediaCloudBadge.CLOUD_ONLY",
             "if (image.isCloudOnly) return null",
             "纯云图不画角标，应被『纯云图显示仅联机』抓住"),
            # 图片级：本地有文件必须不画（2026-11-12 统一口径的核心）
            ("    // 本地有文件（下载来的、上传上去的、固定到本机的）→ 一律不画。\n    return null",
             "    // 本地有文件（下载来的、上传上去的、固定到本机的）→ 一律不画。\n    return MediaCloudBadge.LOCAL_AVAILABLE",
             "本地有文件仍画「本地可用」，应被『本地有文件的图一律不画角标』抓住"),
            # 「同步中」只能给本次下载目标（真机 bug：条件太宽 → 整页未下载云图都变下载中）
            ("downloadInProgress && image.remoteId != null && image.remoteId in targetRemoteIds",
             "downloadInProgress && image.remoteId != null",
             "丢掉『本次目标』限定，整页云图都会显示同步中，应被『只有下载目标才显示同步中』抓住"),
            # 固定态 · 相册级（badgeForAlbum）。带上后一行 when，避免与单图级同名守卫撞串。
            ("    if (cloudStateOfAlbum == MediaCloudActions.STATE_PINNED) return MediaCloudBadge.PINNED\n    return when {",
             "    if (cloudStateOfAlbum == MediaCloudActions.STATE_PINNED) return MediaCloudBadge.LOCAL_AVAILABLE\n    return when {",
             "相册级固定态错显示为本地可用，应被『固定相册显示 Pinned』用例抓住"),
            # 相册级：未接入直接返回 null 的守卫
            ("if (!isLinked) return null",
             "if (!isLinked) return MediaCloudBadge.LOCAL_AVAILABLE",
             "未接入相册错误地画出角标，应被『未接入的本地相册无角标』抓住"),
            # 相册级：混合态
            ("localCount > 0 && cloudCount > 0 -> MediaCloudBadge.MIXED",
             "localCount > 0 && cloudCount > 0 -> MediaCloudBadge.LOCAL_AVAILABLE",
             "混合态错显示为本地可用，应被『本地云端都有显示混合』抓住"),
            # 渲染层颜色：纯函数测试碰不到 Composable，预期存活（盲区证据，真实影响画面）
            ("tint = theme.error,",
             "tint = theme.primary,",
             "错误角标图标错用主色（渲染层，预期存活=盲区证据）"),
        ],
        "auto": False,
    },
    "pending_delete": {
        "source": f"{PKG}/feature/mediaops/manager/PendingDeleteManager.kt",
        "test_class": "*PendingDeleteManagerTest*",
        "description": "照片延迟真删状态机（撤销/到期落盘/连删不泄漏）",
        "mutations": [
            ("            oldCommit(oldBatch)\n", "", "连删时上一批不立即落盘 → 应被『不泄漏』用例抓住"),
            ("            clear()\n            c?.invoke(batch)", "            c?.invoke(batch)", "到期落盘前不清状态 → 应被『到期落盘』或『落盘后不能撤销』抓住"),
            ("        if (job == null) return null", "        if (job == null) return pending", "无可撤销批次却返回非 null → 应被『无待删批次撤销返回 null』抓住"),
            ("        canUndo = true", "        canUndo = false", "安排后不可撤销 → 应被『窗口内撤销』抓住"),
            ("            delay(windowMillis)", "            delay(0)", "窗口缩短为 0（立即删）→ 应被『窗口内撤销不落盘』抓住"),
        ],
        "auto": False,
    },
    "cloud_delete_undo": {
        "source": f"{PKG}/feature/mediaops/manager/DeleteOperations.kt",
        "test_class": "*DeleteOperationsCloudUndoTest*",
        "description": "纯云图删除纳入延迟窗口（可撤回、窗口到期才提交、文案口径）",
        "mutations": [
            # 窗口缩为 0 → 退化成"立即删"，撤回形同虚设
            ("        windowMillis = NoticeDurations.countdownMillis,",
             "        windowMillis = 0L,",
             "撤销窗口缩为 0（云图立即删）→ 应被『窗口内撤回』用例抓住"),
            # 只把本地图排进延迟窗口 → 纯云图又回到无撤回
            ("        pendingDelete.schedule(selectedImages) { batch ->",
             "        pendingDelete.schedule(local) { batch ->",
             "纯云图不进撤销窗口 → 应被『纯云图删除后应可撤回』抓住"),
            # 文案口径：整批纯云图才说"云图"；改成 any 会让混合批次也误报云图
            ("            if (batch.isNotEmpty() && batch.all { it.isCloudOnly }) {",
             "            if (batch.isNotEmpty() && batch.any { it.isCloudOnly }) {",
             "纯云图文案判据 all 改 any → 应被『含本地图的批次文案说图片』抓住"),
        ],
        "auto": False,
    },
    "sort_ops": {
        "source": f"{PKG}/feature/tag/manager/TagSortOperations.kt",
        "test_class": "*TagSortOperationsTest*",
        "description": "标签排序数值计算（分组/子标签插入、重排判据）",
        "mutations": [
            ("internal const val SORT_STEP = 1000",
             "internal const val SORT_STEP = 500",
             "步长改半 → 首/末位取值减半，应被『移到首位/末位』用例抓住"),
            ("                toIndex >= visibleTags.size - 1 || toIndex >= visibleTags.size -> {",
             "                toIndex > visibleTags.size - 1 || toIndex >= visibleTags.size -> {",
             "末位边界 >= 变 >（末位落入中值分支）→ 应被『移到末位』用例抓住"),
            ("                if (gap > 2) {",
             "                if (gap > 3000) {",
             "中值判据放大 → 间隔 3000 落入固定步长分支，应被『取中值』用例抓住"),
            ("prevSortOrder + 500",
             "prevSortOrder + 1000",
             "小间隔固定步长 +500 改 +1000 → 应被『间隔过小退回 500』用例抓住"),
        ],
        "auto": False,
    },
    "media_deletion": {
        "source": f"{PKG}/feature/mediaops/manager/MediaDeletion.kt",
        "test_class": "*MediaDeletionTest*",
        "description": "删除顺序不变量（归档 → 删文件 → 刷新）",
        "mutations": [
            ("        archive(images)\n        val result = fileDeleter(images)\n        onDeleted(result)",
             "        val result = fileDeleter(images)\n        archive(images)\n        onDeleted(result)",
             "归档挪到删文件之后 → 应被『归档早于删文件』抓住"),
            ("        archive(images)\n        return fileDeleter(images)",
             "        val r = fileDeleter(images)\n        archive(images)\n        return r",
             "deleteFilesOnly 里归档挪到删文件之后 → 应被『只归档与删文件』顺序断言抓住"),
        ],
        "auto": False,
    },
    "cloud_orchestrator": {
        "source": f"{PKG}/feature/cloud/manager/CloudMediaOrchestrator.kt",
        "test_class": "*CloudMediaOrchestratorTest*",
        "description": "云编排时序（接入后刷清单、取消接入先删后退出选择）",
        "mutations": [
            ("                cloudInventorySync()\n                refreshCloudPendingAttach()\n                withContext(Dispatchers.Main) { loadAlbumData() }",
             "                refreshCloudPendingAttach()\n                withContext(Dispatchers.Main) { loadAlbumData() }",
             "接入完成后不刷云端清单 → 应被『接入完成后必须刷新云端清单』抓住"),
            ("                // 删除已完成，此刻才清理选择态（顺序固定，勿上移）\n                exitSelectionAfterDetach()",
             "                // 删除已完成，此刻才清理选择态（顺序固定，勿上移）",
             "取消接入不退出选择态 → 应被『取消接入先删云端再退出选择』抓住"),
        ],
        "auto": False,
    },
    "tag_address_reconciler": {
        "source": f"{PKG}/feature/tag/manager/TagAddressReconciler.kt",
        "test_class": "*TagAddressReconcilerTest*",
        "description": "媒体地址校准的地址解析与存活判定（大小过门侧纯逻辑）",
        "mutations": [
            ("        uriToSize[address]\n            ?: uriToSize[\"file://$address\"]\n            ?: mediaIdOf(address)?.let { uriToSize[it] }",
             "        uriToSize[address]",
             "去掉 file:// 与媒体ID 反查回退（裸路径不再命中）→ 应被『裸路径经 file 前缀/经媒体ID 命中断言』抓住"),
            ("            ?: uriToSize[\"file://$address\"]",
             "            ?: uriToSize[\"\"]",
             "file:// 前缀拼接写错 → 应被『裸路径经 file 前缀命中』抓住"),
            ("        if (address.startsWith(\"file://\") || address.startsWith(\"content://\")) address else \"file://$address\"",
             "        \"file://$address\"",
             "normalize 对已带前缀地址也再拼一次 → 应被『normalize 已带前缀则原样』抓住"),
        ],
        "auto": False,
    },
    "viewer_policy": {
        "source": f"{PKG}/feature/viewer/ViewerPolicy.kt",
        "test_class": "*ViewerPolicyTest*",
        "description": "查看器纯策略（档位阈值、深解码护栏、像素化过渡、入场页自动播放）",
        "mutations": [
            ("        width > HIGH_RESOLUTION_EDGE || height > HIGH_RESOLUTION_EDGE",
             "        width >= HIGH_RESOLUTION_EDGE || height >= HIGH_RESOLUTION_EDGE",
             "高分辨率边界 > 变 >=（2048 被判为高分辨率）→ 应被『2048 及以下不算』抓住"),
            ("        if (memoryUsage < MEMORY_HIGH_RES_RATIO) 1024 else 512",
             "        if (memoryUsage < 0.9f) 1024 else 512",
             "内存阈值 0.8 改 0.9 → 应被『0.8 起取小档』抓住"),
            ("            sampleSize *= 2",
             "            sampleSize += 1",
             "采样率翻倍改加一 → 应被『超护栏翻倍到目标』抓住"),
            ("        if (decodedBytes <= maxBytes) return 1",
             "        if (decodedBytes <= maxBytes) return 0",
             "护栏内返回 0（非法采样率）→ 应被『不超护栏时不降采样=1』抓住"),
            ("        scale > fadeStart * DEEP_DECODE_TRIGGER_RATIO",
             "        scale > fadeStart * 1.0f",
             "深解码触发点 0.95 改 1.0 → 应被『触发点在 95%』抓住"),
            ("        position == entryPageIndex && !hasLeftEntryPage",
             "        position == entryPageIndex",
             "去掉『已滑离』条件（滑回入场页仍播）→ 应被『滑离后不再播放』抓住"),
            # 像素画不参与过渡（CONTEXT 不变量）
            ("        if (isPixelArt) 1f else pixelMix(scale, ceiling)",
             "        if (isPixelArt) 0f else pixelMix(scale, ceiling)",
             "像素画在过渡带前被当成平滑（0）→ 应被『像素画不参与像素化过渡』抓住"),
        ],
        "auto": False,
    },
    "pinyin": {
        "source": f"{PKG}/utils/PinyinUtils.kt",
        "test_class": "*PinyinLetterTierTest*",
        "description": "标签搜索拼音评分（缩写精确档 ADR 0040，插在全拼子串之前）",
        "mutations": [
            ("private const val SCORE_LETTER_ABBREV_EXACT = 800",
             "private const val SCORE_LETTER_ABBREV_EXACT = 400",
             "缩写精确档降到全拼子串(500)之下 → 应被『南梁压过分类』抓住"),
            ("if (queryLower.length >= 2 && form.chain.letters == queryLower) {",
             "if (queryLower.length >= 2 && form.chain.letters.startsWith(queryLower)) {",
             "整体相等放宽为前缀 → 应被『南梁好不得等于南梁』抓住"),
        ],
        "auto": False,
    },
    "nav_stack": {
        "source": f"{PKG}/ui/NavStack.kt",
        "test_class": "*NavStackTest*",
        "description": "返回键优先级决策（虚拟相册>子标签>抽屉>对话框>选择态>屏幕返回>退后台）",
        "mutations": [
            ("    isVirtualAlbumOpen -> BackAction.CLOSE_VIRTUAL_ALBUM\n    isSubTagAlbumOpen", "    isSubTagAlbumOpen", "去掉虚拟相册优先 → 应被『虚拟相册优先』抓住"),
            ("    isTagManagerOpen -> BackAction.CLOSE_TAG_MANAGER\n    isCreateAlbumDialogVisible", "    isCreateAlbumDialogVisible", "去掉抽屉优先 → 应被『抽屉优先于对话框与选择态』抓住"),
            ("    isCreateAlbumDialogVisible -> BackAction.CLOSE_CREATE_ALBUM_DIALOG\n    isSelectionMode", "    isSelectionMode", "去掉对话框优先 → 应被『创建相册对话框优先于选择态/屏幕返回』抓住"),
            ("    isSelectionMode -> BackAction.EXIT_SELECTION\n    !isAtRootScreen", "    !isAtRootScreen", "去掉选择态优先 → 应被『选择态优先于屏幕返回』抓住"),
            ("    !isAtRootScreen -> BackAction.SCREEN_BACK\n    else -> BackAction.EXIT_TO_BACKGROUND", "    else -> BackAction.EXIT_TO_BACKGROUND", "根屏判断失效（永远退后台）→ 应被『不在根屏则屏幕返回』抓住"),
        ],
        "auto": False,
    },
    "config_migration": {
        "source": f"{PKG}/data/ConfigMigrationContent.kt",
        "test_class": "*ConfigMigrationContentTest*",
        "description": "迁移内容判据（无内容不写盘，避免首同步用空默认覆盖云端）",
        "mutations": [
            ("        (prefs[PREF_PRIVATE_ALBUMS] as? String).orEmpty().isNotEmpty() ||\n            (prefs[PREF_SECURE_MODE_ENABLED] as? Boolean) == true",
             "        (prefs[PREF_SECURE_MODE_ENABLED] as? Boolean) == true",
             "丢掉『私密相册名单』判据 → 应被『仅有私密相册名单 只算安全模式有内容』抓住"),
            ("            key.startsWith(PREF_GRID_COLUMNS_PREFIX) ||\n                key.startsWith(PREF_SORT_TYPE_PREFIX) ||\n                key.startsWith(PREF_SORT_DIRECTION_PREFIX)",
             "            key.startsWith(PREF_GRID_COLUMNS_PREFIX)",
             "丢掉排序键判据 → 应被『仅排序键 算相册有内容』抓住"),
            ("    ).any { (prefs[it] as? String).orEmpty().isNotEmpty() }",
             "    ).any { (prefs[it] as? String) != null }",
             "空串也算标签有内容（会造出空默认文件）→ 应被『标签筛选状态非空才算内容』抓住"),
        ],
        "auto": False,
    },
    "cloud_busy": {
        "source": f"{PKG}/sync/media/CloudBusyState.kt",
        "test_class": "*CloudBusyStateTest*",
        "description": "忙态按相册/按目标求交集（全局单值会污染其他相册按钮）",
        "mutations": [
            ("    val hits = selectedKeys.filter { it in progress }",
             "    val hits = selectedKeys",
             "接入忙态丢掉『求交集』（任何进行中都会让选中项变忙）→ 应被『接入 A 时选中 B 不忙』抓住"),
            ("    if (selectedInFlight.isEmpty()) return BusyUi(busy = false, done = 0, total = 0, enabled = true)",
             "    if (false) return BusyUi(busy = false, done = 0, total = 0, enabled = true)",
             "下载忙态丢掉『无交集即不忙』→ 应被『DL2 下载中 选中 xp 的图不忙』抓住"),
            ("        enabled = selectedInFlight.size < selectedRemoteIds.size",
             "        enabled = false",
             "部分选中在下载中也禁用（不允许追加新目标）→ 应被『仍有新目标可追加 允许点击』抓住"),
            ("        enabled = true,\n        cancelMode = true",
             "        enabled = false,\n        cancelMode = true",
             "接入中按钮被禁用（无法取消）→ 应被『接入 A 时选中 A 忙 显示 A 的进度且可点取消』抓住"),
        ],
        "auto": False,
    },
    "sync_parallel": {
        "source": f"{PKG}/sync/Parallel.kt",
        "test_class": "*ParallelTest*",
        "description": "并发工具：并发度上限 + 结果保序",
        "mutations": [
            ("            async { sem.withPermit { block(item) } }",
             "            async { block(item) }",
             "删掉 Semaphore 许可 → 并发度失控，应被『并发度不超过上限』抓住"),
            ("    val sem = Semaphore(concurrency.coerceAtLeast(1))",
             "    val sem = Semaphore(1)",
             "并发度退化为 1 → 应被『并发度不超过上限』里 peak>=2 的实满断言抓住"),
            ("        this@mapConcurrent.map { item ->\n            async { sem.withPermit { block(item) } }\n        }.awaitAll()",
             "        this@mapConcurrent.map { item ->\n            async { sem.withPermit { block(item) } }\n        }.awaitAll().reversed()",
             "人为反转结果顺序 → 应被『结果与输入同序』抓住"),
        ],
        "auto": False,
    },
    "sync_retry": {
        "source": f"{PKG}/graph/GraphClientManager.kt",
        "test_class": "*BackoffTest*",
        "description": "重试退避序列 + 429 Retry-After 解析 + 分片大小硬约束",
        "mutations": [
            ("        return (baseMillis shl safe).coerceAtMost(capMillis)",
             "        return (baseMillis shl safe)",
             "去掉退避封顶 → 应被『指数退避序列…封顶』抓住"),
            ("    fun backoffDelay(attempt: Int, baseMillis: Long = 500L, capMillis: Long = 8_000L): Long {",
             "    fun backoffDelay(attempt: Int, baseMillis: Long = 250L, capMillis: Long = 8_000L): Long {",
             "退避基底改小 → 应被『指数退避序列 500…』抓住"),
            ("            return (seconds * 1000L).coerceIn(1_000L, 300_000L)",
             "            return (seconds * 1000L)",
             "Retry-After 去掉夹取 → 应被『Retry-After 数字秒解析并夹取』抓住"),
            ("    internal const val CHUNK_SIZE = 10 * 1024 * 1024",
             "    internal const val CHUNK_SIZE = 5 * 1024 * 1024 + 1",
             "分片大小非 320KiB 整数倍 → 应被『分片大小满足 Graph 硬约束』抓住"),
        ],
        "auto": False,
    },
    "token_cache": {
        "source": f"{PKG}/auth/MsalAuthManager.kt",
        "test_class": "*TokenCacheTest*",
        "description": "令牌缓存 5 分钟提前量",
        "mutations": [
            ("        expiresAtMillis - nowMillis > TOKEN_REFRESH_MARGIN_MS",
             "        expiresAtMillis - nowMillis > 0",
             "去掉 5 分钟提前量（只剩“未过期”）→ 应被『恰好 5 分钟不可复用』抓住"),
            ("    private const val TOKEN_REFRESH_MARGIN_MS = 5 * 60 * 1000L",
             "    private const val TOKEN_REFRESH_MARGIN_MS = 0L",
             "提前量常量改 0 → 应被『恰好 5 分钟不可复用』抓住"),
        ],
        "auto": False,
    },
    "graph_batch": {
        "source": f"{PKG}/graph/GraphBatch.kt",
        "test_class": "*GraphBatchTest*",
        "description": "$batch 切批上限 20 + 响应按 id 归位",
        "mutations": [
            ("    const val MAX_SUB_REQUESTS = 20",
             "    const val MAX_SUB_REQUESTS = 21",
             "切批上限超 Graph 硬上限 20 → 应被『21 个切成 20 加 1』抓住"),
            ("        val map = LinkedHashMap<String, BatchSubResponseDto>(responses.size)\n        for (r in responses) {\n            val id = r.id ?: continue\n            map[id] = r\n        }",
             "        val map = LinkedHashMap<String, BatchSubResponseDto>(responses.size)\n        responses.forEachIndexed { i, r -> map[i.toString()] = r }",
             "按位置归位而非按 id → 应被『响应乱序也能按 id 正确归位』抓住"),
        ],
        "auto": False,
    },
    # ===== 云同步兼容性审查 P0 修复（2026-11-13）=====
    "media_plan_delete_local": {
        "source": f"{PKG}/sync/media/MediaSyncPlanner.kt",
        "test_class": "*MediaSyncPlannerTest*",
        "description": "云端为准：曾上云但云端已无 → 删本地；清单不权威时不删也不重传（P0-5）",
        "mutations": [
            # 云端为准的删除分支错当"上传"（旧行为：无条件重传，用户白删）
            ("knownRemoteId == null -> result.add(Plan.Upload(name, l)) // 真·新增图",
             "knownRemoteId == null -> result.add(Plan.Upload(name, l)) // 真·新增图\n                        knownRemoteId != null -> result.add(Plan.Upload(name, l))",
             "外部删除误判为上传 → 应被『本地有且曾上云但云端没有则删本地』抓住"),
            # 权威性守卫丢失：清单不权威也删本地（误删风险）
            ("remoteAuthoritative -> result.add(Plan.DeleteLocal(name, knownRemoteId)) // 外部删除→本地跟随",
             "true -> result.add(Plan.DeleteLocal(name, knownRemoteId)) // 外部删除→本地跟随",
             "去掉权威性守卫 → 应被『清单不权威则不动』抓住"),
        ],
        "auto": False,
    },
    "media_plan_local_first": {
        "source": f"{PKG}/sync/media/MediaSyncPlanner.kt",
        "test_class": "*MediaSyncPlannerTest*",
        "description": "本地优先：两边都有绝不下拉覆盖；磁盘有则抑制下载（真机 bug：固定覆盖本地）",
        "mutations": [
            # 恢复"时间新者赢"→ 云端时间(常是错误上传时间)会覆盖本地好图
            ("                    if (l > r.captureMillis) result.add(Plan.Upload(name, l))\n                    else Unit",
             "                    if (l > r.captureMillis) result.add(Plan.Upload(name, l))\n                    else result.add(Plan.Download(name, r.remoteId, r.captureMillis))",
             "恢复冲突时云端较新→下拉 → 应被『冲突云端较新也绝不下拉覆盖本地』抓住"),
            # 去掉磁盘存在抑制 → MediaStore 没收录的本地图被重复下载覆盖
            ("                    if (!onDisk && !albumReleased && autoDownloadCloudOnly) {",
             "                    if (!albumReleased && autoDownloadCloudOnly) {",
             "忽略磁盘已有 → 重复下载覆盖 → 应被『磁盘有但MediaStore未收录则既不下拉也不上传』抓住"),
        ],
        "auto": False,
    },
    "exif_date_parse": {
        "source": f"{PKG}/media/TimeMetadataUpdater.kt",
        "test_class": "*ExifDateParseTest*",
        "description": "EXIF 日期解析（下载保序：拒绝占位值/非法/早于1970）",
        "mutations": [
            # 忽略 EXIF 偏移、一律用系统时区 → 跨时区拍摄时间整体偏移数小时
            ("                java.time.ZoneOffset.of(offset.trim())",
             "                zone",
             "忽略 EXIF 偏移 → 应被『带偏移按偏移解析』抓住"),
            ("        if (local.year < 1970) return null",
             "        if (false) return null",
             "不拒早于1970 → 应被『早于1970返回null』抓住"),
        ],
        "auto": False,
    },
    "download_time_finalize": {
        "source": f"{PKG}/media/TimeMetadataUpdater.kt",
        "test_class": "*FinalizeDownloadedTimeTest*",
        "description": "下载时间校正：拍摄/修改时间各自对齐；mtime 用云端修改时间、云端不可信不写 EXIF",
        "mutations": [
            # mtime 不再用云端修改时间（退回拍摄时间/下载时刻）→ 修改时间不保真
            ("        val mtimeTarget = hint.modifiedMillis.takeIf { it > 0 }",
             "        val mtimeTarget = hint.modifiedMillis.takeIf { false }",
             "mtime 不用云端修改时间 → 应被『mtime 用云端修改时间而非拍摄时间』抓住"),
            # 云端值不可信也照写 → 拿上传时刻冒充拍摄时间
            ("            if (hint.takenTrusted && hint.takenMillis > 0) {",
             "            if (hint.takenMillis > 0) {",
             "不校验云端可信度 → 应被『云端不可信则不写EXIF』抓住"),
        ],
        "auto": False,
    },
    "cloud_last_modified_parse": {
        "source": f"{PKG}/sync/media/MediaCloudScanner.kt",
        "test_class": "*MediaCloudScannerTest*",
        "description": "云图修改时间取值：优先客户端 fileSystemInfo.lastModifiedDateTime，退顶层",
        "mutations": [
            # 只取顶层、不取 fileSystemInfo 里的 → 上传回写的修改时间被忽略
            ("        val iso = item.fileSystemInfo?.lastModifiedDateTime ?: item.lastModifiedDateTime ?: return 0",
             "        val iso = item.lastModifiedDateTime ?: return 0",
             "不取 fileSystemInfo 的 lastModifiedDateTime → 应被『lastModifiedMillis 优先客户端』抓住"),
        ],
        "auto": False,
    },
    "sort_default_switch": {
        "source": f"{PKG}/data/SortOrder.kt",
        "test_class": "*SortDefaultsTest*",
        "description": "看图默认排序：相机按拍摄时间、其余按修改时间",
        "mutations": [
            # 相机相册也按修改时间 → 默认排序需求被破坏
            ("    return if (isCamera) SortConfig(SortType.CAPTURE_TIME, SortDirection.DESCENDING)\n    else SortConfig(SortType.MODIFY_TIME, SortDirection.DESCENDING)",
             "    return if (isCamera) SortConfig(SortType.MODIFY_TIME, SortDirection.DESCENDING)\n    else SortConfig(SortType.MODIFY_TIME, SortDirection.DESCENDING)",
             "相机相册也改按修改时间 → 应被『相机相册默认按拍摄时间』抓住"),
        ],
        "auto": False,
    },
    "media_scanner_move": {
        "source": f"{PKG}/sync/media/MediaCloudScanner.kt",
        "test_class": "*MediaCloudScannerDeltaTest*",
        "description": "云端移动图片旧父移除（P0-7）+ 目录改名映射（P0-6）",
        "mutations": [
            # 关闭 2a 预移除 → 移动后旧父残留幻影
            ("                    a.images = a.images.filterNot { it.remoteId in liveIds }.toMutableList()",
             "                    a.images = a.images.toMutableList()",
             "不按 remoteId 从旧父移除 → 应被『云端移动图片后旧父不再残留同一张』抓住"),
            # 改名映射丢失 → reconcile 无法让本地跟随改名
            ("                renamed[id] = album.name",
             "                // renamed[id] = album.name",
             "不记录旧名映射 → 应被『目录改名返回旧名映射』抓住"),
        ],
        "auto": False,
    },
    "media_download_dedup": {
        "source": f"{PKG}/media/MediaContentManager.kt",
        "test_class": "*CloudAlbumMergeTest*",
        "description": "下载中同名隐藏云占位（暂态去重）",
        "mutations": [
            # 关掉"同名隐藏"→ 下载中本地图与云占位同时出现，重复
            ("                    .filterNot { it.name != null && it.name in localNames }",
             "                    .filterNot { false }",
             "不按同名隐藏云占位 → 应被『下载中暂态去重』抓住"),
        ],
        "auto": False,
    },
    "media_attach_tx": {
        "source": f"{PKG}/data/ConfigManager.kt",
        "test_class": "*MediaSyncStateTxTest*",
        "description": "接入进度字段级事务（清单刷新不覆盖 pendingAttach）+ 启动归一化",
        "mutations": [
            # 事务不再重读最新分片（改用传入/旧快照语义）→ 另一写方刚写的 pending 被抹掉
            ("            val shard = root.accounts.getOrPut(id) { MediaSyncStateFile() }\n            block(shard)",
             "            val shard = MediaSyncStateFile()\n            block(shard)\n            root.accounts[id] = shard",
             "事务丢弃同账号其它字段 → 应被『接入进度与清单刷新互不覆盖』抓住"),
            # 归一化不再把 UPLOADING 改 PAUSED → 被杀后仍显示"接入中"且被当已接入
            ("                p.copy(phase = PendingAttach.PHASE_PAUSED, updatedAt = System.currentTimeMillis())",
             "                p",
             "启动不归一化遗留 UPLOADING → 应被『启动归一化把遗留UPLOADING改成PAUSED』抓住"),
        ],
        "auto": False,
    },
    "release_only_uploaded": {
        "source": f"{PKG}/sync/media/MediaCloudActions.kt",
        "test_class": "*ReleaseAndAttachGuardTest*",
        "description": "释放只删已上云的图（未上传的保留，防本地云端都没有=永久丢失）",
        "mutations": [
            # 释放不再校验"已上云"→ 未上传的图也被删
            ("                if (onCloud) releasable.add(img) else notUploaded.add(img)\n            }\n            return ReleasePartition(releasable, notUploaded)",
             "                releasable.add(img)\n            }\n            return ReleasePartition(releasable, notUploaded)",
             "释放不校验已上云 → 应被『未上传的图绝不可释放（保命）』抓住"),
        ],
        "auto": False,
    },
    "attach_guard": {
        "source": f"{PKG}/sync/media/CloudBusyState.kt",
        "test_class": "*ReleaseAndAttachGuardTest*",
        "description": "接入可点性：主相册/纯云/系统虚拟相册不可接入（按钮置灰）",
        "mutations": [
            ("    album.type != com.example.yumoflatimagemanager.data.AlbumType.MAIN &&\n        !album.isCloudOnly &&",
             "    true &&\n        !album.isCloudOnly &&",
             "主相册也算可接入 → 应被『主相册不可接入』抓住"),
            ("    album.type != com.example.yumoflatimagemanager.data.AlbumType.MAIN &&\n        !album.isCloudOnly &&\n        !com.example.yumoflatimagemanager.media.AlbumProjection.isSystemVirtualAlbum(album.name)",
             "    true",
             "任何相册都可接入 → 应被『系统虚拟相册不可接入』抓住"),
        ],
        "auto": False,
    },
    "app_notice_bus": {
        "source": f"{PKG}/ui/components/AppMessageBus.kt",
        "test_class": "*AppMessageBusTest*",
        "description": "唯一提示总线：新覆盖旧、旧动作失效、进度夹取",
        "mutations": [
            # 覆盖时不清旧动作 → 旧"撤回"按钮残留，误撤回
            ("        pendingAction = null // 覆盖旧提示时，旧的动作按钮必须失效，否则会误触发\n        _notice.value = Notice(seq.incrementAndGet(), message)",
             "        _notice.value = Notice(seq.incrementAndGet(), message)",
             "覆盖不清旧动作 → 应被『新提示替换时旧动作不能误触发』抓住"),
            # 不夹取进度 → 越界进度画坏
            ("progress = progress?.coerceIn(0f, 1f)",
             "progress = progress",
             "不夹取进度 → 应被『确定进度被夹到0到1』抓住"),
        ],
        "auto": False,
    },
    "media_account_shard": {
        "source": f"{PKG}/data/ConfigManager.kt",
        "test_class": "*ConfigManagerMediaSyncAccountTest*",
        "description": "媒体同步状态按账号分片 + legacy 迁移认领（P0-9）",
        "mutations": [
            # 关掉分片：始终写/读最后活动账号（等价旧的单份 → 串号）
            ("            val id = realId ?: root.currentAccountId\n            return id?.let { root.accounts[it] } ?: MediaSyncStateFile()\n        }\n    }\n\n    /** 写入当前账号那一片",
             "            val id = root.currentAccountId\n            return id?.let { root.accounts[it] } ?: MediaSyncStateFile()\n        }\n    }\n\n    /** 写入当前账号那一片",
             "读分片忽略当前账号、只认最后活动账号 → 应被『不同账号各写各的片互不污染』抓住"),
            # 不认领 legacy → 旧数据在登录后丢失
            ("                val adopted = root.accounts.remove(LEGACY_ACCOUNT_ID) ?: MediaSyncStateFile()",
             "                val adopted = MediaSyncStateFile()",
             "不认领 legacy 片 → 应被『首次拿到真实账号时认领 legacy 片』抓住"),
        ],
        "auto": False,
    },
}


def gradle_cmd(*args):
    """Pick the right gradle launcher for the platform.

    Use the absolute wrapper path: on Windows `cmd /c gradlew.bat` without a
    path prefix fails to resolve, and the extension-less `gradlew` is a shell
    script, not a native exe.
    """
    if os.name == "nt":
        return ["cmd", "/c", os.path.join(REPO_ROOT, "gradlew.bat"), *args]
    return [os.path.join(REPO_ROOT, "gradlew"), *args]


def classify(returncode, out):
    """Pure decision: turn a Gradle result into 'pass' | 'fail' | 'compile-error'.

    Kept pure and separate from run_tests so it can be self-checked without
    running Gradle at all (see --selfcheck). 'pass'/'fail' is the signal that
    decides KILLED vs SURVIVED, so this function is part of the harness's own
    trust base — a bug here silently corrupts every verdict.
    """
    if returncode == 0:
        return "pass"
    low = out.lower()
    # Kotlin compile errors print `e: <file>:<line>` at line start, and Gradle
    # marks the compiler task FAILED as `> Task :app:compileXxx FAILED`.
    #
    # Both are matched at line start / task-line granularity on purpose. Two
    # substring checks that would otherwise look "obviously fine" are wrong on
    # real output:
    #   - `"e: " in out`: a failing test's assertion message can contain `e: `
    #     mid-line, which would turn a real KILLED into INVALID.
    #   - `"compile" in low and "failed" in low`: a pure test-failure run still
    #     prints the (successful) `> Task :app:compileDebugKotlin` line AND
    #     `> Task :app:testDebugUnitTest FAILED`, so both substrings appear and
    #     every real KILLED would be misread as a compile error.
    if (re.search(r"^e: ", out, re.M)
            or re.search(r"^> Task :.*[Cc]ompile.* FAILED", out, re.M)
            or "compilation error" in low
            or "unresolved reference" in low):
        return "compile-error"
    return "fail"


def run_tests(test_class, timeout=900):
    """Run the targeted test class. Returns (status, output).

    status is one of: 'pass', 'fail', 'compile-error' (decided by classify).
    """
    cmd = gradle_cmd(":app:testDebugUnitTest", "--tests", test_class,
                     "--console=plain", "-q")
    try:
        proc = subprocess.run(
            cmd, cwd=REPO_ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            timeout=timeout, text=True, encoding="utf-8", errors="replace",
            shell=False,
        )
    except subprocess.TimeoutExpired:
        return "compile-error", "timeout"
    out = proc.stdout or ""
    return classify(proc.returncode, out), out


def run_selfcheck():
    """Positive controls for the harness itself. No Gradle, ~instant.

    This is the answer to "who tests the mutation tester?" — we do NOT recurse
    (the harness rests on the compiler and process exit codes, which is where
    the infinite regress terminates). Instead we pin the one part we wrote:
    classify(), the function that turns a Gradle result into pass/fail/
    compile-error and therefore decides every KILLED/SURVIVED verdict.

    Each case is (name, returncode, output, expected). Cases 1 and 3 are
    adversarial: a real test failure whose output contains the substring "e: "
    and the word "compile", which naive substring matching would misclassify.
    """
    cases = [
        ("rc0 无输出 -> pass",
         0, "", "pass"),
        ("rc0 但输出含 e: 干扰 -> 仍 pass",
         0, "e: some log line from a test", "pass"),
        ("对抗：断言失败，输出含成功编译行 + FAILED + 消息含 'e: '",
         1,
         "> Task :app:compileDebugKotlin\n"
         "> Task :app:testDebugUnitTest FAILED\n"
         "  java.lang.AssertionError: expected true but e: was false\n",
         "fail"),
        ("真编译错（行首 e:）-> compile-error",
         1,
         "e: file:///src/CloudStatusBadge.kt:10:12 Unresolved reference: Foo\n",
         "compile-error"),
        ("编译任务 FAILED -> compile-error",
         1,
         "> Task :app:compileDebugKotlin FAILED\n"
         "> Task :app:compileDebugUnitTestKotlin FAILED\n",
         "compile-error"),
        ("unresolved reference -> compile-error",
         1, "error: unresolved reference: MediaCloudBadge\n", "compile-error"),
    ]
    failures = 0
    for name, rc, out, expected in cases:
        got = classify(rc, out)
        ok = got == expected
        if not ok:
            failures += 1
        print(f"  [{'PASS' if ok else 'FAIL'}] {name}  -> {got!r}"
              + ("" if ok else f" (expected {expected!r})"))
    if failures:
        print(f"[selfcheck] {failures}/{len(cases)} failed")
        return 2
    print(f"[selfcheck] {len(cases)}/{len(cases)} passed")
    return 0


def write(path, text):
    with io.open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def read(path):
    with io.open(path, encoding="utf-8") as f:
        return f.read()


def apply_mutation(src, find, replace):
    """Return (mutated_text, occurrence_count) for the pattern `find`.

    occurrence_count is the TRUE number of hits, not capped at 1: the caller
    must reject count>1 because only the first hit is replaced here. Returns
    (src, 0) unchanged when the pattern is absent.
    """
    n = src.count(find)
    if n == 0:
        return src, 0
    return src.replace(find, replace, 1), n


def main():
    ap = argparse.ArgumentParser(description="Small mutation tester for this repo")
    ap.add_argument("--target", default="all", help="target key, or 'all'")
    ap.add_argument("--list", action="store_true", help="list targets and exit")
    ap.add_argument("--limit", type=int, default=0, help="max mutants to run")
    ap.add_argument("--json", default="", help="write JSON report to this path")
    ap.add_argument("--selfcheck", action="store_true",
                    help="run harness self-checks (no Gradle) and exit")
    args = ap.parse_args()

    if args.selfcheck:
        return run_selfcheck()

    if args.list:
        for k, v in TARGETS.items():
            print(f"{k}: {v['description']}")
            print(f"    source: {v['source']}")
            print(f"    test:   {v['test_class']}")
            print(f"    mutants:{len(v['mutations'])}")
        return 0

    keys = list(TARGETS.keys()) if args.target == "all" else [args.target]
    for k in keys:
        if k not in TARGETS:
            print(f"[ERR] unknown target: {k}")
            return 2

    report = []
    any_survived = False
    any_rejected = False

    for key in keys:
        t = TARGETS[key]
        src_path = os.path.join(REPO_ROOT, t["source"])
        if not os.path.isfile(src_path):
            print(f"[ERR] source not found: {src_path}")
            return 2

        print(f"=== target: {key} ({t['description']}) ===")
        print(f"    {t['source']}")
        print(f"    baseline test run ... ", end="", flush=True)
        base_status, _ = run_tests(t["test_class"])
        if base_status != "pass":
            print(base_status.upper())
            print("[ERR] baseline tests must pass before mutating. Abort.")
            return 2
        print("PASS")

        original = read(src_path)
        # Keep a temp copy as a second safety net.
        tmp_backup = tempfile.NamedTemporaryFile(delete=False, suffix=".kt")
        tmp_backup.close()
        shutil.copyfile(src_path, tmp_backup.name)

        results = []
        try:
            for idx, (find, replace, why) in enumerate(t["mutations"], 1):
                if args.limit and len(results) >= args.limit:
                    break
                mutated, n_occurrences = apply_mutation(original, find, replace)
                if n_occurrences == 0:
                    print(f"  [{idx}] SKIP (pattern not found): {find[:60]}")
                    results.append({"idx": idx, "status": "pattern-not-found",
                                    "why": why, "find": find, "replace": replace})
                    continue
                if n_occurrences > 1:
                    # apply_mutation only replaces the FIRST hit, so a non-unique
                    # pattern silently tests a fragment of what it claims to.
                    # Reject it: never counts toward the score, and fails the run.
                    print(f"  [{idx}] REJECTED (not-unique, {n_occurrences}x): {find[:60]}")
                    results.append({"idx": idx, "status": "REJECTED",
                                    "why": why, "find": find, "replace": replace,
                                    "count": n_occurrences})
                    any_rejected = True
                    continue

                write(src_path, mutated)
                t0 = time.time()
                status, out = run_tests(t["test_class"])
                dt = time.time() - t0

                if status == "pass":
                    verdict = "SURVIVED"
                    any_survived = True
                elif status == "fail":
                    verdict = "KILLED"
                else:
                    verdict = "INVALID(compile-error)"

                print(f"  [{idx}] {verdict:<20} {dt:5.1f}s  {why}")
                results.append({"idx": idx, "status": verdict, "why": why,
                                "find": find, "replace": replace,
                                "seconds": round(dt, 1)})
                # restore immediately so the next mutant starts from clean source
                write(src_path, original)
        finally:
            # Always restore the pristine source.
            write(src_path, original)
            try:
                os.unlink(tmp_backup.name)
            except OSError:
                pass

        # Idempotency proof: the source file must be byte-identical to before.
        # Internal string compare (not `git diff`): zero subprocess cost, and it
        # cannot be fooled by .gitattributes newline normalization. A mismatch
        # means the harness itself is broken — the most severe state, so ret=2.
        if read(src_path) != original:
            print(f"[ERR] source not restored after target {key}: {t['source']}")
            return 2

        killed = sum(1 for r in results if r["status"] == "KILLED")
        survived = sum(1 for r in results if r["status"] == "SURVIVED")
        invalid = sum(1 for r in results if r["status"].startswith("INVALID"))
        rejected = sum(1 for r in results if r["status"] == "REJECTED")
        skipped = sum(1 for r in results if r["status"] == "pattern-not-found")
        total_valid = killed + survived
        score = (killed / total_valid * 100.0) if total_valid else 0.0
        print(f"  -> killed={killed} survived={survived} invalid={invalid} "
              f"rejected={rejected} skipped={skipped}  mutation score={score:.0f}%")
        report.append({"target": key, "score": round(score, 1),
                       "killed": killed, "survived": survived,
                       "invalid": invalid, "rejected": rejected,
                       "skipped": skipped,
                       "mutants": results})

    if args.json:
        with io.open(args.json, "w", encoding="utf-8") as f:
            json.dump(report, f, ensure_ascii=False, indent=2)
        print(f"[report] {args.json}")

    return 1 if (any_survived or any_rejected) else 0


if __name__ == "__main__":
    sys.exit(main())
