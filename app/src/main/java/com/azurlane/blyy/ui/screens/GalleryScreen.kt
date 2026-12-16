package com.azurlane.blyy.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.azurlane.blyy.data.model.Ship
import com.azurlane.blyy.data.model.StudentFilterData
import com.azurlane.blyy.ui.components.AdaptiveScreenBackground
import com.azurlane.blyy.ui.components.BlyyBottomSheet
import com.azurlane.blyy.ui.components.BlyyEmptyState
import com.azurlane.blyy.ui.components.BlyySecondaryButton
import com.azurlane.blyy.ui.components.BlyyTopBar
import com.azurlane.blyy.ui.components.ShipCard
import com.azurlane.blyy.ui.components.ShipCardShimmer
import com.azurlane.blyy.ui.theme.*
import com.azurlane.blyy.viewmodel.ArchiveType
import com.azurlane.blyy.viewmodel.GalleryIntent
import com.azurlane.blyy.viewmodel.GalleryViewState
import com.azurlane.blyy.ui.components.rememberBlyyHaptics
import com.azurlane.blyy.ui.components.BlyyHaptic
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.azurlane.blyy.ui.screens.gallery.AdaptiveGalleryTopBar
import com.azurlane.blyy.ui.screens.gallery.FacetFilterBottomSheet
import com.azurlane.blyy.ui.screens.gallery.ModernFilterBottomSheet
import com.azurlane.blyy.ui.screens.gallery.rememberSearchHistory

@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class, FlowPreview::class)
@Composable
fun GalleryScreen(
    state: GalleryViewState,
    filteredShips: List<Ship>,
    onIntent: (GalleryIntent) -> Unit,
    sharedTransitionScope: SharedTransitionScope,
    animatedContentScope: AnimatedContentScope,
    onShipClick: (Ship) -> Unit,
    onShowGallery: (Ship) -> Unit,
    /**
     * 自定义头像：跳转「选择立绘」页（仅 DOCK 舰娘；学生档案无皮肤立绘数据）
     */
    onPickFigureForAvatar: (Ship) -> Unit = {},
    /**
     * 自定义头像：源（file:// 缓存文件或立绘网络 URL）已就绪，跳转裁切页
     */
    onCropAvatar: (Ship, source: String, label: String) -> Unit = { _, _, _ -> },
    /**
     * 船坞顶栏保留的档案切换按钮（设置页逐项选择）。
     * null=设置尚未加载完成：切换器跳过首组合（不播动画），避免冷启动重播收拢动画
     */
    visibleArchiveTabs: Set<ArchiveType>? = ArchiveType.defaultSwitcherTabs,
    /** 长按菜单「档案」：进入站内舰娘详情页 */
    onOpenShipDetail: (Ship) -> Unit = {},
    onScrollStateChange: (isScrolling: Boolean) -> Unit = { _ -> }
) {
    val context = LocalContext.current
    val haptic = rememberBlyyHaptics()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var showFilterSheet by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()

    // 长按菜单：目标舰娘非空时展示精致底部菜单（自定义图片/誓约/立绘/Wiki）
    var contextMenuShip by remember { mutableStateOf<Ship?>(null) }
    // 相册选图目标（PhotoPicker 回调是异步的，须记住当时操作的舰娘）
    var pendingAlbumShip by remember { mutableStateOf<Ship?>(null) }
    val galleryScope = rememberCoroutineScope()

    // 相册选图 → 立即拷贝到私有缓存（content Uri 读取权限随回调销毁失效）→ 进裁切
    val pickAlbumImage = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val ship = pendingAlbumShip
        pendingAlbumShip = null
        if (uri != null && ship != null) {
            galleryScope.launch {
                val cached = withContext(Dispatchers.IO) {
                    com.azurlane.blyy.util.CustomAvatarManager.copyToCacheFile(context, uri)
                }
                if (cached != null) {
                    onCropAvatar(ship, cached.toUri().toString(), "相册图片")
                } else {
                    Toast.makeText(context, "无法读取所选图片", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val allowDecorAnimation by remember {
        derivedStateOf { !gridState.isScrollInProgress }
    }

    // ── 搜索状态管理 ──
    // 以档案为 key：切换档案时输入框随之清空（ViewModel 也会清 searchQuery），
    // 否则会残留上一个档案的关键词，出现"输入框有字、列表却没筛"的错乱
    var searchInput by rememberSaveable(state.archiveType) { mutableStateOf("") }
    val searchFocusRequester = remember { FocusRequester() }
    var isSearchFocused by remember { mutableStateOf(false) }
    val searchHistory = rememberSearchHistory()

    // 顶部合并栏实际高度（px）— 由 AdaptiveGalleryTopBar 测量上报，用于动态计算网格顶部内边距
    var headerHeightPx by remember { mutableIntStateOf(0) }

    // 搜索建议 — 从舰娘名称中实时匹配
    val suggestions by remember(state.ships, searchInput) {
        derivedStateOf {
            if (searchInput.isBlank()) emptyList()
            else state.ships
                .map { it.name }
                .filter { it.contains(searchInput, ignoreCase = true) && !it.equals(searchInput, ignoreCase = true) }
                .distinct()
                .take(5)
        }
    }

    // 实时搜索防抖 — 150ms 延迟，平衡响应性与性能
    LaunchedEffect(Unit) {
        snapshotFlow { searchInput }
            .debounce(150)
            .distinctUntilChanged()
            .collectLatest { query ->
                onIntent(GalleryIntent.Search(query))
            }
    }

    var isTopBarVisible by remember { mutableStateOf(true) }

    val topBarOffset by animateFloatAsState(
        targetValue = if (isTopBarVisible) 0f else AppSpacing.TopBar.HideOffsetPx,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
        label = "topBarOffset"
    )
    val topBarAlpha by animateFloatAsState(
        targetValue = if (isTopBarVisible) 1f else 0f,
        animationSpec = tween(durationMillis = AppAnimation.Duration.Fast, easing = LinearEasing),
        label = "topBarAlpha"
    )

    LaunchedEffect(gridState) {
        var lastIsScrollingState = false
        snapshotFlow {
            Triple(gridState.firstVisibleItemScrollOffset, gridState.firstVisibleItemIndex, gridState.isScrollInProgress)
        }.collectLatest { (offset, index, isScrolling) ->
            val isAtTop = index == 0 && offset < 50
            // 搜索聚焦期间不隐藏顶栏：输入到一半顶栏滑出屏幕（键盘还开着、下拉面板
            // 因 isTopBarVisible 条件一同消失）是明显的状态错乱；键盘自然占据输入空间
            if (isScrolling && !isAtTop && !isSearchFocused) {
                if (isTopBarVisible) isTopBarVisible = false
                if (!lastIsScrollingState) {
                    onScrollStateChange(true)
                    lastIsScrollingState = true
                }
            } else if (!isScrolling) {
                delay(200L)
                if (!isTopBarVisible) isTopBarVisible = true
                if (lastIsScrollingState) {
                    onScrollStateChange(false)
                    lastIsScrollingState = false
                }
            } else if (isAtTop) {
                if (!isTopBarVisible) isTopBarVisible = true
                if (lastIsScrollingState) {
                    onScrollStateChange(false)
                    lastIsScrollingState = false
                }
            }
        }
    }

    // 使用 remember 缓存筛选选项列表，避免每次重组时重复创建。
    // 学生/星原档案走「数据驱动的多维度筛选」（面板由状态里的 facetCategories 生成），
    // 这三份传统选项只对船坞有意义，因此其余档案给一份占位值。
    val allFactions = remember(state.archiveType) {
        when (state.archiveType) {
            com.azurlane.blyy.viewmodel.ArchiveType.DOCK ->
                listOf("全部", "白鹰", "皇家", "重樱", "铁血", "东煌", "撒丁帝国", "北方联合", "自由鸢尾", "维希教廷", "郁金王国", "晶环联盟", "META", "其他", "飓风")
            else -> listOf("全部")
        }
    }
    val allTypes = remember(state.archiveType) {
        when (state.archiveType) {
            com.azurlane.blyy.viewmodel.ArchiveType.DOCK ->
                listOf("全部", "前排先锋", "后排主力", "驱逐", "轻巡", "重巡", "超巡", "战巡", "战列", "航战", "航母", "轻航", "重炮", "维修", "潜艇", "潜母", "运输", "风帆")
            else -> listOf("全部")
        }
    }
    val allRarities = remember(state.archiveType) {
        when (state.archiveType) {
            com.azurlane.blyy.viewmodel.ArchiveType.DOCK ->
                listOf("全部", "海上传奇", "决战方案", "超稀有", "最高方案", "精锐", "稀有", "普通")
            else -> listOf("全部")
        }
    }

    // 筛选计数按档案口径统计：船坞数传统 3 维，其余数多维度筛选的已选维度数
    val activeFilterCount = remember(
        state.archiveType, state.selectedFaction, state.selectedType,
        state.selectedRarity, state.facetFilters
    ) {
        if (state.archiveType == com.azurlane.blyy.viewmodel.ArchiveType.DOCK) {
            var count = 0
            if (state.selectedFaction != "全部") count++
            if (state.selectedType != "全部") count++
            if (state.selectedRarity != "全部") count++
            count
        } else {
            state.facetFilters.count { it.value.isNotEmpty() && it.value != "全部" }
        }
    }

    // 下拉面板是否可见 — 用于显示遮罩
    val isDropdownVisible = isSearchFocused && isTopBarVisible &&
        ((searchInput.isEmpty() && searchHistory.history.isNotEmpty()) ||
         (searchInput.isNotEmpty() && suggestions.isNotEmpty()))

    /**
     * 收藏/取消收藏的提示语。
     * 碧蓝航线船坞里这个动作是「誓约」，其余档案只是「收藏」——同一份数据、
     * 两种语义，文案必须跟着档案走，否则会出现在星原档案里"与角色誓约"的错乱提示。
     */
    fun favoriteMessage(ship: Ship): String {
        val type = com.azurlane.blyy.viewmodel.ArchiveType.fromNameOrNull(ship.archiveType)
            ?: com.azurlane.blyy.viewmodel.ArchiveType.DOCK
        return if (type.hasOath) {
            if (ship.isFavorite) "已解除与${ship.name}的誓约" else "已与${ship.name}誓约"
        } else {
            if (ship.isFavorite) "已取消收藏 ${ship.name}" else "已收藏 ${ship.name}"
        }
    }

    fun openWiki(ship: Ship) {
        haptic(BlyyHaptic.LongPress)
        val url = when (com.azurlane.blyy.viewmodel.ArchiveType.fromNameOrNull(ship.archiveType)) {
            // 学生档案（蔚蓝档案）：link 已存储 gamekee 学生详情页完整 URL
            com.azurlane.blyy.viewmodel.ArchiveType.STUDENT ->
                ship.link.ifBlank { com.azurlane.blyy.viewmodel.ArchiveType.STUDENT.sourceSite }
            // 星原档案（蓝色星原旅谣）：link 是 v3 站点的 codex 详情页，直接打开
            com.azurlane.blyy.viewmodel.ArchiveType.AZUR ->
                ship.link.ifBlank { com.azurlane.blyy.viewmodel.ArchiveType.AZUR.sourceSite + "database" }
            // 舰娘档案（碧蓝航线）：按舰名拼 biligame wiki URL
            else -> {
                val processedName = ship.name
                    .replace(".改", "")
                    .replace("改", "")
                    .replace("Kai", "")

                val wikiNameMapping = mapOf(
                    "DEAD" to "DEAD_MASTER",
                    "BLACK★ROCK" to "BLACK★ROCK_SHOOTER"
                )

                val wikiName = wikiNameMapping[processedName] ?: processedName
                "https://wiki.biligame.com/blhx/${java.net.URLEncoder.encode(wikiName, "UTF-8")}"
            }
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        context.startActivity(intent)
    }

    AdaptiveScreenBackground(
        modifier = Modifier.windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
    ) {
        val statusBarTopPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        // 顶部栏已合并为单面板：用实测高度（px→dp）替代旧的固定内边距，
        // 未测得前回退固定值，避免首帧内容跳动
        val headerTopPadding = if (headerHeightPx > 0) {
            with(LocalDensity.current) { headerHeightPx.toDp() } + AppSpacing.Lg
        } else {
            AppSpacing.TopBar.ContentTopPadding
        }
        val fixedTopPadding = statusBarTopPadding + headerTopPadding
        val fixedBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
            AppSpacing.TopBar.ContentBottomPadding

        when {
            // 1. 首次加载中（无数据）→ 全屏 shimmer
            state.isLoading && filteredShips.isEmpty() -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = AppSpacing.Card.MinWidth),
                    contentPadding = PaddingValues(
                        start = AppSpacing.Screen.Horizontal,
                        end = AppSpacing.Screen.Horizontal,
                        top = fixedTopPadding,
                        bottom = fixedBottomPadding
                    ),
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.Gap.CardGrid),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.Gap.CardGrid),
                    modifier = Modifier.fillMaxSize(),
                    state = gridState
                ) {
                    items(10) { ShipCardShimmer() }
                }
            }
            // 2. 无数据 + 有错误 → 全屏错误状态
            !state.isLoading && state.error != null && filteredShips.isEmpty() -> {
                GalleryErrorState(
                    message = state.error!!,
                    onRetry = { onIntent(GalleryIntent.ForceRefresh) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = fixedTopPadding)
                )
            }
            // 3. 无数据 + 无错误 → 空状态
            !state.isLoading && state.error == null && filteredShips.isEmpty() -> {
                BlyyEmptyState(
                    icon = Icons.Outlined.SearchOff,
                    title = if (state.searchQuery.isNotBlank()) "未找到匹配的结果" else "暂无数据",
                    description = if (state.searchQuery.isNotBlank()) "换个关键词或调整筛选条件试试" else "下拉或点击按钮刷新数据",
                    actionLabel = "刷新",
                    onAction = { onIntent(GalleryIntent.ForceRefresh) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = fixedTopPadding)
                )
            }
            // 4. 有数据（可能同时有错误）→ 显示网格 + 顶部错误横幅
            else -> {
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = AppSpacing.Card.MinWidth),
                        contentPadding = PaddingValues(
                            start = AppSpacing.Screen.Horizontal,
                            end = AppSpacing.Screen.Horizontal,
                            top = fixedTopPadding,
                            bottom = fixedBottomPadding
                        ),
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.Gap.CardGrid),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.Gap.CardGrid),
                        modifier = Modifier.fillMaxSize(),
                        state = gridState
                    ) {
                        itemsIndexed(items = filteredShips, key = { _, ship -> ship.name }) { index, ship ->
                            ShipCard(
                                ship = ship,
                                decorativeAnimation = allowDecorAnimation,
                                onClick = {
                                    haptic(BlyyHaptic.Tick)
                                    onShipClick(ship)
                                },
                                onLongClick = {
                                    haptic(BlyyHaptic.LongPress)
                                    onIntent(GalleryIntent.ToggleFavorite(ship))
                                    Toast.makeText(context, favoriteMessage(ship), Toast.LENGTH_SHORT).show()
                                },
                                onWikiClick = { openWiki(ship) },
                                onOathClick = {
                                    haptic(BlyyHaptic.LongPress)
                                    onIntent(GalleryIntent.ToggleFavorite(ship))
                                    Toast.makeText(context, favoriteMessage(ship), Toast.LENGTH_SHORT).show()
                                },
                                onGalleryClick = {
                                    haptic(BlyyHaptic.Tick)
                                    onShowGallery(ship)
                                },
                                // 船坞长按统一走外部长按菜单（精致底部弹窗），
                                // 内置 DropdownMenu 不再弹出；上方的 onLongClick/onOathClick
                                // 保留作为菜单内「誓约」动作的执行体
                                onRequestContextMenu = { contextMenuShip = it },
                                modifier = with(sharedTransitionScope) {
                                    Modifier.sharedElement(
                                        sharedContentState = rememberSharedContentState(key = "avatar-${ship.name}"),
                                        animatedVisibilityScope = animatedContentScope
                                    )
                                }
                            )
                        }
                    }
                    // 有缓存数据但刷新失败 → 顶部浮一条会自己消失的小提示。
                    // 之前是一条贯穿整宽、常驻的红色横幅，既遮挡内容又让人以为应用坏了。
                    AnimatedVisibility(
                        visible = state.refreshWarning != null,
                        enter = fadeIn() + slideInVertically { -it / 2 },
                        exit = fadeOut() + slideOutVertically { -it / 2 },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = fixedTopPadding)
                            .padding(horizontal = AppSpacing.Screen.Horizontal)
                    ) {
                        RefreshWarningChip(
                            message = state.refreshWarning.orEmpty(),
                            onRetry = { onIntent(GalleryIntent.ForceRefresh) }
                        )
                    }
                }
            }
        }

        // 搜索聚焦遮罩 — 点击外部关闭下拉面板
        if (isDropdownVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures {
                            focusManager.clearFocus()
                        }
                    }
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    translationY = topBarOffset
                    alpha = topBarAlpha
                }
                .windowInsetsPadding(WindowInsets.statusBars)
        ) {
            AdaptiveGalleryTopBar(
                // 标题统一由 ArchiveType 提供：新增档案不再需要在这里加 when 分支
                title = state.archiveType.galleryTitle,
                totalCount = state.ships.size,
                filteredCount = filteredShips.size,
                searchInput = searchInput,
                onSearchInputChange = { searchInput = it },
                isSearchFocused = isSearchFocused,
                onSearchFocusChange = { isSearchFocused = it },
                searchFocusRequester = searchFocusRequester,
                searchHistory = searchHistory.history,
                onHistoryItemClick = { query ->
                    searchInput = query
                    searchHistory.add(query)
                    keyboardController?.hide()
                    focusManager.clearFocus()
                },
                onClearHistory = {
                    haptic(BlyyHaptic.Tick)
                    searchHistory.clear()
                },
                onRemoveHistoryItem = { query ->
                    searchHistory.remove(query)
                },
                onSubmitSearch = { query ->
                    if (query.isNotBlank()) {
                        searchHistory.add(query)
                        keyboardController?.hide()
                        focusManager.clearFocus()
                    }
                },
                suggestions = suggestions,
                onSuggestionClick = { suggestion ->
                    searchInput = suggestion
                    searchHistory.add(suggestion)
                    keyboardController?.hide()
                    focusManager.clearFocus()
                },
                onFilterClick = {
                    haptic(BlyyHaptic.Tick)
                    showFilterSheet = true
                },
                hasActiveFilters = activeFilterCount > 0,
                activeFilterCount = activeFilterCount,
                archiveType = state.archiveType,
                onSwitchArchive = { newType ->
                    haptic(BlyyHaptic.Tick)
                    onIntent(GalleryIntent.SwitchArchive(newType))
                },
                visibleArchiveTabs = visibleArchiveTabs,
                isRefreshing = state.isRefreshing,
                isCacheHit = state.isCacheHit,
                cacheTimestamp = state.cacheTimestamp,
                onHeaderHeightChanged = { headerHeightPx = it }
            )
        }
    }

    if (showFilterSheet) {
        // 维度定义非空 → 数据驱动的多维度面板（学生 14 维 / 星原 N 维共用一套 UI）；
        // 船坞没有数据驱动维度，仍用传统「阵营/舰种/稀有度」三选面板
        if (state.facetCategories.isNotEmpty()) {
            FacetFilterBottomSheet(
                title = when (state.archiveType) {
                    com.azurlane.blyy.viewmodel.ArchiveType.STUDENT -> "学生筛选"
                    com.azurlane.blyy.viewmodel.ArchiveType.AZUR -> "星原筛选"
                    com.azurlane.blyy.viewmodel.ArchiveType.DOCK -> "筛选"
                },
                categories = state.facetCategories,
                selected = state.facetFilters,
                onFilterSelected = { key, value ->
                    onIntent(GalleryIntent.FilterFacet(key, value))
                },
                onReset = { onIntent(GalleryIntent.ResetFacets) },
                onDismiss = { showFilterSheet = false }
            )
        } else {
            ModernFilterBottomSheet(
                onDismiss = { showFilterSheet = false },
                selectedFaction = state.selectedFaction,
                selectedType = state.selectedType,
                selectedRarity = state.selectedRarity,
                onFactionSelected = { onIntent(GalleryIntent.FilterFaction(it)) },
                onTypeSelected = { onIntent(GalleryIntent.FilterType(it)) },
                onRaritySelected = { onIntent(GalleryIntent.FilterRarity(it)) },
                allFactions = allFactions,
                allTypes = allTypes,
                allRarities = allRarities
            )
        }
    }

    // 长按菜单（船坞专属精致底部弹窗）
    contextMenuShip?.let { ship ->
        com.azurlane.blyy.ui.screens.gallery.ShipContextMenuSheet(
            ship = ship,
            onDismiss = { contextMenuShip = null },
            onOpenGallery = { onShowGallery(ship) },
            onOpenWiki = { openWiki(ship) },
            onOpenDetail = { onOpenShipDetail(ship) },
            onToggleOath = {
                onIntent(GalleryIntent.ToggleFavorite(ship))
                Toast.makeText(
                    context,
                    favoriteMessage(ship),
                    Toast.LENGTH_SHORT
                ).show()
            },
            onPickFigure = {
                if (ship.archiveType == com.azurlane.blyy.viewmodel.ArchiveType.DOCK.name) {
                    onPickFigureForAvatar(ship)
                } else {
                    // 学生档案无皮肤立绘数据：入口在菜单层已禁用，此处兜底提示
                    Toast.makeText(context, "该档案没有皮肤立绘数据，请用「从相册选择」", Toast.LENGTH_SHORT).show()
                }
            },
            onPickAlbum = {
                pendingAlbumShip = ship
                pickAlbumImage.launch(
                    androidx.activity.result.PickVisualMediaRequest(
                        ActivityResultContracts.PickVisualMedia.ImageOnly
                    )
                )
            },
            onResetAvatar = {
                Toast.makeText(context, "已恢复默认头像", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

/**
 * 全屏错误状态 — 无数据且加载失败时显示
 */
@Composable
private fun GalleryErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(horizontal = AppSpacing.Screen.Horizontal * 2),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Filled.CloudOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.size(64.dp)
        )
        Spacer(modifier = Modifier.height(AppSpacing.Lg))
        Text(
            text = "加载失败",
            style = AppTypography.TitleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(AppSpacing.Sm))
        Text(
            text = message,
            style = AppTypography.BodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(AppSpacing.Lg))
        // 与 BlyyErrorState 的重试按钮同语言 — 全 App 错误态统一
        BlyySecondaryButton(
            text = "重试",
            onClick = onRetry,
            icon = Icons.Filled.Refresh
        )
    }
}

/**
 * 空状态 — 无数据且无错误时显示
 */
/**
 * 刷新失败的软提示 — 有缓存数据时浮在网格顶部，几秒后自动消失。
 *
 * 设计取舍：
 * - **不遮挡内容**：胶囊形、单行、只覆盖内容区顶部一小条，不再是贯穿整宽的横幅；
 * - **不吓人**：用低饱和的警示色而不是 errorContainer 的红底，失败只是"刷新没成功"；
 * - **不常驻**：由 ViewModel 在 6 秒后清掉状态（切换档案会立即重置）；
 * - 仍保留「重试」入口，让用户能立刻再试一次（会绕过断网退避）。
 */
@Composable
private fun RefreshWarningChip(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(AppSpacing.Corner.Full),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.97f),
        shadowElevation = AppSpacing.Elevation.Md
    ) {
        Row(
            modifier = Modifier.padding(start = AppSpacing.Md, end = AppSpacing.Xs, top = AppSpacing.Xxs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(AppSpacing.Xs))
            Text(
                text = message,
                style = AppTypography.LabelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = AppSpacing.Sm)) {
                Text("重试", style = AppTypography.LabelMedium)
            }
        }
    }
}
