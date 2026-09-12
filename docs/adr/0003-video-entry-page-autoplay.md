# 0003: 视频仅"入场页"自动播放

**Status: accepted**

查看器（`PhotoViewerActivity`）里视频页此前"成为当前页即自动播放"（`onBindViewHolder` 按 `adapterPosition == currentItem` 设 `playWhenReady`，`pauseAllVideosExcept` 对当前页硬编码 `playWhenReady = true`），导致从相册点进查看器后左右滑动到任意视频也自动出声。

决定：视频自动播放仅限**入场页**（直接点进查看器时所在的位置），且**严格一次**：
- 适配器记录 `entryPageIndex`（= Intent 传入的初始位置）与 `hasLeftEntryPage` 标志；
- 一旦 `onPageSelected` 离开入场页，`hasLeftEntryPage = true`，此后任何视频页（**含滑回入场页**）都不再自动播放；
- 滑动到达的视频停在首帧，用户可手动点 ExoPlayer 控制器播放。

关键取舍：
- **strictly-once 而非"仅入场页"**：若只锁 `entryPageIndex`，滑走再滑回会把入场页视频重新 bind 并再次自动播放（viewpager offscreen 回收重绑），违背"其他情况一律不自动播放"。
- **滑动手势起点无状态**：滑动过程中 `SCROLL_STATE_DRAGGING` 仍全量暂停，`IDLE` 时按 `shouldAutoPlay(position)` 决定是否恢复——只有从未离开过入场页时才恢复。
- 视频容器可见性（`setVideoContainerVisible`）与自动播放解耦：滑动到的视频页容器照常显示（底部可看到画面/控制器），只是不自动出声。

同级决策（同 commit `381113d`）：
- 全屏（横屏）隐藏底部 `image_counter`，"1/8"计数在退出全屏（含滑走强退 `exitFullscreenSilent`、释放 `releasePlayer`）时恢复。
- 全屏右上 1/3 屏垂直滑动调 `STREAM_MUSIC` 音量，跟手实时生效，中央音量浮层跟随显示。
- 全屏水平滑动 seek 改为**跟手实时跳转**（拖动中连续 `seekTo`，ExoPlayer 底部控制器进度条随之实时变化），不再弹独立的 seek 浮层迷你进度条；左上角取消区保留，松手回跳拖动起始位置。