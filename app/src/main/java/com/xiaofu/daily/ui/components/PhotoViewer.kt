package com.xiaofu.daily.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Build
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.xiaofu.daily.R
import com.xiaofu.daily.data.MotionPhotoInfo
import com.xiaofu.daily.ui.theme.LocalAppDarkTheme
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 全屏预览的一张图片：文件 + 该图对应的提示（分类/时间等） */
data class ViewerPhoto(val file: File, val hint: String? = null)

data class PhotoViewerRequest(
    val photos: List<ViewerPhoto>,
    val initialIndex: Int,
    val onOpenRecord: ((Int) -> Unit)? = null,
    val onClosed: (() -> Unit)? = null,
)

/**
 * 应用内全屏预览控制器：覆盖层挂在 XiaoFuApp 根节点，和 App 共用同一个 Window，
 * 内容能真正铺到状态栏下面，避免 Dialog 独立窗口带来的色带与图标不生效。
 */
class PhotoViewerHost {
    var request by mutableStateOf<PhotoViewerRequest?>(null)
        private set

    fun show(
        photos: List<ViewerPhoto>,
        initialIndex: Int,
        onOpenRecord: ((Int) -> Unit)? = null,
        onClosed: (() -> Unit)? = null,
    ) {
        if (photos.isEmpty()) return
        request = PhotoViewerRequest(
            photos = photos,
            initialIndex = initialIndex.coerceIn(0, photos.lastIndex),
            onOpenRecord = onOpenRecord,
            onClosed = onClosed,
        )
    }

    fun dismiss() {
        request = null
    }
}

val LocalPhotoViewerHost = staticCompositionLocalOf<PhotoViewerHost?> { null }

/**
 * 全屏图片预览覆盖层：
 * - 铺满整屏（含状态栏区域），状态栏保持显示、图标临时切浅色，关闭后恢复
 * - 实况照片自动播放一遍，支持点按/长按重播，默认有声并带声音开关；播放中支持双指缩放、双击放大与拖动，并按当前缩放状态重播；仅切页或退后台停播
 * - 左右滑动切换；1× 时不抢手势，放大后由图片拖动并禁用 Pager
 * - 双指 1×–5× 缩放、双击 2.5× / 还原；顶部控制栏与序号，底部记录提示
 */
@Composable
fun PhotoViewerHostOverlay(modifier: Modifier = Modifier) {
    val host = LocalPhotoViewerHost.current ?: return
    val request = host.request ?: return
    val photos = request.photos

    fun close() {
        val callback = request.onClosed
        host.dismiss()
        callback?.invoke()
    }

    BackHandler { close() }
    ViewerSystemBars()

    val pagerState = rememberPagerState(initialPage = request.initialIndex) { photos.size }
    var zoomed by remember { mutableStateOf(false) }
    // 默认开声音，同一预览会话内切换图片保留声音开关状态
    var muted by remember { mutableStateOf(false) }
    var replayTrigger by remember { mutableIntStateOf(0) }
    var stopTrigger by remember { mutableIntStateOf(0) }
    var playingPath by remember { mutableStateOf<String?>(null) }

    val currentPhoto = photos[pagerState.currentPage.coerceIn(0, photos.lastIndex)]
    val currentIsMotion by produceState(initialValue = false, currentPhoto.file.path) {
        value = withContext(Dispatchers.IO) { MotionPhotoCache.isMotionPhoto(currentPhoto.file) }
    }
    val currentPlaying = playingPath == currentPhoto.file.path

    LaunchedEffect(pagerState.currentPage) {
        zoomed = false
    }

    // 应用切到后台时立刻停播，避免退出页面后继续出声
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                stopTrigger++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val scrim = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0.35f else 0.62f
    Box(modifier.fillMaxSize().background(Color.Black.copy(alpha = scrim))) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            userScrollEnabled = !zoomed,
        ) { page ->
            val isCurrent = page == pagerState.currentPage
            val pageFile = photos[page].file
            ZoomablePhoto(
                file = pageFile,
                isCurrentPage = isCurrent,
                muted = muted,
                replayTrigger = if (isCurrent) replayTrigger else 0,
                stopTrigger = if (isCurrent) stopTrigger else 0,
                onPlayingChanged = { playing ->
                    playingPath = when {
                        playing -> pageFile.path
                        playingPath == pageFile.path -> null
                        else -> playingPath
                    }
                },
                onZoomChanged = { value ->
                    if (page == pagerState.currentPage) zoomed = value
                },
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .displayCutoutPadding()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { close() }) {
                Icon(
                    painterResource(R.drawable.ic_ms_close),
                    contentDescription = "关闭预览",
                    tint = Color.White,
                )
            }
            if (currentIsMotion) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val pillBg = if (currentPlaying) Color.White else Color.Black.copy(alpha = 0.45f)
                    val pillFg = if (currentPlaying) Color(0xFF141414) else Color.White
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(pillBg)
                            .clickable {
                                if (currentPlaying) stopTrigger++ else replayTrigger++
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_ms_motion_photo),
                            contentDescription = if (currentPlaying) "停止实况" else "重播实况",
                            tint = pillFg,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            "实况",
                            style = MaterialTheme.typography.labelMedium,
                            color = pillFg,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f))
                            .clickable { muted = !muted },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painterResource(if (muted) R.drawable.ic_ms_volume_off else R.drawable.ic_ms_volume_up),
                            contentDescription = if (muted) "开启声音" else "静音",
                            tint = Color.White,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            if (request.onOpenRecord != null) {
                TextButton(
                    onClick = {
                        val index = pagerState.currentPage
                        host.dismiss()
                        request.onOpenRecord.invoke(index)
                    },
                ) {
                    Text("记录详情", color = Color.White)
                }
            }
            Text(
                "${pagerState.currentPage + 1} / ${photos.size}",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }

        val current = photos[pagerState.currentPage.coerceIn(0, photos.lastIndex)]
        val hint = current.hint?.takeIf { it.isNotBlank() }
        if (hint != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)),
                        ),
                    )
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 16.dp),
            ) {
                Text(
                    hint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                )
            }
        }
    }
}

/** 预览期间把状态栏/导航栏图标切成浅色，退出时按当前主题恢复 */
@Composable
private fun ViewerSystemBars() {
    val view = LocalView.current
    val activity = remember(view) { view.context.findActivity() } ?: return
    val dark = LocalAppDarkTheme.current
    DisposableEffect(activity) {
        val controller = WindowCompat.getInsetsController(activity.window, view)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        onDispose {
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }
}

@Composable
private fun ZoomablePhoto(
    file: File,
    isCurrentPage: Boolean,
    muted: Boolean,
    replayTrigger: Int,
    stopTrigger: Int,
    onPlayingChanged: (Boolean) -> Unit,
    onZoomChanged: (Boolean) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var failed by remember(file.path) { mutableStateOf(false) }
    val bitmap by produceState<ImageBitmap?>(initialValue = null, file.path) {
        val loaded = withContext(Dispatchers.IO) { decodePhotoBitmap(file, maxSide = 2048) }
        failed = loaded == null
        value = loaded
    }
    val motionInfo by produceState<MotionPhotoInfo?>(initialValue = null, file.path) {
        value = withContext(Dispatchers.IO) { MotionPhotoCache.inspect(file) }
    }
    val videoAspect by produceState<Float?>(initialValue = null, file.path, motionInfo) {
        val meta = motionInfo ?: return@produceState
        value = withContext(Dispatchers.IO) { readMotionAspectRatio(file, meta) }
    }

    var scale by remember(file.path) { mutableFloatStateOf(1f) }
    var offset by remember(file.path) { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    var playing by remember(file.path) { mutableStateOf(false) }
    var playSession by remember(file.path) { mutableIntStateOf(0) }
    var lastHandledReplay by remember(file.path) { mutableIntStateOf(replayTrigger) }
    var lastHandledStop by remember(file.path) { mutableIntStateOf(stopTrigger) }

    val zoomed = scale > 1.01f

    LaunchedEffect(scale) { onZoomChanged(zoomed) }
    LaunchedEffect(isCurrentPage, playing) {
        onPlayingChanged(isCurrentPage && playing)
    }
    DisposableEffect(file.path) {
        onDispose { onPlayingChanged(false) }
    }

    // 切入当前页且检测到实况数据时，自动播放一遍；仅滑离该页时停播（不因缩放打断）
    LaunchedEffect(isCurrentPage, motionInfo) {
        if (isCurrentPage && motionInfo != null) {
            playSession++
            playing = true
        } else {
            playing = false
        }
    }

    // 响应顶栏实况胶囊重播指令：保持当前缩放与平移状态原地重播
    LaunchedEffect(replayTrigger) {
        if (isCurrentPage && replayTrigger != lastHandledReplay) {
            lastHandledReplay = replayTrigger
            if (motionInfo != null) {
                playSession++
                playing = true
            }
        }
    }

    // 响应顶栏停止或切后台停播指令
    LaunchedEffect(stopTrigger) {
        if (stopTrigger != lastHandledStop) {
            lastHandledStop = stopTrigger
            playing = false
        }
    }

    // 按 Fit 后的实际显示区域限制平移，避免把图片拖出黑边
    fun clamp(o: Offset, s: Float): Offset {
        val w = bitmap?.width ?: 0
        val h = bitmap?.height ?: 0
        if (w <= 0 || h <= 0 || boxSize.width <= 0 || boxSize.height <= 0) return o
        val fit = minOf(boxSize.width.toFloat() / w, boxSize.height.toFloat() / h)
        val maxX = ((w * fit * s - boxSize.width) / 2f).coerceAtLeast(0f)
        val maxY = ((h * fit * s - boxSize.height) / 2f).coerceAtLeast(0f)
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .clipToBounds()
            .pointerInput(file.path, motionInfo) {
                detectTapGestures(
                    onTap = {
                        if (motionInfo != null) {
                            playSession++
                            playing = true
                        }
                    },
                    onLongPress = {
                        if (motionInfo != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            playSession++
                            playing = true
                        }
                    },
                    onDoubleTap = { position ->
                        if (scale > 1.01f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            val target = 2.5f
                            val center = Offset(boxSize.width / 2f, boxSize.height / 2f)
                            scale = target
                            offset = clamp((position - center) * (1f - target), target)
                        }
                    },
                )
            }
            .pointerInput(file.path) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        val multi = pressed > 1
                        val canManipulate = (multi && zoom != 1f) || scale > 1.01f
                        if (canManipulate && boxSize.width > 0 && boxSize.height > 0) {
                            val old = scale
                            val next = (old * zoom).coerceIn(1f, 5f)
                            val centroid = event.calculateCentroid(useCurrent = false)
                            val center = Offset(boxSize.width / 2f, boxSize.height / 2f)
                            val focus = if (centroid != Offset.Unspecified) centroid - center else Offset.Zero
                            val newOffset = (offset + pan) + focus * (1f - next / old)
                            scale = next
                            offset = clamp(newOffset, next)
                            event.changes.forEach { change ->
                                if (change.positionChanged()) change.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        val meta = motionInfo
        // 静态底图与实况视频层共享同一 graphicsLayer 变换矩阵，确保缩放、拖动与放大状态重播严丝合缝
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y,
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                loaded != null -> Image(
                    loaded,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )

                failed -> Text(
                    "图片无法加载",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.8f),
                )

                else -> CircularProgressIndicator(color = Color.White)
            }

            if (playing && meta != null && isCurrentPage && boxSize.width > 0 && boxSize.height > 0) {
                val aspect = videoAspect
                    ?: loaded?.takeIf { it.height > 0 }?.let { it.width.toFloat() / it.height.toFloat() }
                    ?: (boxSize.width.toFloat() / boxSize.height.toFloat())
                val containerAspect = boxSize.width.toFloat() / boxSize.height.toFloat()
                val (fitW, fitH) = if (aspect > containerAspect) {
                    boxSize.width to (boxSize.width / aspect).roundToInt().coerceAtLeast(1)
                } else {
                    (boxSize.height * aspect).roundToInt().coerceAtLeast(1) to boxSize.height
                }
                val density = LocalDensity.current
                key(file.path, playSession) {
                    MotionVideoPlayer(
                        file = file,
                        meta = meta,
                        muted = muted,
                        modifier = Modifier.size(
                            width = with(density) { fitW.toDp() },
                            height = with(density) { fitH.toDp() },
                        ),
                        onFinished = { playing = false },
                    )
                }
            }
        }
    }
}

/**
 * 原生 MediaPlayer + TextureView 实况播放器：
 * - 优先使用 FileDescriptor + offset 原地零拷贝播放，失败时自动提取尾部 MP4 到缓存兜底重试
 * - 首帧渲染（MEDIA_INFO_VIDEO_RENDERING_START）前透明，完全消除黑屏闪烁
 */
@Composable
private fun MotionVideoPlayer(
    file: File,
    meta: MotionPhotoInfo,
    muted: Boolean,
    modifier: Modifier = Modifier,
    onFinished: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestMuted by rememberUpdatedState(muted)
    val latestOnFinished by rememberUpdatedState(onFinished)

    var firstFrameReady by remember { mutableStateOf(false) }
    var activePlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var activeSurface by remember { mutableStateOf<Surface?>(null) }
    var fallbackTempFile by remember { mutableStateOf<File?>(null) }
    var disposed by remember { mutableStateOf(false) }

    LaunchedEffect(muted, activePlayer) {
        val vol = if (muted) 0f else 1f
        runCatching { activePlayer?.setVolume(vol, vol) }
    }

    fun releaseResources() {
        val player = activePlayer
        activePlayer = null
        runCatching {
            player?.setOnPreparedListener(null)
            player?.setOnCompletionListener(null)
            player?.setOnErrorListener(null)
            player?.setOnInfoListener(null)
            if (player?.isPlaying == true) player.stop()
            player?.release()
        }
        val surface = activeSurface
        activeSurface = null
        runCatching { surface?.release() }
        val tmp = fallbackTempFile
        fallbackTempFile = null
        tmp?.delete()
    }

    fun startWithSurface(surface: Surface, useTempFallback: Boolean) {
        if (disposed) return
        scope.launch {
            val tempFile = if (useTempFallback) {
                withContext(Dispatchers.IO) { extractTempMp4(context, file, meta) }
            } else {
                null
            }
            if (disposed) {
                tempFile?.delete()
                return@launch
            }
            if (useTempFallback && tempFile == null) {
                latestOnFinished()
                return@launch
            }
            fallbackTempFile?.delete()
            fallbackTempFile = tempFile

            val mp = MediaPlayer()
            activePlayer = mp
            val prepared = runCatching {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                mp.setSurface(surface)
                if (tempFile != null) {
                    mp.setDataSource(tempFile.path)
                } else {
                    FileInputStream(file).use { fis ->
                        mp.setDataSource(fis.fd, meta.videoOffset, meta.videoLength)
                    }
                }
                mp.setOnInfoListener { _, what, _ ->
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                        firstFrameReady = true
                    }
                    false
                }
                mp.setOnPreparedListener { player ->
                    if (disposed || activePlayer !== player) return@setOnPreparedListener
                    val vol = if (latestMuted) 0f else 1f
                    runCatching {
                        player.setVolume(vol, vol)
                        player.start()
                    }.onFailure { latestOnFinished() }
                }
                mp.setOnCompletionListener {
                    if (!disposed) latestOnFinished()
                }
                mp.setOnErrorListener { failedPlayer, _, _ ->
                    if (disposed || activePlayer !== failedPlayer) return@setOnErrorListener true
                    runCatching { failedPlayer.release() }
                    activePlayer = null
                    if (!useTempFallback && activeSurface != null) {
                        startWithSurface(activeSurface!!, useTempFallback = true)
                    } else {
                        latestOnFinished()
                    }
                    true
                }
                mp.prepareAsync()
                true
            }.getOrDefault(false)

            if (!prepared) {
                runCatching { mp.release() }
                if (activePlayer === mp) activePlayer = null
                if (!useTempFallback && activeSurface != null && !disposed) {
                    startWithSurface(activeSurface!!, useTempFallback = true)
                } else if (!disposed) {
                    latestOnFinished()
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            disposed = true
            releaseResources()
        }
    }

    AndroidView(
        modifier = modifier.graphicsLayer { alpha = if (firstFrameReady) 1f else 0f },
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = false
                isClickable = false
                isFocusable = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        if (disposed) return
                        val surface = Surface(st)
                        activeSurface = surface
                        startWithSurface(surface, useTempFallback = false)
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        disposed = true
                        releaseResources()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                        if (!firstFrameReady && runCatching { activePlayer?.isPlaying == true }.getOrDefault(false)) {
                            firstFrameReady = true
                        }
                    }
                }
            }
        },
    )
}

/** 读取实况内嵌视频的显示宽高比（自动按旋转角度对调宽高） */
private fun readMotionAspectRatio(file: File, meta: MotionPhotoInfo): Float? = runCatching {
    val retriever = MediaMetadataRetriever()
    try {
        FileInputStream(file).use { fis ->
            retriever.setDataSource(fis.fd, meta.videoOffset, meta.videoLength)
        }
        val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return@runCatching null
        val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return@runCatching null
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (w <= 0 || h <= 0) return@runCatching null
        val displayW = if (rotation % 180 != 0) h else w
        val displayH = if (rotation % 180 != 0) w else h
        displayW.toFloat() / displayH.toFloat()
    } finally {
        runCatching { retriever.release() }
    }
}.getOrNull()

/** 兜底方案：将实况图尾部 MP4 片段拷贝到临时缓存文件，供不支持 fd 偏移的机型解码 */
private fun extractTempMp4(context: Context, file: File, meta: MotionPhotoInfo): File? = runCatching {
    val dir = File(context.cacheDir, "motion_play").apply { mkdirs() }
    val outFile = File(dir, "m_${System.nanoTime()}.mp4")
    RandomAccessFile(file, "r").use { raf ->
        raf.seek(meta.videoOffset)
        outFile.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            var remaining = meta.videoLength
            while (remaining > 0) {
                val n = raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n <= 0) break
                out.write(buf, 0, n)
                remaining -= n
            }
        }
    }
    if (outFile.length() > 0L) outFile else {
        outFile.delete()
        null
    }
}.getOrNull()

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
