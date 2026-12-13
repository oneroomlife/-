package com.azurlane.blyy.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azurlane.blyy.data.local.PlayerSettingsDataStore
import com.azurlane.blyy.data.model.ArchiveFacets
import com.azurlane.blyy.data.model.Ship
import com.azurlane.blyy.data.model.StudentFilterData
import com.azurlane.blyy.data.repository.AzurRepository
import com.azurlane.blyy.data.repository.ShipRepository
import com.azurlane.blyy.domain.GetShipsUseCase
import com.azurlane.blyy.domain.ToggleFavoriteUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 档案画廊视图状态
 *
 * 缓存加载机制说明：
 * - [isLoading]：首次加载（数据库无数据）时的加载状态，显示全屏 Loading
 * - [isRefreshing]：后台刷新（缓存过期或手动刷新）时的状态，显示顶部进度条
 */
data class GalleryViewState(
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val ships: List<Ship> = emptyList(),
    val searchQuery: String = "",
    val selectedFaction: String = "全部",
    val selectedType: String = "全部",
    val selectedRarity: String = "全部",
    /** 硬错误：没有任何可显示的数据（UI 显示整页错误 + 重试） */
    val error: String? = null,
    /**
     * 软提示：刷新失败但**有缓存可看**。
     *
     * 与 [error] 分开的原因见 UI：有数据时不该用整页/长条红块遮挡内容，
     * 只在顶部浮一条会自己消失的小提示。
     */
    val refreshWarning: String? = null,
    val archiveType: ArchiveType = ArchiveType.DOCK,
    /** 缓存是否命中（用于 UI 显示"已使用缓存"提示） */
    val isCacheHit: Boolean = false,
    /** 上次缓存时间戳（毫秒），0 表示无缓存 */
    val cacheTimestamp: Long = 0L,
    /**
     * 数据驱动的多维度筛选选中项：key=维度 key, value=选中值（"全部"表示不筛选）。
     *
     * 学生档案（14 维死字段）与星原档案（服务端下发的 N 维）共用这一张表 ——
     * 两边的维度 key 互不冲突，匹配逻辑按 filterData 的实际形状自动选择。
     */
    val facetFilters: Map<String, String> = emptyMap(),
    /** 当前档案的筛选维度定义（由数据推出；DOCK 走传统 3 维，恒为空） */
    val facetCategories: List<com.azurlane.blyy.data.model.FilterCategory> = emptyList()
)

sealed class GalleryIntent {
    object Refresh : GalleryIntent()
    /** 强制刷新（忽略缓存过期检查） */
    object ForceRefresh : GalleryIntent()
    data class Search(val query: String) : GalleryIntent()
    data class FilterFaction(val faction: String) : GalleryIntent()
    data class FilterType(val type: String) : GalleryIntent()
    data class FilterRarity(val rarity: String) : GalleryIntent()
    data class ToggleFavorite(val ship: Ship) : GalleryIntent()
    data class SwitchArchive(val archiveType: ArchiveType) : GalleryIntent()
    /** 多维度筛选：更新某个维度的选中值 */
    data class FilterFacet(val key: String, val value: String) : GalleryIntent()
    /** 重置所有多维度筛选 */
    object ResetFacets : GalleryIntent()
}

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class GalleryViewModel @Inject constructor(
    private val getShipsUseCase: GetShipsUseCase,
    private val toggleFavoriteUseCase: ToggleFavoriteUseCase,
    private val repository: ShipRepository,
    private val azurRepository: AzurRepository,
    private val settingsDataStore: PlayerSettingsDataStore
) : ViewModel() {

    companion object {
        private const val TAG = "GalleryViewModel"
    }

    private val _uiState = MutableStateFlow(GalleryViewState())
    val state: StateFlow<GalleryViewState> = _uiState.asStateFlow()

    /** 已预加载过的档案类型集合，避免重复预加载 */
    private val preloadedArchives = mutableSetOf<ArchiveType>()

    /**
     * 各档案最近一次「连接类失败」的时间戳。
     *
     * 用途是**退避**：断网时切换档案、回到前台、预加载都会各触发一次刷新，
     * 每次都失败意味着三倍的重试风暴 + 三次同样的提示。60 秒内不再自动重试，
     * 用户手动点「重试」才会立刻再试一次。
     */
    private val lastFailureAt = mutableMapOf<ArchiveType, Long>()

    /** 连接类失败后的自动重试冷却窗口 */
    private val REFRESH_BACKOFF_MS = 60_000L

    /** 软提示（刷新失败但显示缓存）的停留时长 */
    private val WARNING_DISMISS_MS = 6_000L

    init {
        // 监听数据库数据，并结合 UI 层的筛选状态进行本地过滤
        // 这是多级缓存中的"持久化存储"层 — Room 数据库
        viewModelScope.launch {
            _uiState.flatMapLatest { state ->
                getShipsUseCase(state.archiveType)
            }.collect { allShips ->
                _uiState.update {
                    it.copy(
                        ships = allShips,
                        // 如果数据库已有数据，关闭首次加载状态
                        isLoading = it.isLoading && allShips.isEmpty(),
                        // 维度定义随数据变化：星原的两份图鉴维度不同，刷新后要跟着变
                        facetCategories = categoriesFor(it.archiveType, allShips)
                    )
                }
            }
        }

        // 初始化：先读取缓存时间戳，再决定是否需要网络刷新
        viewModelScope.launch {
            val archiveType = _uiState.value.archiveType
            val timestamp = settingsDataStore.getArchiveCacheTimestamp(archiveType.name)
            _uiState.update { it.copy(cacheTimestamp = timestamp) }

            val isExpired = settingsDataStore.isArchiveCacheExpired(archiveType.name)
            // 串行化：先完成当前档案刷新，再预加载另一档案，避免并发写入相互干扰
            val refreshJob = if (!isExpired) {
                // 缓存未过期：标记为缓存命中，仅后台静默刷新
                _uiState.update { it.copy(isCacheHit = true) }
                Log.d(TAG, "Cache HIT for $archiveType (age=${System.currentTimeMillis() - timestamp}ms), silent refresh in background")
                refreshData(force = false, silent = true)
            } else {
                // 缓存过期或无缓存：有缓存数据时静默刷新（立即显示缓存），无缓存时显示 Loading
                val hasCachedData = _uiState.value.ships.isNotEmpty()
                Log.d(TAG, "Cache MISS for $archiveType, hasCachedData=$hasCachedData, refreshing...")
                refreshData(force = false, silent = hasCachedData)
            }

            // 等待主档案刷新完成后再预加载下一档案，确保数据加载的原子性与独立性
            refreshJob.join()
            preloadNextArchive(archiveType)
        }
    }

    // 衍生状态：根据当前 ViewState 中的各种条件过滤后的列表
    // 使用 debounce 避免每次按键都触发完整过滤，提升输入流畅度
    private val searchQueryFlow = _uiState
        .map { it.searchQuery }
        .distinctUntilChanged()
        .debounce(200) // 200ms 防抖，减少快速输入时的重复过滤

    val filteredShips = combine(_uiState, searchQueryFlow) { s, debouncedQuery ->
        // 使用防抖后的搜索词，其余筛选条件实时响应
        s.ships.filter { ship ->
            val matchSearch = ship.name.contains(debouncedQuery, ignoreCase = true)
            if (s.archiveType == ArchiveType.DOCK) {
                // 舰娘档案：传统 3 维筛选（阵营 / 舰种 / 稀有度）
                val matchFaction = matchFaction(ship, s.selectedFaction)
                val matchType = matchShipType(ship.type, s.selectedType)
                val matchRarity = s.selectedRarity == "全部" || ship.rarity == s.selectedRarity
                matchSearch && matchFaction && matchType && matchRarity
            } else {
                // 学生 / 星原档案：数据驱动的多维度筛选
                matchSearch && matchFacetFilters(ship, s.facetFilters)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * 多维度筛选匹配。
     *
     * 两套 filterData 形状共存：
     * - 学生档案是 [StudentFilterData]（14 个固定字段）；
     * - 星原档案是 [ArchiveFacets]（服务端下发的 N 维）。
     * 这里按"能解析出哪个就用哪个"分派，任一维度不匹配即淘汰；
     * 某维度在条目的数据里缺失时**跳过该维度**（数据缺失不该把条目筛没）。
     */
    private fun matchFacetFilters(ship: Ship, filters: Map<String, String>): Boolean {
        if (filters.isEmpty()) return true
        val active = filters.filterValues { it.isNotEmpty() && it != "全部" }
        if (active.isEmpty()) return true

        val facets = ArchiveFacets.fromJson(ship.filterData)
        if (facets != null && facets.groups.isNotEmpty()) {
            return active.all { (key, value) -> facets.matches(key, value) }
        }

        val student = StudentFilterData.fromJson(ship.filterData) ?: return true
        return active.all { (key, value) ->
            val fieldValue = student.getFieldValue(key)
            fieldValue.isEmpty() || fieldValue.contains(value, ignoreCase = true)
        }
    }

    /**
     * 阵营匹配：兼容历史数据。
     * - "余烬"：匹配 faction 含"余烬"，或 extra 含 "META" 标签的舰船（META-??? 归类到余烬）
     * - 其余阵营：faction 包含匹配
     */
    private fun matchFaction(ship: Ship, selectedFaction: String): Boolean {
        if (selectedFaction == "全部") return true
        if (ship.faction.contains(selectedFaction)) return true
        // 余烬阵营兜底：META 舰船（extra 含 META 标签）归入余烬
        if (selectedFaction == "META" && ship.extra.contains("META", ignoreCase = true)) return true
        return false
    }

    private fun matchShipType(shipType: String, selectedType: String): Boolean {
        if (selectedType == "全部") return true
        return when (selectedType) {
            // type 字段为组合字符串（如"驱逐·前排先锋"），用 contains 匹配位置标签
            "前排先锋" -> shipType.contains("前排先锋")
            "后排主力" -> shipType.contains("后排主力")
            else -> shipType.contains(selectedType)
        }
    }

    fun onIntent(intent: GalleryIntent) {
        when (intent) {
            is GalleryIntent.Refresh -> refreshData(force = false, silent = true)
            is GalleryIntent.ForceRefresh -> refreshData(force = true, silent = false)
            is GalleryIntent.Search -> _uiState.update { it.copy(searchQuery = intent.query) }
            is GalleryIntent.FilterFaction -> _uiState.update { it.copy(selectedFaction = intent.faction) }
            is GalleryIntent.FilterType -> _uiState.update { it.copy(selectedType = intent.type) }
            is GalleryIntent.FilterRarity -> _uiState.update { it.copy(selectedRarity = intent.rarity) }
            is GalleryIntent.ToggleFavorite -> viewModelScope.launch {
                toggleFavoriteUseCase(intent.ship.name, intent.ship.archiveType, intent.ship.isFavorite)
            }
            is GalleryIntent.FilterFacet -> _uiState.update {
                it.copy(facetFilters = it.facetFilters.toMutableMap().apply {
                    if (intent.value == "全部") remove(intent.key) else put(intent.key, intent.value)
                })
            }
            is GalleryIntent.ResetFacets -> _uiState.update { it.copy(facetFilters = emptyMap()) }
            is GalleryIntent.SwitchArchive -> {
                val newType = intent.archiveType
                if (newType == _uiState.value.archiveType) return
                _uiState.update {
                    it.copy(
                        archiveType = newType,
                        selectedFaction = "全部",
                        selectedType = "全部",
                        selectedRarity = "全部",
                        searchQuery = "",
                        error = null,
                        facetFilters = emptyMap(),
                        // 用空列表推维度：此刻 it.ships 还是上一个档案的条目，
                        // 拿它推出来的面板会张冠李戴（新档案真实数据到达后会自动重算）
                        facetCategories = categoriesFor(newType, emptyList())
                    )
                }
                // 切换档案后检查缓存
                viewModelScope.launch {
                    val timestamp = settingsDataStore.getArchiveCacheTimestamp(newType.name)
                    val isExpired = settingsDataStore.isArchiveCacheExpired(newType.name)
                    _uiState.update { it.copy(cacheTimestamp = timestamp, isCacheHit = !isExpired) }

                    if (isExpired) {
                        // 缓存过期：正常刷新
                        refreshData(force = false, silent = false)
                    } else {
                        // 缓存有效：后台静默刷新
                        refreshData(force = false, silent = true)
                    }
                }
            }
        }
    }

    /** 当前档案的筛选维度定义：学生固定 14 维、星原按数据推、船坞用传统 3 维（空） */
    private fun categoriesFor(
        archiveType: ArchiveType,
        ships: List<Ship>
    ): List<com.azurlane.blyy.data.model.FilterCategory> = when (archiveType) {
        ArchiveType.DOCK -> emptyList()
        ArchiveType.STUDENT -> StudentFilterData.FILTER_CATEGORIES
        ArchiveType.AZUR -> ArchiveFacets.categoriesOf(ships)
    }

    /**
     * 刷新档案数据
     *
     * 多级缓存策略：
     * 1. 内存缓存：StateFlow 中的 ships 列表（由 Room Flow 自动维护）
     * 2. 持久化缓存：Room 数据库 + DataStore 时间戳
     * 3. 网络刷新：缓存过期时从网络拉取最新数据
     *
     * @param force 是否强制刷新（忽略缓存过期检查）
     * @param silent 是否静默刷新（不显示全屏 Loading，仅显示顶部进度条）
     */
    private fun refreshData(force: Boolean = false, silent: Boolean = false): Job {
        return viewModelScope.launch {
            val currentArchive = _uiState.value.archiveType

            // 非强制刷新时，先检查缓存是否过期
            if (!force) {
                val isExpired = settingsDataStore.isArchiveCacheExpired(currentArchive.name)
                if (!isExpired) {
                    // 缓存未过期：跳过网络刷新，仅更新时间戳显示
                    val timestamp = settingsDataStore.getArchiveCacheTimestamp(currentArchive.name)
                    _uiState.update {
                        it.copy(
                            isCacheHit = true,
                            cacheTimestamp = timestamp,
                            isLoading = false,
                            isRefreshing = false
                        )
                    }
                    Log.d(TAG, "Skip refresh for $currentArchive, cache valid")
                    return@launch
                }
            }

            // 断网退避：刚失败过就别再自动重试（手动「重试」会 force=true 绕过）
            if (!force) {
                val failedAt = lastFailureAt[currentArchive]
                if (failedAt != null && System.currentTimeMillis() - failedAt < REFRESH_BACKOFF_MS) {
                    Log.d(TAG, "Skip refresh for $currentArchive: 最近一次失败在冷却窗口内")
                    _uiState.update { it.copy(isLoading = false, isRefreshing = false) }
                    return@launch
                }
            }

            // 设置加载状态
            _uiState.update {
                it.copy(
                    isLoading = if (silent) it.isLoading else true,
                    isRefreshing = true,
                    error = null,
                    refreshWarning = null
                )
            }

            try {
                fetchArchive(currentArchive)
                // 刷新成功：更新缓存时间戳
                settingsDataStore.setArchiveCacheTimestamp(currentArchive.name)
                val newTimestamp = settingsDataStore.getArchiveCacheTimestamp(currentArchive.name)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        isCacheHit = false,
                        cacheTimestamp = newTimestamp,
                        error = null
                    )
                }
                lastFailureAt.remove(currentArchive)
                Log.d(TAG, "Refresh success for $currentArchive, cache updated")
            } catch (e: Exception) {
                val hasCachedData = _uiState.value.ships.isNotEmpty()
                val message = e.message ?: "同步失败，请检查网络后重试"
                lastFailureAt[currentArchive] = System.currentTimeMillis()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        // 有数据 → 软提示（不遮挡内容，几秒后自己消失）；
                        // 没数据 → 硬错误（整页错误 + 重试），否则页面会一片空白
                        error = if (hasCachedData) null else message,
                        refreshWarning = if (hasCachedData) "刷新失败，正在显示缓存数据" else null
                    )
                }
                if (hasCachedData) {
                    // 提示自动消散：失败是暂时的，不该在屏幕上常驻一条红字。
                    // 用 viewModelScope 另起一个任务（而不是当前协程的子任务）：
                    // 否则 refreshJob.join() 会为这条提示多等 6 秒，拖慢下一个档案的预加载。
                    viewModelScope.launch {
                        delay(WARNING_DISMISS_MS)
                        _uiState.update { it.copy(refreshWarning = null) }
                    }
                }
                Log.w(TAG, "Refresh failed for $currentArchive, hasCachedData=$hasCachedData, error=$message", e)
            }
        }
    }

    /** 按档案类型执行一次网络刷新（三条数据源的分派点） */
    private suspend fun fetchArchive(archiveType: ArchiveType) {
        when (archiveType) {
            ArchiveType.DOCK -> repository.refreshShipsFromWiki()
            ArchiveType.STUDENT -> {
                val students = repository.refreshStudentsFromGamekee()
                // 后台启动筛选数据补充，不阻塞 UI，viewModelScope 自动管理生命周期
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        repository.enrichStudentFilterData(students)
                    } catch (e: Exception) {
                        Log.w(TAG, "Enrichment failed (non-critical): ${e.message}")
                    }
                }
            }
            ArchiveType.AZUR -> azurRepository.refreshCharacters()
        }
    }

    /**
     * 预加载下一个档案类型的数据
     *
     * 在当前档案加载完成后，后台预加载轮转顺序里的下一个档案到数据库，
     * 这样用户切换档案时可以立即显示数据，无需等待网络加载。
     * 档案从 2 个涨到 3 个后不再写死"另一个"，改由
     * [ArchiveType.nextForPreload] 给出，未来加第四个档案无需改这里。
     */
    private suspend fun preloadNextArchive(currentType: ArchiveType) {
        val nextType = ArchiveType.nextForPreload(currentType)
        if (nextType == currentType) return

        // 避免重复预加载
        if (nextType in preloadedArchives) return
        preloadedArchives.add(nextType)

        try {
            val isExpired = settingsDataStore.isArchiveCacheExpired(nextType.name)
            if (isExpired) {
                Log.d(TAG, "Preloading $nextType in background")
                fetchArchive(nextType)
                settingsDataStore.setArchiveCacheTimestamp(nextType.name)
                Log.d(TAG, "Preload success for $nextType")
            } else {
                Log.d(TAG, "Skip preload for $nextType, cache valid")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Preload failed for $nextType: ${e.message}")
            // 预加载失败不影响主流程，下次切换时会正常加载
            preloadedArchives.remove(nextType)
        }
    }
}
