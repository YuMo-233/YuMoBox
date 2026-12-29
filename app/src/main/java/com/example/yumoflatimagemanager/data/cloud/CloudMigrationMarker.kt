package com.example.yumoflatimagemanager.data.cloud

/**
 * 一次性旧档迁移标记（`config/cloud_migration.json`）。
 * version >= [CloudFoundationMigrator.MARKER_VERSION] 视为迁移完成；标记可被清除后重跑（迁移本身幂等）。
 */
data class CloudMigrationMarker(
    var version: Int = 0,
    var completedAt: Long = 0
)
