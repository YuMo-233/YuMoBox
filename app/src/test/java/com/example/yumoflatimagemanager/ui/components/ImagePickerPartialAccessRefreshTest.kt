package com.example.yumoflatimagemanager.ui.components

import android.Manifest
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 守住「回到前台重读部分授权态」这条次级路径（B3）。
 *
 * 背景：主题态是结构化相等的 mutableStateOf，主题没变时 ON_RESUME 里赋同值不会触发重组；
 * 扫描键 loadKey 又在 ImagePickerScreen 内部，只重组下层、不会重跑父 lambda。
 * 所以授权态必须自己持有 state，并在 ON_RESUME 里主动重读，否则用户在本页点「管理」
 * 去系统设置改完授权、返回后 banner 会停在旧态。
 *
 * 本用例走**生命周期 PAUSED→RESUMED**（不是 recreate，recreate 会走 onCreate 拿到新值，
 * 覆盖不到 ON_RESUME 这条路径）。
 *
 * 反例：删掉 ON_RESUME 里的 partialAccessState 重读 → 第二步 banner 仍是旧的 → 红。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImagePickerPartialAccessRefreshTest {

    @get:Rule
    val compose = createAndroidComposeRule<ImagePickerActivity>()

    private val app get() = RuntimeEnvironment.getApplication()

    /** banner 是否在语义树中（banner 只在 partialAccess && !isLoading 时渲染）。 */
    private fun bannerShown(): Boolean =
        compose.onAllNodes(hasText("仅可访问你选择的照片")).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `返前台后授权态变化会刷新提示条`() {
        // 说明：Rule 已在测试体之前把 Activity 拉到 RESUMED，其 onCreate 读到的授权态是 false。
        // 所以这里必须先改权限、再走一次 PAUSED→RESUMED，才能触发 ON_RESUME 里的重读——
        // 这正是本用例要覆盖的路径（若走 recreate，会从 onCreate 拿新值，覆盖不到 ON_RESUME）。

        // 第一步：只有 VISUAL_USER_SELECTED → 部分授权
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

        // 回前台后应重读到「部分授权」→ banner 出现（还需等扫描结束 isLoading=false）
        compose.waitUntil(30_000) { bannerShown() }

        // 第二步：用户在系统设置里改成「全部允许」——撤部分授权位、授予全量，
        // 再走一次 PAUSED→RESUMED 模拟从系统设置页返回（不重建 Activity）
        shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

        // 回到前台后应重读到「全量授权」→ banner 消失
        // 反例：删掉 ON_RESUME 里的 partialAccessState 重读，这里会超时（banner 一直是旧的）
        compose.waitUntil(30_000) { !bannerShown() }
        assertThat(bannerShown()).isFalse()
    }
}
