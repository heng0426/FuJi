package com.xiaofu.daily.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xiaofu.daily.AppContainer
import com.xiaofu.daily.R
import com.xiaofu.daily.data.local.entity.RecordEntity
import com.xiaofu.daily.data.local.model.QuickAction
import com.xiaofu.daily.ui.brush.BrushScreen
import com.xiaofu.daily.ui.more.MoreScreen
import com.xiaofu.daily.ui.sync.SyncScreen
import com.xiaofu.daily.ui.editor.AnomalyEditor
import com.xiaofu.daily.ui.editor.DewormEditor
import com.xiaofu.daily.ui.editor.EditorTarget
import com.xiaofu.daily.ui.editor.MomentEditor
import com.xiaofu.daily.ui.editor.VaccineEditor
import com.xiaofu.daily.ui.editor.BrushEditor
import com.xiaofu.daily.ui.editor.VetEditor
import com.xiaofu.daily.ui.editor.WeightEditor
import com.xiaofu.daily.ui.calendar.CalendarScreen
import com.xiaofu.daily.ui.calendar.CalendarViewModel
import com.xiaofu.daily.ui.components.LocalPhotoViewerHost
import com.xiaofu.daily.ui.components.PhotoViewerHost
import com.xiaofu.daily.ui.components.PhotoViewerHostOverlay
import com.xiaofu.daily.ui.nav.LocalNavTuning
import com.xiaofu.daily.ui.nav.NavTuning
import com.xiaofu.daily.ui.nav.NavTuningPanel
import com.xiaofu.daily.ui.records.AnomalyGalleryOverlay
import com.xiaofu.daily.ui.records.GalleryHost
import com.xiaofu.daily.ui.records.LocalGalleryHost
import com.xiaofu.daily.ui.records.RecordsScreen
import com.xiaofu.daily.ui.profile.ProfileScreen
import com.xiaofu.daily.ui.profile.ProfileViewModel
import com.xiaofu.daily.ui.records.RecordsViewModel
import com.xiaofu.daily.ui.today.TodayScreen
import com.xiaofu.daily.ui.theme.LocalAppDarkTheme
import com.xiaofu.daily.ui.today.TodayViewModel
import com.xiaofu.daily.ui.update.UpdateDialog
import com.xiaofu.daily.update.ApkInstaller
import com.xiaofu.daily.update.UpdateManager
import com.xiaofu.daily.update.UpdateState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 首次打卡后「长按可看周期与统计」提示只显示一次；标记存 xiaofu_prefs */
private const val KEY_BRUSH_HINT_DONE = "brush_long_press_hint_done"

private enum class Tab(val label: String, val iconRes: Int) {
    TODAY("今日", R.drawable.ic_ms_home),
    CALENDAR("日历", R.drawable.ic_ms_calendar_month),
    RECORDS("记录", R.drawable.ic_ms_list),
    PROFILE("我的", R.drawable.ic_ms_person),
}

@Composable
fun XiaoFuApp() {
    var selectedTab by rememberSaveable { mutableStateOf(Tab.TODAY) }
    var editor by remember { mutableStateOf<EditorTarget?>(null) }
    // 口腔护理模块页；编辑表单在其上叠加，关掉表单回到模块页
    var showBrush by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var pendingTodaySheet by remember { mutableStateOf<QuickAction?>(null) }
    var showSync by remember { mutableStateOf(false) }
    // 模块页是否由「记录刷牙」推进而来（是则模块页压在填写页之上，返回先回填写页）
    var brushOnTop by remember { mutableStateOf(false) }
    val viewerHost = remember { PhotoViewerHost() }
    val galleryHost = remember { GalleryHost() }
    var pendingRecord by remember { mutableStateOf<RecordEntity?>(null) }
    val viewerVisible = viewerHost.request != null
    val vm: TodayViewModel = viewModel(factory = TodayViewModel.Factory)
    val calendarVm: CalendarViewModel = viewModel(factory = CalendarViewModel.Factory)
    val recordsVm: RecordsViewModel = viewModel(factory = RecordsViewModel.Factory)
    val profileVm: ProfileViewModel = viewModel(factory = ProfileViewModel.Factory)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val accentText = if (LocalAppDarkTheme.current) cs.primary else Color(0xFFB5501A)
    val backdropLayer = rememberGraphicsLayer()

    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("xiaofu_prefs", Context.MODE_PRIVATE) }
    var navTuning by remember { mutableStateOf(NavTuning.load(context)) }
    var showNavTuning by remember { mutableStateOf(false) }
    var showGuide by remember { mutableStateOf(!prefs.getBoolean("onboarding_done", false)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            val prefs = context.getSharedPreferences("xiaofu_prefs", Context.MODE_PRIVATE)
            if (!granted && !prefs.getBoolean("notif_asked", false)) {
                prefs.edit().putBoolean("notif_asked", true).apply()
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val onDelete: (RecordEntity) -> Unit = { record ->
        scope.launch {
            val snapshot = vm.delete(record)
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(
                message = "已删除该记录",
                actionLabel = "撤销",
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed && snapshot != null) {
                vm.restore(snapshot)
            }
        }
    }

    // 只保留最新一条提示：新消息到达即取消上一条，避免快速操作造成积压与延迟
    val messages = remember {
        MutableSharedFlow<String>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }
    LaunchedEffect(Unit) {
        messages.collectLatest { text ->
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text, duration = SnackbarDuration.Short)
        }
    }
    val onMessage: (String) -> Unit = { messages.tryEmit(it) }

    // 升级：检查结果、安装失败/成功提示、通知点击进入
    val updateState by UpdateManager.state.collectAsState()
    val updateProgressHidden by UpdateManager.progressHidden.collectAsState()
    val permissionLauncherForUpdate = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { UpdateManager.installAfterPermission(context) }
    LaunchedEffect(Unit) {
        UpdateManager.consumeStartupMessage()?.let(onMessage)
        // 安装未完成等非阻断信息走轻提示，不再弹模态框
        UpdateManager.messages.collect { onMessage(it) }
    }
    LaunchedEffect(Unit) {
        AppContainer.sync.messages.collect { onMessage(it) }
    }

    if (showGuide && editor == null) {
        AlertDialog(
            onDismissRequest = {
                prefs.edit().putBoolean("onboarding_done", true).apply()
                showGuide = false
            },
            containerColor = cs.surface,
            shape = RoundedCornerShape(22.dp),
            title = {
                Text("欢迎使用小福日常", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GuideRow(R.drawable.ic_ms_water_drop, "点一下「喝水」或「喂食」，3 秒记一笔")
                    GuideRow(R.drawable.ic_ms_calendar_month, "日历可回看，也能补记过去的记录")
                    GuideRow(R.drawable.ic_ms_notifications, "驱虫、疫苗到期前会提醒你")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    prefs.edit().putBoolean("onboarding_done", true).apply()
                    showGuide = false
                }) { Text("开始使用", color = cs.primary, fontWeight = FontWeight.SemiBold) }
            },
        )
    }

    CompositionLocalProvider(
        LocalPhotoViewerHost provides viewerHost,
        LocalGalleryHost provides galleryHost,
        LocalNavTuning provides navTuning,
    ) {
    Box(Modifier.fillMaxSize().background(cs.background)) {
        val current = editor
        Box(
            Modifier
                .fillMaxSize()
                .then(
                    if (viewerVisible && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Modifier.blur(24.dp)
                    } else {
                        Modifier
                    },
                ),
        ) {
        if (current == null && !showBrush && !showMore) {
            Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        backdropLayer.record { this@drawWithContent.drawContent() }
                        drawLayer(backdropLayer)
                    },
            ) {
            Scaffold(
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                ),
                snackbarHost = {
                    if (!showSync) {
                        SnackbarHost(
                            hostState = snackbar,
                            modifier = Modifier
                                .navigationBarsPadding()
                                .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = navTuning.barHeight.dp + navTuning.barBottom.dp + 16.dp),
                        ) { data ->
                            XiaoFuSnackbar(data, accentText)
                        }
                    }
                },
            ) { innerPadding ->
                when (selectedTab) {
                    Tab.TODAY -> TodayScreen(
                        vm = vm,
                        onOpenEditor = { editor = it },
                        onOpenBrush = {
                            brushOnTop = false
                            showBrush = true
                        },
                        onOpenMore = { showMore = true },
                        pendingSheetAction = pendingTodaySheet,
                        onPendingSheetHandled = { pendingTodaySheet = null },
                        onDeleteRecord = onDelete,
                        onMessage = onMessage,
                        modifier = Modifier.padding(innerPadding),
                    )

                    Tab.CALENDAR -> CalendarScreen(
                        vm = calendarVm,
                        actions = vm,
                        onOpenEditor = { editor = it },
                        onDeleteRecord = onDelete,
                        modifier = Modifier.padding(innerPadding),
                    )

                    Tab.RECORDS -> RecordsScreen(
                        vm = recordsVm,
                        actions = vm,
                        onOpenEditor = { editor = it },
                        onDeleteRecord = onDelete,
                        openRecord = pendingRecord,
                        onOpenRecordHandled = { pendingRecord = null },
                        modifier = Modifier.padding(innerPadding),
                    )
                    Tab.PROFILE -> ProfileScreen(
                        vm = profileVm,
                        modifier = Modifier.padding(innerPadding),
                        onMessage = onMessage,
                        onOpenSync = { showSync = true },
                        onOpenNavTuning = { showNavTuning = true },
                    )
                }
            }
            }
                BottomNav(
                    selected = selectedTab,
                    onSelect = { selectedTab = it },
                    backdrop = backdropLayer,
                    tuning = navTuning,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        } else if (current == null && !showBrush && showMore) {
            MoreScreen(
                vm = vm,
                onBack = { showMore = false },
                onOpenAction = { action ->
                    showMore = false
                    when (action) {
                        QuickAction.WATER, QuickAction.MAIN_FOOD, QuickAction.SNACK -> {
                            pendingTodaySheet = action
                        }
                        QuickAction.BRUSH -> editor = EditorTarget.Brush()
                        QuickAction.WEIGHT -> editor = EditorTarget.Weight()
                        QuickAction.DEWORM -> editor = EditorTarget.Deworm()
                        QuickAction.VACCINE -> editor = EditorTarget.Vaccine()
                        QuickAction.VET -> editor = EditorTarget.Vet()
                        QuickAction.ANOMALY -> editor = EditorTarget.Anomaly()
                    }
                },
                onOpenBrush = {
                    showMore = false
                    brushOnTop = false
                    showBrush = true
                },
            )
        } else if (current != null && showBrush && brushOnTop) {
            // 口腔护理页由填写页正向推入：填写页留在下层（继续组合，返回时输入与照片不丢），
            // 模块页铺在上面，返回键先回填写页
            EditorHost(
                target = current,
                vm = vm,
                onClose = {
                    editor = null
                    brushOnTop = false
                },
                onOpenModule = { brushOnTop = true; showBrush = true },
                onBrushSaved = { isNew ->
                    if (isNew && !showBrush && !prefs.getBoolean(KEY_BRUSH_HINT_DONE, false)) {
                        prefs.edit().putBoolean(KEY_BRUSH_HINT_DONE, true).apply()
                        onMessage("长按按钮可查看护理周期与统计")
                    }
                },
            )
            BrushScreen(
                vm = vm,
                onBack = {
                    showBrush = false
                    brushOnTop = false
                },
                // 下层已有「记录刷牙」时：打卡直接回到那一页（不丢已填内容）；
                // 编辑某条历史记录才替换成对应的表单
                onOpenEditor = { target ->
                    val keepExisting = target.record == null && editor is EditorTarget.Brush
                    if (!keepExisting) editor = target
                    brushOnTop = false
                },
                onMessage = onMessage,
            )
        } else if (current == null) {
            BrushScreen(
                vm = vm,
                onBack = { showBrush = false },
                onOpenEditor = { editor = it },
                onMessage = onMessage,
            )
        } else {
            EditorHost(
                target = current,
                vm = vm,
                onClose = { editor = null },
                onOpenModule = { brushOnTop = true; showBrush = true },
                onBrushSaved = { isNew ->
                    // 仅「首页刷牙入口 + 首次新建」成功后提示一次，标记写本机
                    if (isNew && !showBrush && !prefs.getBoolean(KEY_BRUSH_HINT_DONE, false)) {
                        prefs.edit().putBoolean(KEY_BRUSH_HINT_DONE, true).apply()
                        onMessage("长按按钮可查看护理周期与统计")
                    }
                },
            )
        }

            if (galleryHost.visible) {
                AnomalyGalleryOverlay(
                    onDismiss = { galleryHost.dismiss() },
                    onOpenRecord = { record ->
                        galleryHost.dismiss()
                        pendingRecord = record
                        selectedTab = Tab.RECORDS
                    },
                )
            }
            if (showSync) {
                Box(Modifier.fillMaxSize()) {
                    SyncScreen(
                        onBack = { showSync = false },
                        onMessage = onMessage,
                    )
                    SnackbarHost(
                        hostState = snackbar,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 20.dp),
                    ) { data ->
                        XiaoFuSnackbar(data, accentText)
                    }
                }
            }
        }
        PhotoViewerHostOverlay()
        val upgrade = updateState
        val showWorkingDialog = upgrade is UpdateState.Working && !updateProgressHidden
        if (upgrade is UpdateState.Available || showWorkingDialog ||
            upgrade is UpdateState.NeedsPermission || upgrade is UpdateState.Failed
        ) {
            UpdateDialog(
                state = upgrade,
                onInstall = { UpdateManager.install(it, context) },
                onLater = { UpdateManager.dismiss() },
                onSkip = { UpdateManager.skip() },
                onCancel = { UpdateManager.cancelDownload() },
                onHideProgress = { UpdateManager.hideProgress() },
                onRetry = {
                    val manifest = (upgrade as? UpdateState.Failed)?.manifest
                    if (manifest != null) UpdateManager.install(manifest, context) else UpdateManager.check()
                },
                onManualInstall = { UpdateManager.installManually() },
                onOpenPermission = {
                    permissionLauncherForUpdate.launch(ApkInstaller.permissionIntent(context))
                },
                onClose = { UpdateManager.dismiss() },
            )
        }
        if (showNavTuning) {
            NavTuningPanel(
                tuning = navTuning,
                onChange = { next ->
                    navTuning = next
                    NavTuning.save(context, next)
                },
                onDone = { showNavTuning = false },
            )
        }
    }
    }
}

@Composable
private fun BottomNav(
    selected: Tab,
    onSelect: (Tab) -> Unit,
    backdrop: GraphicsLayer?,
    tuning: NavTuning,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val dark = LocalAppDarkTheme.current
    val density = LocalDensity.current
    val blurLayer = rememberGraphicsLayer()
    var barOrigin by remember { mutableStateOf(Offset.Zero) }
    // 系统跨窗口模糊不可用时退化为更实的底，保证文字可读
    val canSample = backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val blurRadius = with(density) { tuning.blurRadius.dp.toPx() }

    val shape = RoundedCornerShape(tuning.barRadius.dp)
    val glassTop = when {
        canSample && dark -> cs.surface.copy(alpha = tuning.glassTop)
        canSample -> Color.White.copy(alpha = tuning.glassTop)
        dark -> cs.surface.copy(alpha = 0.94f)
        else -> Color.White.copy(alpha = 0.92f)
    }
    val glassBottom = when {
        canSample && dark -> cs.surface.copy(alpha = tuning.glassBottom)
        canSample -> Color.White.copy(alpha = tuning.glassBottom)
        dark -> cs.surface.copy(alpha = 0.90f)
        else -> Color.White.copy(alpha = 0.88f)
    }
    val rimTop = Color.White.copy(alpha = tuning.rimTop)
    val rimBottom = if (dark) Color.White.copy(alpha = tuning.rimBottom) else Color.Black.copy(alpha = tuning.rimBottom)
    val sheenTop = Color.White.copy(alpha = tuning.sheen)
    val activeColor = if (dark) cs.primary else Color(0xFFB5501A)
    val idleColor = if (dark) Color.White.copy(alpha = 0.55f) else Color(0xFF1C1B1A).copy(alpha = 0.55f)
    val pillShape = RoundedCornerShape(tuning.pillRadius.dp)

    Box(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.navigationBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
            )
            .padding(bottom = tuning.barBottom.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .height(tuning.barHeight.dp)
                .shadow(
                    elevation = tuning.barShadow.dp,
                    shape = shape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = 0.10f),
                    spotColor = Color.Black.copy(alpha = 0.20f),
                )
                .clip(shape)
                .border(
                    width = tuning.barBorder.dp,
                    brush = Brush.verticalGradient(listOf(rimTop, rimBottom)),
                    shape = shape,
                )
                .onGloballyPositioned { barOrigin = it.positionInRoot() },
        ) {
            // 1. 下层内容模糊采样：把底栏背后的画面做高斯模糊后铺在玻璃下方
            if (canSample) {
                Canvas(Modifier.matchParentSize()) {
                    val w = size.width.roundToInt()
                    val h = size.height.roundToInt()
                    if (w <= 0 || h <= 0) return@Canvas
                    blurLayer.record(size = IntSize(w, h)) {
                        translate(-barOrigin.x, -barOrigin.y) {
                            drawLayer(backdrop!!)
                        }
                    }
                    blurLayer.renderEffect = BlurEffect(blurRadius, blurRadius, TileMode.Clamp)
                    drawLayer(blurLayer)
                }
            }
            // 2. 玻璃底色（压在模糊层之上，弱化背景对比、统一色调）
            Box(
                Modifier
                    .matchParentSize()
                    .background(Brush.verticalGradient(listOf(glassTop, glassBottom))),
            )
            // 3. 顶部柔光，模拟弧面高光
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0f to sheenTop,
                            0.62f to Color.Transparent,
                            1f to Color.Transparent,
                        ),
                    ),
            )
            Row(
                modifier = Modifier
                    .height(tuning.barHeight.dp)
                    .padding(horizontal = tuning.rowPadding.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Tab.entries.forEach { tab ->
                    val active = tab == selected
                    val iconScale by animateFloatAsState(
                        targetValue = if (active) tuning.iconScale else 1f,
                        animationSpec = tween(180),
                        label = "tabScale",
                    )
                    Box(Modifier.width(tuning.cellWidth.dp), contentAlignment = Alignment.Center) {
                        Column(
                            modifier = Modifier
                                .width(tuning.pillWidth.dp)
                                .then(
                                    if (active) {
                                        Modifier.shadow(
                                            elevation = tuning.pillShadow.dp,
                                            shape = pillShape,
                                            clip = false,
                                            ambientColor = Color.Black.copy(alpha = 0.08f),
                                            spotColor = Color.Black.copy(alpha = 0.12f),
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .clip(pillShape)
                                .background(
                                    when {
                                        active && dark -> Color.White.copy(alpha = 0.22f)
                                        active -> Color.White.copy(alpha = 1f)
                                        else -> Color.Transparent
                                    },
                                )
                                .then(
                                    if (active) {
                                        Modifier.border(
                                            width = tuning.pillBorder.dp,
                                            brush = Brush.verticalGradient(
                                                listOf(
                                                    Color.White.copy(alpha = if (dark) 0.28f else 1f),
                                                    Color.White.copy(alpha = if (dark) 0.06f else 0.72f),
                                                ),
                                            ),
                                            shape = pillShape,
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .clickable { onSelect(tab) }
                                .padding(
                                    horizontal = tuning.pillPadH.dp,
                                    vertical = tuning.pillPadV.dp,
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                painterResource(tab.iconRes),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(tuning.iconSize.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                                tint = if (active) activeColor else idleColor,
                            )
                            Text(
                                tab.label,
                                fontSize = tuning.labelSize.sp,
                                lineHeight = (tuning.labelSize + 2.5f).sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) activeColor else idleColor,
                                modifier = Modifier.padding(top = tuning.labelGap.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaceholderScreen(title: String, hint: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = cs.onBackground)
            Text(
                hint,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
                lineHeight = 20.sp,
            )
        }
    }
}

/** 自定义提示条：奶白卡片 + 描边 + 橘色操作，替代 Material 默认深色 Snackbar */
@Composable
private fun XiaoFuSnackbar(data: SnackbarData, accent: Color) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(8.dp, shape, clip = false)
            .clip(shape)
            .background(cs.surface)
            .border(1.dp, cs.outline, shape)
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            data.visuals.message,
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurface,
            modifier = Modifier.weight(1f),
        )
        data.visuals.actionLabel?.let { label ->
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { data.performAction() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        if (data.visuals.withDismissAction) {
            Icon(
                painterResource(R.drawable.ic_ms_close),
                contentDescription = "关闭",
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { data.dismiss() }
                    .padding(8.dp)
                    .size(16.dp),
                tint = cs.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun GuideRow(iconRes: Int, text: String) {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(cs.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(iconRes), null, Modifier.size(18.dp), tint = cs.onPrimaryContainer)
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurface,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

/**
 * 记录编辑页的统一宿主。刷牙页额外支持「进模块页」与「保存回调」，
 * 其余编辑页只有关闭动作。
 */
@Composable
private fun EditorHost(
    target: EditorTarget,
    vm: TodayViewModel,
    onClose: () -> Unit,
    onOpenModule: () -> Unit,
    onBrushSaved: (Boolean) -> Unit,
) {
    when (target) {
        is EditorTarget.Weight -> WeightEditor(vm, target.record, target.occurredAtMs, onClose)
        is EditorTarget.Deworm -> DewormEditor(vm, target.record, target.occurredAtMs, onClose)
        is EditorTarget.Vaccine -> VaccineEditor(vm, target.record, target.occurredAtMs, onClose)
        is EditorTarget.Anomaly -> AnomalyEditor(vm, target.record, target.occurredAtMs, onClose)
        is EditorTarget.Vet -> VetEditor(vm, target.record, target.occurredAtMs, onClose)
        is EditorTarget.Brush -> BrushEditor(
            vm = vm,
            record = target.record,
            initialOccurredAt = target.occurredAtMs,
            onBack = onClose,
            onOpenModule = onOpenModule,
            onSaved = onBrushSaved,
        )
        is EditorTarget.Moment -> MomentEditor(vm, target.record, target.occurredAtMs, onClose)
    }
}
