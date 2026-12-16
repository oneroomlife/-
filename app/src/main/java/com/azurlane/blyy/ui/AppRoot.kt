package com.azurlane.blyy.ui

// 应用根组合函数 — 导航图、底部导航栏、抽屉菜单与更新弹窗
// 从 MainActivity 拆分而来，Activity 仅保留生命周期与悬浮窗服务控制职责

import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.navDeepLink
import com.azurlane.blyy.MainActivity
import com.azurlane.blyy.ui.components.BlyyHaptic
import com.azurlane.blyy.ui.components.ModernDrawerSheet
import com.azurlane.blyy.ui.components.ModernNavigationBar
import com.azurlane.blyy.ui.components.SecretaryChibiOverlay
import com.azurlane.blyy.ui.components.UpdateAvailableDialog
import com.azurlane.blyy.ui.components.rememberBlyyHaptics
import com.azurlane.blyy.ui.screens.AboutScreen
import com.azurlane.blyy.ui.screens.AssistantConfigScreen
import com.azurlane.blyy.ui.screens.AssistantScreen
import com.azurlane.blyy.ui.screens.AvatarCropScreen
import com.azurlane.blyy.ui.screens.AvatarFigurePickerScreen
import com.azurlane.blyy.ui.screens.BackupRestoreScreen
import com.azurlane.blyy.ui.screens.birthday.BirthdayCalendarScreen
import com.azurlane.blyy.ui.screens.ConversationListScreen
import com.azurlane.blyy.ui.screens.GalleryScreen
import com.azurlane.blyy.ui.screens.GuessByImageScreen
import com.azurlane.blyy.ui.screens.GuessBySkillScreen
import com.azurlane.blyy.ui.screens.GuessByVoiceScreen
import com.azurlane.blyy.ui.screens.GuessHistoryScreen
import com.azurlane.blyy.ui.screens.HomeScreen
import com.azurlane.blyy.ui.screens.IconSettingsScreen
import com.azurlane.blyy.ui.screens.ImageCropperScreen
import com.azurlane.blyy.ui.screens.JiuxinChatScreen
import com.azurlane.blyy.ui.screens.JiuxinConfigScreen
import com.azurlane.blyy.ui.screens.JiuxinShipConfigScreen
import com.azurlane.blyy.ui.screens.PersonalScoreScreen
import com.azurlane.blyy.ui.screens.SdResourceGalleryScreen
import com.azurlane.blyy.ui.screens.SecretaryShipModeScreen
import com.azurlane.blyy.ui.screens.SecretaryShipPickFromGalleryScreen
import com.azurlane.blyy.ui.screens.SecretaryShipPickFromHomeScreen
import com.azurlane.blyy.ui.screens.SecretaryShipRandomScreen
import com.azurlane.blyy.ui.screens.SecretaryShipSettingsScreen
import com.azurlane.blyy.ui.screens.SettingsScreen
import com.azurlane.blyy.ui.screens.ShipDetailScreen
import com.azurlane.blyy.ui.screens.ShipGalleryScreen
import com.azurlane.blyy.ui.screens.StudentGalleryScreen
import com.azurlane.blyy.ui.screens.VoiceScreen
import com.azurlane.blyy.ui.screens.WatermarkCameraScreen
import com.azurlane.blyy.ui.screens.WatermarkEditorScreen
import com.azurlane.blyy.ui.screens.gameimport.GameAssetViewerScreen
import com.azurlane.blyy.ui.screens.gameimport.GameImportScreen
import com.azurlane.blyy.ui.screens.live2d.Live2dLibraryScreen
import com.azurlane.blyy.ui.screens.live2d.Live2dViewerScreen
import com.azurlane.blyy.ui.theme.AppAnimation
import com.azurlane.blyy.util.AppUpdateChecker
import com.azurlane.blyy.util.wiki.WikiUrls
import com.azurlane.blyy.viewmodel.ArchiveType
import com.azurlane.blyy.viewmodel.GalleryViewModel
import com.azurlane.blyy.viewmodel.GuessShipViewModel
import com.azurlane.blyy.viewmodel.HomeViewModel
import com.azurlane.blyy.viewmodel.SecretaryShipIntent
import com.azurlane.blyy.viewmodel.SecretaryShipViewModel
import com.azurlane.blyy.viewmodel.SettingsViewModel
import com.azurlane.blyy.viewmodel.ShipGalleryViewModel
import com.azurlane.blyy.viewmodel.StudentGalleryViewModel
import com.azurlane.blyy.viewmodel.UpdateCheckViewModel
import com.azurlane.blyy.viewmodel.VoiceIntent
import com.azurlane.blyy.viewmodel.VoiceViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed class Screen(val route: String, val label: String, val icon: ImageVector) {
    object Home : Screen("home", "后宅", Icons.Default.Home)
    object Gallery : Screen("gallery", "船坞", Icons.AutoMirrored.Filled.List)
    object About : Screen("about", "关于", Icons.Default.Info)
}

private const val TAG = "AppRoot"

/**
 * 从全屏查看器（live2d / gameimport/view）返回后，秘书舰小人的重新挂载延迟（ms）。
 *
 * 小人内部是 GLSurfaceView：重新挂载要建 EGL 上下文、上传 Spine 图集纹理，是几十毫秒级的
 * 主线程 + GPU 尖峰。以前这个开销正好落在 pop 转场动画的帧预算里，表现为「退出卡顿」。
 * 延迟到转场收尾之后再挂载，动画期间就不做重活了（略大于 popExit 的 350ms）。
 */
private const val ChibiRemountDelayMillis = 380L

/** Material Motion — Fade Through，用于底部 Tab 同级切换 */
private fun tabFadeThroughEnter(): EnterTransition =
    fadeIn(
        animationSpec = tween(
            durationMillis = AppAnimation.Duration.Smooth,
            delayMillis = AppAnimation.Duration.Micro,
            easing = AppAnimation.Easings.EmphasizedDecelerate
        )
    ) + scaleIn(
        initialScale = 0.96f,
        animationSpec = tween(
            durationMillis = AppAnimation.Duration.Smooth,
            delayMillis = AppAnimation.Duration.Micro,
            easing = AppAnimation.Easings.EmphasizedDecelerate
        )
    )

private fun tabFadeThroughExit(): ExitTransition =
    fadeOut(animationSpec = tween(AppAnimation.Duration.Micro, easing = AppAnimation.Easings.EmphasizedAccelerate)) +
        scaleOut(
            targetScale = 1.04f,
            animationSpec = tween(AppAnimation.Duration.Micro, easing = AppAnimation.Easings.EmphasizedAccelerate)
        )

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
@UnstableApi
fun AppContent() {
    val navController = rememberNavController()
    val screens = listOf(Screen.Home, Screen.Gallery)
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val context = LocalContext.current
    val haptic = rememberBlyyHaptics()
    val scope = rememberCoroutineScope()

    val showBottomBar = currentDestination?.route?.startsWith("voice/") != true &&
            currentDestination?.route?.startsWith("gallery/") != true &&
            currentDestination?.route?.startsWith("student_voice/") != true &&
            currentDestination?.route?.startsWith("student_gallery/") != true &&
            currentDestination?.route?.startsWith("azur_voice/") != true &&
            currentDestination?.route?.startsWith("azur_gallery/") != true &&
            currentDestination?.route?.startsWith("guess_image") != true &&
            currentDestination?.route?.startsWith("guess_voice") != true &&
            currentDestination?.route?.startsWith("guess_skill") != true &&
            currentDestination?.route?.startsWith("guess_history") != true &&
            currentDestination?.route != "my_scores" &&
            currentDestination?.route != Screen.About.route &&
            currentDestination?.route?.startsWith("secretary") != true &&
            currentDestination?.route?.startsWith("avatar_") != true &&
            currentDestination?.route != "settings" &&
            currentDestination?.route != "backup_restore" &&
            currentDestination?.route?.startsWith("ship_detail") != true &&
            currentDestination?.route?.startsWith("live2d") != true &&
            // 游戏资源导入：与 Live2D 皮肤库一致，整段功能页都不显示底部导航
            currentDestination?.route?.startsWith("gameimport") != true &&
            currentDestination?.route != "assistant" &&
            currentDestination?.route != "assistant_config" &&
            currentDestination?.route != "jiuxin_config" &&
            currentDestination?.route != "jiuxin_chat" &&
            currentDestination?.route != "jiuxin_ship_config" &&
            currentDestination?.route != "jiuxin_conversation_list" &&
            currentDestination?.route != "app_icon_settings" &&
            currentDestination?.route != "sd_resource_gallery" &&
            currentDestination?.route != "birthday_calendar" &&
            currentDestination?.route?.startsWith("image_cropper") != true &&
            currentDestination?.route != "watermark_camera" &&
            currentDestination?.route?.startsWith("watermark_editor") != true

    val drawerState = remember { DrawerState(initialValue = DrawerValue.Closed) }

    // 导航目标变化时自动关闭菜单，防止切换到其他界面时侧拉菜单错误显示
    LaunchedEffect(currentDestination?.route) {
        if (drawerState.isOpen) {
            drawerState.close()
        }
    }

    // 外部入口（桌面小组件/通知/deeplink）导航桥：MainActivity 解析 extra/uri 后写入
    // pendingNavRoute，此处统一执行导航。runCatching 兜底路由参数异常，避免闪退。
    val pendingNavRoute = (context as? MainActivity)
        ?.pendingNavRoute
        ?.collectAsStateWithLifecycle()
        ?.value
    LaunchedEffect(pendingNavRoute) {
        if (!pendingNavRoute.isNullOrBlank()) {
            runCatching {
                navController.navigate(pendingNavRoute) { launchSingleTop = true }
            }
            (context as? MainActivity)?.consumePendingNavRoute()
        }
    }

    // 屏幕方向变化时自动关闭菜单，防止横屏模式下侧拉菜单错误保持显示
    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration.orientation) {
        if (drawerState.isOpen && configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            drawerState.close()
        }
    }

    var isBottomBarVisible by remember { mutableStateOf(true) }

    // 底部导航 Gallery 标签动态文本 — DOCK 模式"船坞"，STUDENT 模式"成员"
    var galleryLabel by remember { mutableStateOf("船坞") }

    val bottomBarOffset by animateFloatAsState(
        targetValue = if (showBottomBar && isBottomBarVisible) 0f else 300f,
        animationSpec = AppAnimation.Springs.Gentle,
        label = "bottomBarOffset"
    )
    val bottomBarAlpha by animateFloatAsState(
        targetValue = if (showBottomBar && isBottomBarVisible) 1f else 0f,
        animationSpec = tween(durationMillis = AppAnimation.Duration.Fast, easing = AppAnimation.Easings.Standard),
        label = "bottomBarAlpha"
    )

    SharedTransitionLayout {
        // ── 启动时自动检测更新 ──
        // 状态由 UpdateCheckViewModel 持有，确保配置变更时不丢失，且 init 块只执行一次
        val updateCheckViewModel: UpdateCheckViewModel = hiltViewModel()
        val updateChecker: AppUpdateChecker = updateCheckViewModel.updateChecker
        val updateInfo by updateCheckViewModel.updateInfo.collectAsStateWithLifecycle()
        val isRefreshingDriveLink by updateCheckViewModel.isRefreshingDriveLink.collectAsStateWithLifecycle()

        if (updateInfo != null) {
            // 先捕获当前值，避免回调中 updateInfo 已被置空导致 NPE
            val currentUpdateInfo = updateInfo!!
            UpdateAvailableDialog(
                updateInfo = currentUpdateInfo,
                isRefreshingDriveLink = isRefreshingDriveLink,
                onUpdateViaGithub = {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(currentUpdateInfo.downloadUrl))
                        context.startActivity(intent)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to open GitHub update URL", e)
                        Toast.makeText(context, "无法打开浏览器，请稍后重试", Toast.LENGTH_SHORT).show()
                    }
                    updateCheckViewModel.dismissUpdate()
                },
                onUpdateViaDrive = {
                    // 点击"通过网盘更新"时，先强制刷新网盘链接，确保打开的是 GitHub 仓库中最新的链接
                    // 而非启动检查时缓存的旧链接。刷新期间 UI 显示 loading 状态。
                    updateCheckViewModel.refreshDriveLink { latestLink ->
                        val linkToOpen = latestLink ?: currentUpdateInfo.driveLink
                        if (linkToOpen != null) {
                            try {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(linkToOpen.url))
                                context.startActivity(intent)
                            } catch (e: Exception) {
                                Log.e(TAG, "Failed to open drive URL", e)
                                Toast.makeText(context, "无法打开浏览器，请稍后重试", Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            Toast.makeText(context, "网盘链接获取失败，请稍后重试或使用 GitHub 更新", Toast.LENGTH_SHORT).show()
                        }
                        updateCheckViewModel.dismissUpdate()
                    }
                },
                onSkipVersion = {
                    // 用户点击"稍后自行更新"按钮 → 记录跳过版本，下次启动不再提示
                    scope.launch {
                        try {
                            updateChecker.skipVersion(currentUpdateInfo.versionName)
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to skip version", e)
                        }
                    }
                    updateCheckViewModel.dismissUpdate()
                },
                onDismiss = {
                    // 用户点击空白区域或按返回键 → 仅关闭弹窗，不记录跳过，下次启动仍会提示
                    updateCheckViewModel.dismissUpdate()
                }
            )
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            // Live2D 查看器内横向拖动用于平移模型：关闭抽屉边缘手势，
            // 否则从左边缘起手的拖动会被抽屉抢走并弹出菜单栏
            gesturesEnabled = currentDestination?.route?.startsWith("live2d/view") != true &&
                currentDestination?.route?.startsWith("gameimport/view") != true,
            drawerContent = {
                ModernDrawerSheet(
                    currentRoute = currentDestination?.route,
                    onNavigate = { route ->
                        haptic(BlyyHaptic.Tick)
                        // 先关闭抽屉，等待关闭动画完成后再导航，避免菜单与页面切换动画冲突
                        scope.launch {
                            drawerState.close()
                            navController.navigate(route) { launchSingleTop = true }
                        }
                    },
                    onClose = {
                        haptic(BlyyHaptic.Tick)
                        scope.launch { drawerState.close() }
                    }
                )
            }
        ) {
            val secretaryViewModel: SecretaryShipViewModel = hiltViewModel()
            val secretaryState by secretaryViewModel.state.collectAsStateWithLifecycle()

            Box(modifier = Modifier.fillMaxSize()) {
                NavHost(
                    navController = navController,
                    startDestination = Screen.Home.route,
                    modifier = Modifier.fillMaxSize(),
                    enterTransition = {
                        // Material Motion — Container Transform 风格：横向滑入 + 淡入
                        // 注：slideInHorizontally 需 FiniteAnimationSpec<IntOffset>，
                        // AppAnimation.Springs.Gentle 是 spring<Float> 无法直接复用，
                        // 故内联 spring 与 Gentle 同参（dampingRatio=0.9, stiffness=MediumLow）
                        slideInHorizontally(
                            initialOffsetX = { it / 3 },
                            // Springs.gentle() 跨类型变体 — 与 Float 令牌 Gentle 同参，消除内联
                            animationSpec = AppAnimation.Springs.gentle()
                        ) + fadeIn(
                            tween(
                                durationMillis = AppAnimation.Duration.Normal,
                                delayMillis = 50,
                                easing = AppAnimation.Easings.EmphasizedDecelerate
                            )
                        )
                    },
                    exitTransition = {
                        slideOutHorizontally(
                            targetOffsetX = { -it / 5 },
                            animationSpec = tween(
                                durationMillis = AppAnimation.Duration.Normal,
                                easing = AppAnimation.Easings.EmphasizedAccelerate
                            )
                        ) + fadeOut(
                            tween(
                                durationMillis = AppAnimation.Duration.Fast,
                                easing = AppAnimation.Easings.EmphasizedAccelerate
                            )
                        )
                    },
                    popEnterTransition = {
                        slideInHorizontally(
                            initialOffsetX = { -it / 5 },
                            animationSpec = AppAnimation.Springs.gentle()
                        ) + fadeIn(
                            tween(
                                durationMillis = AppAnimation.Duration.Normal,
                                delayMillis = 50,
                                easing = AppAnimation.Easings.EmphasizedDecelerate
                            )
                        )
                    },
                    popExitTransition = {
                        slideOutHorizontally(
                            targetOffsetX = { it / 3 },
                            animationSpec = tween(
                                durationMillis = AppAnimation.Duration.Normal,
                                easing = AppAnimation.Easings.EmphasizedAccelerate
                            )
                        ) + fadeOut(
                            tween(
                                durationMillis = AppAnimation.Duration.Fast,
                                easing = AppAnimation.Easings.EmphasizedAccelerate
                            )
                        )
                    }
                ) {
                    composable(
                        route = Screen.Home.route,
                        enterTransition = { tabFadeThroughEnter() },
                        exitTransition = { tabFadeThroughExit() },
                        popEnterTransition = { tabFadeThroughEnter() },
                        popExitTransition = { tabFadeThroughExit() }
                    ) {
                        val viewModel: HomeViewModel = hiltViewModel()
                        val state by viewModel.state.collectAsStateWithLifecycle()
                        HomeScreen(
                            state = state,
                            onIntent = viewModel::onIntent,
                            onShipClick = { ship -> navController.navigate("voice/${ship.name}?avatarUrl=${Uri.encode(ship.avatarUrl)}") },
                            onNavigateToGallery = {
                                haptic(BlyyHaptic.Tick)
                                navController.navigate(Screen.Gallery.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            onShowGallery = { ship -> navController.navigate("gallery/${ship.name}?avatarUrl=${Uri.encode(ship.avatarUrl)}") },
                            onOpenMenu = {
                                haptic(BlyyHaptic.Tick)
                                scope.launch { drawerState.open() }
                            },
                            sharedTransitionScope = this@SharedTransitionLayout,
                            animatedContentScope = this
                        )
                    }
                    composable(
                        route = Screen.Gallery.route,
                        enterTransition = { tabFadeThroughEnter() },
                        exitTransition = { tabFadeThroughExit() },
                        popEnterTransition = { tabFadeThroughEnter() },
                        popExitTransition = { tabFadeThroughExit() }
                    ) {
                        val viewModel: GalleryViewModel = hiltViewModel()
                        val state by viewModel.state.collectAsStateWithLifecycle()
                        val filteredShips by viewModel.filteredShips.collectAsStateWithLifecycle()
                        // 顶栏保留的档案切换按钮（设置页逐项选择）；空集合时船坞顶栏隐藏切换器
                        val settingsViewModel: SettingsViewModel = hiltViewModel()
                        val visibleArchiveTabs by settingsViewModel.visibleArchiveTabs.collectAsStateWithLifecycle()
                        // 档案类型变化时同步底部导航标签：DOCK→"船坞"，STUDENT→"成员"，AZUR→"星原"
                        LaunchedEffect(state.archiveType) {
                            galleryLabel = state.archiveType.navLabel
                        }
                        GalleryScreen(
                            state = state,
                            filteredShips = filteredShips,
                            onIntent = viewModel::onIntent,
                            sharedTransitionScope = this@SharedTransitionLayout,
                            animatedContentScope = this,
                            onShipClick = { ship ->
                                when (state.archiveType) {
                                    ArchiveType.DOCK -> navController.navigate("voice/${ship.name}?avatarUrl=${Uri.encode(ship.avatarUrl)}")
                                    ArchiveType.STUDENT -> navController.navigate("student_voice/${ship.name}?avatarUrl=${Uri.encode(ship.avatarUrl)}&studentLink=${Uri.encode(ship.link)}")
                                    ArchiveType.AZUR -> navController.navigate("azur_voice/${ship.name}?avatarUrl=${Uri.encode(ship.avatarUrl)}&entryUrl=${Uri.encode(ship.link)}")
                                }
                            },
                            onShowGallery = { ship ->
                                when (state.archiveType) {
                                    ArchiveType.DOCK -> navController.navigate("gallery/${ship.name}?avatarUrl=${Uri.encode(ship.avatarUrl)}")
                                    ArchiveType.STUDENT -> navController.navigate("student_gallery/${ship.name}?avatarUrl=${Uri.encode(ship.avatarUrl)}&studentLink=${Uri.encode(ship.link)}")
                                    ArchiveType.AZUR -> navController.navigate("azur_gallery/${ship.name}?avatarUrl=${Uri.encode(ship.avatarUrl)}&entryUrl=${Uri.encode(ship.link)}")
                                }
                            },
                            // 自定义头像：立绘选择页（菜单层已限定 DOCK，此处再兜底一次）
                            onPickFigureForAvatar = { ship ->
                                if (state.archiveType == ArchiveType.DOCK) {
                                    navController.navigate("avatar_figure/${Uri.encode(ship.name)}")
                                }
                            },
                            // 自定义头像：源已就绪进裁切页（相册缓存文件/立绘网络 URL）
                            onCropAvatar = { ship, source, label ->
                                navController.navigate(
                                    "avatar_crop/${ship.archiveType}/${Uri.encode(ship.name)}" +
                                        "?source=${Uri.encode(source)}&label=${Uri.encode(label)}"
                                )
                            },
                            onScrollStateChange = { isScrolling ->
                                isBottomBarVisible = !isScrolling
                            },
                            visibleArchiveTabs = visibleArchiveTabs,
                            onOpenShipDetail = { ship ->
                                navController.navigate(
                                    "ship_detail/${Uri.encode(ship.name)}?archiveType=${ship.archiveType}"
                                ) { launchSingleTop = true }
                            }
                        )
                    }
                    composable(
                        route = "voice/{shipName}?avatarUrl={avatarUrl}",
                        arguments = listOf(
                            navArgument("shipName") { type = NavType.StringType },
                            // 可选参数：deeplink（blyy://voice/企业）与小组件跳转可能不带 query，
                            // 缺省空串由 VoiceScreen 的头像兜底逻辑处理
                            navArgument("avatarUrl") {
                                type = NavType.StringType
                                defaultValue = ""
                            }
                        ),
                        deepLinks = listOf(
                            navDeepLink { uriPattern = "blyy://voice/{shipName}?avatarUrl={avatarUrl}" }
                        )
                    ) { backStackEntry ->
                        val shipName = backStackEntry.arguments?.getString("shipName")
                        val avatarUrl = backStackEntry.arguments?.getString("avatarUrl")
                        val viewModel: VoiceViewModel = hiltViewModel()

                        LaunchedEffect(shipName, avatarUrl) {
                            if (shipName != null && avatarUrl != null) {
                                viewModel.onIntent(VoiceIntent.LoadVoices(shipName, avatarUrl))
                            }
                        }

                        VoiceScreen(
                            onBack = { navController.popBackStack() },
                            onOpenDetail = { name, archive ->
                                navController.navigate(
                                    "ship_detail/${Uri.encode(name)}?archiveType=$archive"
                                ) { launchSingleTop = true }
                            },
                            sharedTransitionScope = this@SharedTransitionLayout,
                            animatedContentScope = this,
                            voiceViewModel = viewModel
                        )
                    }
                    composable(
                        route = "gallery/{shipName}?avatarUrl={avatarUrl}",
                        arguments = listOf(
                            navArgument("shipName") { type = NavType.StringType },
                            navArgument("avatarUrl") { type = NavType.StringType }
                        )
                    ) { backStackEntry ->
                        val shipName = backStackEntry.arguments?.getString("shipName") ?: ""
                        val avatarUrl = backStackEntry.arguments?.getString("avatarUrl") ?: ""
                        val viewModel: ShipGalleryViewModel = hiltViewModel()
                        val galleryState by viewModel.state.collectAsStateWithLifecycle()

                        LaunchedEffect(shipName) {
                            viewModel.loadGallery(shipName)
                        }

                        ShipGalleryScreen(
                            shipName = shipName,
                            avatarUrl = avatarUrl,
                            state = galleryState,
                            viewModel = viewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    // ── 自定义头像：立绘选择 → 3:4 裁切 ──
                    composable(
                        route = "avatar_figure/{shipName}",
                        arguments = listOf(
                            navArgument("shipName") { type = NavType.StringType }
                        )
                    ) { entry ->
                        val shipName = entry.arguments?.getString("shipName") ?: ""
                        val viewModel: ShipGalleryViewModel = hiltViewModel()
                        AvatarFigurePickerScreen(
                            shipName = shipName,
                            viewModel = viewModel,
                            onBack = { navController.popBackStack() },
                            onCropFigure = { url, label ->
                                navController.navigate(
                                    "avatar_crop/DOCK/${Uri.encode(shipName)}" +
                                        "?source=${Uri.encode(url)}&label=${Uri.encode(label)}"
                                )
                            }
                        )
                    }
                    composable(
                        route = "avatar_crop/{archiveType}/{shipName}?source={source}&label={label}",
                        arguments = listOf(
                            navArgument("archiveType") { type = NavType.StringType },
                            navArgument("shipName") { type = NavType.StringType },
                            navArgument("source") {
                                type = NavType.StringType
                                defaultValue = ""
                            },
                            navArgument("label") {
                                type = NavType.StringType
                                defaultValue = ""
                            }
                        )
                    ) { entry ->
                        AvatarCropScreen(
                            shipName = entry.arguments?.getString("shipName") ?: "",
                            archiveType = entry.arguments?.getString("archiveType") ?: "DOCK",
                            source = entry.arguments?.getString("source") ?: "",
                            label = entry.arguments?.getString("label") ?: "",
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(
                        route = "student_voice/{studentName}?avatarUrl={avatarUrl}&studentLink={studentLink}",
                        arguments = listOf(
                            navArgument("studentName") { type = NavType.StringType },
                            navArgument("avatarUrl") { type = NavType.StringType },
                            navArgument("studentLink") { type = NavType.StringType }
                        )
                    ) { backStackEntry ->
                        val studentName = backStackEntry.arguments?.getString("studentName") ?: ""
                        val avatarUrl = backStackEntry.arguments?.getString("avatarUrl") ?: ""
                        val studentLink = backStackEntry.arguments?.getString("studentLink") ?: ""
                        val viewModel: VoiceViewModel = hiltViewModel()

                        LaunchedEffect(studentName, avatarUrl, studentLink) {
                            // 链接可能为空（详情页入口只带名字）：ViewModel 会回查数据库补齐，
                            // 因此这里只挡"没名字"这一种情况，否则页面永远是空语音
                            if (studentName.isNotEmpty()) {
                                viewModel.onIntent(
                                    VoiceIntent.LoadStudentVoices(studentName, avatarUrl, studentLink)
                                )
                            }
                        }

                        VoiceScreen(
                            onBack = { navController.popBackStack() },
                            onOpenDetail = { name, archive ->
                                navController.navigate(
                                    "ship_detail/${Uri.encode(name)}?archiveType=$archive"
                                ) { launchSingleTop = true }
                            },
                            sharedTransitionScope = this@SharedTransitionLayout,
                            animatedContentScope = this,
                            voiceViewModel = viewModel
                        )
                    }
                    composable(
                        route = "student_gallery/{studentName}?avatarUrl={avatarUrl}&studentLink={studentLink}",
                        arguments = listOf(
                            navArgument("studentName") { type = NavType.StringType },
                            navArgument("avatarUrl") { type = NavType.StringType },
                            navArgument("studentLink") { type = NavType.StringType }
                        )
                    ) { backStackEntry ->
                        val studentName = backStackEntry.arguments?.getString("studentName") ?: ""
                        val avatarUrl = backStackEntry.arguments?.getString("avatarUrl") ?: ""
                        val studentLink = backStackEntry.arguments?.getString("studentLink") ?: ""
                        val viewModel: StudentGalleryViewModel = hiltViewModel()
                        val galleryState by viewModel.state.collectAsStateWithLifecycle()

                        LaunchedEffect(studentName, studentLink) {
                            if (studentName.isNotEmpty()) {
                                viewModel.loadGallery(studentName, studentLink)
                            }
                        }

                        StudentGalleryScreen(
                            studentName = studentName,
                            avatarUrl = avatarUrl,
                            state = galleryState,
                            viewModel = viewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(
                        route = "azur_voice/{name}?avatarUrl={avatarUrl}&entryUrl={entryUrl}",
                        arguments = listOf(
                            navArgument("name") { type = NavType.StringType },
                            navArgument("avatarUrl") {
                                type = NavType.StringType
                                defaultValue = ""
                            },
                            navArgument("entryUrl") { type = NavType.StringType }
                        )
                    ) { backStackEntry ->
                        val name = backStackEntry.arguments?.getString("name") ?: ""
                        val avatarUrl = backStackEntry.arguments?.getString("avatarUrl") ?: ""
                        val entryUrl = backStackEntry.arguments?.getString("entryUrl") ?: ""
                        val viewModel: VoiceViewModel = hiltViewModel()

                        LaunchedEffect(name, avatarUrl, entryUrl) {
                            // 同学生档案：entryUrl 为空时由 ViewModel 回查数据库补齐 codex 地址
                            if (name.isNotEmpty()) {
                                viewModel.onIntent(VoiceIntent.LoadAzurVoices(name, avatarUrl, entryUrl))
                            }
                        }

                        VoiceScreen(
                            onBack = { navController.popBackStack() },
                            onOpenDetail = { detailName, archive ->
                                navController.navigate(
                                    "ship_detail/${Uri.encode(detailName)}?archiveType=$archive"
                                ) { launchSingleTop = true }
                            },
                            sharedTransitionScope = this@SharedTransitionLayout,
                            animatedContentScope = this,
                            voiceViewModel = viewModel
                        )
                    }
                    composable(
                        route = "azur_gallery/{name}?avatarUrl={avatarUrl}&entryUrl={entryUrl}",
                        arguments = listOf(
                            navArgument("name") { type = NavType.StringType },
                            navArgument("avatarUrl") {
                                type = NavType.StringType
                                defaultValue = ""
                            },
                            navArgument("entryUrl") { type = NavType.StringType }
                        )
                    ) { backStackEntry ->
                        val name = backStackEntry.arguments?.getString("name") ?: ""
                        val avatarUrl = backStackEntry.arguments?.getString("avatarUrl") ?: ""
                        val entryUrl = backStackEntry.arguments?.getString("entryUrl") ?: ""
                        val viewModel: StudentGalleryViewModel = hiltViewModel()
                        val galleryState by viewModel.state.collectAsStateWithLifecycle()

                        LaunchedEffect(name, entryUrl) {
                            if (name.isNotEmpty()) {
                                viewModel.loadAzurGallery(name, entryUrl)
                            }
                        }

                        StudentGalleryScreen(
                            studentName = name,
                            avatarUrl = avatarUrl,
                            state = galleryState,
                            viewModel = viewModel,
                            onBack = { navController.popBackStack() },
                            subtitle = "星原图集",
                            downloadFolder = "AzurGallery"
                        )
                    }
                    composable("guess_image") {
                        val viewModel: GuessShipViewModel = hiltViewModel()
                        GuessByImageScreen(
                            viewModel = viewModel,
                            onBack = { navController.popBackStack() },
                            onHistory = { navController.navigate("guess_history") }
                        )
                    }
                    composable("guess_voice") {
                        val viewModel: GuessShipViewModel = hiltViewModel()
                        GuessByVoiceScreen(
                            viewModel = viewModel,
                            onBack = { navController.popBackStack() },
                            onHistory = { navController.navigate("guess_history") }
                        )
                    }
                    // 技能识舰娘：题面是技能图标，答出持有该技能的舰娘
                    composable("guess_skill") {
                        val viewModel: GuessShipViewModel = hiltViewModel()
                        GuessBySkillScreen(
                            viewModel = viewModel,
                            onBack = { navController.popBackStack() },
                            onHistory = { navController.navigate("guess_history") }
                        )
                    }
                    composable("guess_history") {
                        GuessHistoryScreen(
                            onBack = { navController.popBackStack() },
                            onScoreBoard = { navController.navigate("my_scores") }
                        )
                    }
                    composable("watermark_camera") {
                        WatermarkCameraScreen(
                            onBack = { navController.popBackStack() },
                            onEditImage = { imageUri, watermarkId ->
                                // URI 必须编码，避免 content:// 中的特殊字符破坏 query 参数
                                val encodedUri = Uri.encode(imageUri.toString())
                                val encodedWid = watermarkId?.let { Uri.encode(it) } ?: ""
                                navController.navigate("watermark_editor?uri=$encodedUri&wid=$encodedWid")
                            }
                        )
                    }
                    composable(
                        route = "watermark_editor?uri={uri}&wid={wid}",
                        arguments = listOf(
                            navArgument("uri") {
                                type = NavType.StringType
                                defaultValue = ""
                            },
                            navArgument("wid") {
                                type = NavType.StringType
                                defaultValue = ""
                            }
                        )
                    ) { entry ->
                        val uriStr = entry.arguments?.getString("uri").orEmpty()
                        val widStr = entry.arguments?.getString("wid").orEmpty()
                        WatermarkEditorScreen(
                            imageUri = uriStr.takeIf { it.isNotBlank() }?.let(Uri::parse),
                            initialWatermarkId = widStr.takeIf { it.isNotBlank() },
                            onBack = { navController.popBackStack() },
                            onRetake = {
                                // 返回相机页重拍；相机页不在栈中时兜底导航
                                if (!navController.popBackStack("watermark_camera", false)) {
                                    navController.navigate("watermark_camera") { launchSingleTop = true }
                                }
                            }
                        )
                    }
                    // 舰娘详情（站内档案）：替代"点 Wiki 跳浏览器"
                    composable(
                        route = "ship_detail/{shipName}?archiveType={archiveType}",
                        arguments = listOf(
                            navArgument("shipName") { type = NavType.StringType },
                            navArgument("archiveType") {
                                type = NavType.StringType
                                defaultValue = "DOCK"
                            }
                        )
                    ) { entry ->
                        val detailName = entry.arguments?.getString("shipName").orEmpty()
                        val detailArchive = entry.arguments?.getString("archiveType") ?: "DOCK"
                        ShipDetailScreen(
                            shipName = detailName,
                            archiveType = detailArchive,
                            onBack = { navController.popBackStack() },
                            onOpenVoice = { name, avatar ->
                                when (ArchiveType.fromNameOrNull(detailArchive)) {
                                    ArchiveType.STUDENT -> navController.navigate(
                                        "student_voice/${Uri.encode(name)}?avatarUrl=${Uri.encode(avatar)}&studentLink="
                                    )
                                    ArchiveType.AZUR -> navController.navigate(
                                        "azur_voice/${Uri.encode(name)}?avatarUrl=${Uri.encode(avatar)}&entryUrl="
                                    )
                                    else -> navController.navigate(
                                        "voice/${Uri.encode(name)}?avatarUrl=${Uri.encode(avatar)}"
                                    )
                                }
                            },
                            onOpenGallery = { name, avatar ->
                                when (ArchiveType.fromNameOrNull(detailArchive)) {
                                    ArchiveType.STUDENT -> navController.navigate(
                                        "student_gallery/${Uri.encode(name)}?avatarUrl=${Uri.encode(avatar)}&studentLink="
                                    )
                                    ArchiveType.AZUR -> navController.navigate(
                                        "azur_gallery/${Uri.encode(name)}?avatarUrl=${Uri.encode(avatar)}&entryUrl="
                                    )
                                    else -> navController.navigate(
                                        "gallery/${Uri.encode(name)}?avatarUrl=${Uri.encode(avatar)}"
                                    )
                                }
                            },
                            onOpenWiki = { name, link ->
                                // 星原/学生档案的 link 就是详情页完整 URL，直接打开；
                                // 船坞的 link 只是 biligame wiki 的舰名后缀，按舰名拼 URL
                                runCatching {
                                    val url = when {
                                        ArchiveType.fromNameOrNull(detailArchive) == ArchiveType.AZUR &&
                                            link.isNotBlank() -> link
                                        ArchiveType.fromNameOrNull(detailArchive) == ArchiveType.STUDENT &&
                                            link.isNotBlank() -> link
                                        else -> WikiUrls.page(name)
                                    }
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                }
                            }
                        )
                    }
                    // 我的成绩榜：纯本地个人历史榜（无全服榜、无网络、无凭证）
                    composable("my_scores") {
                        PersonalScoreScreen(
                            onBack = { navController.popBackStack() },
                            onStartGame = { navController.navigate("guess_image") { launchSingleTop = true } }
                        )
                    }
                    composable(Screen.About.route) {
                        AboutScreen(
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable("settings") {
                        SettingsScreen(
                            onBack = { navController.popBackStack() },
                            onNavigateToAssistantConfig = { navController.navigate("assistant_config") },
                            onNavigateToJiuxinConfig = { navController.navigate("jiuxin_config") },
                            onNavigateToAppIconSettings = { navController.navigate("app_icon_settings") },
                            onNavigateToBackup = { navController.navigate("backup_restore") { launchSingleTop = true } }
                        )
                    }
                    // 备份与恢复：誓约 / 成绩 / 设置的唯一换机通道
                    composable("backup_restore") {
                        BackupRestoreScreen(onBack = { navController.popBackStack() })
                    }
                    composable("app_icon_settings") {
                        IconSettingsScreen(
                            onBack = { navController.popBackStack() },
                            onNavigateToCropper = { imageUri ->
                                // 将图片 URI 编码后作为路径参数传递
                                val encoded = android.net.Uri.encode(imageUri.toString())
                                navController.navigate("image_cropper/$encoded")
                            }
                        )
                    }
                    composable(
                        route = "image_cropper/{imageUri}",
                        arguments = listOf(
                            navArgument("imageUri") { type = NavType.StringType }
                        )
                    ) { backStackEntry ->
                        val imageUriStr = backStackEntry.arguments?.getString("imageUri") ?: ""
                        val imageUri = android.net.Uri.parse(imageUriStr)
                        ImageCropperScreen(
                            imageUri = imageUri,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable("assistant") {
                        AssistantScreen(
                            onBack = { navController.popBackStack() },
                            onNavigateToSettings = {
                                navController.navigate("settings") { launchSingleTop = true }
                            }
                        )
                    }
                    composable("assistant_config") {
                        AssistantConfigScreen(
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable("jiuxin_config") {
                        JiuxinConfigScreen(
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable("jiuxin_ship_config") {
                        JiuxinShipConfigScreen(
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable("jiuxin_chat") {
                        JiuxinChatScreen(
                            onBack = { navController.popBackStack() },
                            onNavigateToConfig = { navController.navigate("jiuxin_config") },
                            onNavigateToShipConfig = { navController.navigate("jiuxin_ship_config") }
                        )
                    }
                    composable("jiuxin_conversation_list") {
                        ConversationListScreen(
                            onBack = { navController.popBackStack() },
                            onNavigateToChat = { navController.navigate("jiuxin_chat") },
                            onNavigateToConfig = { navController.navigate("jiuxin_config") }
                        )
                    }
                    composable("secretary_mode") {
                        val sdResourceLink by secretaryViewModel.sdResourceLink.collectAsStateWithLifecycle()
                        val isRefreshingSdLink by secretaryViewModel.isRefreshingSdLink.collectAsStateWithLifecycle()
                        SecretaryShipModeScreen(
                            secretaryState = secretaryState,
                            onBack = { navController.popBackStack() },
                            onRandomFlip = { navController.navigate("secretary_random") },
                            onSelectFromHome = { navController.navigate("secretary_pick_home") },
                            onSelectFromGallery = { navController.navigate("secretary_pick_gallery") },
                            onClearSecretary = {
                                secretaryViewModel.onIntent(SecretaryShipIntent.ClearSecretary)
                            },
                            onOpenSettings = { navController.navigate("secretary_settings") },
                            sdResourceLink = sdResourceLink,
                            isRefreshingSdLink = isRefreshingSdLink,
                            onRefreshSdLink = { secretaryViewModel.refreshSdResourceLink() },
                            onEnsureSdLinkLoaded = { secretaryViewModel.ensureSdResourceLinkLoaded() }
                        )
                    }
                    composable("secretary_settings") {
                        // WithLifecycle — 悬浮窗开关状态仅前台收集，后台不触发无谓重组
                        val overlayEnabled by secretaryViewModel.overlayRunning.collectAsStateWithLifecycle()

                        SecretaryShipSettingsScreen(
                            secretaryState = secretaryState,
                            onBack = { navController.popBackStack() },
                            isOverlayEnabled = overlayEnabled,
                            onToggleOverlay = { enabled ->
                                val activity = context as? MainActivity
                                if (enabled) {
                                    activity?.startOverlayService()
                                } else {
                                    activity?.stopOverlayService()
                                }
                            },
                            onToggleDialogue = { enabled ->
                                secretaryViewModel.onIntent(SecretaryShipIntent.SetDialogueEnabled(enabled))
                            },
                            onSetAutoPlay = { enabled, interval ->
                                secretaryViewModel.onIntent(SecretaryShipIntent.SetAutoPlay(enabled, interval))
                            },
                            onSetSdSkin = { skin ->
                                secretaryViewModel.onIntent(SecretaryShipIntent.SetSdSkin(skin))
                            },
                            onSetSdScale = { scale ->
                                secretaryViewModel.onIntent(SecretaryShipIntent.SetSdScale(scale))
                            },
                            onOpenSdGallery = { navController.navigate("sd_resource_gallery") },
                            onClearSdResource = {
                                secretaryViewModel.onIntent(SecretaryShipIntent.SetSdResourceId(""))
                            },
                            onToggleOverlayTouchPassthrough = { enabled ->
                                secretaryViewModel.onIntent(SecretaryShipIntent.SetOverlayTouchPassthrough(enabled))
                            },
                            onSetSdFrameRate = { frameRate ->
                                secretaryViewModel.onIntent(SecretaryShipIntent.SetSdFrameRate(frameRate))
                            }
                        )
                    }
                    composable("sd_resource_gallery") {
                        SdResourceGalleryScreen(
                            selectedResourceId = secretaryState.sdResourceId,
                            onSelectResource = { resourceId ->
                                secretaryViewModel.onIntent(SecretaryShipIntent.SetSdResourceId(resourceId))
                            },
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable("birthday_calendar") {
                        BirthdayCalendarScreen(
                            onBack = { navController.popBackStack() },
                            onOpenVoice = { shipName, avatarUrl ->
                                // 与船坞入口一致：舰名不编码（路径段直拼），头像 URL 编码
                                navController.navigate("voice/$shipName?avatarUrl=${Uri.encode(avatarUrl)}")
                            }
                        )
                    }
                    composable("live2d") {
                        Live2dLibraryScreen(
                            onBack = { navController.popBackStack() },
                            onOpenViewer = { modelId, displayName ->
                                // id 与显示名都编码，避免特殊字符破坏路由
                                navController.navigate(
                                    "live2d/view/${Uri.encode(modelId)}?name=${Uri.encode(displayName)}"
                                )
                            },
                            // 游戏资源包导入已独立成单独功能，这里只做入口跳转
                            onOpenGameBundles = {
                                navController.navigate("gameimport?kind=live2d")
                            }
                        )
                    }
                    // ---- 游戏资源导入（独立功能：Live2D / SD 小人 / 动态皮肤 / 静态立绘）----
                    composable(
                        route = "gameimport?kind={kind}",
                        arguments = listOf(
                            navArgument("kind") {
                                type = NavType.StringType
                                defaultValue = ""
                            }
                        )
                    ) { backStackEntry ->
                        val kindKey = backStackEntry.arguments?.getString("kind")
                        GameImportScreen(
                            onBack = { navController.popBackStack() },
                            onOpenLive2d = { assetId, name ->
                                navController.navigate(
                                    "live2d/view/${Uri.encode(assetId)}?name=${Uri.encode(name)}"
                                )
                            },
                            onOpenAsset = { kind, assetId, name ->
                                navController.navigate(
                                    "gameimport/view/${kind.key}/${Uri.encode(assetId)}?name=${Uri.encode(name)}"
                                )
                            },
                            initialKind = com.azurlane.blyy.util.gameimport.GameAssetKind.fromKey(kindKey)
                        )
                    }
                    composable(
                        route = "gameimport/view/{kind}/{assetId}?name={name}",
                        arguments = listOf(
                            navArgument("kind") { type = NavType.StringType },
                            navArgument("assetId") { type = NavType.StringType },
                            navArgument("name") {
                                type = NavType.StringType
                                defaultValue = ""
                            }
                        ),
                        // 查看器内部是 setZOrderOnTop 的 GLSurfaceView（SurfaceFlinger 独立图层），
                        // 不参与 Compose 转场：滑动它不跟、alpha 也不吃，只会在 onDispose 被动撤掉。
                        // 所以「看得见的」淡入淡出全部交给页面自己（内容与 GL 顶点 alpha 走同一条
                        // 时间线，归零后才 pop）；路由这里只做极短的兜底，避免与页内动画叠成两层
                        // 半透明（两层 alpha 相乘会让内容看起来发灰、变慢）。
                        enterTransition = {
                            fadeIn(tween(durationMillis = AppAnimation.Duration.Micro))
                        },
                        exitTransition = {
                            fadeOut(tween(durationMillis = AppAnimation.Duration.Micro))
                        },
                        // 返回：查看器此时已被页内动画淡到全透明，路由层直接用最短时长收尾，
                        // 让列表页尽快开始淡入 —— 用户按返回后感知到的第一帧就是列表。
                        popEnterTransition = {
                            fadeIn(
                                tween(
                                    durationMillis = AppAnimation.Duration.Quick,
                                    easing = AppAnimation.Easings.EmphasizedDecelerate
                                )
                            )
                        },
                        popExitTransition = {
                            fadeOut(tween(durationMillis = AppAnimation.Duration.Instant))
                        }
                    ) {
                        GameAssetViewerScreen(onBack = { navController.popBackStack() })
                    }
                    composable(
                        route = "live2d/view/{modelId}?name={name}",
                        arguments = listOf(
                            navArgument("modelId") { type = NavType.StringType },
                            navArgument("name") {
                                type = NavType.StringType
                                defaultValue = ""
                            }
                        )
                    ) {
                        Live2dViewerScreen(
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable("secretary_random") {
                        SecretaryShipRandomScreen(
                            viewModel = secretaryViewModel,
                            onBack = { navController.popBackStack() },
                            onComplete = { navController.navigate("home") { popUpTo("secretary_mode") { inclusive = true } } }
                        )
                    }
                    composable("secretary_pick_home") {
                        val homeVm: HomeViewModel = hiltViewModel()
                        val homeState by homeVm.state.collectAsStateWithLifecycle()
                        SecretaryShipPickFromHomeScreen(
                            ships = homeState.favoriteShips,
                            onBack = { navController.popBackStack() },
                            onShipSelected = { ship ->
                                secretaryViewModel.onIntent(SecretaryShipIntent.SelectShip(ship))
                                navController.navigate("home") { popUpTo("secretary_mode") { inclusive = true } }
                            }
                        )
                    }
                    composable("secretary_pick_gallery") {
                        val galleryVm: GalleryViewModel = hiltViewModel()
                        val filteredShips by galleryVm.filteredShips.collectAsStateWithLifecycle()
                        SecretaryShipPickFromGalleryScreen(
                            ships = filteredShips,
                            onBack = { navController.popBackStack() },
                            onShipSelected = { ship ->
                                secretaryViewModel.onIntent(SecretaryShipIntent.SelectShip(ship))
                                navController.navigate("home") { popUpTo("secretary_mode") { inclusive = true } }
                            }
                        )
                    }
                }

                // 只有当悬浮窗未开启时才在应用内显示立绘
                // 显示条件：figureUrl 非空（网络立绘回退）或 webChibiUrl 非空（网页 Q版小人回退）
                // 或 sdResourceId 非空（SD 资源直接渲染）
                // 路由遮蔽：仅 live2d 查看器（全屏 GL 手势区与小人交互冲突）。
                // 今日秘书舰系列页（secretary_*）此前被整体遮蔽，导致"点击打开今日秘书舰
                // 界面 SD 小人异常消失"，且秘书舰设置页的大小滑块因此失去实时预览——
                // 小人正是这些页面的操作主体，应保持可见（2026-10-24 解除遮蔽）。
                val overlayEnabledForChibi by secretaryViewModel.overlayRunning.collectAsStateWithLifecycle()
                val hasChibiContent = secretaryState.figureUrl.isNotEmpty() ||
                    secretaryState.webChibiUrl.isNotEmpty() ||
                    secretaryState.sdResourceId.isNotEmpty() ||
                    // 只有游戏导入的 SD、没设置 pin 也没网络立绘时也要显示
                    secretaryState.sdAvailable
                val currentRoute = currentDestination?.route
                val routeAllowsChibi = currentRoute?.startsWith("live2d") != true &&
                    currentRoute?.startsWith("gameimport/view") != true

                // 【退场降载】隐藏要瞬时（否则小人会盖在全屏查看器上），但「重新显示」推迟到
                // pop 转场结束之后：小人是 GLSurfaceView，重新挂载 = 新建 EGL 上下文 + Spine
                // 纹理上传，压在退场动画的帧预算里就是那段顿挫。首次组合时保持 true，
                // 不拖慢冷启动后小人的出现。
                var chibiRevealReady by remember { mutableStateOf(true) }
                LaunchedEffect(routeAllowsChibi) {
                    if (!routeAllowsChibi) {
                        chibiRevealReady = false
                    } else if (!chibiRevealReady) {
                        delay(ChibiRemountDelayMillis)
                        chibiRevealReady = true
                    }
                }
                if (hasChibiContent && !overlayEnabledForChibi && routeAllowsChibi && chibiRevealReady) {
                    SecretaryChibiOverlay(
                        figureUrl = secretaryState.figureUrl,
                        shipName = secretaryState.shipName,
                        dialogue = if (secretaryState.dialogueEnabled) secretaryState.currentDialogue else null,
                        modifier = Modifier.fillMaxSize(),
                        onTap = {
                            secretaryViewModel.ensureVoicesLoaded(secretaryState.shipName)
                            secretaryViewModel.onIntent(SecretaryShipIntent.PlayRandomVoice)
                        },
                        selectedSkin = secretaryState.sdSkin,
                        sdScale = secretaryState.sdScale,
                        sdResourceId = secretaryState.sdResourceId,
                        webChibiUrl = secretaryState.webChibiUrl,
                        hasSdBundle = secretaryState.sdAvailable,
                        // 帧率档位与应用外的悬浮窗共用同一设置（用户只在设置页看到一处开关）
                        frameRate = secretaryState.sdFrameRate,
                        // 注意：这里**不**传 touchPassthrough。触摸穿透是给系统悬浮窗用的
                        // （跨应用才需要"窗口不接收事件 + 窗口足够透明"两件事），而本分支只在
                        // 悬浮窗未挂上时渲染，且小人是 AndroidView 里的 GLSurfaceView——
                        // 即使它不消费事件，Compose 命中测试仍把它当最上层节点，下层页面
                        // 拿不到手势。真正的应用内穿透要靠"抓帧换静帧"那套（见
                        // SecretaryChibiOverlay 的 interactive 分支），与窗口级开关无关。
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .graphicsLayer {
                            translationY = bottomBarOffset
                            alpha = bottomBarAlpha
                        }
                ) {
                    ModernNavigationBar(
                        screens = screens,
                        currentDestination = currentDestination,
                        galleryLabel = galleryLabel,
                        onNavigate = { route ->
                            haptic(BlyyHaptic.Tick)
                            navController.navigate(route) {
                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    )
                }
            }
        }
    }
}
