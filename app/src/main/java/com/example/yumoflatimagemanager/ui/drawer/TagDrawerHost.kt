package com.example.yumoflatimagemanager.ui.drawer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.yumoflatimagemanager.MainViewModel
import androidx.compose.ui.platform.LocalDensity

@Composable
fun TagDrawerHost(
    viewModel: MainViewModel,
    drawerController: DrawerController,
    isOpen: Boolean,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    showSubTagAlbumButton: Boolean = true,
    showFab: Boolean = true,
    content: @Composable () -> Unit
) {
    // 用 ViewTreeObserver 监听键盘高度（覆盖层也能感知）
    val keyboardHeightState = rememberKeyboardHeight()
    val imeBottomDp = with(LocalDensity.current) { keyboardHeightState.value.toDp() }

    BackHandler(enabled = isOpen) {
        onClose()
    }

    Box(modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.navigationBarsPadding()) {
            content()
        }

        if (showFab) {
            FloatingActionButton(
                onClick = onOpen,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(16.dp),
                shape = RoundedCornerShape(12.dp),
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                contentColor = MaterialTheme.colorScheme.onSurface
            ) {
                Icon(
                    imageVector = Icons.Default.Menu,
                    contentDescription = "标签抽屉",
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = isOpen,
            enter = fadeIn(animationSpec = tween(200)),
            exit = fadeOut(animationSpec = tween(200))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.3f))
                    .clickable(onClick = onClose)
                    .zIndex(9f)
            )
        }

        TagManagerDrawer(
            viewModel = viewModel,
            drawerController = drawerController,
            isOpen = isOpen,
            onClose = onClose,
            showSubTagAlbumButton = showSubTagAlbumButton,
            showScrim = false,
            imeBottomDp = imeBottomDp,
            modifier = Modifier.zIndex(10f)
        )
    }
}
