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
import subprocess
import sys
import time

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PKG = "app/src/main/java/com/example/yumoflatimagemanager"
TEST_PKG = "app/src/test/java/com/example/yumoflatimagemanager"
HARNESS_REL = os.path.join("scripts", "mutation_test.py")

# ---------------------------------------------------------------------------
# Targets: one entry per source file under test.
# `mutations` are hand-written, high-value changes (literal -> replacement).
# `auto` enables basic operator mutations generated from the source text.
# ---------------------------------------------------------------------------
TARGETS = {
    "secure_direct_media": {
        "source": f"{PKG}/secure/SecureLocations.kt",
        "test_class": "*SecureLocationSafetyTest*",
        "description": "安全模式只匹配已登记的隐藏位置和本层普通媒体文件",
        "mutations": [
            ("isMediaName(file) && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)",
             "isMediaName(file)",
             "只看扩展名会把以图片后缀结尾的目录整个移走"),
            ("fun ready() = owns() && Files.isRegularFile(nomedia.toPath(), NOFOLLOW_LINKS)",
             "fun ready() = Files.isRegularFile(nomedia.toPath(), NOFOLLOW_LINKS)",
             "只凭隐藏标记接管同名第三方目录会误恢复他人的照片"),
        ],
    },
    "progress_metrics": {
        "source": f"{PKG}/ui/components/progress/ProgressMetrics.kt",
        "test_class": "*ProgressMetricsTest*",
        "description": "进度百分比映射与完成淡出（验收：百分比→宽度、完成态淡出时机、减少动效分支）",
        "mutations": [
            ("return minOf(99, floor(clamped * 100f).toInt())",
             "return minOf(100, floor(clamped * 100f).toInt() + 1)",
             "未跑满也允许 100 且向上取整 → 99.9% 显示成 100% 却还差一截，应被『未跑满最多显示99』抓住"),
            ("if (clamped >= 1f) return 100",
             "if (clamped > 1f) return 100",
             "完成边界从 >= 退成 > → 正好跑满时落到 99，用户看到 99% 不动，应被『跑满必须显示100』抓住"),
            ("return clamped.coerceAtLeast(MinVisibleFraction)",
             "return clamped",
             "去掉最小可见下限 → 极小进度退化成 0 宽圆角矩形，应被『极小非零进度给出可见下限』抓住"),
            ("if (total <= 0) return 0f",
             "if (total < 0) return 0f",
             "总数=0 不再兜底 → 0/0 得 NaN 把整条进度画崩，应被『总数非法时比例为0』抓住"),
            ("if (elapsedMillis <= CompletionHoldMillis) return 1f",
             "if (elapsedMillis <= CompletionHoldMillis * 2) return 1f",
             "满格保持时长翻倍 → 450ms 仍是满的，应被『完成后先满格保持再线性淡出』抓住"),
            ("return 1f - (fadeElapsed.toFloat() / FadeOutMillis.toFloat())",
             "return 1f - (fadeElapsed.toFloat() / (FadeOutMillis * 2).toFloat())",
             "淡出速度减半 → 500ms 处不再是 0.5，应被同一条断言抓住"),
            ("fun isReducedMotion(durationScale: Float): Boolean = durationScale <= 0f",
             "fun isReducedMotion(durationScale: Float): Boolean = durationScale < 0f",
             "缩放=0 时不再判减少动效 → 关了动画仍照常播，应被『减少动效按动画时长缩放判定』抓住"),
        ],
    },
    "progress_states": {
        "source": f"{PKG}/ui/components/progress/ProgressSemantics.kt",
        "test_class": "*ProgressSemanticsTest*",
        "description": "进度四态的无障碍语义（验收：失败/完成必须念出文案，不能只靠颜色）",
        "mutations": [
            ('internal fun ProgressStatus.defaultStateDescription(): String? = when (this) {\n    ProgressStatus.Active -> null\n    ProgressStatus.Paused -> "已暂停"\n    ProgressStatus.Failed -> "失败"',
             'internal fun ProgressStatus.defaultStateDescription(): String? = when (this) {\n    ProgressStatus.Active -> null\n    ProgressStatus.Paused -> "已暂停"\n    ProgressStatus.Failed -> "已暂停"',
             "失败念成已暂停 → 读屏/色盲用户分不清失败与暂停，应被『失败态把状态念出来』抓住"),
            ('internal fun ProgressStatus.defaultStateDescription(): String? = when (this) {\n    ProgressStatus.Active -> null\n    ProgressStatus.Paused -> "已暂停"\n    ProgressStatus.Failed -> "失败"\n    ProgressStatus.Completed -> "已完成"',
             'internal fun ProgressStatus.defaultStateDescription(): String? = when (this) {\n    ProgressStatus.Active -> null\n    ProgressStatus.Paused -> "已暂停"\n    ProgressStatus.Failed -> "失败"\n    ProgressStatus.Completed -> "失败"',
             "完成念成失败 → 任务成功却报错，应被『完成态语义是已完成』抓住"),
            ("progressBarRangeInfo = ProgressBarRangeInfo(ProgressMetrics.clampFraction(progress), 0f..1f)",
             "progressBarRangeInfo = ProgressBarRangeInfo(0f, 0f..1f)",
             "进度值恒为 0 → 读屏永远念 0%，应被『确定进度暴露进度值供读屏念百分比』抓住"),
        ],
    },
    "album_filter_row_index": {
        "source": f"{PKG}/ui/screens/AlbumsGridScrollAnchor.kt",
        "test_class": "*AlbumFilterGuideTest*",
        "description": "「显示全部」回位目标下标（筛选行 = 主要相册数 + 1）（Item 354）",
        "mutations": [
            ("fun filterRowIndex(mainAlbumCount: Int): Int = mainAlbumCount + 1",
             "fun filterRowIndex(mainAlbumCount: Int): Int = mainAlbumCount + 2",
             "回位目标下标多算一格（滚过头落到第一个自定义相册）→ 应被『筛选行下标等于主要相册数加一』抓住"),
        ],
    },
    "album_filter_guide": {
        "source": f"{PKG}/ui/components/AlbumFilterGuide.kt",
        "test_class": "*AlbumFilterGuideTest*",
        "description": "筛选态底部引导条的显隐判据、文案与隐藏数量，以及筛选行回位下标（Item 354 / 453 / 454）。Item 454 移除了引导条自闪，回位闪光改在筛选行上复用 TagFlashOverlay（由 tag_flash 目标覆盖）。",
        "mutations": [
            ("fun isVisible(state: CustomAlbumFilter): Boolean = state != CustomAlbumFilter.ALL",
             "fun isVisible(state: CustomAlbumFilter): Boolean = state == CustomAlbumFilter.ALL",
             "显隐判据反了（未筛选时显示、筛选时不显示）→ 应被『all态引导条不显示』『仅本地与仅云端都显示引导条』同时抓住"),
            ("fun isVisible(state: CustomAlbumFilter): Boolean = state != CustomAlbumFilter.ALL",
             "fun isVisible(state: CustomAlbumFilter): Boolean = true",
             "引导条恒显示（未筛选也占一条）→ 应被『all态引导条不显示』抓住"),
            ("fun hiddenCount(total: Int, visible: Int): Int = (total - visible).coerceAtLeast(0)",
             "fun hiddenCount(total: Int, visible: Int): Int = (visible - total).coerceAtLeast(0)",
             "隐藏数量方向反了（减数被减数对调）→ 可见数少于总数时恒返回 0，应被『隐藏数量等于总数减可见数』抓住"),
            ("if (hidden <= 0) \"当前仅显示 $label\" else",
             "if (hidden < 0) \"当前仅显示 $label\" else",
             "边界从『没有隐藏就不提数量』放宽到负数 → 0 个隐藏也报「有 0 个相册被隐藏」，应被『没有隐藏相册时不提隐藏数量』抓住"),
        ],
    },
    "tag_flash": {
        "source": f"{PKG}/ui/components/TagFlashOverlay.kt",
        "test_class": "*TagFlashOverlayTest*",
        "description": "标签闪光的扫过半径、软边平滑度与两段时长（错一点就是四角清不干净或提前清状态）",
        "mutations": [
            ("const val STAIN_ALPHA = 0.60f",
             "const val STAIN_ALPHA = 1.00f",
             "染色改成全不透明 → 图看不见了，应被『整格染色的不透明度落在约定区间』抓住"),
            ("const val SOFT_EDGE_FRACTION = 0.10f",
             "const val SOFT_EDGE_FRACTION = 0.20f",
             "软边带宽度翻倍 → 硬边虽然也没了，但糊成一片、观感与约定不符，应被『软边带取短边 10%』抓住"),
            ("sweepFraction.coerceIn(0f, 1f) * (maxRadius + softEdge)",
             "sweepFraction.coerceIn(0f, 1f) * maxRadius",
             "圆只扩到半对角线、没多走一条软边 → 四角始终留一撮颜色，应被『t=500ms 四角染色归零』抓住"),
            ("return surfaceAlpha * (t * t * (3f - 2f * t))",
             "return surfaceAlpha * t",
             "软边从 smoothstep 退化成线性 → 两端出现折点/硬棱，应被『带内 1/4 处是 0.09375 而不是 0.15』抓住"),
            ("val inner = circleRadius - softEdge",
             "val inner = circleRadius",
             "软边起点从圆半径改成圆内沿 → 带内第一个采样点直接满值，应被『带内 alpha 从 0 起单调升到满』抓住"),
            ("        return FastOutSlowInEasing.transform(", 
             "        return androidx.compose.animation.core.LinearEasing.transform(", 
             "缓动丢成线性（匀速扩散、没有先快后慢）→ 半程只走 0.5，应被『半程进度 0.777 / 已过一半』抓住"),
            ("val faded = afterSweep.toFloat() / TagFlashTiming.DISPLAY_MILLIS.toFloat()",
             "val faded = afterSweep.toFloat() / (TagFlashTiming.DISPLAY_MILLIS * 2).toFloat()",
             "慢淡时长翻倍 → 中点不再是 0.5、10000ms 处还剩一半，应被『淡出段中点与末尾 alpha』抓住"),
            ("        sqrt(width * width + height * height) / 2f",
             "        sqrt(width * width + height * height)",
             "半对角线没有除以 2 → 软边起点整圈外移，应被『半对角线走到四角』抓住"),
            ("minOf(width, height) * SOFT_EDGE_FRACTION",
             "maxOf(width, height) * SOFT_EDGE_FRACTION",
             "软边宽度改用长边 → 长条格子软边过宽，应被『非正方形格子按短边取 10%』抓住"),
            ("private const val GRADIENT_EDGE_STEPS = 8",
             "private const val GRADIENT_EDGE_STEPS = 1",
             "软边带只剩两端两个停靠点 → 带内变成一条折线（硬棱回潮），应被『带内要有贴近中点的停靠点』抓住"),
        ],
    },
    "tag_flash_batch": {
        "source": f"{PKG}/feature/tag/model/TagFlashBatch.kt",
        "test_class": "*TagFlashClearGuardTest*",
        "description": "辉光批次的号与清理：item334 两条根因的落点（同色要换新号、定时器只能清自己那批）",
        "mutations": [
            ("if (green.isEmpty() && red.isEmpty()) return null",
             "if (green.isEmpty() || red.isEmpty()) return null",
             "空批守卫从且改成或 → 只有红/只有绿的批次整批不发辉光，应被『红-only 第二批仍要闪』抓住"),
            ("val batch = TagFlashBatch(id = nextId + 1, green = green, red = red)",
             "val batch = TagFlashBatch(id = nextId, green = green, red = red)",
             "批次号不自增（同色第二批与上一批同号）→ 卡片不重播，应被『同色第二批 id 必须是 2』抓住"),
            ("_batches.value = _batches.value + batch",
             "_batches.value = listOf(batch)",
             "只保留最新一批、丢掉前一批 → 重叠批次里先到的图立刻断闪，应被『第 2 批存活时第 1 批的图仍在』抓住"),
            ("_batches.value = _batches.value.filterNot { it.id == batchId }",
             "_batches.value = emptyList()",
             "定时器退回「谁先到谁清空全局」→ 第 1 批把第 2 批的辉光抹掉，应被『t=10700 时第二批仍在』抓住"),
            ("_batches.value = _batches.value.filterNot { it.id == batchId }",
             "_batches.value = _batches.value.filter { it.id == batchId }",
             "清理条件反了（留下到期的、删掉还活着的）→ 到期图不消失、别的图反被删，应被『t=11700 才允许清空』抓住"),
            ("_batches.value.lastOrNull { it.green.contains(uri) || it.red.contains(uri) }",
             "_batches.value.firstOrNull { it.green.contains(uri) || it.red.contains(uri) }",
             "取批从最新换成最旧 → 同一张图连两批时取到旧颜色（或旧批次号），应被『同色第二批取到 id=2』抓住"),
            ("_batches.value.lastOrNull { it.green.contains(uri) || it.red.contains(uri) }",
             "_batches.value.lastOrNull { it.green.contains(uri) }",
             "红闪判定被摘掉 → 已存在的图不闪，应被『第 2 批是红闪、红集合必须生效』抓住"),
        ],
    },
    "fastthumb": {
        "source": f"{PKG}/ui/components/FastLocalThumbDecoder.kt",
        "test_class": "*FastLocalThumbDecoderTest*",
        "description": "本地直解快路径的采样率与准入判定",
        "mutations": [
            ("if (shortSide <= targetSize) return 1",
             "if (shortSide <= targetSize) return 2",
             "源图小于目标时不再返回 1 → 解出比源图更小的图，应被『源图短边不超过目标时采样率为 1』抓住"),
            ("while (shortSide / (sample * 2) >= targetSize && sample < (1 shl 8))",
             "while (shortSide / (sample * 2) > targetSize && sample < (1 shl 8))",
             "边界从『不小于目标』收紧成『大于目标』→ 恰好等于目标时多降一档，应被『采样后短边仍不小于目标』抓住"),
            ("internal fun isLocalScheme(scheme: String?): Boolean = scheme == \"content\" || scheme == \"file\"",
             "internal fun isLocalScheme(scheme: String?): Boolean = true",
             "不再拦非本地 scheme → 云图/网络图绕开自有链路，应被『非本地 scheme 一律不走快路径』抓住"),
            # 长条分支：极端长条按长边收缩，把总像素压回目标格量级；普通图一律不收缩。
            # 去掉长条判定 → 675×900 的普通竖图（60.7 万像素 > 目标格 4 倍）也按长边收，
            # 短边被压到 338 以下整幅发糊，应被『普通图的短边不受长边收缩影响』抓住。
            ("if (!isExtremeStrip) return bitmap",
             "if (false) return bitmap",
             "取消长条判定 → 普通竖图也被按长边收缩、短边低于目标，应被『普通图的短边不受长边收缩影响』抓住"),
            ("if (pixels <= targetSize.toLong() * targetSize * 4) return bitmap",
             "if (pixels <= targetSize.toLong() * targetSize * 40) return bitmap",
             "长条收缩门槛抬到 40 倍 → 2600×340 长条不再收缩、总像素爆到目标格 7.7 倍，应被『长条图的总像素』抓住"),
            ("val isExtremeStrip = longSide >= shortSide * 2",
             "val isExtremeStrip = longSide >= shortSide * 20",
             "长条判定比例从 2 抬到 20 → 2600×340（7.6 倍）不再算长条，应被『长条图的总像素』抓住"),
        ],
    },
    "cover_metrics": {
        "source": f"{PKG}/ui/components/AlbumCoverPrewarm.kt",
        "test_class": "*AlbumCoverMetricsTest*",
        "description": "首屏封面预热的尺寸算式（错 1px 缓存键就对不上，预热全部白做）",
        "mutations": [
            ("CARD_HEIGHT_DP * COVER_WEIGHT * density",
             "CARD_HEIGHT_DP * density",
             "封面区高度漏乘 0.65 权重"),
            ("GRID_SPACING_DP * (span - 1) * density",
             "GRID_SPACING_DP * (span - 1)",
             "列间距没按密度换算"),
            ("GRID_H_PADDING_DP * 2f * density",
             "GRID_H_PADDING_DP * density",
             "左右内边距只算了一边"),
            ("maxOf(cellPx, coverHeightPx)",
             "cellPx",
             "漏掉封面区高度这个地板（列数多时解码尺寸偏小、放大发虚）"),
        ],
    },
    "pending_list": {
        "source": f"{PKG}/ui/components/PendingListHolder.kt",
        "test_class": "*PendingListHolderTest*",
        "description": "进程内列表的归属令牌（防前一实例抹掉后一次写入）",
        "mutations": [
            ("if (ownerToken != token) return false",
             "if (false) return false",
             "不再校验归属 → 前一个实例退出会抹掉后一次写入的列表，界面出现 5/0"),
            ("token += 1",
             "token += 0",
             "令牌不再自增 → 所有实例都认为自己是当前持有者"),
            ("items = null",
             "items = items",
             "release 不再真的清空 → 静态引用常驻，泄漏整个相册列表"),
            ("fun peek(): List<T> = items ?: emptyList()",
             "fun peek(): List<T> = items ?: throw IllegalStateException()",
             "冷恢复时抛异常而不是回退空列表"),
        ],
    },
    "imagecache": {
        "source": f"{PKG}/ui/components/PixelArtImage.kt",
        "test_class": "*ImageCacheInvalidationTest*",
        "description": "删除图片后自建缓存的键归属判定（cacheKeyBelongsTo）",
        "mutations": [
            ("if (key == modelText) return true",
             "if (key == modelText) return false",
             "完全相等也不再算本图，应被『不带尺寸的源短边键属于该图』抓住"),
            ("return sep == '|' || sep == '#'",
             "return true",
             "丢掉分隔符校验 → 前缀相同的别的图被连带清掉，应被『前缀相同的另一张图不被误清』抓住"),
            ("return sep == '|' || sep == '#'",
             "return sep == '|'",
             "只认竖线不认井号 → 长条图区域缓存漏清，应被『带井号的长条区域键属于该图』抓住"),
            ("return sep == '|' || sep == '#'",
             "return sep == '#'",
             "只认井号不认竖线 → 清晰图缓存漏清（删掉的图会重新出现），应被『带竖线尺寸的清晰图键属于该图』抓住"),
        ],
    },
    "sizetier": {
        "source": f"{PKG}/media/SizeTierTable.kt",
        "test_class": "*SizeTierTableRefreshTest*",
        "description": "屏幕尺寸变化后尺寸档位重算（refresh）",
        "mutations": [
            ("if (dm.widthPixels == lastWidthPx && dm.heightPixels == lastHeightPx) return false",
             "if (dm.widthPixels == lastWidthPx && dm.heightPixels == lastHeightPx) return true",
             "尺寸没变也报告已重算，应被『屏幕尺寸没变时不重算』抓住"),
            ("if (!initialized) {\n            init(context)\n            return initialized\n        }",
             "if (!initialized) return false",
             "未初始化时 refresh 什么都不做，应被『未初始化时 refresh 等价于 init』抓住"),
            ("gridTiers[cols] = Tier(max(1, (cellPx * CROP_HEADROOM).roundToInt()))",
             "gridTiers[cols] = Tier(max(1, cellPx.roundToInt()))",
             "丢掉 1.3 倍余量 → 格子放大后发糊，应被『档位等于格宽乘余量系数』抓住"),
            ("        val w = dm.widthPixels\n        val h = dm.heightPixels",
             "        val w = dm.heightPixels\n        val h = dm.widthPixels",
             "把宽高读反 → 横屏档位反而变小，应被『切换屏幕宽度后档位跟着变大』抓住"),
        ],
    },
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
            # 渲染层颜色：已抽成纯函数 badgeTintColor，单测逐条钉死（不再是盲区）
            ("MediaCloudBadge.ERROR -> scheme.error",
             "MediaCloudBadge.ERROR -> scheme.primary",
             "错误角标错用主色，应被『错误角标用错误色』抓住"),
        ],
        "auto": False,
    },
    "grid_prefetch_step": {
        "source": f"{PKG}/ui/performance/ScrollAwareGridPrefetchStrategy.kt",
        "test_class": "*SlotsPerVisibleLineTest*",
        "description": "网格预取的行步长换算：一行的格子数（列数），不是一屏总格子数",
        "mutations": [
            ("return offsetsY.groupingBy { it }.eachCount().values.max()",
             "return offsetsY.size",
             "把一屏总格子数当行步长（历史缺陷本体）→ 应被『总格子数不是行步长』抓住"),
            ("return offsetsY.groupingBy { it }.eachCount().values.max()",
             "return offsetsY.groupingBy { it }.eachCount().values.min()",
             "取最小行而非最大行 → 应被『末行不满时取最大组而非最小组』『首个可见行被顶部裁掉只剩两格时取下面满行』抓住"),
            ("    if (offsetsY.isEmpty()) return 1\n", "",
             "删掉空列表兜底（改为抛异常）→ 应被『空列表兜底返回一』抓住"),
            ("    if (offsetsY.isEmpty()) return 1",
             "    if (offsetsY.isEmpty()) return 0",
             "空列表返回 0（行步长为 0 会导致预取原地不动）→ 应被『空列表兜底返回一』抓住"),
        ],
        "auto": False,
    },
    "pending_delete": {
        "source": f"{PKG}/feature/mediaops/manager/PendingDeleteManager.kt",
        "test_class": "*PendingDeleteManagerTest*",
        "description": "照片延迟真删状态机（撤销/到期落盘/连删不泄漏/可观察快照）",
        "mutations": [
            ("            oldCommit(oldBatch)\n", "", "连删时上一批不立即落盘 → 应被『不泄漏』用例抓住"),
            ("            clear()\n            c?.invoke(batch)", "            c?.invoke(batch)", "到期落盘前不清状态 → 应被『到期落盘』或『落盘后不能撤销』抓住"),
            ("        if (job == null) return null", "        if (job == null) return pending", "无可撤销批次却返回非 null → 应被『无待删批次撤销返回 null』抓住"),
            ("        canUndo = true", "        canUndo = false", "安排后不可撤销 → 应被『窗口内撤销』抓住"),
            ("            delay(windowMillis)", "            delay(0)", "窗口缩短为 0（立即删）→ 应被『窗口内撤销不落盘』抓住"),
            # 缺陷③：快照只在首次推送、之后不更新 → UI 的 effect 键永不变化，第二批撤回条被吞
            ("        _snapshot.value = PendingDeleteSnapshot(",
             "        if (_snapshot.value == null) _snapshot.value = PendingDeleteSnapshot(",
             "快照只在首次推送、之后不再更新 → 应被『连续两批删除产生两个不同token的快照』抓住"),
            # 缺陷③：撤销/提交后快照残留 → UI 下次组合再弹一条已失效的撤回
            ("        canUndo = false\n        _snapshot.value = null",
             "        canUndo = false",
             "清空状态时不清快照 → 应被『撤销后快照置空』抓住"),
            # 批次序号不自增 → 撤销后重删同一张图，effect 键不变、撤回条不弹
            ("            batchId = nextBatchId++", "            batchId = nextBatchId",
             "批次序号不自增 → 应被『撤销后重删同一张图 仍产生新的批次序号』抓住"),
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
            # 原文为多行具参调用（本轮代码形状：selectedImages/opToken/message + lambda）。
            # 替换体只保留本地图：用调用点可见的 selectedImages.filterNot{isCloudOnly} 折算。
            ("        pendingDelete.schedule(\n" +
             "            selectedImages,\n" +
             "            opToken = opToken,\n" +
             "            message = deletedMessage(selectedImages)\n" +
             "        ) { batch ->",
             "        pendingDelete.schedule(\n" +
             "            selectedImages.filterNot { it.isCloudOnly },\n" +
             "            opToken = opToken,\n" +
             "            message = deletedMessage(selectedImages)\n" +
             "        ) { batch ->",
             "纯云图不进撤销窗口 → 应被『纯云图删除后应可撤回』抓住"),
            # 文案口径：整批纯云图才说"云图"；改成 any 会让混合批次也误报云图
            ("            if (batch.isNotEmpty() && batch.all { it.isCloudOnly }) {",
             "            if (batch.isNotEmpty() && batch.any { it.isCloudOnly }) {",
             "纯云图文案判据 all 改 any → 应被『含本地图的批次文案说图片』抓住"),
            # CP-1：注销若不在 finally（或干脆不注销），窗口到期提交这一路就丢注销。
            # 保留 withContext 外壳、只清空 lambda 体：语法仍合法，避免被读成 INVALID 而不是 KILLED。
            ("                    withContext(Dispatchers.Main) {\n" +
             "                        onRemovePendingOperationImageIds(batch.map { it.id }.toSet())\n" +
             "                    }",
             "                    withContext(Dispatchers.Main) {\n" +
             "                    }",
             "提交路径不注销待删 id（CP-1 退化）→ 应被『窗口到期提交_注销待删id』抓住"),
            # DF-1：进入撤销窗口时若不登记待删 id，窗口内的整表重读会把已乐观隐藏的行塞回网格
            ("        onAddPendingOperationImageIds(selectedImages.map { it.id }.toSet())",
             "        onAddPendingOperationImageIds(emptySet())",
             "进入撤销窗口不登记待删 id（DF-1 退化）→ 应被『删除进入撤销窗口_登记待删id』抓住"),
            # 撤销出口若不注销，这些行会被 pending 过滤永久挡住、回不来
            ("            onRemovePendingOperationImageIds(restored.map { it.id }.toSet())",
             "            onRemovePendingOperationImageIds(emptySet())",
             "撤销时不注销待删 id → 应被『撤销_注销待删id』抓住"),
            # 坑1 顺序保证：删本地文件前必须 join 归档任务（归档读像素算哈希，文件删了算不出）。
            # 只引用不等待（isCompleted 读属性），保语法合法且不布孤行，绕开顺序不变量。
            ("                    archiveJob?.join()",
             "                    archiveJob?.isCompleted",
             "删除/绕过 archiveJob.join，归档与删文件顺序保证失效 → 应被『本地图删除_归档未完成前不得删文件』抓住"),
        ],
        "auto": False,
    },
    # 标签虚拟相册的 pending 过滤读路径：切相册走 onImagesChanged（loadTagAlbumImages）
    # 与无副作用查询 getTagAlbumImages 各一条。两条读路径都要锁——任一漏 filter，DF-1 修好的
    # 回闪会从该路径漏回来。锚点靠上一行 sortImages 的变量名（filtered/matched）唯一区分，
    # 因为 `.filter { it.id !in pendingOperationImageIdsProvider() }` 本身出现两次。
    "tag_album_load_pending": {
        "source": f"{PKG}/feature/tag/manager/TagAlbumProvider.kt",
        "test_class": "*TagAlbumProviderPendingFilterTest*",
        "description": "标签虚拟相册切相册读路径剔除进行中图片（loadTagAlbumImages）",
        "mutations": [
            ("                MediaManager.sortImages(filtered, sortConfig)\n" +
             "                    .filter { it.id !in pendingOperationImageIdsProvider() }",
             "                MediaManager.sortImages(filtered, sortConfig)\n" +
             "                    .filter { true }",
             "切相册读路径不剔除进行中图片 → 应被『pending 命中时两条读路径都剔除进行中图片』抓住"),
        ],
        "auto": False,
    },
    "tag_album_query_pending": {
        "source": f"{PKG}/feature/tag/manager/TagAlbumProvider.kt",
        "test_class": "*TagAlbumProviderPendingFilterTest*",
        "description": "标签虚拟相册无副作用查询剔除进行中图片（getTagAlbumImages）",
        "mutations": [
            ("        MediaManager.sortImages(matched, sortConfig)\n" +
             "            .filter { it.id !in pendingOperationImageIdsProvider() }",
             "        MediaManager.sortImages(matched, sortConfig)\n" +
             "            .filter { true }",
             "无副作用查询读路径不剔除进行中图片 → 应被『pending 命中时两条读路径都剔除进行中图片』抓住"),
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
    "cloud_attach_decision": {
        "source": f"{PKG}/ui/cloud/CloudAttachDecision.kt",
        "test_class": "*CloudAttachDecisionTest*",
        "description": "接入云盘账号判定（0/1/多账号分支、非 ACTIVE 剔除、私密相册阿里云盘风险提示）",
        "mutations": [
            ("    accounts.filter { it.status == CloudAccountStatus.ACTIVE }",
             "    accounts",
             "不再剔除非 ACTIVE 账号（需重新授权/已登出也参与选择）→ 应被『非 ACTIVE 不参与选择』抓住"),
            ("        usable.isEmpty() -> CloudAttachDecision.NeedCloudAccount",
             "        usable.isEmpty() -> CloudAttachDecision.PickAccount(emptyList(), null)",
             "零账号不再提示去云盘中心 → 应被『零账号提示去云盘中心』抓住"),
            ("        usable.size == 1 -> {",
             "        usable.size <= 2 -> {",
             "两个可用账号被当成单账号自动跳过选择器 → 应被『多账号弹选择器』抓住"),
            ("    if (privateAlbum && provider == CloudProvider.ALIYUN) CLOUD_PRIVACY_HINT else null",
             "    if (privateAlbum && provider == CloudProvider.ONEDRIVE) CLOUD_PRIVACY_HINT else null",
             "私密风险提示判错服务商 → 应被『私密+阿里云盘给风险提示』抓住"),
            ("            hint = cloudPickHint(privateAlbum),",
             "            hint = null,",
             "选择器丢掉私密隐私提示 → 应被『私密多账号带隐私提示』抓住"),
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
        "description": "退避基底默认值 + 分片大小硬约束（退避主体已抽到 net/HttpRetry.kt，见 http_retry 目标）",
        "mutations": [
            ("    fun backoffDelay(attempt: Int, baseMillis: Long = 500L, capMillis: Long = 8_000L): Long =",
             "    fun backoffDelay(attempt: Int, baseMillis: Long = 250L, capMillis: Long = 8_000L): Long =",
             "转发层退避基底默认值改小 → 应被『指数退避序列 500…』抓住"),
            ("    internal const val CHUNK_SIZE = 10 * 1024 * 1024",
             "    internal const val CHUNK_SIZE = 5 * 1024 * 1024 + 1",
             "分片大小非 320KiB 整数倍 → 应被『分片大小满足 Graph 硬约束』抓住"),
        ],
        "auto": False,
    },
    "http_retry": {
        "source": f"{PKG}/net/HttpRetry.kt",
        "test_class": "*BackoffTest*",
        "description": "重试退避序列 + 429 Retry-After 解析（通用重试组件）",
        "mutations": [
            ("        return minOf(capMillis, delay)",
             "        return delay",
             "去掉退避封顶 → 应被『指数退避序列…封顶』抓住"),
            ("            return (seconds * 1000L).coerceIn(1_000L, 300_000L)",
             "            return (seconds * 1000L)",
             "Retry-After 去掉夹取 → 应被『Retry-After 数字秒解析并夹取』抓住"),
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
    "all_album_cover": {
        "source": f"{PKG}/media/AllAlbumCover.kt",
        "test_class": "*AllAlbumCoverTest*",
        "description": "「所有」拼图封面与相册网格同源（按排序取前 4，含云图）",
        "mutations": [
            # 退回裸拼接（原真机缺陷）→ 封面不再跟随排序
            ("        val picked = MediaManager.sortImages(\n            mergeCandidates(allImages, allVideos, allPrivateImages, allCloudImages),\n            savedSortConfig ?: defaultSortConfigFor(ALL_ALBUM_ID),\n        ).take(MAX_TILES)",
             "        val picked = (allImages + allVideos + allPrivateImages).take(MAX_TILES)",
             "封面退回未排序裸拼接 → 应被『按修改时间倒序取前4』抓住"),
            # 忽略用户设过的排序 → 永远走默认序
            ("            savedSortConfig ?: defaultSortConfigFor(ALL_ALBUM_ID),",
             "            defaultSortConfigFor(ALL_ALBUM_ID),",
             "忽略用户在「所有」里设的排序 → 应被『用户设过的排序优先』抓住"),
            # 只取 1 张 → 拼图退化成单图
            (").take(MAX_TILES)",
             ").take(1)",
             "拼图只取 1 张 → 应被『最多取4张』抓住"),
            # 不并入云图（原真机缺陷：云端图片被"跳过"）→ 纯云封面出不来
            ("        val locals = allImages + allVideos + allPrivateImages\n        val localNames = locals.mapNotNull { it.name }.toHashSet()\n        return locals + allCloudImages.filterNot { it.name != null && it.name in localNames }",
             "        val locals = allImages + allVideos + allPrivateImages\n        val localNames = locals.mapNotNull { it.name }.toHashSet()\n        return locals",
             "候选不并入云图 → 应被『云图纳入候选』抓住"),
            # 去掉同名去重 → 已下载的同名图在封面里重复
            ("        return locals + allCloudImages.filterNot { it.name != null && it.name in localNames }",
             "        return locals + allCloudImages",
             "不去重同名云占位 → 应被『本地已有同名文件时隐藏同名云占位』抓住"),
        ],
        "auto": False,
    },
    "media_thumb_policy": {
        "source": f"{PKG}/ui/components/MediaThumbPolicy.kt",
        "test_class": "*MediaThumbPolicyTest*",
        "description": "缩略图取图来源：云图/云视频→云端缩略图、本地视频→抽首帧、本地图→解码",
        "mutations": [
            # 先判 isVideo：云视频会被误判成本地抽帧 → 必空白（原真机缺陷）
            ("        image.isCloudOnly -> ThumbSource.CLOUD_THUMB\n        image.isVideo -> ThumbSource.LOCAL_VIDEO_FRAME",
             "        image.isVideo -> ThumbSource.LOCAL_VIDEO_FRAME\n        image.isCloudOnly -> ThumbSource.CLOUD_THUMB",
             "先判视频再判云 → 云视频误入本地抽帧，应被『云端视频走云端缩略图』抓住"),
            # 云图不特殊处理 → 退回本地图片分支（虽然 uri 仍能走 Coil，但语义错、且视频会漏）
            ("        image.isCloudOnly -> ThumbSource.CLOUD_THUMB\n",
             "",
             "去掉云图分支 → 应被『云端图片走云端缩略图』抓住"),
            # 本地视频不抽帧 → 退回本地图片（原真机缺陷：视频格透明"空气"）
            ("        image.isVideo -> ThumbSource.LOCAL_VIDEO_FRAME\n",
             "",
             "本地视频不抽帧 → 应被『本地视频抽首帧』抓住"),
        ],
        "auto": False,
    },
    "cover_picker": {
        "source": f"{PKG}/media/CoverPicker.kt",
        "test_class": "*CoverPickerTest*",
        "description": "单图封面选取：优先非视频、全视频退首张、空为空",
        "mutations": [
            # 不再跳过视频 → 视频当选封面（相册/标签卡封面变视频占位）
            ("            if (!item.isVideo) return item\n",
             "            return item\n",
             "不再跳过视频 → 应被『优先取第一张非视频』抓住"),
            # 全视频时不退首张 → 返回 null（封面空白）
            ("        return sorted.firstOrNull()",
             "        return null",
             "全视频不退首张 → 应被『全是视频时退回第一张』抓住"),
            # sortConfig 非空时也保持原序 → 排序失效（带下一行以区分 pickFirstItem 的同名行）
            ("        val sorted = if (sortConfig != null) MediaManager.sortImages(mediaItems, sortConfig) else mediaItems\n        return pickFirstFromSorted(sorted)",
             "        val sorted = mediaItems\n        return pickFirstFromSorted(sorted)",
             "忽略排序配置 → 应被『给定排序时先排序再取』抓住"),
            # pickFirstItem 退化成返回首项（不排序）→ 视频卡封面不随排序
            ("    fun pickFirstItem(mediaItems: List<ImageItem>, sortConfig: SortConfig?): ImageItem? {\n        val sorted = if (sortConfig != null) MediaManager.sortImages(mediaItems, sortConfig) else mediaItems\n        return pickFirstImage(sorted)",
             "    fun pickFirstItem(mediaItems: List<ImageItem>, sortConfig: SortConfig?): ImageItem? {\n        return mediaItems.firstOrNull()",
             "pickFirstItem 退化成首项不排序 → 应被『pickFirstItem 按排序返回条目』抓住"),
        ],
        "auto": False,
    },
    "viewer_chrome": {
        "source": f"{PKG}/feature/viewer/ViewerChromePolicy.kt",
        "test_class": "*ViewerChromePolicyTest*",
        "description": "查看器顶/底栏显隐：全屏 或 放大 任一成立即隐藏",
        "mutations": [
            # 去掉全屏来源（原真机缺陷：视频全屏不隐藏菜单）
            ("        isFullscreen || scale > ZOOM_HIDE_THRESHOLD",
             "        scale > ZOOM_HIDE_THRESHOLD",
             "全屏不再隐藏顶/底栏 → 应被『视频全屏时隐藏』抓住"),
            # 阈值 > 变 >= → 恰好 1.02 被误判为看细节
            ("        isFullscreen || scale > ZOOM_HIDE_THRESHOLD",
             "        isFullscreen || scale >= ZOOM_HIDE_THRESHOLD",
             "阈值 > 改 >=（1.02 误隐藏）→ 应被『等于阈值不隐藏』抓住"),
            # 去掉放大来源 → 图片放大不再让位
            ("        isFullscreen || scale > ZOOM_HIDE_THRESHOLD",
             "        isFullscreen",
             "放大不再隐藏顶/底栏 → 应被『放大超过阈值时隐藏』抓住"),
            # btn_info 与底栏/计数器拆分后独立可见性：只有视频全屏才隐藏信息钮
            ("    fun shouldHideInfoButton(isVideoFullscreen: Boolean): Boolean = isVideoFullscreen",
             "    fun shouldHideInfoButton(isVideoFullscreen: Boolean): Boolean = false",
             "信息钮视频全屏也不隐藏 → 应被『视频全屏时信息钮隐藏』抓住"),
            ("    fun shouldHideInfoButton(isVideoFullscreen: Boolean): Boolean = isVideoFullscreen",
             "    fun shouldHideInfoButton(isVideoFullscreen: Boolean): Boolean = true",
             "信息钮恒隐藏（图片放大也消失）→ 应被『图片放大时信息钮不隐藏』抓住"),
        ],
        "auto": False,
    },
    "albums_custom_filter": {
        "source": f"{PKG}/ui/screens/AlbumCustomFilter.kt",
        "test_class": "*AlbumCustomFilterTest*",
        "description": "相册三态过滤：ALL 全显、LOCAL 去云、CLOUD 只云、无云相册恒 ALL、循环顺序、解析容错",
        "mutations": [
            # LOCAL 态反向只留云相册 → 过滤语义彻底反了
            ("    CustomAlbumFilter.LOCAL -> albums.filterNot { isCloud(it) }",
             "    CustomAlbumFilter.LOCAL -> albums.filter { isCloud(it) }",
             "LOCAL 态反向只留云相册 → 应被『local_过滤掉纯云与已接入云的混合相册』抓住"),
            # CLOUD 态反向只留本地相册
            ("    CustomAlbumFilter.CLOUD -> albums.filter { isCloud(it) }",
             "    CustomAlbumFilter.CLOUD -> albums.filterNot { isCloud(it) }",
             "CLOUD 态反向只留本地相册 → 应被『cloud_只留纯云与已接入云的混合相册』抓住"),
            # 无云相册仍循环切态 → 没有云相册时标题整行不可点，恒回 ALL
            ("    if (!hasCloudAlbum) CustomAlbumFilter.ALL else when (state) {",
             "    if (false) CustomAlbumFilter.ALL else when (state) {",
             "无云相册仍循环切态 → 应被『无云相册时next恒为all』抓住"),
            # ALL 直接跳到 CLOUD 破坏循环顺序
            ("        CustomAlbumFilter.ALL -> CustomAlbumFilter.LOCAL",
             "        CustomAlbumFilter.ALL -> CustomAlbumFilter.CLOUD",
             "ALL 直接跳到 CLOUD 破坏循环顺序 → 应被『next循环_all到local到cloud再回all』抓住"),
            # 解析容错大小写 → 篡改非法值回落边界（大小写敏感，小写枚举名应非法）
            ("            runCatching { valueOf(value) }.getOrDefault(ALL)",
             "            runCatching { valueOf(value.uppercase()) }.getOrDefault(ALL)",
             "解析容错大小写（篡改非法值回落边界）→ 应被『解析非法值回落all』中的小写断言抓住"),
        ],
        "auto": False,
    },
    "mainviewmodel_leave_selection": {
        "source": f"{PKG}/MainViewModel.kt",
        "test_class": "*MainViewModelLeaveSelectionTest*",
        "description": "退后台清理瞬时态只清 moved 角标，不代做清多选的退出决定",
        "mutations": [
            # 把 exitSelectionMode 重新塞回离开页面的清理 → 多选被误清
            ("        clearMovedImages() // 经 MediaActions 委托（by mediaActions）转发",
             "        selectionManager.exitSelectionMode(); clearMovedImages()",
             "把 exitSelectionMode 重新塞回离开页面的清理 → 多选被误清，应被『退后台清空瞬时状态后多选与勾选仍保留_核心回归』抓住"),
            # 整段清空 moved 清理 → 已移动角标不再清
            ("        clearMovedImages() // 经 MediaActions 委托（by mediaActions）转发",
             "        /* clearMovedImages 已被移除 */",
             "整段清空 moved 清理 → 已移动角标不再清，应被『退后台仍清已移动角标_清理未被一并删空』抓住"),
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
    "move_route_cloud_only": {
        "source": f"{PKG}/feature/mediaops/manager/MoveRouting.kt",
        "test_class": "*MoveRoutingTest*",
        "description": "移动路由：只有纯云图+云相册目标才云端直连；本地图必须走本地搬（防丢本地副本）",
        "mutations": [
            # 纯云图+云目标不再走云端直连 → 退化成下载再搬
            ("    targetCloudLinked -> MoveRoute.CLOUD_ONLY_VIA_CLOUD",
             "    targetCloudLinked -> MoveRoute.DOWNLOAD_THEN_LOCAL",
             "云+纯云不走云端直连 → 应被『纯云图 目标云相册 走云端直连』抓住"),
            # 本地图也走云端 move → 会丢本地副本
            ("    !isCloudOnly -> MoveRoute.LOCAL_MOVE",
             "    !isCloudOnly -> MoveRoute.CLOUD_ONLY_VIA_CLOUD",
             "本地图误走云端 move → 应被『本地图 永远走本地搬』抓住"),
            # 纯云图+本地目标误走云端 → 目标无云目录
            ("    else -> MoveRoute.DOWNLOAD_THEN_LOCAL",
             "    else -> MoveRoute.CLOUD_ONLY_VIA_CLOUD",
             "纯云+本地目标误走云端 → 应被『纯云图 目标纯本地相册 走下载再搬』抓住"),
            # 拆分把本地图也算进纯云 → 目标云时本地图被云端 move 丢副本
            ("        if (img.isCloudOnly) cloudOnly.add(img) else local.add(img)",
             "        cloudOnly.add(img)",
             "拆分把本地图当纯云 → 应被『拆分 纯云图与本地图』抓住"),
        ],
        "auto": False,
    },
    "media_upload_gate": {
        "source": f"{PKG}/sync/media/MediaUploadGate.kt",
        "test_class": "*MediaUploadGateTest*",
        "description": "上传通道互斥：持有时 tryAcquire 必 false（后台同步据此让路、不阻塞）",
        "mutations": [
            # tryAcquire 改成永远成功（不退让）→ 应被『空置时 tryAcquire 成功 占用后再次失败』抓住
            ("    suspend fun tryAcquire(): Boolean = mutex.tryLock()",
             "    suspend fun tryAcquire(): Boolean = true",
             "tryAcquire 恒成功 → 应被『空置时 tryAcquire 成功 占用后再次失败』抓住"),
        ],
        "auto": False,
    },
    "upload_session_name": {
        "source": f"{PKG}/graph/GraphClientManager.kt",
        "test_class": "*UploadSessionNameTest*",
        "description": "createUploadSession body.name 取路径末段（防止与路径不符 400）",
        "mutations": [
            # 取路径首段而非末段（错配）→ 应被『取路径末段作为文件名』抓住
            ("        remotePath.substringAfterLast('/').ifBlank { remotePath }",
             "        remotePath.substringBefore('/').ifBlank { remotePath }",
             "name 取路径首段 → 应被『取路径末段作为文件名』抓住"),
            # JSON 不转义双引号 → 应被『JSON 转义反斜杠与双引号』抓住
            ("        s.replace(\"\\\\\", \"\\\\\\\\\").replace(\"\\\"\", \"\\\\\\\"\")",
             "        s",
             "JSON 不转义 → 应被『JSON 转义反斜杠与双引号』抓住"),
        ],
        "auto": False,
    },
    "media_activity_group": {
        "source": f"{PKG}/sync/media/MediaActivityTracker.kt",
        "test_class": "*MediaActivityTrackerTest*",
        "description": "媒体活动分组：同类相加、异类分行（异类不相加→不串味）",
        "mutations": [
            # 异类也相加成一条（丢失分支）→ 应被『异类各占一条 不合并』抓住
            ("            val (d, t) = byKind[op.kind] ?: (0 to 0)\n            byKind[op.kind] = (d + op.done) to (t + op.total)",
             "            byKind[op.kind] = op.done to op.total",
             "同类不相加（后者覆盖前者）→ 应被『同类多路相加成一条』抓住"),
            # 不再按 Kind 顺序输出（用输入序）→ 应被『输出按 Kind 声明序 稳定不抖动』抓住
            ("        return Kind.entries.mapNotNull { k -> byKind[k]?.let { (d, t) -> MediaActivity(k, d, t) } }",
             "        return byKind.entries.map { (k, v) -> MediaActivity(k, v.first, v.second) }",
             "不按 Kind 声明序输出 → 应被『输出按 Kind 声明序 稳定不抖动』抓住"),
            # total 为 0 时也算进度（除零/假进度）→ 应被『进度 total 未知时为 null』抓住
            ("        val progress: Float? get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null",
             "        val progress: Float? get() = (done.toFloat() / total).coerceIn(0f, 1f)",
             "total 未知也硬算进度 → 应被『进度 total 未知时为 null』抓住"),
        ],
        "auto": False,
    },
    "cloud_delete_by_identity": {
        "source": f"{PKG}/sync/media/MediaCloudActions.kt",
        "test_class": "*CloudDeleteByIdentityTest*",
        "description": "云端删除优先按 remoteId（ADR 0044）：同名不同图不误删",
        "mutations": [
            # 退化为纯按名字匹配 → 同名不同图被误删
            ("        ): Boolean = when {\n            remoteIds.isNotEmpty() -> childId in remoteIds\n            else -> childName != null && childName in names\n        }",
             "        ): Boolean = when {\n            else -> childName != null && childName in names\n        }",
             "有 remoteId 也退回按名匹配 → 应被『有 remoteId 时同名不同 id 不删』抓住"),
        ],
        "auto": False,
    },
    "delta_deletion_extract": {
        "source": f"{PKG}/sync/engine/SyncEngine.kt",
        "test_class": "*RemoteDeletionTombsTest*",
        "description": "delta 删除事件提取（ADR 0044）：只认 deleted+id+基线命中",
        "mutations": [
            # 不检查 deleted → 新增/更新项被当成删除，误删本地
            ("            if (item.deleted == null) continue",
             "            if (false) continue",
             "更新项也当删除 → 应被『未删除的项不产出墓碑』抓住"),
            # 不查基线 → 历史删除被重复处理
            ("            val relPath = idToPath[id] ?: continue",
             "            val relPath = idToPath[id] ?: (\"X\" + id)",
             "基线未命中也给路径 → 应被『删除项但基线里没有对应 id 忽略』抓住"),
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
            # 先上传再释放：上传失败的图也并入可释放 → 会删掉本地云端都没有的图
            ("                if (img.id in uploadedOkIds) releasable.add(img) else stillLocal.add(img)",
             "                releasable.add(img)",
             "上传失败也并入可释放 → 应被『上传失败的图必须保留（保命）』抓住"),
            # 不管上传成功与否，全部当作成功 → 应被『部分成功 只并入成功的』抓住
            ("                if (img.id in uploadedOkIds) releasable.add(img) else stillLocal.add(img)",
             "                stillLocal.add(img)",
             "待上传一律当作失败 → 应被『上传成功的图并入可释放』抓住"),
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
    "sync_delete_evidence": {
        "source": f"{PKG}/sync/engine/SyncPlanner.kt",
        "test_class": "*SyncPlannerTest*",
        "description": "删除必须有证据（ADR 0043）：无墓碑不删；有 REMOTE 墓碑且本地未变才删本地",
        "mutations": [
            # 退回旧行为：云端缺失就删本地（这正是"新建标签立刻同步就消失"的元凶）
            ("                        remoteTomb == null -> {\n                            // 基线里有、云端现在没有，但**没有任何删除证据**。",
             "                        remoteTomb == null -> {\n                            result.add(SyncPlanItem(path, SyncAction.DELETE_LOCAL, null, null, 0L, \"旧行为\"))\n                            // 基线里有、云端现在没有，但**没有任何删除证据**。",
             "云端缺失无证据也删本地 → 应被『云端缺失且无删除证据 应上传』抓住"),
            # 有 REMOTE 墓碑时不再核对本地是否被改写 → 复用 id 的新标签被误删
            ("                        b.localSize != l.size || b.localMtime != l.mtime -> {",
             "                        false -> {",
             "有墓碑时不核对本地内容 → 应被『云端删除有证据但本地已被改写 应上传』抓住"),
            # 本地删除证据不校验 remoteId → 同路径新文件被误删云端
            ("                        localTomb != null &&\n                            (b.remoteId == r.id || localTomb.remoteId == r.id) -> {",
             "                        localTomb != null -> {",
             "本地墓碑不校验云端身份 → 应被『本地删除证据与云端 id 不符 应下载』抓住"),
        ],
        "auto": False,
    },
    "app_notice_bus": {
        "source": f"{PKG}/ui/components/AppMessageBus.kt",
        "test_class": "*AppMessageBusTest*",
        "description": "唯一提示总线：新覆盖旧、旧动作失效、进度夹取、跨批次抑制不串味",
        "mutations": [
            # 覆盖时不清旧动作 → 旧"撤回"按钮残留，误撤回
            ("        pendingAction = null // 覆盖旧提示时，旧的动作按钮必须失效，否则会误触发\n        _notice.value = Notice(seq.incrementAndGet(), message, opToken = opToken, kind = kind)",
             "        _notice.value = Notice(seq.incrementAndGet(), message, opToken = opToken, kind = kind)",
             "覆盖不清旧动作 → 应被『新提示替换时旧动作不能误触发』抓住"),
            # 不夹取进度 → 越界进度画坏
            ("progress = progress?.coerceIn(0f, 1f)",
             "progress = progress",
             "不夹取进度 → 应被『确定进度被夹到0到1』抓住"),
            # 缺陷③：抑制判定按"族前缀"而不是"精确 token" → 点掉 a 就会连 b 一起吞
            ("        kind == NoticeKind.INFO && opToken != null && isSuppressed(opToken)",
             "        kind == NoticeKind.INFO && opToken != null &&\n            (isSuppressed(opToken) || suppressed.keys.any { it.substringBefore(':') == opToken.substringBefore(':') })",
             "抑制按族前缀匹配（跨批次串味）→ 应被『点掉A的撤回条 A的完成提示被抑制 但B的撤回条照常弹』抓住"),
            # 缺陷③变体：旧批完成提示直接覆盖新批的撤回条 → 用户点不到撤回
            ("        if (currentToken == opToken) return false\n        return currentToken.substringBefore(':') == opToken.substringBefore(':')",
             "        if (currentToken == opToken) return false\n        return false",
             "取消同族避让 → 应被『旧批完成提示不顶掉新批撤回条_yieldToInteractive』抓住"),
            # 避让过宽：同批次也会被吞 → 正常完成提示消失
            ("        if (currentToken == opToken) return false\n",
             "",
             "同批次也避让（正常完成提示被吞）→ 应被『yieldToInteractive不吞跨族或同批次提示』抓住"),
            # 避让不看 kind → INFO 覆盖 INFO 也被拦，提示不更新
            ("        if (current.kind != NoticeKind.INTERACTIVE) return false\n",
             "",
             "避让不限定交互型 → 应被『yieldToInteractive只避让交互型不避让纯文字』抓住"),
        ],
        "auto": False,
    },
    "media_account_shard": {
        "source": f"{PKG}/data/ConfigManager.kt",
        "test_class": "*ConfigManagerMediaSyncAccountTest*",
        "description": "媒体同步状态按账号分片 + legacy 迁移认领（P0-9）",
        "mutations": [
            # 读分片只认旧裸 key、丢掉规范 key（<provider>:<providerAccountId>）→ 写进去的片读不回来
            ("                root.accounts[shardKeyFor(CloudProvider.ONEDRIVE, rawId)]?.let { return it }\n                root.accounts[rawId]?.let { return it }",
             "                root.accounts[rawId]?.let { return it }",
             "读分片丢掉规范 key → 应被『不同账号各写各的片互不污染』抓住"),
            # 不认领 legacy → 旧数据在登录后丢失
            ("                val adopted = root.accounts.remove(LEGACY_ACCOUNT_ID) ?: MediaSyncStateFile()",
             "                val adopted = MediaSyncStateFile()",
             "不认领 legacy 片 → 应被『首次拿到真实账号时认领 legacy 片』抓住"),
        ],
        "auto": False,
    },
    "cloud_move_restore_time": {
        "source": f"{PKG}/sync/media/CloudMediaMover.kt",
        "test_class": "*CloudMediaMoverTimeTest*",
        "description": "移动后时间回写：修改时间回写、拍摄时间不可信时不写 createdDateTime（防日期失真）",
        "mutations": [
            # 不看 captureTrusted，直接用拍摄时间写 createdDateTime → 应被『拍摄时间不可信时绝不写 createdDateTime（红线）』抓住
            ("        createdIso = captureMillis.takeIf { captureTrusted && it > 0 }",
             "        createdIso = captureMillis.takeIf { it > 0 }",
             "不管可信度就写拍摄时间 → 应被『拍摄时间不可信时绝不写 createdDateTime（红线）』抓住"),
            # 修改时间不回写 → 应被『修改时间总是回写（有值）』抓住
            ("        modifiedIso = lastModifiedMillis.takeIf { it > 0 }\n            ?.let { cloudMillisToIso(it) }",
             "        modifiedIso = null",
             "不写修改时间 → 应被『修改时间总是回写（有值）』抓住"),
        ],
        "auto": False,
    },
    "cloud_move_resolve": {
        "source": f"{PKG}/sync/media/CloudMediaMover.kt",
        "test_class": "*CloudMediaMoverTest*",
        "description": "移动的云端侧纯逻辑：resolveCloudItems 定位 remoteId / uniqueName 重名落位",
        "mutations": [
            # 落点表用错键（不归一 file://）→ 本地项按路径查不到云端
            ("            ?: keyToRemote[keyOf(img.uri.toString())]",
             "            ?: keyToRemote[img.uri.toString()]",
             "落点表用未归一键查询 → 应被『本地项经落点表反查 remoteId』抓住"),
            # 不用自带 remoteId（改回退兜底）→ 优先级错，应被『remoteId 自带优先』抓住
            ("        val rid = img.remoteId",
             "        val rid: String? = null",
             "丢弃自带 remoteId → 应被『remoteId 自带优先于落点表与文件名』抓住"),
            # 重名不递增（固定 (1)）→ 连续撞名时生成重复名，应被『连续重名递增到空位』抓住
            ("        var i = 1\n        while (\"$stem ($i)$ext\" in taken) i++",
             "        var i = 1",
             "重名序号不递增 → 应被『连续重名递增到空位』抓住"),
            # 无冲突时也改名 → 应被『无重名时保持原名』抓住
            ("        if (baseName !in taken) return baseName",
             "        if (baseName !in taken) return \"$baseName (0)\"",
             "无冲突也改名 → 应被『无重名时保持原名』抓住"),
            # 无扩展名处理错（把整串当 stem 之外）→ 应被『无扩展名文件重名加序号』抓住
            ("        val stem = if (dot > 0) baseName.substring(0, dot) else baseName",
             "        val stem = baseName",
             "无扩展名时误带扩展名 → 应被『无扩展名文件重名加序号』抓住"),
        ],
        "auto": False,
    },
    "cloud_live_downloaded_ids": {
        "source": f"{PKG}/sync/media/MediaCloudScanner.kt",
        "test_class": "*MediaCloudScannerTest*",
        "description": "云占位过滤判据：只有落点文件真实存在的 remoteId 才算『本地已有』",
        "mutations": [
            # 不查文件存在性、账本照单全收 → 残留账本会把云占位误滤（应被『账本条数多于落点文件时只留存在的』抓住）
            ("        .mapNotNullTo(HashSet()) { (remoteId, loc) -> remoteId.takeIf { exists(loc) } }",
             "        .mapNotNullTo(HashSet()) { (remoteId, loc) -> remoteId }",
             "不看文件存在性直接收录 → 应被『账本条数多于落点文件时只留存在的』抓住"),
            # 存在性判反 → 只有文件已删的才收录（应被『落点文件存在的才算本地已有』抓住）
            ("        .mapNotNullTo(HashSet()) { (remoteId, loc) -> remoteId.takeIf { exists(loc) } }\n\n    /**\n     * 并行版",
             "        .mapNotNullTo(HashSet()) { (remoteId, loc) -> remoteId.takeIf { !exists(loc) } }\n\n    /**\n     * 并行版",
             "存在性判反 → 应被『落点文件存在的才算本地已有』抓住"),
        ],
        "auto": False,
    },
    "tag_filter_size_gate": {
        "source": f"{PKG}/feature/filter/manager/FilterEngine.kt",
        "test_class": "*FilterEngineTest*",
        "description": "大小预筛门（残缺不参与候选、门作废条件、大小命中判定）",
        "mutations": [
            # size<=0 也算完整身份 → 应被『残缺身份计入缺口但不进候选集』抓住
            ("                    if (size == null || size <= 0) {",
             "                    if (size == null) {",
             "把 size<=0 也当完整候选 → 应被『残缺身份计入缺口但不进候选集』抓住"),
            # 去掉 complete 前置 → 门作废也能跳过 → 应被『候选集为空时门作废永不跳过』抓住
            ("            complete && itemSize > 0 && itemSize !in sizes",
             "            itemSize > 0 && itemSize !in sizes",
             "门作废仍能跳过 → 应被『候选集为空时门作废永不跳过』抓住"),
            # 去掉 itemSize>0 → 尺寸未知也判跳过 → 应被『条目尺寸未知时保守不跳过』抓住
            ("            complete && itemSize > 0 && itemSize !in sizes",
             "            complete && itemSize !in sizes",
             "尺寸未知也跳过 → 应被『条目尺寸未知时保守不跳过』抓住"),
        ],
        "auto": False,
    },
    "tag_filter_backfill": {
        "source": f"{PKG}/feature/tag/manager/TagIdentityBackfill.kt",
        "test_class": "*TagIdentityBackfillTest*",
        "description": "分级回写（幂等、size 覆盖语义、地址入槽、绝不造新身份卡）",
        "mutations": [
            # 去掉"哈希必须在档案里"红线 → 会凭空造新身份卡 → 应被『哈希不在档案时不新增身份卡』抓住
            ("        val identity = tagData.images[hash] ?: return false",
             "        val identity = tagData.images.getOrPut(hash) { TagData.ImageIdentity() }",
             "地址/大小可造新身份卡 → 应被『哈希不在档案时不新增身份卡』抓住"),
            # size 只在缺失时写（不覆盖坏值）→ 应被『大小坏掉时用观测值覆盖』抓住
            ("        if (identity.size == size) return false",
             "        if (identity.size != null) return false",
             "坏大小不被覆盖 → 应被『大小坏掉时用观测值覆盖』抓住"),
            # 忽略 size<=0 校验 → 无效大小也写 → 应被『观测大小无效时不写大小』抓住
            ("        if (size == null || size <= 0) return false",
             "        if (size == null) return false",
             "无效大小(<=0)也写入 → 应被『观测大小无效时不写大小』抓住"),
            # 槽位分发错（路径也当 uri 槽）→ 应被『文件路径入path槽』『槽位按地址形态分发』抓住
            ("        address.startsWith(\"content://\") -> Slot.URI",
             "        address.startsWith(\"content://\") -> Slot.PATH",
             "content 地址入错槽 → 应被『content地址入uri槽』抓住"),
        ],
        "auto": False,
    },
    "tag_filter_address_verdict": {
        "source": f"{PKG}/feature/filter/manager/FilterEngine.kt",
        "test_class": "*CloudSuspectedTest*",
        "description": "地址命中分级（NO_SIZE 待回填 / 大小不符复核 / 云图直通 / 未命中）",
        "mutations": [
            # 未命中返回 NO_SIZE 而非 MISS → 应被『地址未命中返回MISS』抓住
            ("                else -> return AddressVerdict.MISS",
             "                else -> return AddressVerdict.NO_SIZE",
             "未命中当成待回填 → 应被『地址未命中返回MISS』抓住"),
            # 档案无大小当成已确认 → 应被『地址命中但档案无大小走NO_SIZE』抓住
            ("addressToSize[hitKey] ?: addressToSize[uriString] ?: return AddressVerdict.NO_SIZE",
             "addressToSize[hitKey] ?: addressToSize[uriString] ?: return AddressVerdict.CONFIRMED",
             "无大小当成已确认(不回填) → 应被『地址命中但档案无大小走NO_SIZE』抓住"),
            # 云图不再直通（走大小复核）→ 应被『云图地址命中即使大小不符也放行』抓住
            ("            if (CloudUri.isCloud(image.uri)) return AddressVerdict.CLOUD_CONFIRMED",
             "            if (false) return AddressVerdict.CLOUD_CONFIRMED",
             "云图不走直通 → 应被『云图地址命中即使大小不符也放行』抓住"),
        ],
        "auto": False,
    },
    "emoji_pinyin_multi": {
        "source": f"{PKG}/utils/PinyinUtils.kt",
        "test_class": "*PinyinUtilsPolyphoneTest*",
        "description": "emoji 多音节（星星=xing xing star）撑起 xingxing/xx 搜索；按码点遍历防 4 字节 emoji 劈裂",
        "mutations": [
            # emoji 退回单格（整串压一格）→ 星星 emoji 只贡献单字母 x，xingxing/xx 都搜不到
            ("        EMOJI_PINYIN[chStr]?.split(' ')?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }",
             "        EMOJI_PINYIN[chStr]?.let { listOf(it.replace(\" \", \"\")) }?.takeIf { it.isNotEmpty() }",
             "emoji 退回单格 → 应被『星星可按xingxing/xx命中』抓住"),
            # 分隔符切错（仍单格）→ 同上，多音节查询搜不到
            ("        EMOJI_PINYIN[chStr]?.split(' ')?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }",
             "        EMOJI_PINYIN[chStr]?.split(',')?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }",
             "emoji 音节分隔符切错 → 应被『星星可按xingxing/xx命中』抓住"),
            # 退回按 char 前进（charCount 恒 1）→ 增补平面 emoji 被劈成两个孤立代理，两路都搜不到
            ("            val cp = Character.codePointAt(text, i)\n            val charCount = Character.charCount(cp)",
             "            val cp = Character.codePointAt(text, i)\n            val charCount = 1",
             "退回按 char 遍历 → 应被『增补平面星星 emoji 按 xingxing/xx 命中』抓住"),
        ],
        "auto": False,
    },
    "effective_sort_config": {
        "source": f"{PKG}/data/SortOrder.kt",
        "test_class": "*EffectiveSortConfigTest*",
        "description": "相册封面生效排序：保存值优先、否则按默认（相机拍摄/其余修改）——封面与网格同源",
        "mutations": [
            # 忽略保存值，永远走默认 → 用户设的排序不影响封面
            ("): SortConfig = saved[albumIdOrPath] ?: defaultSortConfigFor(albumIdOrPath)",
             "): SortConfig = defaultSortConfigFor(albumIdOrPath)",
             "忽略保存值 → 应被『用户设过则用保存值』抓住"),
            # 兜底退化成写死拍摄时间 → 非相机相册排序口径错
            ("): SortConfig = saved[albumIdOrPath] ?: defaultSortConfigFor(albumIdOrPath)",
             "): SortConfig = saved[albumIdOrPath] ?: SortConfig(SortType.CAPTURE_TIME, SortDirection.DESCENDING)",
             "兜底退化拍摄时间 → 应被『未设过则按默认非相机为修改时间』抓住"),
        ],
        "auto": False,
    },
    "viewer_time": {
        "source": f"{PKG}/feature/viewer/ViewerTimePolicy.kt",
        "test_class": "*ViewerTimePolicyTest*",
        "description": "详情页时间行跟随相册排序：修改→修改时间、创建→创建时间、其余→拍摄时间",
        "mutations": [
            # 写死拍摄时间（原真机缺陷）→ 排序与显示不一致
            ("        SortType.MODIFY_TIME -> (modifyTime ?: captureTime ?: createTime) to TimeKind.MODIFY\n        SortType.CREATE_TIME -> (createTime ?: captureTime ?: modifyTime) to TimeKind.CREATE\n        else -> (captureTime ?: modifyTime ?: createTime) to TimeKind.CAPTURE",
             "        else -> (captureTime ?: modifyTime ?: createTime) to TimeKind.CAPTURE",
             "忽略排序写死拍摄时间 → 应被『修改/创建排序显示对应时间』抓住"),
            # 修改/创建 分支写反
            ("        SortType.MODIFY_TIME -> (modifyTime ?: captureTime ?: createTime) to TimeKind.MODIFY\n        SortType.CREATE_TIME -> (createTime ?: captureTime ?: modifyTime) to TimeKind.CREATE",
             "        SortType.MODIFY_TIME -> (createTime ?: captureTime ?: modifyTime) to TimeKind.MODIFY\n        SortType.CREATE_TIME -> (modifyTime ?: captureTime ?: createTime) to TimeKind.CREATE",
             "修改/创建取反 → 应被『修改时间排序显示修改时间』抓住"),
        ],
        "auto": False,
    },
    "deletion_tomb": {
        "source": f"{PKG}/sync/media/MediaDeletionTomb.kt",
        "test_class": "*MediaDeletionTombTest*",
        "description": "媒体删除墓碑：key=相册名/文件名，extended 写点、pruned 清过期、keysForAlbum 按册取",
        "mutations": [
            # key 不含相册名 → 跨相册同名图互相误伤
            ('        return "$albumName/$fileName"',
             '        return fileName',
             "key 丢了相册名 → 应被『key 由相册名与文件名拼成』抓住"),
            # 空文件名也造 key → 全册共用一个空 key 误伤
            ("        if (fileName.isNullOrBlank()) return null",
             "        if (fileName == null) return null",
             "空文件名也造 key → 应被『文件名为空不可作墓碑』抓住"),
            # extended 不写时间戳（写 0）
            ("            out[key] = now",
             "            out[key] = 0L",
             "墓碑时刻写 0 → 应被『extended 写入删除时刻』抓住"),
            # pruned 永不清理 → 无限增长
            ("            if (now - t <= ttlMillis) out[k] = t",
             "            out[k] = t",
             "永不清理过期墓碑 → 应被『pruned 清掉过期墓碑』抓住"),
            # keysForAlbum 不过滤相册前缀 → 混入别的册
            ('        val prefix = "$albumName/"',
             '        val prefix = ""',
             "keysForAlbum 不按册过滤 → 应被『只取该册的文件名』抓住"),
        ],
        "auto": False,
    },
    "media_planner_tomb": {
        "source": f"{PKG}/sync/media/MediaSyncPlanner.kt",
        "test_class": "*MediaSyncPlannerTest*",
        "description": "reconcile 墓碑拦截：命中删除墓碑的仅云端图绝不回拉",
        "mutations": [
            # 去掉墓碑判定 → 删过的图被当云端独有又下载回来（原真机缺陷）
            ("                    if (!onDisk && !albumReleased && autoDownloadCloudOnly && name !in tombstonedNames) {",
             "                    if (!onDisk && !albumReleased && autoDownloadCloudOnly) {",
             "去掉墓碑拦截 → 应被『命中墓碑的仅云端图绝不回拉』抓住"),
        ],
        "auto": False,
    },
    "refresh_selection_clear": {
        "source": f"{PKG}/ui/RefreshManager.kt",
        "test_class": "*RefreshManagerSelectionTest*",
        "description": "离开相册无条件清空选中（角标残留兜底）：旧实现只在多选态才清",
        "mutations": [
            # 退回"只在多选态才清" → 选中残留但多选已关时擦不掉（原真机缺陷）
            ("        selectionManager.exitSelectionMode()\n    }",
             "        if (selectionManager.isSelectionMode) selectionManager.toggleSelectionMode()\n    }",
            "只在多选态才清 → 应被『选中残留但多选态已关闭时仍被清空』抓住"),
        ],
        "auto": False,
    },
    "size_tier_table": {
        "source": f"{PKG}/media/SizeTierTable.kt",
        "test_class": "*SizeTierTableTest*",
        "description": "尺寸档位表：未初始化回退历史常数（不退化兜底）+ 单调性",
        "mutations": [
            # 回退值写错 → 改造前行为不再等价，未初始化路径会悄悄变糊
            ("        4 -> 338",
             "        4 -> 300",
             "回退档位 4 列写错 → 应被『未初始化时回退历史常数表』抓住"),
            # 单调性破坏：列越多档位反而越大，格窄却解更大，白费内存
            ("        8 -> 203",
             "        8 -> 999",
             "回退档位 8 列反增 → 应被『列数越多档位越小』抓住"),
        ],
        "auto": False,
    },
    "large_image_gate": {
        "source": f"{PKG}/media/LargeImageGate.kt",
        "test_class": "*LargeImageGateTest*",
        "description": "大图降采样基准：2 的整数次幂、最小满足倍数",
        "mutations": [
            # 不降采样 → 超大图直接 OOM（红线之一）
            ("        if (size.pixels <= budget) return 1",
             "        return 1",
             "永不降采样 → 应被『超大图倍数总是2的整数次幂』抓住"),
            # 倍数不取 2 的幂 → 坐标换算出现余数误差（文档明令禁止）
            ("            sample *= 2",
             "            sample += 1",
             "倍数按 +1 递增 → 应被『倍数总是2的整数次幂』抓住"),
        ],
        "auto": False,
    },
    "fling_truncation": {
        "source": f"{PKG}/ui/performance/TruncatingFlingBehavior.kt",
        "test_class": "*FlingTruncationPolicyTest*",
        "description": "惯性收尾截断：保护窗、残余速度阈值、时长上限",
        "mutations": [
            # 去掉保护窗 → 每次短促轻甩都被硬切，手感断裂
            ("        if (elapsedMs < minDurationMs) return false",
             "        if (false) return false",
             "去掉前段保护窗 → 应被『保护窗内即便速度很低也不截断』抓住"),
            # 速度判定漏绝对值 → 向上甩永远截不掉，长尾只在向下甩消失
            ("        return abs(velocity) <= residualVelocity",
             "        return velocity <= residualVelocity",
             "速度判定漏绝对值 → 应被『负速度也按绝对值判定』抓住"),
            # 时长上限复活 → 把还在飞的运动硬切，用户感知"没惯性"
            ("        return abs(velocity) <= residualVelocity",
             "        return elapsedMs >= 900L || abs(velocity) <= residualVelocity",
             "重新加回 900ms 硬上限 → 应被『时长再长、只要还在动就不截断』抓住"),
        ],
        "auto": False,
    },
    "viewer_level_policy": {
        "source": f"{PKG}/feature/viewer/ViewerLevelPolicy.kt",
        "test_class": "*ViewerLevelPolicyTest*",
        "description": "详情页档位与进度：打底长边分档、淡出终点不为零、区域解码判据",
        "mutations": [
            # 普通图打底档降一档 → 画质退化（验收红线：分辨率不得下降）
            ("            else -> 3072",
             "            else -> 2048",
             "普通图打底从 3072 降到 2048 → 应被『普通图按 3072 打底』抓住"),
            # 长条判据阈值放宽 → 长条图被当普通图，解出细长小图
            ("    const val LONG_IMAGE_RATIO = 3.0f",
             "    const val LONG_IMAGE_RATIO = 30.0f",
             "长条阈值放宽到 30 → 应被『长条图按 4096 打底』抓住"),
            # 淡出终点降到 0 → 末帧硬切，观感"啪"地消失
            ("    const val PROGRESS_FADE_END_ALPHA = 0.1f",
             "    const val PROGRESS_FADE_END_ALPHA = 0f",
             "淡出终点降到 0 → 应被『进度层淡出终点不降到零』抓住"),
            # 区域解码判据反向 → 没放大也去开区域解码，白耗资源
            ("    fun shouldPreferRegion(pixelRatio: Float): Boolean = pixelRatio > 1f",
             "    fun shouldPreferRegion(pixelRatio: Float): Boolean = pixelRatio < 1f",
             "区域解码判据反向 → 应被『放大超过一屏一源像素才走区域解码』抓住"),
        ],
        "auto": False,
    },
    "tile_geometry": {
        "source": f"{PKG}/feature/viewer/TileGeometry.kt",
        "test_class": "*TileGeometryTest*",
        "description": "瓦片几何：层级取 2 的幂、跨度换算、行列裁剪、可见区域覆盖与外扩 clamp",
        "mutations": [
            # 跨度换算错 → 所有瓦片位置整体错位（画面出现接不上的梯形）
            ("    fun tileSpanInSource(level: Int): Int = TILE_PX * level.coerceIn(1, MAX_LEVEL)",
             "    fun tileSpanInSource(level: Int): Int = TILE_PX * 1",
             "跨度忽略层级 → 应被『跨度等于边长乘以层级』抓住"),
            # 层级不再向上取到 2 的幂 → 坐标换算出现余数误差
            ("        while (level < requiredSample && level < MAX_LEVEL) level *= 2",
             "        while (level < requiredSample && level < MAX_LEVEL) level += 1",
             "层级改成逐级 +1（非 2 的幂）→ 应被『向上取到 2 的幂』抓住"),
            # 未放大也解区域 → 白白多开一条链路
            ("        if (!(requiredSample > 1f)) return 1",
             "        if (!(requiredSample > 1f)) return 2",
             "未放大时层级给 2 → 应被『未放大时层级为 1』抓住"),
            # 末列不裁剪 → 解出越界区域，解码器抛异常或裁出错位块
            ("        val right = minOf(left + span, sourceWidth)",
             "        val right = left + span",
             "末列不裁剪到图宽 → 应被『最后一行一列被裁剪』抓住"),
            # 外扩不 clamp → 行列越界，向解码器请求不存在的区域
            ("        val lastCol = ((clampRight - 1) / span + margin).coerceIn(0, maxCol)",
             "        val lastCol = ((clampRight - 1) / span + margin)",
             "外扩后列号不 clamp → 应被『外扩不会越出图片边界』抓住"),
            # 粗层用 +1 而不是翻倍 → 采样倍数不再是 2 的幂，块边界与精层对不齐
            ("        return safe * 2",
             "        return safe + 1",
             "粗层改成 +1（非 2 的幂）→ 应被『粗层是层级翻倍』抓住"),
            # 最粗档仍返回粗层 → 请求超出 MAX_LEVEL 的层级
            ("        if (safe >= MAX_LEVEL) return 0",
             "        if (safe >= MAX_LEVEL) return MAX_LEVEL",
             "最粗档仍给粗层 → 应被『最粗档没有更粗的层』抓住"),
        ],
        "auto": False,
    },
    "viewer_placeholder_policy": {
        "source": f"{PKG}/feature/viewer/ViewerPlaceholderPolicy.kt",
        "test_class": "*ViewerPlaceholderPolicyTest*",
        "description": "详情页占位尺寸预演：等比适配取小者、结果夹在视图内、缩略图边长夹 [128,1024]",
        "mutations": [
            # 适配比例改成取大者 → 占位框会把图裁掉一块，与真图尺寸不一致（画面跳一下）
            ("        val scale = min(",
             "        val scale = maxOf(",
             "适配比例取大者 → 应被『横图按宽度适配』与『竖图按高度适配』抓住"),
            # 不做视图内夹取 → ceil 多出的 1px 触发一次多余布局
            ("        val w = ceil(srcWidth * scale).toInt().coerceIn(1, viewWidth)",
             "        val w = ceil(srcWidth * scale).toInt()",
             "宽度不夹视图 → 应被『结果绝不超过视图尺寸』抓住"),
            # 缩略图边长改用长边 → 长条图会要一张横跨全图的大缩略图，白占内存
            ("        return min(fittedWidth, fittedHeight).coerceIn(MIN_THUMB_EDGE, MAX_THUMB_EDGE)",
             "        return maxOf(fittedWidth, fittedHeight).coerceIn(MIN_THUMB_EDGE, MAX_THUMB_EDGE)",
             "缩略图取长边而非短边 → 应被『缩略图边长取短边』抓住"),
            # 上限放宽 → 超出低清垫底的定位
            ("        return min(fittedWidth, fittedHeight).coerceIn(MIN_THUMB_EDGE, MAX_THUMB_EDGE)",
             "        return min(fittedWidth, fittedHeight).coerceIn(MIN_THUMB_EDGE, 4096)",
             "缩略图上限放宽到 4096 → 应被『缩略图边长上限 1024』抓住"),
        ],
        "auto": False,
    },
    "viewer_zoom_retention": {
        "source": f"{PKG}/ui/components/ViewerPhotoView.kt",
        "test_class": "*PhotoViewLayoutTimingTest*",
        "description": "照片重新布局后的倍率、横纵焦点和最新手势",
        "mutations": [
            ("    val zoom = scale", "    val zoom = 1f",
             "丢弃当前手势，重复布局后回到一倍"),
            ("    val u = (width / 2f - rect.left) / rect.width()", "    val u = 0.5f",
             "横向平移错误地回到图片中央"),
            ("    val v = (height / 2f - rect.top) / rect.height()", "    val v = 0.5f",
             "纵向平移错误地回到图片中央"),
        ],
        "auto": False,
    },
    "hd_canvas_transition": {
        "source": f"{PKG}/feature/viewer/HdCanvasTransition.kt",
        "test_class": "*HdCanvasTransitionTest*",
        "description": "高清图到位的画布几何：适配取小者、画布同异判定、锚点反解捏合焦点、越界夹取",
        "mutations": [
            # 适配比例改成取大者 → 画布尺寸算错，比例变化时会把图裁掉一块
            ("        val scale = min(",
             "        val scale = maxOf(",
             "适配比例取大者 → 应被『适配矩形与 PhotoView 的 FIT_CENTER 同口径』抓住"),
            # 宽高任一项相同就算同一块画布 → 比例变了也不换画布，退回被裁的老毛病
            ("        abs(a.width - b.width) <= tolerance && abs(a.height - b.height) <= tolerance",
             "        abs(a.width - b.width) <= tolerance || abs(a.height - b.height) <= tolerance",
             "同异判定用或 → 应被『画布相同判定有亚像素容差』抓住"),
            # 不夹平移 → 图比视口大的方向可以拖出黑边
            ("            wanted.coerceIn(viewSize - contentSize - origin, -origin)",
             "            wanted",
             "平移不夹边界 → 应被『任意锚点与倍率下画面都不越界』抓住"),
            # 适配态的焦点给 0 → 未放大时锚点被当成左上角，画面偏出去
            ("            return CanvasTransform(1f, viewWidth / 2f, viewHeight / 2f)",
             "            return CanvasTransform(1f, 0f, 0f)",
             "适配态焦点给 0 → 应被『锚点在中心且未放大时目标是适配态』抓住"),
            # 倍率不夹 → 超过上限的倍率被原样喂给 setScale（越界直接抛异常）
            ("        return oldScale.coerceIn(lo, hi)",
             "        return oldScale",
             "倍率不夹上下限 → 应被『超出缩放上限的倍率被夹回上限』抓住"),
            # 画布同异反判 → 比例没变也要重排一次（白闪、抖动）
            ("            canvasChanged = !sameCanvas(oldRect, newRect),",
             "            canvasChanged = sameCanvas(oldRect, newRect),",
             "画布同异反判 → 应被『横竖比例不同要换画布』抓住"),
            # 锚点横纵坐标写反 → 偏一侧的锚点会被摆到别处
            ("            anchorU = anchor[0],",
             "            anchorU = anchor[1],",
             "锚点纵横写反 → 应被『锚点偏一侧且已放大时屏幕坐标不动』抓住"),
        ],
        "auto": False,
    },
    "blur_policy": {
        "source": f"{PKG}/feature/viewer/BlurPolicy.kt",
        "test_class": "*BlurPolicyTest*",
        "description": "模糊占位：放大超 1.2 倍才糊、模糊前先缩到 300 以内、半径夹 [1,6]",
        "mutations": [
            # 阈值降到 1.0 → 几乎每张缩略图都要糊一遍，白烧 CPU
            ("        return displayEdge.toFloat() / thumbEdge > NO_BLUR_MAGNIFICATION",
             "        return displayEdge.toFloat() / thumbEdge >= 1f",
             "放大阈值降到 1.0 → 应被『恰好等于阈值不糊』与『缩略图比显示还大不糊』抓住"),
            # 去掉只缩不放 → 小缩略图被放大到 300 再糊，白烧几倍 CPU
            ("        return min(thumbEdge, BLUR_TARGET_EDGE)",
             "        return BLUR_TARGET_EDGE",
             "模糊前无条件放大到 300 → 应被『缩略图比 300 小时保持原尺寸』抓住"),
            # 半径上限放开 → 糊成一团平均色，认不出是哪张照片
            ("        return (displayEdge.toFloat() / target).roundToInt().coerceIn(1, MAX_BLUR_RADIUS)",
             "        return (displayEdge.toFloat() / target).roundToInt()",
             "模糊半径不设上限 → 应被『模糊半径不超过上限』抓住"),
            # 半径下限抬到 2 → 本该只糊 1px 的轻度情况被过度模糊
            ("        return (displayEdge.toFloat() / target).roundToInt().coerceIn(1, MAX_BLUR_RADIUS)",
             "        return (displayEdge.toFloat() / target).roundToInt().coerceIn(2, MAX_BLUR_RADIUS)",
             "模糊半径下限抬到 2 → 应被『模糊半径至少为 1』抓住"),
        ],
        "auto": False,
    },
    "writing_window": {
        "source": f"{PKG}/feature/viewer/WritingWindowPolicy.kt",
        "test_class": "*WritingWindowPolicyTest*",
        "description": "刚写完判定：mtime 未知/未来不算命中，推迟量取剩余窗口并夹 [0,2000]",
        "mutations": [
            # 把未来时间当命中 → 时区错乱/桌面复制来的文件会被误判为正在写，白等 2 秒
            ("        if (delta <= 0L) return 0L",
             "        if (delta <= -86400000L) return 0L",
             "未来 mtime 当成刚写入 → 应被『mtime 在未来不推迟』抓住"),
            # 推迟量写死上限 → 已写 119 秒的文件还要等满 2 秒，纯属白等
            ("        return (window - delta).coerceIn(0L, MAX_DELAY_MS)",
             "        return MAX_DELAY_MS",
             "推迟量写死 2000ms → 应被『临近窗口末尾时推迟量接近 0』抓住"),
            # 窄窗口内也按宽窗口算剩余 → 已写 9.5 秒的文件被等满 2 秒上限
            ("            delta <= NARROW_WINDOW_MS -> NARROW_WINDOW_MS",
             "            delta <= NARROW_WINDOW_MS -> WIDE_WINDOW_MS",
             "窄窗口按宽窗口算 → 应被『窄窗口内按窄窗口算剩余』抓住"),
        ],
        "auto": False,
    },
    "viewer_trim_policy": {
        "source": f"{PKG}/feature/viewer/ViewerTrimPolicy.kt",
        "test_class": "*ViewerTrimPolicyTest*",
        "description": "内存压力分级：非零等级至少丢瓦片，RUNNING_CRITICAL 及以上连内存缓存一起丢",
        "mutations": [
            # 临界档降为普通档 → 系统快被杀时内存缓存还占着，直接换来一次 OOM
            ("        trimLevel >= RUNNING_CRITICAL -> LEVEL_RELEASE_ALL",
             "        trimLevel >= RUNNING_CRITICAL -> LEVEL_RELEASE_TILES",
             "临界档只丢瓦片 → 应被『RUNNING_CRITICAL 连内存缓存一起丢』抓住"),
            # 普通档抬成全丢 → 用户切出去再切回来，图全要重解，白卡一下
            ("        else -> LEVEL_RELEASE_TILES",
             "        else -> LEVEL_RELEASE_ALL",
             "普通档丢得比临界档还狠 → 应被『RUNNING_MODERATE 只丢瓦片』抓住"),
            # 无压力也回收 → 每收到一次空通知就清缓存
            ("        trimLevel <= 0 -> 0",
             "        trimLevel <= 0 -> LEVEL_RELEASE_TILES",
             "零等级也回收 → 应被『无内存压力不回收』抓住"),
        ],
        "auto": False,
    },
    "card_grid_target_size_rotation": {
        "source": f"{PKG}/ui/components/SimplifiedImageCard.kt",
        "test_class": "*SimplifiedImageCardRotationTargetSizeTest*",
        "description": "转屏后图片格/视频格解码目标尺寸须随屏宽重算，remember 键不得退回只按列数",
        "mutations": [
            ("val imageSize = remember(columnCount, screenWidthDp) {",
             "val imageSize = remember(columnCount) {",
             "ImageContent imageSize 键退回只按列数(坑2-A SimplifiedImageCard.kt:567)"),
            ("val videoTargetSize = remember(columnCount, screenWidthDp) {",
             "val videoTargetSize = remember(columnCount) {",
             "VideoContent videoTargetSize 键退回只按列数(坑2-A SimplifiedImageCard.kt:644)"),
        ],
        "auto": False,
    },
    "grid_lowres_preloader_rotation_key": {
        "source": f"{PKG}/ui/components/GridLowResPreloader.kt",
        "test_class": "*SimplifiedImageCardRotationTargetSizeTest*",
        "description": "低清预取器 remember 键须含屏宽，源码守卫禁止退回只按列数",
        "mutations": [
            ("val targetSize = remember(columnCount, screenWidthDp) { SimpleImageEngine.getGridImageSize(columnCount) }",
             "val targetSize = remember(columnCount) { SimpleImageEngine.getGridImageSize(columnCount) }",
             "低清预取器 remember 键退回只按列数(坑2-B GridLowResPreloader.kt:56)"),
        ],
        "auto": False,
    },
    "media_scope_rebuild_after_release": {
        "source": f"{PKG}/media/MediaContentManager.kt",
        "test_class": "*MediaContentManagerScopeReuseTest*",
        "description": "release 后再次 initialize 须重建已 cancel 的 coroutineScope，否则后台任务无法恢复",
        "mutations": [
            ("        if (!coroutineScope.isActive) {",
             "        if (false) {",
             "去掉 scope 失效重建(坑3 MediaContentManager.kt:370)，复用一个已 cancel 的旧 scope"),
        ],
        "auto": False,
    },
    # ── 五类 UX 改造批次新增：菜单 DIY 排序 / 拖拽几何 / 边缘翻页排除区 / 相册网格锚点 ──
    "menu_order_logic": {
        "source": f"{PKG}/data/MenuOrderLogic.kt",
        "test_class": "*MenuOrderLogicTest*",
        "description": "菜单 DIY 排序纯逻辑（缺失补回、外层封顶顺移、扁平表回推、就地搬移）",
        "mutations": [
            # 扫过持久化串后，默认区块里没出现过的已知 id 必须补回该区末尾。
            ("        for (id in defaults.outer) if (seen.add(id)) outer.add(id)",
             "        for (id in defaults.outer) if (false) outer.add(id)",
             "外层缺失项不再按默认归属补回 → 应被『未知id被丢弃_已知id保留(外层补回 privacy)』抓住"),
            ("        for (id in defaults.drawer) if (seen.add(id)) drawer.add(id)",
             "        for (id in defaults.drawer) if (false) drawer.add(id)",
             "抽屉缺失项不再补回 → 应被『未知id被丢弃_已知id保留(抽屉补回 pin/release)』抓住"),
            # 外层封顶：溢出项顺移到抽屉最前；从尾部删则留下最后几项，顺序翻转。
            ("            while (outer.size > MAX_OUTER) outer.removeAt(outer.size - 1)\n" +
             "            drawer.addAll(0, overflow)\n        }\n        return MenuLayout(outer, drawer)\n    }\n\n    /** 序列化",
             "            while (outer.size > MAX_OUTER) outer.removeAt(0)\n" +
             "            drawer.addAll(0, overflow)\n        }\n        return MenuLayout(outer, drawer)\n    }\n\n    /** 序列化",
             "封顶时从头删而非尾删 → 外层留下最后四项而非前三项，应被『外层超过4_溢出顺移到抽屉最前』抓住"),
            # 扁平表回推：分隔位之后才是抽屉，分隔位本身必须丢掉。
            ("            flat.subList(0, idx) to flat.subList(idx + 1, flat.size)",
             "            flat.subList(0, idx) to flat.subList(idx, flat.size)",
             "抽屉段把分隔位本身也收进来 → 应被『由扁平表还原_项跨过分隔位即换区』抓住"),
            # 无分隔位时全部算外层（再由封顶顺移），不能全塞抽屉。
            ("        val (before, after) = if (idx < 0) {\n            flat to emptyList()",
             "        val (before, after) = if (idx < 0) {\n            emptyList<String>() to flat",
             "无分隔位时误把全部项当抽屉 → 应被『扁平表无分隔位_全归外层并封顶』抓住"),
            ("        val drawer = after.toMutableList()\n" +
             "        if (outer.size > MAX_OUTER) {",
             "        val drawer = after.toMutableList()\n" +
             "        if (outer.size > MAX_OUTER + 1) {",
             "扁平表回推的外层封顶放松一档 → 应被『由扁平表还原_外层超过4溢出』抓住"),
            # onMove 语义：取-删-插；插入下标错一位就整体错位。
            ("        list.add(to, item)",
             "        list.add(to - 1, item)",
             "搬移插入下标错一位 → 应被『moveMutable_正常移动』抓住"),
            ("        if (from == to) return false",
             "        if (false) return false",
             "同位置也搬移并返回 true → 应被『moveMutable_同位置或越界返回false』抓住"),
            # clampSentinel 已从 Compose 层搬进逻辑层（object 内 public），MORE 夹回 MAX_OUTER。
            # 注意：`<=` 改 `<` 在此处是等价变异（index==MAX_OUTER 时 removeAt+add 同一位置仍是原列表，
            # 只有列表对象身份不同、内容相同），测不出来。改用有行为差的：原地返回改成返回空表。
            ("        if (index < 0 || index <= MAX_OUTER) return flat",
             "        if (index < 0 || index <= MAX_OUTER) return emptyList()",
             "早退分支返回空表而非原列表 → 应被『MORE 恰在 MAX_OUTER 时不移动』与『无 MORE 原样返回』抓住"),
            ("        mutable.add(MAX_OUTER, MORE_SENTINEL)",
             "        mutable.add(MAX_OUTER - 1, MORE_SENTINEL)",
             "MORE 夹回时插错位一档 → 应被『MORE 超界_夹回第4位且顺移次序对』抓住"),
            # reorderOnDrop：松手单次落位。溢出标记依赖「搬完再看 MORE 下标」，
            # 改到搬之前看就永远 false（提示不弹，外层被挤进抽屉用户不知情）。
            ("        val overflowed = mutable.indexOf(MORE_SENTINEL) > MAX_OUTER",
             "        val overflowed = flat.indexOf(MORE_SENTINEL) > MAX_OUTER",
             "溢出判定用搬移前的下标 → 永远 false，应被『抽屉拖回外层已满_溢出并顺移一项』抓住"),
            # outerDropTarget：外层内部重排时「删自身左移」补偿。
            ("            val to = if (insertSlot > from) insertSlot - 1 else insertSlot",
             "            val to = insertSlot",
             "外层内部重排不做删自身左移补偿 → 应被『outerDropTarget_外层内部重排』抓住"),
            # outerDropTarget：外层已满时抽屉拖入占最后槽位，而非末尾追加（追加会被 clamp 挤回）。
            ("        val to = if (moreIndex < MAX_OUTER) {",
             "        val to = if (moreIndex <= MAX_OUTER) {",
             "外层满时仍按追加处理 → 落位后被 clamp 挤回抽屉（白拖），应被『外层已满_抽屉拖入占最后槽位』抓住"),
            # 外层内部重排的上界必须止于「更多」左侧（moreIndex-1）；
# 放宽到 moreIndex 会让外层项落到分隔位右侧，等于掉进抽屉。
            ("            val clamped = to.coerceIn(0, (moreIndex - 1).coerceAtLeast(0))",
             "            val clamped = to.coerceIn(0, moreIndex)",
             "外层内部重排上界放宽到分隔位 → 拖到行末的外层项会跳过 MORE 掉进抽屉，应被『越界插入位夹紧』抓住"),
            # 抽屉拖入的上界是「当前外层格数」（moreIndex），放宽到 MAX_OUTER 会在外层未满时插到 MORE 右侧。
            ("            insertSlot.coerceIn(0, moreIndex)",
             "            insertSlot.coerceIn(0, MAX_OUTER)",
             "抽屉拖入上界不用当前外层格数 → 外层未满时会插到 MORE 右侧(掉进抽屉)，应被『抽屉拖入越界插入位按外层格数夹紧』抓住"),
            # visualSlot / occupantAtVisualSlot（必修 M2 让位预演口径）：分区判定与「只数可见项」。
            # 分区判定反了（底行当抽屉）→ 底行项的视觉位次会从「更多」之后开始数，让位预演整体错位。
            ("        val region = if (moreIndex >= 0 && idx > moreIndex) REGION_DRAWER else REGION_OUTER",
             "        val region = if (moreIndex >= 0 && idx < moreIndex) REGION_DRAWER else REGION_OUTER",
             "视觉槽位分区判定反了 → 应被『视觉槽位_外层项与抽屉项分区不同』抓住"),
            # 位次从 0 起：改成从 1 起，整个抽屉段都会多挪一格，叠到右邻居身上（M2 复发）。
            # 注意：把抽屉区起点从 moreIndex+1 改成 moreIndex 是**等价变异**（循环里 MORE 哨兵
            # 本来就被 `cellId != MORE_SENTINEL` 跳过，多走一格不改变 ordinal），所以这里不用它。
            ("        return region to ordinal",
             "        return region to ordinal + 1",
             "视觉位次从 1 起而非 0 → 整段抽屉项让位预演偏一格，应被『视觉槽位_外层项与抽屉项分区不同』抓住"),
            # 隐藏项不占坑：把可见性过滤去掉，隐藏项会白占一个位次（让位预演整段偏一格）。
            ("            if (cellId != MORE_SENTINEL && isVisible(cellId)) ordinal++",
             "            if (cellId != MORE_SENTINEL) ordinal++",
             "视觉位次把隐藏项也数进去 → 应被『视觉槽位_只数可见项_隐藏项不占坑』抓住"),
            # 逆查询同样必须跳过隐藏项与「更多」，否则正反查不再互逆。
            ("            if (cellId == MORE_SENTINEL || !isVisible(cellId)) continue",
             "            if (cellId == MORE_SENTINEL) continue",
             "逆查询不跳过隐藏项 → 正反查不再互逆，应被『视觉槽位占位者_正查反查互逆』抓住"),
            # 逆查询的外层终点是「更多」所在位；放到表尾会让外层越界槽位命中抽屉项。
            ("        val to = if (region == REGION_OUTER) {\n            if (moreIndex >= 0) moreIndex else flat.size\n        } else {\n            flat.size\n        }",
             "        val to = flat.size",
             "逆查询外层区间不截止于 MORE → 外层空槽会命中抽屉项，应被『视觉槽位占位者_正查反查互逆』抓住"),
        ],
        "auto": False,
    },
    "menu_drag_logic": {
        "source": f"{PKG}/data/MenuDragLogic.kt",
        "test_class": "*MenuDragLogicTest*",
        "description": "菜单拖拽几何/速度纯逻辑（速度符号与深度映射、落点判定、切片像素、让位预演）",
        "mutations": [
            ("                -depth * maxMultiplier",
             "                depth * maxMultiplier",
             "顶部触发带符号丢失(上滑变下滑) → 应被『贴顶部边缘_向上满速』抓住"),
            ("                val depth = ((band - intoTop) / band).coerceIn(0f, 1f)",
             "                val depth = (intoTop / band).coerceIn(0f, 1f)",
             "深度映射反了(越靠边越慢) → 应被『贴顶部边缘_向上满速』或『侵入越深速度越大_单调』抓住"),
            ("        multiplier > 0f -> ScrollDirection.DOWN",
             "        multiplier >= 0f -> ScrollDirection.DOWN",
             "零倍率被判成向下滚 → 应被『两带之外不滚动』抓住"),
            # 被拖项自身不得参与落点判定。
            ("        val others = cells.filter { it.index != draggingIndex }",
             "        val others = cells",
             "被拖项自身参与落点判定 → 应被『被拖项本身不会被选中』抓住"),
            # 兜底是二维欧氏最近；只看 x 会在同列多行时选错行。
            ("            dx * dx + dy * dy",
             "            dx * dx",
             "兜底只按 x 距离(忽略行) → 应被『拖到很远的空白处_兜底取欧氏最近』抓住"),
            # 切片像素 = 基础速度 × 秒数 × 倍率。
            ("        return basePxPerSecond * (sliceDurationMs / 1000f) * multiplier",
             "        return basePxPerSecond * (sliceDurationMs / 1000f) + multiplier",
             "倍率错成加法 → 应被『切片像素与切片时长成正比』抓住"),
            # 底行行带：漏 aёextraTolerance 会让行间空隙被判成「不在底行」，抽屉项拖不回常规菜单。
            ("        val half = rowRect.height / 2f + extraTolerance",
             "        val half = rowRect.height / 2f",
             "行带容差被丢弃 → 应被『行带容差_只补行间空隙』抓住"),
            # 行带用上下沿闭区间：写成开区间会让恰好压在行边沿的手指判不中。
            ("        return pointerY >= rowRect.centerY - half && pointerY <= rowRect.centerY + half",
             "        return pointerY > rowRect.centerY - half && pointerY < rowRect.centerY + half",
             "行带边沿由闭区间改开区间 → 应被『行带内_中心线上下各半高都算』抓住"),
            # ── 落点滞回层 DragHoverHysteresis（必修 M1）──
            # 边界语义：严格小于才保持。改 `<` 为 `<=` 会让「位移恰好等于死区」不翻面，
            # 死区被悄悄放大一点点；必须由「位移恰好等于死区时接受」那条抓住。
            ("            if (dx * dx + dy * dy < threshold * threshold) return index",
             "            if (dx * dx + dy * dy <= threshold * threshold) return index",
             "滞回边界由『小于』放宽成『小于等于』→ 恰好等于死区时不翻面，应被『位移恰好等于死区时接受_差一点则不动』抓住"),
            # 接受新落点后基准点必须前移。忘了前移会让基准永远停在起手点，
            # 指针在新位置附近小幅回摆时按「距起手点」判定，误翻回旧落点。
            ("            index = raw\n            acceptedX = pointerX\n            acceptedY = pointerY\n            return index",
             "            index = raw\n            return index",
             "接受新落点后基准点不前移 → 应被『落点变更后基准点随之前移』抓住"),
            # 死区参数三元的兜底分支：负数/零按零处理（= 任何位移立即接受）。
            ("            val threshold = if (activationDistance > 0f) activationDistance else 0f",
             "            val threshold = activationDistance",
             "死区参数不再对非正值兜底 → 负值平方成真死区，应被『零死区任何位移立即接受_负死区按零处理』抓住"),
            # ── 让位预演 planYield（缺陷②：未拖动格重合）──
            # 被拖项必须从目标集合里剔除，否则它会带着「跟手位移 + 让位位移」双重偏移。
            ("            if (id == draggedId) continue",
             "            if (false) continue",
             "被拖项混进让位结果 → 应被『底行左移_腾出的空坑由邻居直接填补_目标两两不相交』抓住"),
            # SpaceEvenly 把剩余空间切成 **n+1** 份；写成 n 份会让每格整体偏移，相邻格贴死甚至重叠。
            ("        val gap = ((box.second - box.first) - totalWidth).let { if (it > 0f) it / (newMembers.size + 1) else 0f }",
             "        val gap = ((box.second - box.first) - totalWidth).let { if (it > 0f) it / newMembers.size else 0f }",
             "SpaceEvenly 份数错成 n（应为 n+1）→ 应被『隐藏项不占槽_不产生它的目标』或『抽屉跨项移动_各格占不同槽位且不重叠』抓住"),
            # 每行必须用**自己那一行**的实测盒；共用「最宽行」的盒会把没变动的行也算出非 0 位移。
            ("                val box = rowBox(curRow, rects) ?: fallbackDrawerBox ?: return@forEachIndexed",
             "                val box = fallbackDrawerBox ?: rowBox(curRow, rects) ?: return@forEachIndexed",
             "抽屉各行共用兜底行盒 → 应被『抽屉未变动的行_不产生位移』抓住"),
            # 单格行实测不足两格时应放弃预演（返回 null），否则会把唯一一格按错误盒挪走。
            ("        if (measured.size < 2) return null",
             "        if (measured.isEmpty()) return null",
             "单格行也硬反推行盒（<2 的守卫被放宽）→ 应被『抽屉跨项移动_各格占不同槽位且不重叠』中的单格行 h 断言抓住"),
            # 行盒两端留白取**相邻间距中位数**；改成取首段间距会让行盒整体偏窄、各格落位整体漂移。
            ("        val gap = medianOf(measured.zipWithNext { a, b -> b.left - a.right }).coerceAtLeast(0f)",
             "        val gap = measured.zipWithNext { a, b -> b.left - a.right }.first().coerceAtLeast(0f)",
             "行盒留白取首段间距而非中位数 → 应被『行盒外扩的留白取实测间距中位数_间距个数为偶数时取中间两数均值』抓住"),
            # 中位数偶数个取**中间两数均值**；改成取左端会让行盒宽度偏小。
            ("        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f",
             "        return if (sorted.size % 2 == 1) sorted[mid] else sorted[mid - 1]",
             "中位数偶数个取左端而非均值 → 应被『行盒外扩的留白取实测间距中位数_间距个数为偶数时取中间两数均值』抓住"),
            # 抽屉行数变化时中心线自**底向上**推（面板贴底、抽屉向上长）；改成自顶向下会让新增行
            # 跑到最上方、原行整体下移，新旧行叠在同一水平带。
            ("            bottom - (newRowCount - 1 - index) * pitch - rowHeight / 2f",
             "            bottom - index * pitch - rowHeight / 2f",
             "抽屉行中心自顶向下推（应为自底向上）→ 应被『拖动让抽屉多出一行_新行落在最下方且原行整体上移』抓住"),
            # 底行行成员必须过滤隐藏项；漏过滤会让 hidden 项也进均分、与可见格抢槽位。
            ("            for (i in 0 until end) {\n                val id = flat[i]\n                if (isVisible(id)) members.add(id)",
             "            for (i in 0 until end) {\n                val id = flat[i]\n                members.add(id)",
             "底行行成员不过滤隐藏项 → 应被『隐藏项不占槽_不产生它的目标』抓住"),
            # ── 动画中途相交消解（缺陷② 的第二处根因：端点不叠 ≠ 中途不叠）──
            # 判据失效（恒 false）→ 跨行挤出场景的中途重叠无人剔除。
            ("        return feasible && lo < hi - 1e-4f",
             "        return false",
             "轨迹相交判据恒 false → 应被『轨迹重叠判定_直线互换必然相交』抓住"),
            # 判据过宽（恒 true）→ 每个格都被摘掉，让位全没。
            ("        return feasible && lo < hi - 1e-4f",
             "        return true",
             "轨迹相交判据恒 true → 应被『同区内跨区但不跨行时_仍然预演且全程不叠』抓住"),
            # 贴着擦过（间距恰为 0）不应算相交：else 分支要求 d 严格为正。
            ("            else -> d > 0f",
             "            else -> d >= 0f",
             "贴边(间距恰为0)被误判为相交 → 应被『轨迹重叠判定』中的贴着擦过用例抓住"),
            # 兜底消解每轮只摘一格；一次摘多个/摘到静止格会把整行连锁拖空。
            ("            val v = victim ?: break\n            deltas.remove(v)",
             "            deltas.clear()\n            val v = victim ?: \"\"",
             "兜底消解一次清空整表 → 应被『同区内跨区但不跨行时_仍然预演且全程不叠』抓住"),
            # 被兜底摘掉的格必须记进 removed（渲染层据此淡出）。漏记 = 它停在原地不淡、
            # 邻居滑过来压住它，正是用户报的"两格重合"。
            ("            deltas.remove(v)\n            removed.add(v)",
             "            deltas.remove(v)",
             "兜底摘掉的格不记进 removed → 应被『兜底摘多格时_每一个都记进 removed』抓住"),
            # 弃动即淡出：跨行格被摘出位移表后必须淡出。
            # 注意 removedByResidual 那半边**不单独锚**：同行内重排的格宽之和恒等于当前行总宽
            # （成员集合相同），SpaceEvenly 目标必然互不相交，故该分支在 planYield 内不可达（纯防御）。
            ("            (crossing + removedByResidual).toSet()",
             "            removedByResidual.toSet()",
             "淡出集合丢掉跨行格 → 应被『跨行格被排除预演_但仍能被 crossBandIds 精确识别』抓住"),
            # 位移表为空时不得淡出任何人：实测几何不足会让位移表空、而跨行集合仍非空，
            # 若照淡就会出现"一格无故变暗、周围一格没动"。
            ("        val faded: Set<String> = if (deltas.isEmpty()) {",
             "        val faded: Set<String> = if (false) {",
             "位移表为空时仍按跨行集合淡出 → 应被『位移表为空时谁都不淡_避免无故变暗』抓住"),
            # 兜底消解必须逐轮重判，直到无冲突为止。只跑一轮就退出 = 第二对冲突留下来没人摘。
            ("        while (guard++ <= deltas.size) {",
             "        while (guard++ < 1) {",
             "兜底只消解一轮就退出_留下第二对重叠 → 应被『兜底摘多格时_每一个都记进 removed』抓住"),
            # ── 让位动画：无条件读进度 + 标量插值（跨容器落位后"让位静默消失"的回归钉）──
            # 最关键的一条：把「读进度」挪进 if 分支 = 复刻原缺陷（running=false 时不读快照状态 →
            # 绘制阶段不登记失效依赖 → 让位静默消失）。带计数器的假进度源会读到 0 次而失败。
            ("        val raw = readRawProgress()",
             "        val raw = if (running) readRawProgress() else 0f",
             "把『无条件读进度』挪进 if 分支(复刻原缺陷) → 应被『每帧进度_无论running真假都必须读一次进度源』抓住"),
            # running 必须为假时返回 0（停在起点）；改成恒返回原值 = 换批时把旧进度当新批进度用，整行先跳一下。
            ("        return if (running) raw.coerceIn(0f, 1f) else 0f",
             "        return raw.coerceIn(0f, 1f)",
             "running 为假时不再归零(整行先跳一下) → 应被『running为假时归一进度恒为0_停在起点』抓住"),
            # running 为真时不该吞掉进度：反过来写成恒 0 会让动画永远停在起点、让位完全不可见。
            ("        return if (running) raw.coerceIn(0f, 1f) else 0f",
             "        return 0f",
             "running 为真时恒归零(让位永不出现) → 应被『running时归一进度_夹到0到1』抓住"),
            # 越界夹取不能少：动画帧偶给略超 1 的插值，不夹会插到终点外。
            ("        return if (running) raw.coerceIn(0f, 1f) else 0f",
             "        return if (running) raw else 0f",
             "归一进度不再夹取越界 → 应被『running时归一进度_夹到0到1』抓住"),
            # 标量插值两端必须精确：把 t<=0 分支改成走线性，会让静止帧把格子推到起点以外。
            ("        t <= 0f -> from\n",
             "        t <= 0f -> from + (to - from) * t\n",
             "标量插值 t<=0 不再精确取起点(静止帧抖动) → 应被『标量插值_两端精确_中间线性』抓住"),
            # 标量插值 t>=1 必须取终点。
            ("        t >= 1f -> to\n",
             "        t >= 1f -> from + (to - from) * t\n",
             "标量插值 t>=1 不再精确取终点(过冲) → 应被『标量插值_两端精确_中间线性』抓住"),
            # 标量插值中间段必须是线性：改成二次会让起手帧透明度跳变（0.25 vs 期望 1）。
            ("        else -> from + (to - from) * t\n",
             "        else -> from + (to - from) * t * t\n",
             "标量插值中间段变二次(透明度/位移曲线错) → 应被『标量插值_两端精确_中间线性』抓住"),
        ],
        "auto": False,
    },
    "selection_action_yield_draw_order": {
        "source": f"{PKG}/ui/components/SelectionActionGrid.kt",
        "test_class": "*SelectionActionGridYieldDrawOrderTest*",
        "description": "多选菜单让位：绘制阶段必须无条件读动画进度（跨容器落位后让位静默消失的根因守卫）",
        "mutations": [
            # 复刻原缺陷：读取被条件包住 → running 置 true 之前那帧不登记依赖。
            ("    fun touchForDraw() {\n        MenuDragLogic.yieldFrameProgress(running) { progress.value }\n    }\n\n    /** 当前各格的位移",
             "    fun touchForDraw() {\n        if (running) MenuDragLogic.yieldFrameProgress(running) { progress.value }\n    }\n\n    /** 当前各格的位移",
             "让位依赖登记被 running 条件包住(原缺陷形态) → 应被『进度只能经无条件读的封装取_不得条件读』抓住"),
            # 复刻原缺陷的另一种写法：条件读 progress。
            ("    fun touchForDraw() {\n        MenuDragLogic.yieldFrameProgress(running) { progress.value }\n    }\n\n    /** 当前各格的位移",
             "    fun touchForDraw() {\n        val t = if (running) progress.value else 0f\n    }\n\n    /** 当前各格的位移",
             "touchForDraw 退回条件读 progress(原缺陷形态) → 应被『进度只能经无条件读的封装取_不得条件读』抓住"),
            # 布局未就绪的分支不再登记依赖 → 首帧不重绘。
            ("                        yieldTransition.touchForDraw()\n                        yieldFade.touchForDraw()\n                    } else if (isDragging) {",
             "                        \n                    } else if (isDragging) {",
             "rect 未就绪时不登记让位依赖(首帧不重绘) → 应被『布局未就绪与被拖两条路径都要登记让位依赖』抓住"),
            # 被拖分支不再登记依赖 → 拖动中其它格让位不重绘。
            ("                        yieldTransition.touchForDraw()\n                        yieldFade.touchForDraw()\n                        translationX = pointer.value.x - rect.centerX",
             "                        translationX = pointer.value.x - rect.centerX",
             "被拖分支不登记让位依赖 → 应被『布局未就绪与被拖两条路径都要登记让位依赖』抓住"),
            # 恢复到「先取 rect、空则早退」的原结构 → 依赖登记再次被跳过。
            ("                    val rect = cellRects[id]\n                    if (rect == null) {",
             "                    val rect = cellRects[id]\n                    if (rect == null) return@graphicsLayer\n                    if (rect == null) {",
             "绘制阶段恢复提前返回(原缺陷结构性根源) → 应被『绘制阶段不得有提前返回』抓住"),
            # 只登记依赖却不取用动画值 → 让位永远停在原点。
            ("                        translationX = yieldOffset?.x ?: 0f",
             "                        translationX = 0f",
             "让位分支 x 位移不再取用动画值 → 应被『让位分支必须真的取用动画值』抓住"),
            ("                        translationY = yieldOffset?.y ?: 0f",
             "                        translationY = 0f",
             "让位分支 y 位移不再取用动画值 → 应被『让位分支必须真的取用动画值』抓住"),
            ("                        val yieldOffset = yieldTransition.offsets()[id]",
             "                        val yieldOffset = yieldTransition.offsets().values.firstOrNull()",
             "让位分支不按本格取位移(错拿别人的位置) → 应被『让位分支必须真的取用动画值』抓住"),
        ],
        "auto": False,
    },
    "edge_swipe": {
        "source": f"{PKG}/ui/components/EdgeSwipeFrameLayout.kt",
        "test_class": "*EdgeSwipeExclusionTest*",
        "description": "系统手势排除区按侧登记（exclusionSidesFor）：登记判据须与边缘接管同构，防死区",
        "mutations": [
            # 恰好等于放大门槛时视为未放大（<= 而非 <）。
            ("    if (scale <= EdgeSwipeFrameLayout.MIN_TRACK_SCALE || viewWidth <= 0 || itemCount <= 1) return emptySet()",
             "    if (scale < EdgeSwipeFrameLayout.MIN_TRACK_SCALE || viewWidth <= 0 || itemCount <= 1) return emptySet()",
             "放大门槛 <= 放宽为 < → 应被『恰好等于放大门槛也视为未放大』抓住"),
            ("    if (scale <= EdgeSwipeFrameLayout.MIN_TRACK_SCALE || viewWidth <= 0 || itemCount <= 1) return emptySet()",
             "    if (scale <= EdgeSwipeFrameLayout.MIN_TRACK_SCALE || viewWidth < 0 || itemCount <= 1) return emptySet()",
             "零宽视口不再直接清空 → 应被『视口宽度无效时不登记』抓住"),
            # 首图左侧没有上一页，永不登记。
            ("    if (contentLeft >= -edgeEps && currentItem > 0) sides += EdgeSide.LEFT",
             "    if (contentLeft >= -edgeEps && currentItem >= 0) sides += EdgeSide.LEFT",
             "首图也登记左侧(死区) → 应被『首图左顶边只登记右侧』抓住"),
            ("    if (contentRight <= viewWidth + edgeEps && currentItem < itemCount - 1) sides += EdgeSide.RIGHT",
             "    if (contentRight <= viewWidth + edgeEps && currentItem <= itemCount - 1) sides += EdgeSide.RIGHT",
             "末图也登记右侧(死区) → 应被『末图右顶边只登记左侧』抓住"),
            # 顶边容差须与 resolveEdgeTarget 同一余量(1px)。
            ("    val edgeEps = 1f\n    if (scale <=",
             "    val edgeEps = 0f\n    if (scale <=",
             "顶边容差 1px 变 0 → 应被『左边缘容差1px内视为顶边』抓住"),
            # ---- 收尾翻页判据（方案A：速度优先、位移兜底）与 1x 返回区 ----
            ("const val COMMIT_FLING_FACTOR = 1.5f",
             "const val COMMIT_FLING_FACTOR = 3.0f",
             "翻页速度阈值倍率 1.5→3，快划不再强制翻页（治便秘失效）→ 应被『速度恰好等于阈值即翻页』抓住"),
            ("const val COMMIT_FRACTION = 0.15f",
             "const val COMMIT_FRACTION = 0.5f",
             "兜底位移阈值 15%→50%，大幅位移不再翻页 → 应被『兜底分支位移超过阈值就翻页』抓住"),
            ("velocity >= minFlingVelocityPxPerSec * flingFactor",
             "velocity > minFlingVelocityPxPerSec * flingFactor",
             "速度判据 >= 改 >，临界速度漏翻 → 应被『速度恰好等于阈值即翻页』抓住"),
            ("abs(stolenDx) > viewWidth * commitFraction",
             "abs(stolenDx) < viewWidth * commitFraction",
             "兜底位移判据 > 反向成 <，位移不再兜底翻页 → 应被『兜底分支位移超过阈值就翻页』抓住"),
            ("if (scale > EdgeSwipeFrameLayout.MIN_TRACK_SCALE || viewWidth <= 0) return false",
             "if (scale >= EdgeSwipeFrameLayout.MIN_TRACK_SCALE || viewWidth <= 0) return false",
             "返回区放大门槛 > 改 >=，等于门槛就误吞手势 → 应被『恰好等于放大门槛视为未放大返回区生效』抓住"),
            ("val left = insetLeftPx + touchSlopPx",
             "val left = insetLeftPx",
             "返回区左边界丢掉 touchSlop，判定偏窄 → 应被『1x时左边缘inset加slop内起手判为返回区』抓住"),
            ("max(insetPx, dpStripPx)",
             "min(insetPx, dpStripPx)",
             "排除区窄条取小值，inset 大时也缩回 24dp → 应被『inset比24dp大时用实测inset』抓住"),
            ("zoomed && pannable -> when {",
             "zoomed -> when {",
             "放大但图无平移余地时跳过整幅横滑分支，翻不动 → 应被『放大但无平移余地时按整幅横滑翻页』抓住"),
            ("dx < 0f && atRightEdge -> currentItem + 1",
             "dx < 0f && atLeftEdge -> currentItem + 1",
             "翻页目标边缘判据左右搞反 → 应被『放大且图已顶右边缘才翻下一页』抓住"),
            ("return if (target in 0 until itemCount) target else -1",
             "return target",
             "目标越界不夹回，首/末页越界翻页 → 应被『末图左滑不翻页』抓住"),
            ("dy > abs(dx)",
             "dy > 0f",
             "纵向下滑判据丢掉「必须纵向为主」，横滑也被判成关闭 → 应被『横滑为主不判下滑关闭』抓住"),
            ("viewHeight > 0 && dy > viewHeight * fraction",
             "viewHeight > 0 && dy >= viewHeight * fraction",
             "下滑关闭阈值 > 改 >=，临界位移误关 → 应被『恰好两成屏高不关闭』抓住"),
        ],
        "auto": False,
    },
    "grid_scroll_anchor": {
        "source": f"{PKG}/ui/screens/AlbumsGridScrollAnchor.kt",
        "test_class": "*AlbumsGridScrollAnchorTest*",
        "description": "主页相册网格「扁平 item 下标与相册 id」换算（列数漂移修复的锚点）",
        "mutations": [
            # 「我的相册」标题项必须返回 null（不能把某个相册 id 顶给恢复逻辑）。
            # 只把标题判定挪到 index==mainCount 是等价变异（前面 `index <= mainCount`
            # 已经先返回，落下来 customIndex 又是 -1 照样 null），必须改返回值才有行为差。
            ("        if (index == mainCount + 1) return null // 「我的相册」标题",
             "        if (index == mainCount + 1) return mainIds.lastOrNull() // 「我的相册」标题",
             "标题项顶替成最后一个 main 相册而非 null → 应被『albumIdAt - 各位置映射正确』抓住"),
            # main 段右边界收紧（== mainCount 落空）→ 最后一个 main 相册被当标题。
            ("        if (index <= mainCount) return mainIds[index - 1] // 1..mainCount",
             "        if (index < mainCount) return mainIds[index - 1] // 1..mainCount",
             "main 段右边界 <= 变 < → 应被『albumIdAt - 各位置映射正确(camera@3)』抓住"),
            ("        val customIndex = index - (mainCount + 2) // 0-based into customIds",
             "        val customIndex = index - (mainCount + 1) // 0-based into customIds",
             "custom 段起点少跳一个标题 → 应被『albumIdAt - 各位置映射正确』抓住"),
            ("        if (mainIndex >= 0) return mainIndex + 1 // main 从下标 1 开始",
             "        if (mainIndex >= 0) return mainIndex + 2 // main 从下标 1 开始",
             "main 段下标偏移错 → 应被『indexOfAlbum - main 与 custom 段各自命中』抓住"),
            ("        if (customIndex >= 0) return mainIds.size + 2 + customIndex // 跳过两段标题",
             "        if (customIndex >= 0) return mainIds.size + 1 + customIndex // 跳过两段标题",
             "custom 段漏跳一个标题 → 应被『indexOfAlbum - main 与 custom 段各自命中』抓住"),
        ],
        "auto": False,
    },
    "albums_grid_scroll_policy": {
        "source": f"{PKG}/data/AlbumsGridScrollPolicy.kt",
        "test_class": "*AlbumsGridScrollPolicyTest*",
        "description": "主页滚动位处置：内存无条件记(含0,0)、磁盘守(0,0)/无变化两道红线",
        "mutations": [
            # 内存记忆被磁盘守卫拖累（守卫拒绝时记旧值）→ 缺陷 ① 原样复现：
            # 滚回顶部进相册，内存记成旧底部，退回又回弹。
            ("        return SavePlan(remember = next, writeToDisk = write)",
             "        return SavePlan(remember = previous ?: next, writeToDisk = write)",
             "内存被磁盘守卫拖累 → 应被『planSave 磁盘拒绝落盘时内存照样记本次位置』抓住"),
            # 删掉 (0,0) 写盘守卫 → 无配置启动落盘默认值，首轮同步覆盖云端（红线破防）。
            ("        if (next.index == 0 && next.offset == 0) return false\n        return true",
             "        return true",
             "删 (0,0) 写盘守卫 → 应被『无旧值且位置在顶部时不写盘』或『旧值存在时回到顶部仍不写盘』抓住"),
            # 「无变化」不比 albumId → 列表位置没动、顶部相册换了锚点却漏写。
            ("            previous.albumId == next.albumId\n", "            true\n",
             "无变化判定漏掉 albumId → 应被『位置没动但顶部相册 id 变了要写盘』抓住"),
            # 「无变化」只比 albumId、不比 index/offset → 同一相册内滚动却不写。
            ("previous.index == next.index && previous.offset == next.offset &&\n", "",
             "无变化判定漏掉下标与偏移 → 应被『同一相册内滚动位置变化要写盘』抓住"),
            # ── 接线层：判定被执行才是缺陷①真正生效的接缝 ──
            # 删掉「先记内存」这行 → 滚回顶部退出后仍按磁盘旧值恢复（原样复发）。
            ("        memory.remember(plan.remember)\n", "",
             "applySave 漏记会话内存 → 应被『applySave_磁盘拒绝落盘时内存仍记住顶部位置』抓住"),
            # 内存优先被改成磁盘优先 → 同一会话内回到顶部也会回弹。
            ("        memory.resolveForRestore(disk)", "        disk",
             "恢复时丢掉会话内存（改回只读磁盘）→ 应被『resolveRestore_内存优先于磁盘旧底部值』抓住"),
            # 冷启动不清会话记忆 → 上一会话位置把「冷启动从顶部开始」顶掉。
            ("        memory.clear()\n        return hadDiskEntry", "        return hadDiskEntry",
             "冷启动不作废会话记忆 → 应被『prepareClear_冷启动先作废记忆再决定是否写盘』抓住"),
        ],
        "auto": False,
    },
    "albums_grid_scroll_memory": {
        "source": f"{PKG}/data/AlbumsGridScrollMemory.kt",
        "test_class": "*AlbumsGridScrollMemoryTest*",
        "description": "主页滚动位会话内存：恢复内存优先、顶部(0,0)有效、clear 作废",
        "mutations": [
            # 恢复永远用磁盘 → 内存记了也没人读，缺陷 ① 原样复现。
            ("fun resolveForRestore(disk: ScrollPosition): ScrollPosition = remembered ?: disk",
             "fun resolveForRestore(disk: ScrollPosition): ScrollPosition = disk",
             "恢复忽略内存 → 应被『记住顶部位置后优先于磁盘旧底部值』抓住"),
            # 把顶部 (0,0) 当"无记忆"丢弃 → 同样是缺陷 ①。
            ("    fun remember(position: ScrollPosition) {\n        remembered = position\n    }",
             "    fun remember(position: ScrollPosition) {\n        if (position.index != 0 || position.offset != 0) remembered = position\n    }",
             "记住时丢弃顶部 (0,0) → 应被『记住顶部位置后优先于磁盘旧底部值』抓住"),
            # clear 不作废 → 冷启动会接上一会话位置，与「冷启动从顶部开始」冲突。
            ("    fun clear() {\n        remembered = null\n    }",
             "    fun clear() {\n    }",
             "clear 不作废记忆 → 应被『clear 后回到磁盘兜底』抓住"),
        ],
        "auto": False,
    },
    "cloud_download_plan": {
        "source": f"{PKG}/sync/media/CloudDownloadPlan.kt",
        "test_class": "*CloudDownloadPlanTest*",
        "description": "云图按需下载的目标解析：只吃条目自带的 remoteId + 缓存清单，不列云端目录",
        "mutations": [
            ("if (img.remoteId.isNotBlank()) out[img.remoteId] = album.name to img",
             "if (false) out[img.remoteId] = album.name to img",
             "缓存索引全丢 → 应被『index 跨相册按 remoteId 建索引』抓住"),
            ("cached?.first?.takeIf { it.isNotBlank() } ?: item.albumId",
             "item.albumId",
             "落点相册名不用缓存清单的真名 → 应被『有缓存条目时 用缓存里的相册真名 与 可信拍摄时间』抓住"),
            ("img?.name?.takeIf { it.isNotBlank() } ?: item.name?.takeIf { it.isNotBlank() }",
             "item.name?.takeIf { it.isNotBlank() }",
             "忽略缓存里的文件名 → 应被『有缓存条目时 用缓存里的相册真名 与 可信拍摄时间』抓住"),
            ("if (img != null) CloudMediaDownloadCore.hintOf(img)\n        else CloudMediaDownloadCore.hintOf(item)",
             "CloudMediaDownloadCore.hintOf(item)",
             "有缓存也用条目兜底 hint（丢可信拍摄时间）→ 应被『有缓存条目时 …可信拍摄时间』抓住"),
        ],
        "auto": False,
    },
    "move_cloud_side": {
        "source": f"{PKG}/feature/mediaops/manager/MoveRouting.kt",
        "test_class": "*CloudMediaMoverTest*",
        "description": "移动的逐张收尾：只对本地搬成功的项动云端；云端定位只认 remoteId/落点，不按名字猜",
        "mutations": [
            # 回到旧行为：整批交给云端 → 本地没搬成功的那张云端也被删（丢图红线）。
            ("    localImages.filter { it.id in finalNames }",
             "    localImages",
             "收尾不收窄到本地成功子集 → 应被『本地部分成功 只对成功子集收尾云端』抓住"),
            # 反方向：把成功的也排除 → 真移动失效，云端源永远删不掉。
            ("    localImages.filter { it.id in finalNames }",
             "    localImages.filter { it.id !in finalNames }",
             "收尾取反成失败子集 → 应被『本地全部成功 收尾集合等于整批』抓住"),
            # 空白 remoteId 也算命中 → 会拿空白句柄去删/移云端。
            ("        if (img.remoteId.isNullOrBlank()) unresolved.add(img) else resolvable.add(img)",
             "        if (img.remoteId == null) unresolved.add(img) else resolvable.add(img)",
             "空白 remoteId 被当可定位 → 应被『未定位项 单独计数 不混进已删或失败』抓住"),
            # 未定位项不再单独计数 → 用户看不到「未删源」，等于静默保留。
            ("        if (img.remoteId.isNullOrBlank()) unresolved.add(img) else resolvable.add(img)",
             "        resolvable.add(img)",
             "未定位项不计数（全算可定位）→ 应被『未定位项 单独计数 不混进已删或失败』抓住"),
        ],
        "auto": False,
    },
    "cloud_media_mover_resolve": {
        "source": f"{PKG}/sync/media/CloudMediaMover.kt",
        "test_class": "*CloudMediaMoverTest*",
        "description": "云端句柄解析：只认 remoteId 与落点表精确命中，remoteId 缺失绝不按文件名猜删",
        "mutations": [
            # 恢复「按文件名猜」第三级（旧缺陷）→ 同名文件会被误删。
            ("        val rid = img.remoteId?.takeIf { it.isNotBlank() }\n            ?: keyToRemote[keyOf(img.uri.toString())]",
             "        val rid = img.remoteId?.takeIf { it.isNotBlank() }\n            ?: keyToRemote[keyOf(img.uri.toString())]\n            ?: img.name?.let { it }",
             "恢复按名字兜底匹配 → 应被『本地项 云端有同名项也不按文件名猜 remoteId』抓住"),
            # remoteId 空串也直接采信 → 空白句柄被拿去删云端。
            ("        val rid = img.remoteId?.takeIf { it.isNotBlank() }",
             "        val rid = img.remoteId",
             "空白 remoteId 也采信 → 应被『空白 remoteId 不算命中 交回落点表』抓住"),
            # 落点表整级失效 → 已下载的云图再也定位不到，云端源永远留着。
            ("            ?: keyToRemote[keyOf(img.uri.toString())]",
             "",
             "删掉落点表精确命中 → 应被『本地项 经落点表反查 remoteId』抓住"),
        ],
        "auto": False,
    },
    # ── item355：移动 = 源消失（云端删源 / 复制不删） ──
    "cloud_move_source_gone": {
        "source": f"{PKG}/sync/media/CloudSideExecution.kt",
        "test_class": "*CloudMoveSemanticsTest*",
        "description": "移动=源消失：纯云→纯本地删源、三条云端 move 路径、复制零删除、删源失败部分失败",
        "mutations": [
            # 删源那步被跳过（当成成功）→ 云端源永远删不掉，移动退化成复制。
            ("                val r = gateway.deleteItem(token, remoteId)",
             "                val r = CloudCallResult(true)",
             "删源调用被跳过 → 应被『纯云图移动到纯本地相册 云端删源恰好一次』抓住"),
            # 目标纯本地却走云端 move 分支 → 源没删，目标云端目录凭空多一份。
            ("    else -> CloudSourceDisposition.DELETE_SOURCE",
             "    else -> CloudSourceDisposition.MOVE_TO_CLOUD_TARGET",
             "纯本地目标误走云端 move → 应被『纯云图移动到纯本地相册 云端删源恰好一次』抓住"),
            # 复制也删源 → 复制后源消失（复制红线：两边都在）。
            ("    isCopy -> CloudSourceDisposition.KEEP",
             "    isCopy -> CloudSourceDisposition.DELETE_SOURCE",
             "复制也删源 → 应被『复制到纯本地相册 云端删源零次』抓住"),
            # 删源失败被当成成功 → 提示变成静默成功，用户不知道云端原件还在。
            ("                    Log.w(CLOUD_SIDE_TAG, \"删除源云端文件失败 $remoteId: ${r.code} ${r.message}\"); failed++",
             "                    doneIds.add(remoteId); deleted++",
             "删源失败被当成功 → 应被『删源失败 结果为部分失败且只尝试一次』抓住"),
        ],
        "auto": False,
    },
    # ── item347：编辑标签页搜索框键盘「确定」的三分支 ──
    "tag_selection_ime_done": {
        "source": f"{PKG}/ui/screens/TagSelectionScreen.kt",
        "test_class": "*TagSelectionScreenImeDoneTest*",
        "description": "搜索框 ImeAction.Done 三段分流：有搜索词只清词、无搜索词有已选等同点确定、both 空时只收键盘",
        "mutations": [
            # 分支条件写反：无已选时反而确认、有已选时不确认。
            ("} else if (selectedTagIds.isNotEmpty()) {",
             "} else if (selectedTagIds.isEmpty()) {",
             "已选判空条件写反 → 应被『搜索词为空且有已选按 Done 等同点确定』与『搜索词为空且无已选按 Done 不触发确认』双双抓住"),
            # 分支体丢了确认动作：键按下去什么都不发生，等同把「确定」吞掉。
            ("                                confirmWithKeyboard()\n",
             "                                Unit\n",
             "无搜索词有已选时只走空实现、不调确认 → 应被『搜索词为空且有已选按 Done 等同点确定』抓住"),
            # 第一分支条件写反：带搜索词时不清词，反而落到确认分支。
            ("if (searchQuery.isNotEmpty()) {\n                                // 有搜索词",
             "if (searchQuery.isEmpty()) {\n                                // 有搜索词",
             "清词分支条件写反 → 带搜索词按 Done 会滑进确认分支，应被『搜索词非空按 Done 只清空搜索不触发确认』抓住"),
        ],
        "auto": False,
    },
    # ── item349：设置一级页 + 6 个二级页（方案 B）──
    "settings_back_to_index": {
        "source": f"{PKG}/ui/ScreenManager.kt",
        "test_class": "*SettingsNavigationTest*",
        "description": "设置二级页的返回目标必须是一级页入口列表；6 个入口必须各进自己的二级页",
        "mutations": [
            ("                // 设置二级页：返回一级页入口列表（Item 349）\n                navigateToSettings()",
             "                // 设置二级页：返回一级页入口列表（Item 349）\n                navigateToAlbums()",
             "二级页返回改成直接回相册列表（跳过一级页）→ 应被『六个二级页按系统返回键都回到一级页』抓住"),
            ("            SettingsEntry.CLOUD_MEDIA -> Screen.SettingsCloudMedia",
             "            SettingsEntry.CLOUD_MEDIA -> Screen.Settings",
             "云媒体入口不跳二级页、停在原地 → 应被『六个入口分别进入对应二级页』抓住"),
        ],
        "auto": False,
    },
    "settings_index_rows": {
        "source": f"{PKG}/ui/screens/SettingsScreen.kt",
        "test_class": "*SettingsIndexScreenTest*",
        "description": "一级页 6 行入口与每行副标题（行数少一条或多条、副标题掉锚点都要红）",
        "mutations": [
            ("SettingsGroups.forEach { (groupTitle, entries) ->",
             "SettingsGroups.drop(1).forEach { (groupTitle, entries) ->",
             "漏掉一组入口（账户组整块不画）→ 应被『一级页渲染出六行入口且每行都有副标题』抓住"),
            ("                modifier = Modifier.testTag(\"settings_entry_subtitle_\" + entry.name),",
             "                modifier = Modifier.testTag(\"subtitle_\" + entry.name),",
             "副标题测试锚点改名 → 每行副标题断言取不到节点，应被抓住"),
        ],
        "auto": False,
    },
    "settings_cloud_delete_confirm": {
        "source": f"{PKG}/ui/screens/SettingsSecondaryScreens.kt",
        "test_class": "*SettingsIndexScreenTest*",
        "description": "云媒体「删除云端备份」的危险动作必须走二次确认：点菜单项只弹确认、点确认才删",
        "mutations": [
            ("                        onClick = {\n                            menuOpen = false\n                            confirmOpen = true\n                        },",
             "                        onClick = {\n                            menuOpen = false\n                            onDelete()\n                            confirmOpen = true\n                        },",
             "点菜单项就直接删、不等确认 → 应被『确认前不得执行删除』抓住"),
            ("                        confirmOpen = false\n                        onDelete()",
             "                        confirmOpen = false",
             "确认按钮空实现、不执行删除 → 应被『点确认才真正删除该行』抓住"),
        ],
        "auto": False,
    },
    "settings_vm_state": {
        "source": f"{PKG}/MainViewModel.kt",
        "test_class": "*SettingsViewModelStateTest*",
        "description": "设置二级页控件改的是 ViewModel 状态且已落盘（一级页副标题/排序菜单共读同一处）",
        "mutations": [
            ("    fun updateRandomConfig(config: com.example.yumoflatimagemanager.data.RandomConfig) {\n        randomConfig = config",
             "    fun updateRandomConfig(config: com.example.yumoflatimagemanager.data.RandomConfig) {\n        randomConfig = config.copy(enabled = true)",
             "关掉随机排序后状态仍是开启 → 应被『随机排序开关切换后状态与落盘一致』抓住"),
            ("        tagRecycleConfig = config\n        ConfigManager.writeTagConfig(config)",
             "        tagRecycleConfig = config",
             "回收站档位只改内存不落盘 → 应被『标签回收站档位切换后状态与落盘一致』抓住"),
        ],
        "auto": False,
    },
    # ── item348：编辑标签页「打开时自动聚焦搜索」开关 ──
    "tag_selection_auto_focus": {
        "source": f"{PKG}/ui/screens/TagSelectionScreen.kt",
        "test_class": "*TagSelectionScreenAutoFocusTest*",
        "description": "打开编辑标签页时开关开才聚焦搜索栏并弹键盘，关则保持原样不抢焦点",
        "mutations": [
            # 开关被写死成关：进了页面也不聚焦，等于功能白做。
            ("if (autoFocusSearch) {",
             "if (false) {",
             "自动聚焦条件写死成假 → 应被『开关开_进入页面搜索框自动获得焦点』抓住"),
        ],
        "auto": False,
    },
    # ── item348：自动聚焦开关的持久化默认值（默认关，老用户无感）──
    "tag_selection_auto_focus_default": {
        "source": f"{PKG}/data/PreferencesManager.kt",
        "test_class": "*TagSelectionAutoFocusSettingTest*",
        "description": "自动聚焦开关的默认值必须是关，否则老用户一升级就抢键盘",
        "mutations": [
            # 默认值从关改成开：老用户无感这条硬约束直接失效。
            ("getBoolean(KEY_TAG_SELECTION_AUTO_FOCUS, false)",
             "getBoolean(KEY_TAG_SELECTION_AUTO_FOCUS, true)",
             "默认值从关改成开 → 应被『设置页开关切换后持久化值正确』的默认关断言抓住"),
        ],
        "auto": False,
    },
    "drawer_selected_tag_bar": {
        "source": f"{PKG}/ui/screens/components/SelectedTagBar.kt",
        "test_class": "*TagManagerDrawerSelectedTagBarTest*",
        "description": "抽屉已选标签条（Item 344）：排除项判定与点击回调分流",
        "mutations": [
            ("val excluded = chip.id in excludedIds",
             "val excluded = false",
             "排除判定恒假 → 排除项按激活样式渲染、tag 也走激活分支，应被『排除项用 excluded tag、激活项没有 excluded tag』抓住"),
            ("onClick = { if (excluded) onRemoveExcluded(chip.id) else onRemove(chip.id) }",
             "onClick = { onRemove(chip.id) }",
             "点击不分流 → 虚拟相册里点排除项误走激活回调，应被『点排除 chip 只记取消排除、不记激活』抓住"),
        ],
        "auto": False,
    },
    "update_version": {
        "source": f"{PKG}/update/Version.kt",
        "test_class": "*VersionTest*",
        "description": "更新检查的语义化版本比较（Item 357）：1.10.0>1.9.9、预发布优先级、缺省段与 v 前缀归一",
        "mutations": [
            ("        if (preRelease.isEmpty()) return 1 // 正式版高于同号预发布",
             "        if (preRelease.isEmpty()) return -1",
             "正式版被判成低于同号预发布 → 1.0.0 与 1.0.0-beta 反过来，应被『正式版高于同号预发布』抓住"),
            ("                ai != null -> -1 // 数字标识优先级低于字母标识",
             "                ai != null -> 1",
             "数字标识优先级反了 → alpha.1 与 alpha.a 顺序颠倒，应被『数字标识低于字母标识』抓住"),
            ("fun isNewer(candidate: String, current: String): Boolean = compare(candidate, current) > 0",
             "fun isNewer(candidate: String, current: String): Boolean = compare(candidate, current) >= 0",
             "相等也算更新 → 同版本每次都算新版本，应被『同版本不算新版本』抓住"),
            ("        major.compareTo(other.major).takeIf { it != 0 }?.let { return it }",
             "        major.compareTo(other.major).takeIf { it != 0 }?.let { return -it }",
             "主版本号比较方向反了 → 2.0.0 被判成小于 1.0.0，应被『主版本更高的更新』抓住"),
            ("        patch.compareTo(other.patch).takeIf { it != 0 }?.let { return it }",
             "        // 补丁号不参与比较",
             "忽略补丁号 → 1.9.10 与 1.9.9 判等，应被『补丁号更高的更新』抓住"),
        ],
        "auto": False,
    },
    "update_notice_once": {
        "source": f"{PKG}/update/UpdateNoticePolicy.kt",
        "test_class": "*UpdateNoticePolicyTest*",
        "description": "更新提示节流（Item 357）：同版本只弹一次、有新版本号才可能再弹、已是最新不弹",
        "mutations": [
            ("    return Version.isNewer(candidateVersion, dismissedVersion)",
             "    return true",
             "无视已读版本号 → 同版本每次都弹，应被『同版本已提示过就不再弹』抓住"),
            ("    if (!Version.isNewer(candidateVersion, currentVersion)) return false",
             "    if (!Version.isNewer(candidateVersion, currentVersion)) return true",
             "已是最新也提示 → 没有新版本时误报，应被『比当前版本旧不提示』抓住"),
            ("    if (dismissedVersion.isNullOrBlank()) return true",
             "    if (dismissedVersion.isNullOrBlank()) return false",
             "从未提示过也不弹 → 新版本永远不提示，应被『新版本且从未提示过则提示』抓住"),
        ],
        "auto": False,
    },
    "update_cache_lru": {
        "source": f"{PKG}/update/UpdateCache.kt",
        "test_class": "*UpdateCacheTest*",
        "description": "更新日志缓存（Item 357）：条数上限 LRU 淘汰最旧、原子写盘可重载",
        "mutations": [
            ("            val oldest = memory.keys.firstOrNull() ?: break",
             "            val oldest = memory.keys.lastOrNull() ?: break",
             "淘汰最新而非最旧 → 刚看过的版本反而丢，应被『淘汰最旧一条』抓住"),
            ("        while (memory.size > maxEntries || totalBytes() > maxBytes) {",
             "        while (memory.size > maxEntries + 1) {",
             "条数上限失效、字节上限也不管 → 缓存无界增长，应被『条数上限』与『字节上限』抓住"),
            ("        val payload = ReleaseCachePayload(savedAt = System.currentTimeMillis(), entries = memory.values.toList())",
             "        val payload = ReleaseCachePayload(savedAt = System.currentTimeMillis(), entries = memory.values.take(1).toList())",
             "写盘只落一条 → 重开页面历史版本全丢，应被『落盘后可重载全部条目』抓住"),
        ],
        "auto": False,
    },
    "cloud_hash_map": {
        "source": f"{PKG}/data/cloud/hashmap/CloudHashMapOps.kt",
        "test_class": "*CloudHashMapTest*",
        "description": "云端哈希映射表纯逻辑（Item 404 阶段 1）：LWW 合并、列目录对账、墓碑 compact",
        "mutations": [
            ("require(local.version == remote.version) {",
             "require(true) {",
             "版本不一致不再报错 → 应被『merge 两版本不等抛 IllegalArgumentException』抓住"),
            ("if (a.time != b.time) return if (a.time > b.time) a else b",
             "if (a.time != b.time) return if (a.time < b.time) a else b",
             "时间旧的反而胜出 → 应被『merge 新 entry 胜旧 entry』抓住"),
            ("if (entryA != null && entryB == null) return a",
             "if (entryA != null && entryB == null) return b",
             "同时间墓碑压过 entry → 应被『merge 同时间 entry 胜墓碑且可交换』抓住"),
            ("if (entryA.hash != entryB.hash) return if (entryA.hash > entryB.hash) a else b",
             "if (entryA.hash != entryB.hash) return if (entryA.hash < entryB.hash) a else b",
             "同时间 hash 取小者 → 应被『merge 同时间 entry 对 entry 取 hash 字典序大者』抓住"),
            ("val missing = entries.keys.filter { it !in remoteIds }",
             "val missing = entries.keys.filter { it in remoteIds }",
             "删反了（删还在的、留已没的）→ 应被『reconcile 只删缺失条目且不补未知 id』抓住"),
            ("tombstones = tombstones - remoteId",
             "tombstones = tombstones",
             "recordEntry 不清同 id 墓碑 → 应被『recordEntry 覆盖并清墓碑』抓住"),
            ("entries = entries - remoteId,",
             "entries = entries,",
             "markDeleted 不删 entry → 应被『markDeleted 删 entry 写墓碑』抓住"),
            ("if (id !in newTombstones) {",
             "if (id in newTombstones) {",
             "缺失 id 写不进墓碑 → 应被『reconcile 只删缺失条目且不补未知 id』抓住"),
            ("val cutoff = now - retentionMillis",
             "val cutoff = now + retentionMillis",
             "到期线方向反了 → 应被『compact 边界 刚到期删未到期留且 entries 不动』抓住"),
            ("val kept = tombstones.filterValues { it.deletedAt > cutoff }",
             "val kept = tombstones.filterValues { it.deletedAt >= cutoff }",
             "边界从删 deletedAt <= cutoff 退成 < cutoff（刚到期不删）→ 应被『compact 边界 刚到期删未到期留且 entries 不动』抓住"),
        ],
        "auto": False,
    },
    "cloud_hash_map_codec": {
        "source": f"{PKG}/data/cloud/hashmap/CloudHashMapCodec.kt",
        "test_class": "*CloudHashMapTest*",
        "description": "云端哈希映射表 JSON 编解码（Item 404 阶段 1）：version 校验、key 排序确定性",
        "mutations": [
            ("if (version != CLOUD_HASH_MAP_VERSION) {",
             "if (false) {",
             "version 不符照样解析 → 应被『version 不符抛 IllegalArgumentException』抓住"),
            ("for (id in entries.keys.sorted()) {",
             "for (id in entries.keys) {",
             "entries 不按 key 排序 → 应被『编码 key 排序确定性』抓住"),
            ("for (id in tombstones.keys.sorted()) {",
             "for (id in tombstones.keys) {",
             "tombstones 不按 key 排序 → 应被『编码 key 排序确定性』抓住"),
            ("obj.put(\"sizeBytes\", entry.sizeBytes)",
             "obj.put(\"sizeBytes\", 0L)",
             "sizeBytes 落盘恒为 0 → 应被『编解码往返相等』抓住"),
        ],
        "auto": False,
    },
    "cloud_hash_map_store": {
        "source": f"{PKG}/data/cloud/hashmap/CloudHashMapStore.kt",
        "test_class": "*CloudHashMapStoreTest*",
        "description": "云端哈希映射表本地缓存仓库（Item 404 阶段 2b）：落盘重载、坏文件兜底、sanitize、merge 落盘",
        "mutations": [
            ("        val merged = mergeCloudHashMaps(current, remote)",
             "        val merged = current",
             "mergeRemote 不合并远端 → 应被『mergeRemote LWW 合并并落盘』抓住"),
            ("        } catch (e: Exception) {\n            CloudHashMap()\n        }",
             "        } catch (e: Exception) {\n            throw e\n        }",
             "坏 JSON 不兜底直接抛 → 应被『坏 JSON 文件返回空表不抛且后续写入产出合法 JSON』抓住"),
            ("sb.append(if (ok) c else '_')",
             "sb.append(if (ok) c else c)",
             "sanitize 不替换非法字符 → 应被『accountId 含斜杠与点点时不越出 cacheDir』抓住"),
            ("        persist(next)\n        current = next",
             "        current = next",
             "写操作不落盘 → 应被『recordUpload 落盘且新 store 重载得到同一条目』抓住"),
            ("        current = CloudHashMap()\n        return !file.exists() || file.delete()",
             "        return !file.exists() || file.delete()",
             "不重置内存表 → 应被『deleteLocal 删文件并重置内存表』抓住"),
            ("        return !file.exists() || file.delete()",
             "        return true",
             "不删文件也报成功 → 应被『deleteLocal 删除后文件不存在』抓住"),
        ],
        "auto": False,
    },
    "cloud_hash_map_registry": {
        "source": f"{PKG}/data/cloud/hashmap/CloudHashMapSyncRegistry.kt",
        "test_class": "*CloudHashMapSyncRegistryTest*",
        "description": "每账号注册表（Item 404 阶段 2g）：登出/删账号清本机缓存文件",
        "mutations": [
            ("        val cached = syncs.remove(acct)\n        if (cached != null) {\n            cached.deleteLocalCache()\n            return\n        }",
             "        val cached: CloudHashMapSync? = null\n        if (cached != null) {\n            cached.deleteLocalCache()\n            return\n        }",
             "有缓存实例也走未命中分支（实例内存表不清）→ 应被『clearAccount 缓存里有实例时也删文件并清空快照』抓住"),
            ("            CloudHashMapStore(acct, File(context.filesDir, \"cloud_hash_map\")).deleteLocal()",
             "            Unit",
             "无缓存实例时不删文件 → 应被『clearAccount 无缓存实例时直接删文件』抓住"),
        ],
        "auto": False,
    },
    "cloud_hash_map_reconcile": {
        "source": f"{PKG}/data/cloud/hashmap/CloudHashMapReconcile.kt",
        "test_class": "*CloudHashMapReconcileTest*",
        "description": "哈希映射表对账 + 过期墓碑清理 + 后台刷新（Item 404 阶段 2h）：空清单跳过、compact 调用、先读云再对账",
        "mutations": [
            ("        if (remoteIds.isNotEmpty()) {",
             "        if (true) {",
             "空清单也 reconcile → 应被『refreshAll 清单为空时跳过 reconcile 不把本地条目写成墓碑』抓住"),
            ("        changed = runCatching { sync.compact() }.getOrDefault(false) || changed",
             "        changed = changed || false",
             "不调 compact → 应被『refreshAll 清掉超过 30 天的旧墓碑并保留 30 天内的墓碑』抓住"),
            ("                runCatching { sync.refreshFromCloud() }",
             "                runCatching { }",
             "不先读云合并直接对账 → 应被『refreshAll 合并云端条目后对账并最终 flush 上传』抓住"),
        ],
        "auto": False,
    },
    "cloud_hash_map_sync": {
        "source": f"{PKG}/data/cloud/hashmap/CloudHashMapSync.kt",
        "test_class": "*CloudHashMapSyncTest*",
        "description": "云端哈希映射表同步层（Item 404 阶段 2c）：If-Match 上传、读云合并、冲突重试一次、clean 不请求、dirty 清除",
        "mutations": [
            ("ifMatch = etag", "ifMatch = null",
             "上传不带 If-Match → 应被『refresh 记住 eTag 后 flush 带 If-Match』抓住"),
            ("val merged = store.mergeRemote(remote)", "val merged = remote",
             "refresh 不合并本地 → 应被『refreshFromCloud 合并云端更新并落盘』抓住"),
            ("                if (isConflict(result.error)) {\n                    retryAfterConflict()\n                } else {",
             "                if (isConflict(result.error)) {\n                    false\n                } else {",
             "冲突不重读重试 → 应被『冲突时重读远端合并并用新 eTag 重试一次』抓住"),
            ("            if (!dirty) return true", "            if (!dirty && false) return true",
             "clean 不跳过仍发上传 → 应被『再 flush 不发请求』抓住"),
            ("                    dirty = false\n                    lastETag = result.value.eTag",
             "                    lastETag = result.value.eTag",
             "上传成功不清 dirty → 应被『再 flush 不发请求』抓住"),
        ],
        "auto": False,
    },
    "cloud_hash_map_recorder": {
        "source": f"{PKG}/data/cloud/hashmap/CloudHashMapUploadRecorder.kt",
        "test_class": "*CloudHashMapUploadRecorderTest*",
        "description": "上传成功写哈希入表 Recorder（Item 404 阶段 2d）：空白 remoteId/缺账号/空 hash 守卫、按需 refresh、批量顺序处理",
        "mutations": [
            ("        if (rid.isEmpty()) return false",
             "        if (false) return false",
             "remoteId 空白不拦 → 应被『remoteId 空白时拒绝且不写表』抓住"),
            ("        val acct = accountId?.trim()?.takeIf { it.isNotEmpty() }\n            ?: defaultAccountProvider(context)?.trim()?.takeIf { it.isNotEmpty() }\n            ?: return false",
             "        val acct = accountId?.trim()?.takeIf { it.isNotEmpty() }\n            ?: defaultAccountProvider(context)?.trim()?.takeIf { it.isNotEmpty() }\n            ?: \"\"",
             "缺账号不拦 → 应被『无账号时拒绝而默认账号可用时入表』抓住"),
            ("        val normalizedHash = hash.trim().takeIf { it.isNotEmpty() } ?: return false",
             "        val normalizedHash = hash.trim()",
             "hash 空白不拦 → 应被『hash 为 null 或空白时拒绝』抓住"),
            ("        if (!sync.lastRefreshOk) {\n            runCatching { sync.refreshFromCloud() }\n        }",
             "        if (false) {\n            runCatching { sync.refreshFromCloud() }\n        }",
             "不按需刷新同步表 → 应被『正常上传写入哈希条目并刷新同步表』抓住"),
            ("            for ((accountId, remoteId, img) in entries) {",
             "            for ((accountId, remoteId, img) in entries.take(1)) {",
             "批量只处理第一条 → 应被『enqueueUploadBatch 顺序处理两条』抓住"),
            ("        val hash = hashProvider(context, file)?.trim()?.takeIf { it.isNotEmpty() } ?: return false",
             "        val hash = hashProvider(context, file)?.trim()?.takeIf { it.isNotEmpty() } ?: return true",
             "空哈希也返回成功 → 应被『recordFileHash 哈希为空时不写表』抓住"),
            ("            sizeBytes = file.length().coerceAtLeast(0L),",
             "            sizeBytes = 0L,",
             "字节数恒 0 → 应被『recordFileHash 成功写入文件哈希与字节数』抓住"),
            ("            if (\n                existing != null &&\n                existing.hashKind == CLOUD_HASH_KIND_PIXEL_SHA256_V1 &&\n                existing.hash.isNotBlank()\n            ) {\n                return@launch\n            }",
             "            if (false) {\n                return@launch\n            }",
             "已有哈希也重算 → 应被『enqueueFileHash 已有像素哈希时不重算』抓住"),
        ],
        "auto": False,
    },
    "cloud_hash_map_lookup": {
        "source": f"{PKG}/data/cloud/hashmap/CloudHashMapLookup.kt",
        "test_class": "*CloudHashMapLookupTest*",
        "description": "云图标签路径只读本地哈希映射表（Item 404 阶段 2e）：账号路由、hashKind/空白 hash 守卫",
        "mutations": [
            ("        if (entry.hashKind != CLOUD_HASH_KIND_PIXEL_SHA256_V1) return@runCatching null",
             "        if (false) return@runCatching null",
             "hashKind 不校验 → 应被『hashKind 非 pixel-sha256-v1 返回 null』抓住"),
            ("        if (entry.hash.isBlank()) return@runCatching null",
             "        if (false) return@runCatching null",
             "空白 hash 不拦 → 应被『entry hash 空白返回 null』抓住"),
            ("        val sync = syncProvider(context, ref.accountId) ?: return@runCatching null",
             "        val sync = syncProvider(context, ref.remoteId) ?: return@runCatching null",
             "把 remoteId 当账号 → 应被『旧格式 URI 归默认账号命中 hash』抓住"),
            ("        val entry = sync.snapshot().entries[ref.remoteId] ?: return@runCatching null",
             "        val entry = sync.snapshot().entries[ref.accountId] ?: return@runCatching null",
             "用账号当 remoteId 查表 → 应被『新格式 URI 命中对应账号 hash』抓住"),
        ],
        "auto": False,
    },
    "cloud_hash_map_backfill": {
        "source": f"{PKG}/data/cloud/hashmap/CloudHashMapBackfill.kt",
        "test_class": "*CloudHashMapBackfillTest*",
        "description": "旧云图哈希懒补（Item 404 阶段 2f）：已有哈希不下载、下载失败不写表、清理临时文件、pendingItems 过滤已有哈希",
        "mutations": [
            ("        val sync = syncProvider(context, accountId) ?: return false\n        if (hasUsableHash(sync, remoteId)) return true",
             "        val sync = syncProvider(context, accountId) ?: return false\n        if (false) return true",
             "已有哈希仍下载 → 应被『映射表已有像素哈希时不再下载』抓住"),
            ("            if (!downloaded) return false",
             "            if (downloaded) return false",
             "下载失败仍写表（成功反被拦）→ 应被『下载失败时不写表并清理临时文件』抓住"),
            ("            runCatching { tmp.delete() }",
             "            Unit",
             "不删临时文件 → 应被『正常懒补下载算哈希写回并清理临时文件』抓住"),
            ("                    if (hasUsableHash(sync, remoteId)) continue",
             "                    if (false) continue",
             "pendingItems 不跳过已有哈希 → 应被『pendingItems 跳过视频与已有哈希并按账号去重』抓住"),
        ],
        "auto": False,
    },
    "cloud_duplicate_detect": {
        "source": f"{PKG}/data/cloud/dedup/DuplicateDetection.kt",
        "test_class": "*DuplicateDetectionTest*",
        "description": "云图去重判定层（Item 406 阶段 A）：哈希+大小同图、无哈希同名同大小疑似、相册命中率三档阈值、同册不配对、顺序稳定",
        "mutations": [
            # 相册级 CONFIRMED 阈值 0.9 → 0.8：0.8 命中率应仍是 HINT，不能被升成 CONFIRMED
            ("    private const val CONFIRMED_HIT_RATE = 0.9",
             "    private const val CONFIRMED_HIT_RATE = 0.8",
             "相册级确认阈值放宽到 0.8 → 应被『命中率0.8仍只出 HINT』抓住"),
            # 相册级 HINT 阈值 0.5 → 0.4：0.4 命中率应不出建议，不能被放宽成 HINT
            ("    private const val HINT_HIT_RATE = 0.5",
             "    private const val HINT_HIT_RATE = 0.4",
             "相册级提示阈值放宽到 0.4 → 应被『命中率4比10不出相册建议』抓住"),
            # hashKind 不校验：SHA256_FULL 等文件字节哈希被当成像素哈希 → 同图误判
            ("        if (hashKind != VALID_HASH_KIND) return null",
             "        if (false) return null",
             "hashKind 不校验（算法不同不可比）→ 应被『hashKind 非 pixel-sha256-v1 视为无哈希，只 SUSPECT』抓住"),
            # size 比较丢掉：同 hash 不同大小被当成同一张图
            ("    private fun hashSizeKey(hash: String, sizeBytes: Long): String = \"$hash|$sizeBytes\"",
             "    private fun hashSizeKey(hash: String, sizeBytes: Long): String = \"$hash|0\"",
             "分组键丢掉大小 → 应被『同 hash 但 size 不等不算同图』抓住"),
            # 相册级 SUSPECT 升成 CONFIRMED：无哈希只提示被当成可确认的重复
            ("                        scope = DuplicateScope.ALBUM,\n                        confidence = DuplicateConfidence.SUSPECT,",
             "                        scope = DuplicateScope.ALBUM,\n                        confidence = DuplicateConfidence.CONFIRMED,",
             "无哈希相册对升成 CONFIRMED → 应被『两册都无哈希只出 SUSPECT 且永不 CONFIRMED』抓住"),
            # 图片级 SUSPECT 升成 CONFIRMED：同名同大小（无哈希）被当成确认同图
            ("                scope = DuplicateScope.IMAGE,\n                confidence = DuplicateConfidence.SUSPECT,",
             "                scope = DuplicateScope.IMAGE,\n                confidence = DuplicateConfidence.CONFIRMED,",
             "无哈希同名同大小升成 CONFIRMED → 应被『无哈希同名同大小只出 SUSPECT』抓住"),
            # 图片级「≥2 个不同相册」放宽成「≥1」：同一相册内的重复也配成一组
            ("        for ((hashSize, group) in byHashSize) {\n            if (distinctAlbumCount(group) < 2) continue",
             "        for ((hashSize, group) in byHashSize) {\n            if (distinctAlbumCount(group) < 1) continue",
             "同册内部重复也成组 → 应被『同一相册内的重复不配对』抓住"),
        ],
        "auto": False,
    },
    "cloud_duplicate_ui": {
        "source": f"{PKG}/ui/cloud/DuplicateUiLogic.kt",
        "test_class": "*DuplicateUiLogicTest*",
        "description": "云图去重提示与删除确认（Item 406 阶段 B）：首次提示弹一次三态、默认只删这一份、CONFIRMED 才给都删、文案只提示不自动删",
        "mutations": [
            ("        hasSuggestions && !alreadyShown",
             "        hasSuggestions && alreadyShown",
             "首次提示口径反了（弹过才弹、没弹过不弹）→ 应被『首次提示三态』抓住"),
            ("        if (confidence == DuplicateConfidence.CONFIRMED) {",
             "        if (confidence != DuplicateConfidence.SUSPECT) {",
             "HINT 也给了都删选项（D9 只允许 CONFIRMED）→ 应被『CONFIRMED 才给都删』抓住"),
            ("    fun defaultDeleteChoice(): DuplicateDeleteChoice = DuplicateDeleteChoice.ONLY_THIS",
             "    fun defaultDeleteChoice(): DuplicateDeleteChoice = DuplicateDeleteChoice.BOTH",
             "默认删除动作变成都删 → 应被『默认删是只删这一份』抓住"),
            ("        \"发现 \" + groupCount + \" 组重复，只提示不自动删除\"",
             "        \"发现 \" + groupCount + \" 组重复，会自动删除\"",
             "提示文案改成会自动删 → 应被『提示文案带组数且声明不自动删』抓住"),
        ],
        "auto": False,
    },
    "cloud_album_migration": {
        "source": f"{PKG}/data/cloud/migration/AlbumMigrationEngine.kt",
        "test_class": "*AlbumMigrationEngineTest*",
        "description": "整本相册同服务商跨账号迁移状态机：数量/大小校验、切主与删源顺序、断点续跑不重复上传",
        "mutations": [
            # 校验数量不相等也放过 → 目标少图也应失败，但会放行成 DONE
            ("        if (expectedSizes.size != actualSizes.size) {",
             "        if (false) {",
             "数量校验失效 → 应被『目标少一张时校验失败且源文件仍在』抓住"),
            # 单文件大小不一致也放过 → 截断上传应失败
            ("            if (targetSize != size) {",
             "            if (false) {",
             "大小校验失效 → 应被『目标大小不一致失败且源文件仍在』抓住"),
            # 切主失败被吞 → 校验/切主失败后也会进 CLEANING 删源
            ("        if (!result.switched) {",
             "        if (false) {",
             "切主失败仍继续 → 应被『切主失败进失败态且源文件仍在』抓住"),
            # CLEANING 删源失败被吞 → 源没删完也报 DONE
            ("        if (failures.isNotEmpty()) {",
             "        if (false) {",
             "删源失败被忽略 → 应被『删源失败进失败态可恢复且恢复后完成』抓住"),
            # COPYING 断点续跑不跳过已传文件 → 恢复会重复上传已成功的
            ("            if (!item.targetRemoteId.isNullOrBlank()) continue",
             "            if (false) continue",
             "续跑重复上传 → 应被『复制中途失败后恢复不重复上传已成功的文件』抓住"),
        ],
        "auto": False,
    },
    "cloud_album_migration_rules": {
        "source": f"{PKG}/data/cloud/migration/AlbumMigrationModels.kt",
        "test_class": "*AlbumMigrationEngineTest*",
        "description": "迁移入口校验：跨服务商拒绝、同账号拒绝、不建迁移任务行",
        "mutations": [
            # 跨服务商判断失效 → 跨账号跨服务商也被放行
            ("    if (sourceProvider != targetProvider) {",
             "    if (false) {",
             "跨服务商不拒绝 → 应被『跨服务商与同账号都被拒绝且不建行』抓住"),
            # 同账号判断失效 → 迁到自己也放行
            ("    if (source == target) {",
             "    if (false) {",
             "同账号不拒绝 → 应被『跨服务商与同账号都被拒绝且不建行』抓住"),
        ],
        "auto": False,
    },
    "cloud_album_migration_ui": {
        "source": f"{PKG}/ui/cloud/AlbumMigrationUiLogic.kt",
        "test_class": "*AlbumMigrationUiLogicTest*",
        "description": "整本相册迁移界面纯逻辑：目标账号筛选（同服务商且非源账号且 ACTIVE）、阿里云盘内容检测/封号风险提示、六态中文标签、仅 FAILED 可重试",
        "mutations": [
            # 目标筛选去掉服务商限制 → 跨服务商账号混进候选
            ("    accounts.filter { it.provider == sourceProvider && it.id != sourceAccountId && it.status == CloudAccountStatus.ACTIVE }",
             "    accounts.filter { it.id != sourceAccountId && it.status == CloudAccountStatus.ACTIVE }",
             "跨服务商账号混进候选目标 → 应被『目标只列同服务商其他可用账号』抓住"),
            # 阿里云盘风险提示丢失 → 确认弹窗不再警示检测/封号
            ("    CloudProvider.ALIYUN -> ALBUM_MIGRATION_ALIYUN_WARNING",
             "    CloudProvider.ALIYUN -> null",
             "阿里云盘目标不再提示检测/封号 → 应被『阿里云盘目标给出检测封号风险提示』抓住"),
            # 可重试判定放水 → 非 FAILED 也给出重试
            ("fun canRecover(state: MigrationState): Boolean = state == MigrationState.FAILED",
             "fun canRecover(state: MigrationState): Boolean = state != MigrationState.DONE",
             "非 FAILED 也可重试 → 应被『只有失败态可以重试』抓住"),
            # 状态文案退化 → SWITCHING 标签写短
            ("    MigrationState.SWITCHING -> \"切换归属中\"",
             "    MigrationState.SWITCHING -> \"切换中\"",
             "切换归属中文案退化 → 应被『六个状态都有中文标签』抓住"),
        ],
        "auto": False,
    },
}


def gradle_cmd(*args, root=None):
    """Pick the right gradle launcher for the platform.

    Use the absolute wrapper path: on Windows `cmd /c gradlew.bat` without a
    path prefix fails to resolve, and the extension-less `gradlew` is a shell
    script, not a native exe.

    `root` lets a parallel worker run the wrapper inside its own git worktree;
    defaults to the main repo so every existing caller is unchanged.
    """
    base = root or REPO_ROOT
    if os.name == "nt":
        return ["cmd", "/c", os.path.join(base, "gradlew.bat"), *args]
    return [os.path.join(base, "gradlew"), *args]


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


def gradle_cmd_tests(test_classes, timeout=900, root=None, jvmargs=None):
    """Run several test classes in ONE Gradle invocation.

    This is the whole point of batching: the per-invocation fixed cost (JVM
    start, daemon, configuration, incremental compile of the mutated source,
    test-JVM boot, Robolectric framework load) dominates the few seconds a
    single test class takes. Passing N `--tests` patterns runs N classes for
    the price of one launch.

    `root` runs in a worker's worktree; `jvmargs` pins a distinct daemon per
    worker (Gradle reuses one daemon per JVM-args signature, so identical args
    would serialize workers onto a single daemon — distinct args give each
    worker its own, which is the whole point of parallelism).

    Returns (returncode, output). No verdict here: which mutant got killed is
    decided per test class from the JUnit XML (see read_suite_result), not
    from the process exit code, because a batch can legitimately fail for one
    class while passing another.
    """
    args = [":app:testDebugUnitTest"]
    for tc in test_classes:
        args += ["--tests", tc]
    args += ["--console=plain", "-q"]
    if jvmargs:
        args += ["-Dorg.gradle.jvmargs=" + jvmargs]
    try:
        proc = subprocess.run(
            gradle_cmd(*args, root=root), cwd=root or REPO_ROOT,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout,
            text=True, encoding="utf-8", errors="replace", shell=False,
        )
    except subprocess.TimeoutExpired:
        return 1, "timeout"
    return proc.returncode, (proc.stdout or "")


RESULTS_DIR = os.path.join(REPO_ROOT, "app", "build", "test-results",
                           "testDebugUnitTest")


def results_dir_for(root=None):
    """The test-results dir for the main repo (default) or a worker worktree."""
    if root is None:
        return RESULTS_DIR
    return os.path.join(root, "app", "build", "test-results", "testDebugUnitTest")


def suite_xml_path(test_class, root=None):
    """JUnit XML for a Gradle `--tests` pattern or a bare class name.

    Accepts both the `*Pattern*` form used by TARGETS (matched against the
    fully-qualified class in the filename) and a bare simple name (matched on
    the last path segment). Only exact `TEST-<fqcn>.xml` files are considered,
    so the match cannot pick up a different class that merely shares a suffix.
    Returns None when nothing is found.

    `root` selects a worker worktree's results dir; defaults to the main repo.
    """
    results_dir = results_dir_for(root)
    if not os.path.isdir(results_dir):
        return None
    fqcns = [n[len("TEST-"):-len(".xml")] for n in os.listdir(results_dir)
             if n.startswith("TEST-") and n.endswith(".xml")]
    if "*" in test_class or "." in test_class:
        pat = re.compile(test_class.replace(".", r"\.").replace("*", ".*"))
        cand = [f for f in fqcns if pat.fullmatch(f)]
    else:
        cand = [f for f in fqcns if f.rsplit(".", 1)[-1] == test_class]
    if not cand:
        return None
    return os.path.join(results_dir, "TEST-" + cand[0] + ".xml")


def classify_suite(xml_text):
    """Pure decision for one class from its JUnit XML.

    Returns 'pass' | 'fail' | 'skipped' | 'missing'.

    Why per-class XML instead of the process exit code: a batch runs several
    injected mutants at once and, on a kill, ONE class fails while its
    batch-mates still pass. The process exit code cannot say which; the XML
    can. 'missing' (no file, or tests=0) means the class never ran, which in a
    batch is what a compile error looks like from the classifier's side.
    'skipped' (everything skipped) is not real verification, so it must not be
    scored as SURVIVED.

    Kept pure and self-checked, same trust-base reasoning as classify().
    """
    if not xml_text or not xml_text.strip():
        return "missing"
    m = re.search(r"<testsuite\b[^>]*>", xml_text)
    if not m:
        return "missing"
    attr = dict(re.findall(r'(\w+)="(\d+)"', m.group(0)))
    tests = int(attr.get("tests", 0))
    skipped = int(attr.get("skipped", 0))
    failures = int(attr.get("failures", 0))
    errors = int(attr.get("errors", 0))
    if tests == 0:
        return "missing"
    if failures or errors:
        return "fail"
    if skipped == tests:
        return "skipped"
    return "pass"


def read_suite_result(test_class, root=None):
    """classify_suite() applied to the on-disk XML for a test class."""
    p = suite_xml_path(test_class, root=root)
    if p is None:
        return "missing"
    try:
        return classify_suite(read(p))
    except Exception:
        return "missing"


def clear_suite_xml(test_classes, root=None):
    """Delete the JUnit XML for these classes before a run.

    So that a `missing` verdict afterwards really means "this class did not
    run in this batch" — not "a stale file from an earlier run is still on
    disk". Only exact TEST-<fqcn>.xml matches are removed.
    """
    for tc in test_classes:
        p = suite_xml_path(tc, root=root)
        if p:
            try:
                os.unlink(p)
            except OSError:
                pass


def changed_files(base_ref):
    """Repo-relative paths of everything touched since `base_ref`.

    Two sources unioned: tracked changes (staged + unstaged) vs base_ref, and
    untracked, non-ignored files. `-z` gives NUL-separated, unquoted paths, so
    spaces/Chinese in filenames survive. Git always emits repo-relative,
    forward-slash paths.
    """
    def run(args):
        try:
            r = subprocess.run(["git", "-C", REPO_ROOT, *args],
                               stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                               text=True, encoding="utf-8", errors="replace")
        except OSError:
            return ""
        return r.stdout or ""
    tracked = run(["diff", "--name-only", "-z", base_ref])
    untracked = run(["ls-files", "-z", "--others", "--exclude-standard"])
    return sorted({p for p in (tracked + untracked).split("\0") if p})


def targets_touched_by(paths):
    """Which TARGETS a set of repo-relative changed paths affects.

    A target is touched if either its `source` file changed (the code under
    test moved) or its test class file changed (the assertions moved). The
    test side maps a changed file's basename onto the `--tests` pattern, so
    `MediaSyncPlannerTest.kt` matches both planner targets — correct, both
    must be re-checked.

    Returns (target_keys, harness_changed).
    """
    abs_changed = {os.path.normpath(os.path.join(REPO_ROOT, p)) for p in paths}
    stems = {}
    for p in paths:
        base = os.path.basename(os.path.normpath(p))
        if base.endswith(".kt"):
            stems[base[:-3]] = True
    harness_changed = any(
        os.path.normpath(p) == os.path.normpath(HARNESS_REL) for p in paths)

    hits = []
    for key, t in TARGETS.items():
        src_hit = os.path.normpath(os.path.join(REPO_ROOT, t["source"])) in abs_changed
        pattern = t["test_class"].strip("*")
        test_hit = any(stem in pattern for stem in stems)
        if src_hit or test_hit:
            hits.append(key)
    return hits, harness_changed


def test_class_name(pattern):
    """The simple class name behind a `--tests` pattern.

    `*CloudStatusBadgeTest*` -> `CloudStatusBadgeTest`; a fully-qualified
    pattern keeps its last segment. Used both as the `--tests` argument and as
    the key in dep-map / batch bookkeeping.
    """
    return pattern.strip("*").split(".")[-1]


# ---------------------------------------------------------------------------
# Batching: run several mutants in one Gradle invocation.
#
# The batch invariant that makes this safe: within one Gradle run, EVERY
# mutated source file must be a pairwise-distinct file (no two mutants edit
# the same code), and every test class must be distinct (a class appears once,
# so its XML unambiguously says whether its mutant was killed). The trap is
# cross-talk: if mutant A's mutated file is also exercised by mutant B's test
# class, A's breakage makes B's class fail, and B is then read as KILLED when
# its assertions are actually blind — a false KILLED, the dangerous direction.
# The dep-map guard below excludes that pairing.
# ---------------------------------------------------------------------------

def _source_symbols(src_text):
    """Top-level declaration names of a Kotlin source file (regex, no parser).

    Deliberately coarse: missing a symbol only makes the guard *less*
    conservative, so we err toward catching common shapes. Symbols are used
    only to detect "test class B references file A'".
    """
    return set(re.findall(
        r"^(?:internal |private |public |abstract |open |sealed |data |enum )*"
        r"(?:class|object|interface|fun)\s+(\w+)",
        src_text, re.M))


def _iter_test_files():
    for root, _dirs, files in os.walk(os.path.join(REPO_ROOT, TEST_PKG)):
        for f in files:
            if f.endswith(".kt"):
                yield f[:-3], os.path.join(root, f)


def build_dep_map():
    """{source file: set of test-class names that reference any of its symbols}.

    Conservative on purpose: a symbol-name collision adds a spurious
    dependency, which only causes MORE batches (safe); it never removes a real
    dependency. A missed reference could let a cross-talk pair through, which
    is why we scan every test file rather than a curated subset.
    """
    sym2src = {}
    for t in TARGETS.values():
        src_path = os.path.join(REPO_ROOT, t["source"])
        if not os.path.isfile(src_path):
            continue
        for sym in _source_symbols(read(src_path)):
            sym2src.setdefault(sym, set()).add(t["source"])

    dep = {t["source"]: set() for t in TARGETS.values()}
    for cls, path in _iter_test_files():
        try:
            text = read(path)
        except OSError:
            continue
        for sym, srcs in sym2src.items():
            if re.search(r"\b" + re.escape(sym) + r"\b", text):
                for s in srcs:
                    if s in dep:
                        dep[s].add(cls)
    return dep


def build_batches(mutants, dep):
    """Assign mutants to batches so that within a batch there is no conflict.

    Conflict between mutants m, n iff any of:
      - same source file (can't inject both), or
      - same test class (can't attribute the failure), or
      - cross-talk: T(m)'s class references S(n), or T(n)'s class references S(m).

    Greedy first-fit in degree-descending order. The lower bound on batch count
    is max(largest same-class cluster, largest same-source cluster) = 8 here
    (badge has 8 mutants sharing CloudStatusBadgeTest); greedy lands at 8-11.
    """
    def conflict(m, n):
        if m["source"] == n["source"]:
            return True
        if m["test_class"] == n["test_class"]:
            return True
        if test_class_name(m["test_class"]) in dep.get(n["source"], ()):
            return True
        if test_class_name(n["test_class"]) in dep.get(m["source"], ()):
            return True
        return False

    deg = {id(m): 0 for m in mutants}
    for i, m in enumerate(mutants):
        for n in mutants[i + 1:]:
            if conflict(m, n):
                deg[id(m)] += 1
                deg[id(n)] += 1

    batches = []
    for m in sorted(mutants, key=lambda x: deg[id(x)], reverse=True):
        for b in batches:
            if all(not conflict(m, o) for o in b):
                b.append(m)
                break
        else:
            batches.append([m])
    return batches


def run_batch(batch, root=None, jvmargs=None):
    """Inject a batch of mutants, run their classes in ONE Gradle call.

    Returns (verdicts, skipped, fallback) where:
      verdicts: {id(mutant): 'KILLED'|'SURVIVED'|'INVALID'}
      skipped:  {id(mutant): 'pattern-not-found'|'REJECTED'} (never injected)
      fallback: mutants the caller must re-run serially — the batch hit a
                compile error / produced no report (so per-class XML cannot be
                trusted), or a mutant's own class never ran.

    Rests on the batching invariant (distinct sources, distinct classes), so
    every injected source is written from its own pristine text. All touched
    files are restored in `finally`; a byte-compare asserts the restore.

    `root`/`jvmargs` let a parallel worker inject and run inside its own git
    worktree; defaults reproduce the original in-place behaviour exactly.
    """
    base = root or REPO_ROOT
    valid, skipped = [], {}
    for m in batch:
        p = os.path.join(base, m["source"])
        _, n = apply_mutation(read(p), m["find"], m["replace"])
        if n == 0:
            skipped[id(m)] = "pattern-not-found"
        elif n > 1:
            skipped[id(m)] = "REJECTED"
        else:
            valid.append(m)

    verdicts = {}
    if not valid:
        return verdicts, skipped, []

    pristine = {os.path.join(base, m["source"]): read(os.path.join(base, m["source"]))
                for m in valid}
    touched = {os.path.join(base, m["source"]) for m in valid}
    try:
        for m in valid:
            p = os.path.join(base, m["source"])
            write(p, apply_mutation(pristine[p], m["find"], m["replace"])[0])
        clear_suite_xml([m["test_class"] for m in valid], root=root)
        rc, out = gradle_cmd_tests([m["test_class"] for m in valid],
                                   root=root, jvmargs=jvmargs)

        if classify(rc, out) == "compile-error":
            return {}, skipped, valid  # whole batch unusable -> serial retry

        fallback, saw_fail, saw_pass = [], False, False
        for m in valid:
            st = read_suite_result(m["test_class"], root=root)
            if st == "fail":
                verdicts[id(m)] = "KILLED"
                saw_fail = True
            elif st == "pass":
                verdicts[id(m)] = "SURVIVED"
                saw_pass = True
            elif st == "skipped":
                verdicts[id(m)] = "INVALID(skipped)"
            else:  # missing
                fallback.append(m)
        # Every class missing at once means the run produced nothing usable.
        if not saw_fail and not saw_pass and not verdicts:
            return {}, skipped, valid
        return verdicts, skipped, fallback
    finally:
        for p, text in pristine.items():
            write(p, text)
        for p in touched:
            # byte-identical restore check; a mismatch means the harness is
            # broken, and the caller turns that into exit code 2.
            if p in pristine and read(p) != pristine[p]:
                raise RuntimeError(f"source not restored: {p}")
        for p in touched:
            if not os.path.isfile(p):
                raise RuntimeError(f"source vanished: {p}")


def run_selfcheck():
    """Positive controls for the harness itself. No Gradle, ~instant.

    This is the answer to "who tests the mutation tester?" — we do NOT recurse
    (the harness rests on the compiler and process exit codes, which is where
    the infinite regress terminates). Instead we pin the two pure functions we
    wrote that decide verdicts: classify() (per-invocation status) and
    classify_suite() (per-class status under batching).

    classify cases are (name, returncode, output, expected). Cases 1 and 3 are
    adversarial: a real test failure whose output contains the substring "e: "
    and the word "compile", which naive substring matching would misclassify.

    classify_suite cases are (name, xml_head, expected): the smallest XML that
    exercises each branch (fail / pass / skipped / missing / malformed).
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
    suite_cases = [
        ("XML: 1 个失败 -> fail",
         '<testsuite name="X" tests="5" skipped="0" failures="1" errors="0">',
         "fail"),
        ("XML: 全通过 -> pass",
         '<testsuite name="X" tests="5" skipped="0" failures="0" errors="0">',
         "pass"),
        ("XML: 有 error 也算失败 -> fail",
         '<testsuite name="X" tests="3" skipped="0" failures="0" errors="1">',
         "fail"),
        ("XML: 全跳过 ≠ 真验证 -> skipped",
         '<testsuite name="X" tests="2" skipped="2" failures="0" errors="0">',
         "skipped"),
        ("XML: tests=0 视为没跑 -> missing",
         '<testsuite name="X" tests="0" skipped="0" failures="0" errors="0">',
         "missing"),
        ("XML: 空串（编译错没产报告）-> missing", "", "missing"),
        ("XML: 畸形无 testsuite -> missing", "not xml at all", "missing"),
    ]
    failures = 0
    total = 0
    for name, rc, out, expected in cases:
        total += 1
        got = classify(rc, out)
        ok = got == expected
        if not ok:
            failures += 1
        print(f"  [{'PASS' if ok else 'FAIL'}] {name}  -> {got!r}"
              + ("" if ok else f" (expected {expected!r})"))
    for name, xml, expected in suite_cases:
        total += 1
        got = classify_suite(xml)
        ok = got == expected
        if not ok:
            failures += 1
        print(f"  [{'PASS' if ok else 'FAIL'}] {name}  -> {got!r}"
              + ("" if ok else f" (expected {expected!r})"))
    if failures:
        print(f"[selfcheck] {failures}/{total} failed")
        return 2
    print(f"[selfcheck] {total}/{total} passed")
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


def collect_mutants(keys, limit=0):
    """Flatten the selected targets into a list of self-describing mutants."""
    out = []
    for key in keys:
        t = TARGETS[key]
        for idx, (find, replace, why) in enumerate(t["mutations"], 1):
            out.append({"target": key, "idx": idx, "source": t["source"],
                        "test_class": t["test_class"], "find": find,
                        "replace": replace, "why": why})
    return out[:limit] if limit else out


def run_baseline(keys):
    """One pristine test run for every class the selected targets touch.

    Was once per target (28 runs); the source tree is identical for all of
    them, so one run proves the same thing. Returns True iff every touched
    class passes, else prints the offenders and returns False (caller aborts).
    """
    classes = sorted({test_class_name(TARGETS[k]["test_class"]) for k in keys})
    print(f"[baseline] {len(classes)} class(es) ... ", end="", flush=True)
    rc, out = gradle_cmd_tests(classes)
    if classify(rc, out) == "compile-error":
        print("COMPILE-ERROR")
        print("[ERR] baseline does not compile; abort.")
        return False
    bad = [c for c in classes if read_suite_result(c) != "pass"]
    if bad:
        print("FAIL")
        print("[ERR] baseline classes not passing: " + ", ".join(bad))
        return False
    print("PASS")
    return True


def run_one_serial(m):
    """Run a single mutant in its own Gradle call. Returns (status, seconds)."""
    p = os.path.join(REPO_ROOT, m["source"])
    original = read(p)
    t0 = time.time()
    try:
        write(p, apply_mutation(original, m["find"], m["replace"])[0])
        status, _ = run_tests(m["test_class"])
        verdict = {"pass": "SURVIVED", "fail": "KILLED"}.get(
            status, "INVALID(compile-error)")
    finally:
        write(p, original)
    return verdict, round(time.time() - t0, 1)


def run_all_serial(mutants):
    """One Gradle run per mutant (the old mechanism; fallback + --serial)."""
    results = []
    for m in mutants:
        _, n = apply_mutation(read(os.path.join(REPO_ROOT, m["source"])),
                              m["find"], m["replace"])
        secs = None
        if n == 0:
            status = "pattern-not-found"
        elif n > 1:
            status = "REJECTED"
        else:
            status, secs = run_one_serial(m)
        print(f"  [{m['target']}#{m['idx']}] {status:<22} {m['why'][:44]}")
        r = dict(m); r["status"] = status
        if secs is not None:
            r["seconds"] = secs
        results.append(r)
    return results


def run_all_batched(mutants):
    """Assign mutants to no-conflict batches, one Gradle run per batch."""
    dep = build_dep_map()
    batches = build_batches(mutants, dep)
    print(f"[batch] {len(mutants)} mutant(s) -> {len(batches)} gradle run(s)")
    status = {}
    fallback = []
    for bi, b in enumerate(batches, 1):
        verdicts, skipped, fb = run_batch(b)
        status.update(verdicts)
        status.update(skipped)
        fallback += fb
        k = sum(1 for v in verdicts.values() if v == "KILLED")
        s = sum(1 for v in verdicts.values() if v == "SURVIVED")
        print(f"  batch {bi}/{len(batches)}: {len(b)} mutant(s)  "
              f"killed={k} survived={s} fallback={len(fb)} skipped={len(skipped)}")
    for m in fallback:
        print(f"  [fallback] {m['target']}#{m['idx']} -> serial retry")
        status[id(m)] = run_one_serial(m)[0]
    results = []
    for m in mutants:
        r = dict(m)
        r["status"] = status.get(id(m), "INVALID(unknown)")
        results.append(r)
    return results


# ---------------------------------------------------------------------------
# Parallel pool: run independent batches concurrently in isolated git worktrees.
#
# Why a pool and not just more Gradle parallelism: the dominant cost per batch
# is a fixed Gradle tax — KSP annotation processing + Kotlin increment compile +
# a fresh test JVM loading the Robolectric framework — roughly 15s no matter how
# few mutants a batch holds. Twelve *safe* batches (the colouring lower bound is
# forced by same-source / same-class / cross-talk constraints) therefore cost
# ~180s serially even on a warm daemon. The only way down is to overlap batches.
#
# Key design points:
#  - Each worker gets its OWN git worktree, so two workers never mutate the same
#    file at once (the whole reason batching is safe in-place cannot hold across
#    concurrent runs of one tree).
#  - Each worker gets a DISTINCT org.gradle.jvmargs marker. Gradle reuses a
#    single daemon per JVM-args signature; identical args would funnel every
#    worker onto one daemon and serialize them. Distinct markers → distinct
#    daemons → real overlap.
#  - Worktrees PERSIST across runs (under .mutation_worktrees/, git-ignored), so
#    after the first cold run the daemons stay warm and the build/test caches are
#    populated: steady-state full runs drop to well under two minutes.
#  - Correctness is unchanged: every worker reuses run_batch(), so the same
#    mutations, the same cross-talk-safe grouping, the same per-class XML
#    verdicts and the same restore-and-verify finally block apply. Worker count
#    only changes WHERE a batch runs, never HOW it is judged.
# ---------------------------------------------------------------------------

WORKTREES_DIR = os.path.join(REPO_ROOT, ".mutation_worktrees")


def _run_git(args, cwd=None):
    return subprocess.run(["git", "-C", cwd or REPO_ROOT, *args],
                          stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                          text=True, encoding="utf-8", errors="replace")


def _sync_worktree_state(wt):
    """Make a worktree's app/ source mirror the main repo's CURRENT working tree.

    Worktrees are checked out from HEAD, so without this they would miss the
    user's uncommitted edits — exactly the code `--changed` is meant to verify.
    We restore the worktree to clean HEAD first (dropping any leftover mutation),
    then copy over every tracked file that differs from HEAD plus every untracked
    source file, byte-for-byte. Only app/ matters for build/test, so we scope the
    copy there to keep it fast and avoid touching the worktree's own .git/metadata.

    Fast path: when the main repo has NO uncommitted changes under app/, the only
    thing that could differ in the worktree is a leftover mutation from an
    interrupted run, so we just `git checkout -- .` (cheap, mtime-stable for
    unchanged files) and skip the byte copies entirely. This keeps repeat runs
    warm: resetting every file every run would otherwise bust the incremental
    compile cache and add ~25s.
    """
    changed = _run_git(["diff", "--name-only", "HEAD", "--", "app"], cwd=REPO_ROOT).stdout or ""
    untracked = _run_git(["ls-files", "--others", "--exclude-standard", "--", "app"],
                         cwd=REPO_ROOT).stdout or ""
    rel_paths = {p for p in (changed + "\n" + untracked).splitlines() if p.strip()}

    if not rel_paths:
        # Fast path: nothing uncommitted to mirror. Only touch the worktree if a
        # previous run left a REAL change (interrupted mutation). The worktree is
        # configured with core.autocrlf=false (see prepare_worktrees), so its LF
        # files match the LF HEAD blobs exactly and `git diff` reports a genuine
        # change — not the CRLF noise that autocrlf=true would produce. Skipping
        # the reset keeps the incremental compile cache warm (~25s saved).
        rc = _run_git(["diff", "--quiet", "--", "app"], cwd=wt).returncode
        if rc != 0:
            _run_git(["checkout", "--", "."], cwd=wt)
            _run_git(["clean", "-fd", "--", "app/src"], cwd=wt)
        return

    # 1) Clean-restore the worktree so a stale mutation cannot leak in.
    _run_git(["checkout", "--", "."], cwd=wt)

    # 2) Mirror the main repo's diverged files into the worktree.
    _run_git(["clean", "-fd", "--", "app/src"], cwd=wt)
    for rel in rel_paths:
        src = os.path.join(REPO_ROOT, rel)
        dst = os.path.join(wt, rel)
        if not os.path.isfile(src):
            # Deleted in the main working tree → drop it in the worktree too.
            if os.path.isfile(dst):
                try:
                    os.unlink(dst)
                except OSError:
                    pass
            continue
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        with io.open(src, "rb") as fsrc:
            data = fsrc.read()
        with io.open(dst, "wb") as fdst:
            fdst.write(data)


def prepare_worktrees(n):
    """Ensure `n` persistent worker worktrees exist, clean, and synced to the
    main repo's current source.

    Returns a list of worktree paths. Reuses existing ones (keeping their warm
    daemons and caches); creates missing ones from HEAD. Every worktree is then
    synced to the main working tree (see _sync_worktree_state) so uncommitted
    edits are honoured and no stale mutation survives. local.properties
    (sdk.dir) is copied because it is git-ignored and machine-specific.
    """
    os.makedirs(WORKTREES_DIR, exist_ok=True)
    paths = []
    for i in range(n):
        wt = os.path.join(WORKTREES_DIR, f"w{i}")
        if not os.path.isdir(os.path.join(wt, "app")):
            _run_git(["worktree", "add", "-f", wt, "HEAD"])
        # Fast-forward the reusable worktree to the main repo's current HEAD so it
        # is not stuck on whatever commit it was first created at. (Mutations are
        # always restored by run_batch's finally, so a hard reset is safe here and
        # drops any stale edit.) We reset to the resolved commit rather than
        # `pull`, which this local-only workflow never uses.
        main_head = (_run_git(["rev-parse", "HEAD"]).stdout or "").strip()
        if main_head:
            _run_git(["reset", "--hard", main_head], cwd=wt)
        # Disable CRLF translation inside the worktree so its LF files match the
        # LF HEAD blobs exactly. With the main repo's core.autocrlf=true, every
        # checked-out file would otherwise look "modified" (LF vs expected CRLF),
        # making `git diff` permanently dirty and forcing a cache-busting reset on
        # every run.
        _run_git(["config", "core.autocrlf", "false"], cwd=wt)
        src = os.path.join(REPO_ROOT, "local.properties")
        dst = os.path.join(wt, "local.properties")
        if os.path.isfile(src) and not os.path.isfile(dst):
            with io.open(src, encoding="utf-8") as f:
                text = f.read()
            with io.open(dst, "w", encoding="utf-8") as f:
                f.write(text)
        _sync_worktree_state(wt)
        paths.append(wt)
    return paths


def remove_worktrees():
    """Drop the pool (for --clean). Best-effort; git worktree prune after."""
    if not os.path.isdir(WORKTREES_DIR):
        return
    for name in os.listdir(WORKTREES_DIR):
        wt = os.path.join(WORKTREES_DIR, name)
        _run_git(["worktree", "remove", "-f", wt])
    _run_git(["worktree", "prune"])
    try:
        os.rmdir(WORKTREES_DIR)
    except OSError:
        pass


def _worker_jvmargs(i):
    """Distinct JVM-args signature per worker → distinct Gradle daemon."""
    return (f"-Xmx3g -XX:MaxMetaspaceSize=768m "
            f"-Dfile.encoding=UTF-8 -Dmut.worker={i}")


def run_all_parallel(mutants, workers):
    """Run no-conflict batches across `workers` persistent worktrees.

    Load balance is by batch COUNT, not mutant count: each batch costs one
    roughly-fixed Gradle tax regardless of how many mutants it carries, so the
    worker wall time is driven by how many batches it gets. Largest batches go
    first (round-robin) to even out the tail.

    Returns the same per-mutant result list as run_all_batched.
    """
    import threading

    dep = build_dep_map()
    batches = build_batches(mutants, dep)
    workers = max(1, min(workers, len(batches)))
    # Round-robin largest-first so every worker gets a comparable NUMBER of batches.
    ordered = sorted(batches, key=lambda b: -len(b))
    buckets = [[] for _ in range(workers)]
    for idx, b in enumerate(ordered):
        buckets[idx % workers].append(b)

    wts = prepare_worktrees(workers)
    print(f"[batch] {len(mutants)} mutant(s) -> {len(batches)} gradle run(s) "
          f"over {workers} worker(s)")

    status, fallback = {}, []
    lock = threading.Lock()

    def work(i):
        wt = wts[i]
        jvm = _worker_jvmargs(i)
        for b in buckets[i]:
            try:
                verdicts, skipped, fb = run_batch(b, root=wt, jvmargs=jvm)
            except RuntimeError as e:
                with lock:
                    print(f"  [w{i}] ERROR {e}")
                continue
            with lock:
                status.update(verdicts)
                status.update(skipped)
                fallback.extend(fb)
                k = sum(1 for v in verdicts.values() if v == "KILLED")
                s = sum(1 for v in verdicts.values() if v == "SURVIVED")
                print(f"  [w{i}] batch {len(b)} mutant(s): killed={k} "
                      f"survived={s} fallback={len(fb)} skipped={len(skipped)}")

    threads = [threading.Thread(target=work, args=(i,)) for i in range(workers)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()

    for m in fallback:
        print(f"  [fallback] {m['target']}#{m['idx']} -> serial retry")
        status[id(m)] = run_one_serial(m)[0]
    results = []
    for m in mutants:
        r = dict(m)
        r["status"] = status.get(id(m), "INVALID(unknown)")
        results.append(r)
    return results


def aggregate(results):
    """Group per-target, print the report, and return flags for the exit code."""
    order, per = [], {}
    for r in results:
        if r["target"] not in per:
            per[r["target"]] = []
            order.append(r["target"])
        per[r["target"]].append(r)

    report = []
    any_survived = any_rejected = any_skipped = any_invalid = False
    for k in order:
        rs = per[k]
        killed = sum(1 for r in rs if r["status"] == "KILLED")
        survived = sum(1 for r in rs if r["status"] == "SURVIVED")
        invalid = sum(1 for r in rs if r["status"].startswith("INVALID"))
        rejected = sum(1 for r in rs if r["status"] == "REJECTED")
        skipped = sum(1 for r in rs if r["status"] == "pattern-not-found")
        any_survived |= survived > 0
        any_rejected |= rejected > 0
        any_skipped |= skipped > 0
        any_invalid |= invalid > 0
        total = killed + survived
        score = (killed / total * 100.0) if total else 0.0
        print(f"=== {k}: killed={killed} survived={survived} invalid={invalid} "
              f"rejected={rejected} skipped={skipped} score={score:.0f}% ===")
        for r in rs:
            flag = "  <== 盲区(存活)" if r["status"] == "SURVIVED" else ""
            print(f"    {r['idx']:>2}  {r['status']:<22} {r['why']}{flag}")
        report.append({"target": k, "score": round(score, 1), "killed": killed,
                       "survived": survived, "invalid": invalid,
                       "rejected": rejected, "skipped": skipped, "mutants": rs})
    return report, any_survived, any_rejected, any_skipped, any_invalid


def run_verify(mutants):
    """Prove batching == serial on the same set, verdict by verdict.

    The safety net for the whole batching idea: if the dep-map guard or the
    XML reading were subtly wrong, a packaged verdict would disagree with the
    one-mutant-per-run verdict. Any disagreement is a harness bug -> exit 2.
    """
    print("[verify] running BATCHED ...")
    b = {(r["target"], r["idx"]): r["status"] for r in run_all_batched(mutants)}
    print("[verify] running SERIAL ...")
    s = {(r["target"], r["idx"]): r["status"] for r in run_all_serial(mutants)}
    mism = [(k, b.get(k), s.get(k)) for k in b if b.get(k) != s.get(k)]
    if mism:
        for k, a, c in mism:
            print(f"[MISMATCH] {k[0]}#{k[1]}: batched={a} serial={c}")
        return 2
    print(f"[verify] OK: {len(b)} mutant(s), batched == serial")
    return 0


def main():
    ap = argparse.ArgumentParser(description="Small mutation tester for this repo")
    ap.add_argument("--target", default="",
                    help="target key, or 'all'. Omitted -> quick path: only "
                         "targets touched by git changes. Full sweep needs an "
                         "explicit --target all.")
    ap.add_argument("--list", action="store_true", help="list targets and exit")
    ap.add_argument("--limit", type=int, default=0, help="max mutants to run")
    ap.add_argument("--json", default="", help="write JSON report to this path")
    ap.add_argument("--selfcheck", action="store_true",
                    help="run harness self-checks (no Gradle) and exit")
    ap.add_argument("--changed", action="store_true",
                    help="explicit synonym for the quick path (targets touched "
                         "by git changes). Same as omitting --target.")
    ap.add_argument("--base-ref", default="HEAD",
                    help="git ref to diff against for --changed (default HEAD)")
    ap.add_argument("--serial", action="store_true",
                    help="one Gradle run per mutant (old mechanism; also the "
                         "automatic fallback when a batch cannot compile)")
    ap.add_argument("--verify-batching", action="store_true",
                    help="run batched AND serial, assert equal verdicts, exit 2 "
                         "on mismatch")
    ap.add_argument("--workers", type=int, default=0,
                    help="run batches in N parallel git worktrees. Default 0 = "
                         "auto: min(3, cpu//6), which is ~3 on a 16-20 core box "
                         "and empirically the sweet spot for 16GB RAM. Pass 1 to "
                         "disable parallelism (old in-place batching). Worktrees "
                         "persist under .mutation_worktrees/ so repeat runs stay "
                         "warm (cold first run ~130s, then ~90s).")
    ap.add_argument("--clean", action="store_true",
                    help="drop the persistent .mutation_worktrees/ pool once this "
                         "run is finished (cleaning used to return before the run, "
                         "so a --json path was never written)")
    args = ap.parse_args()

    if args.workers <= 0:
        cpu = os.cpu_count() or 4
        args.workers = max(1, min(3, cpu // 6))

    if args.selfcheck:
        return run_selfcheck()

    if args.list:
        for k, v in TARGETS.items():
            print(f"{k}: {v['description']}")
            print(f"    source: {v['source']}")
            print(f"    test:   {v['test_class']}")
            print(f"    mutants:{len(v['mutations'])}")
        return 0

    # ---- pick targets -------------------------------------------------------
    # Default is the quick path: only targets touched by git changes. A full
    # sweep requires an explicit `--target all`; a single key is also explicit.
    # (`--changed` is a synonym for the quick path, kept for muscle memory.)
    quick = args.changed or args.target == ""
    full = args.target == "all"
    if quick:
        paths = changed_files(args.base_ref)
        keys, harness_changed = targets_touched_by(paths)
        if not keys:
            print(f"[noop] quick: {len(paths)} changed file(s) since "
                  f"{args.base_ref} touched no mutation-backed target -- "
                  f"nothing inspected (0 of {len(TARGETS)} targets)")
            return 0
        print(f"[mode] quick: {len(keys)} of {len(TARGETS)} target(s) touched "
              f"since {args.base_ref}")
        print(f"[changed] {len(keys)} target(s): {', '.join(keys)}")
        if harness_changed:
            print("[warn] scripts/mutation_test.py itself changed -> mutation "
                  "strings may be stale; run --target all to be sure")
    else:
        keys = list(TARGETS.keys()) if full else [args.target]
        for k in keys:
            if k not in TARGETS:
                print(f"[ERR] unknown target: {k}")
                return 2
        if full:
            print(f"[mode] full: all {len(keys)} target(s)")
        else:
            print(f"[mode] single: {args.target}")

    for k in keys:
        src = os.path.join(REPO_ROOT, TARGETS[k]["source"])
        if not os.path.isfile(src):
            print(f"[ERR] source not found: {src}")
            return 2

    mutants = collect_mutants(keys, args.limit)
    if not mutants:
        print("[noop] no mutants selected")
        return 0

    # ---- one baseline for the whole selection -------------------------------
    # Validated against the main repo's pristine source; worktrees are checked
    # out from HEAD, so a green baseline here proves the same classes pass in
    # every worker before any mutation is injected.
    if not run_baseline(keys):
        return 2

    # ---- run ----------------------------------------------------------------
    try:
        if args.verify_batching:
            return run_verify(mutants)
        if args.serial:
            results = run_all_serial(mutants)
        elif args.workers > 1:
            results = run_all_parallel(mutants, args.workers)
        else:
            results = run_all_batched(mutants)
    except RuntimeError as e:
        # Idempotency failure: the harness did not restore a source file.
        print(f"[ERR] {e}")
        return 2

    report, any_survived, any_rejected, any_skipped, any_invalid = aggregate(results)

    if args.json:
        with io.open(args.json, "w", encoding="utf-8") as f:
            json.dump(report, f, ensure_ascii=False, indent=2)
        print(f"[report] {args.json}")

    ret = 1 if (any_survived or any_rejected) else 0
    # In quick mode a SKIP/INVALID is a real signal: the mutation string
    # likely no longer matches the code you just edited. Don't let it pass.
    if quick and (any_skipped or any_invalid):
        ret = 1
    if quick:
        print(f"[mode] quick: covered {len(keys)} of {len(TARGETS)} target(s); "
              f"the remaining {len(TARGETS) - len(keys)} were not inspected "
              f"in this run")
    if args.clean:
        # Drop the persistent pool only now, with the report already on disk.
        remove_worktrees()
        print("[clean] removed .mutation_worktrees/")
    return ret


if __name__ == "__main__":
    sys.exit(main())
