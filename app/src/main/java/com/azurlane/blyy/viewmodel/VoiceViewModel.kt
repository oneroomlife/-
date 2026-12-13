package com.azurlane.blyy.viewmodel

import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.azurlane.blyy.data.local.PlayerSettingsDataStore
import com.azurlane.blyy.data.model.VoiceLanguage
import com.azurlane.blyy.data.model.VoiceLine
import com.azurlane.blyy.data.repository.ShipRepository
import com.azurlane.blyy.domain.GetVoicesUseCase
import com.azurlane.blyy.service.PlaybackServiceConnection
import com.azurlane.blyy.service.whenReady
import com.google.common.util.concurrent.MoreExecutors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlinx.coroutines.Job

data class VoiceViewState(
    val isLoading: Boolean = false,
    val isRetrying: Boolean = false,
    val retryCount: Int = 0,
    val shipName: String = "",
    val avatarUrl: String = "",
    val figureUrl: String = "",
    val currentSkinFigureUrl: String = "",
    val wikiUrl: String = "",
    val voices: List<VoiceLine> = emptyList(),
    val error: String? = null,
    val currentVoiceIndex: Int = -1,
    val isPlaying: Boolean = false,
    val voiceLanguage: VoiceLanguage = VoiceLanguage.CN,
    val studentLink: String = "",  // 非空时表示当前为学生档案，用于重试逻辑
    /** 当前语音页所属档案（DOCK / STUDENT / AZUR），决定头像解析与重试走哪条数据源 */
    val archiveType: String = "DOCK",
    /** 非碧蓝航线的条目定位串（学生档案 = gamekee 学生页，星原档案 = v3 codex 页），重试与分享用 */
    val entryUrl: String = "",
    val isCacheHit: Boolean = false,  // 语音数据是否来自缓存
    /**
     * 数据加载成功、但源站确实没有这个条目的语音（例如奇波）。
     *
     * 与 [error] 的区别是"这不是故障"：UI 应当显示中性空态，
     * 而不是红色报错块 + 重试（那个重试按钮永远修不好"源站没收录"）。
     */
    val emptyResult: Boolean = false,
    /** 船坞里是否已誓约（= Ship.isFavorite）：决定本地头像是否取 `_h` 婚皮变体 */
    val isOathed: Boolean = false
)

sealed class VoiceIntent {
    data class LoadVoices(val shipName: String, val avatarUrl: String) : VoiceIntent()
    data class LoadStudentVoices(val studentName: String, val avatarUrl: String, val studentLink: String) : VoiceIntent()
    /** 星原档案（gamekee v3）：语音从结构化接口取，[entryUrl] 为 codex 详情页 URL */
    data class LoadAzurVoices(val shipName: String, val avatarUrl: String, val entryUrl: String) : VoiceIntent()
    data class PlayVoiceAtIndex(val index: Int, val playMode: PlayMode = PlayMode.PLAY_ONCE) : VoiceIntent()
    data class PlayRandomVoice(val excludeIndex: Int = -1) : VoiceIntent()
    object TogglePlayPause : VoiceIntent()
    object SkipNext : VoiceIntent()
    object SkipPrevious : VoiceIntent()
    data class SetVoiceLanguage(val language: VoiceLanguage) : VoiceIntent()
}

@HiltViewModel
class VoiceViewModel @OptIn(UnstableApi::class)
@Inject constructor(
    private val getVoicesUseCase: GetVoicesUseCase,
    private val playbackServiceConnection: PlaybackServiceConnection,
    private val settingsDataStore: PlayerSettingsDataStore,
    private val repository: ShipRepository,
    private val azurRepository: com.azurlane.blyy.data.repository.AzurRepository,
    private val shipDao: com.azurlane.blyy.data.local.ShipDao
) : ViewModel() {

    private val _isLoading = MutableStateFlow(false)
    private val _isRetrying = MutableStateFlow(false)
    private val _retryCount = MutableStateFlow(0)
    private val _isCacheHit = MutableStateFlow(false)
    private val _emptyResult = MutableStateFlow(false)
    private val _error = MutableStateFlow<String?>(null)
    private val _playbackError = MutableStateFlow<String?>(null)
    val playbackError: StateFlow<String?> = _playbackError
    fun clearPlaybackError() { _playbackError.value = null }
    private val _shipName = MutableStateFlow("")
    private val _avatarUrl = MutableStateFlow("")

    /**
     * 船坞里该舰娘的"誓约"标记（= `Ship.isFavorite`，与列表卡片同一套约定）。
     *
     * 语音页头像要走「和船坞列表完全一致」的解析链：本地 assets 里誓约舰娘有 `_h` 婚皮变体，
     * 没有这个标记就只能拿到默认立绘——头像与船坞里看到的不是同一张。
     */
    private val _isOathed = MutableStateFlow(false)
    private val _figureUrl = MutableStateFlow("")
    private val _wikiUrl = MutableStateFlow("")
    private val _voices = MutableStateFlow<List<VoiceLine>>(emptyList())
    private val _currentVoiceIndex = MutableStateFlow(-1)
    private val _isPlaying = MutableStateFlow(false)
    private val _syncedFigureUrl = MutableStateFlow<String?>(null)
    private val _voiceLanguage = MutableStateFlow(VoiceLanguage.CN)
    private val _studentLink = MutableStateFlow("")
    private val _archiveType = MutableStateFlow(ArchiveType.DOCK.name)
    private val _entryUrl = MutableStateFlow("")
    private var figureSyncJob: Job? = null

    /** ViewModel 是否已销毁 — 防止销毁后 listener 才被挂到共享 MediaController 上造成泄漏 */
    private var cleared = false

    /** playerListener 是否已成功挂载到共享 MediaController 上 */
    private var listenerAttached = false

    /** 串行化 listener 的挂载/卸载决策，彻底封死 attach 与 onCleared 之间的竞态 */
    private val listenerLock = Any()

    companion object {
        private const val TAG = "VoiceViewModel"
        /** 最大重试次数 */
        private const val MAX_RETRY_COUNT = 3
        /** 重试间隔（毫秒）— 指数退避 */
        private const val RETRY_BASE_DELAY_MS = 1000L
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            android.util.Log.d(TAG, "VV onIsPlayingChanged: $isPlaying")
            _isPlaying.value = isPlaying
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            android.util.Log.d(TAG, "VV onMediaItemTransition: ${mediaItem?.mediaId}")
            mediaItem?.mediaId?.let { mediaId ->
                val voices = state.value.voices
                val index = voices.indexOfFirst {
                    it.audioUrlCn == mediaId || it.audioUrlJp == mediaId
                }
                if (index != -1) {
                    _currentVoiceIndex.value = index
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _playbackError.value = when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                    "网络连接失败，请检查网络后重试"
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                    "网络连接超时，请重试"
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                    "资源访问被拒绝（防盗链），请重试"
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED ->
                    "音频文件损坏或格式不支持"
                else -> "播放失败，请重试"
            }
        }
    }

    init {
        // 修复监听器泄漏竞态：若 ViewModel 在 Future 完成前销毁，原实现会在
        // onCleared 之后才把 playerListener 挂到共享 MediaController 上，
        // 导致 listener 永久残留在单例连接上（每次进出语音页泄漏一个）。
        // 挂载/卸载决策均在 listenerLock 内进行，封死并发窗口。
        playbackServiceConnection.mediaController.addListener({
            val controller = playbackServiceConnection.mediaController.get()
            android.util.Log.d(TAG, "VV future completed, controller=$controller")
            synchronized(listenerLock) {
                if (!cleared && controller != null) {
                    controller.addListener(playerListener)
                    listenerAttached = true
                }
            }
        }, MoreExecutors.directExecutor())

        viewModelScope.launch {
            settingsDataStore.voiceLanguage.collect { lang ->
                _voiceLanguage.value = lang
            }
        }
    }

    val state: StateFlow<VoiceViewState> = combine(
        _isLoading, _voices, _error, _shipName, _avatarUrl, _figureUrl, _wikiUrl, _currentVoiceIndex, _isPlaying, settingsDataStore.favorites, _syncedFigureUrl, _voiceLanguage, _studentLink, _isRetrying, _retryCount, _isCacheHit, _isOathed, _archiveType, _entryUrl, _emptyResult
    ) { args: Array<Any?> ->
        val isLoading = args[0] as Boolean
        @Suppress("UNCHECKED_CAST")
        val originalVoices = args[1] as List<VoiceLine>
        val error = args[2] as String?
        val shipName = args[3] as String
        val avatarUrl = args[4] as String
        val figureUrl = args[5] as String
        val wikiUrl = args[6] as String
        val currentVoiceIndex = args[7] as Int
        val isPlaying = args[8] as Boolean
        @Suppress("UNCHECKED_CAST")
        val favorites = args[9] as Set<String>
        val syncedFigure = args[10] as String?
        val voiceLanguage = args[11] as VoiceLanguage
        val studentLink = args[12] as String
        val isRetrying = args[13] as Boolean
        val retryCount = args[14] as Int
        val isCacheHit = args[15] as Boolean
        val isOathed = args[16] as Boolean
        val archiveType = args[17] as String
        val entryUrl = args[18] as String
        val emptyResult = args[19] as Boolean

        val sortedVoices = originalVoices.sortedByDescending { voice ->
            voice.audioUrlCn in favorites || voice.audioUrlJp in favorites
        }

        VoiceViewState(
            isLoading = isLoading,
            voices = sortedVoices,
            error = error,
            shipName = shipName,
            avatarUrl = avatarUrl,
            figureUrl = figureUrl,
            currentSkinFigureUrl = syncedFigure ?: figureUrl,
            wikiUrl = wikiUrl,
            currentVoiceIndex = currentVoiceIndex,
            isPlaying = isPlaying,
            voiceLanguage = voiceLanguage,
            studentLink = studentLink,
            isRetrying = isRetrying,
            retryCount = retryCount,
            isCacheHit = isCacheHit,
            isOathed = isOathed,
            archiveType = archiveType,
            entryUrl = entryUrl,
            emptyResult = emptyResult
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = VoiceViewState(isLoading = true)
    )

    fun onIntent(intent: VoiceIntent) {
        when (intent) {
            is VoiceIntent.LoadVoices -> loadVoices(intent.shipName, intent.avatarUrl)
            is VoiceIntent.LoadStudentVoices -> loadStudentVoices(intent.studentName, intent.avatarUrl, intent.studentLink)
            is VoiceIntent.LoadAzurVoices -> loadAzurVoices(intent.shipName, intent.avatarUrl, intent.entryUrl)
            is VoiceIntent.PlayVoiceAtIndex -> playVoiceAtIndex(intent.index, intent.playMode)
            is VoiceIntent.PlayRandomVoice -> playRandomVoice(intent.excludeIndex)
            VoiceIntent.TogglePlayPause -> togglePlayPause()
            VoiceIntent.SkipNext -> skipNext()
            VoiceIntent.SkipPrevious -> skipPrevious()
            is VoiceIntent.SetVoiceLanguage -> setVoiceLanguage(intent.language)
        }
    }

    private fun onController(command: (Player) -> Unit) {
        // 通过 whenReady 回调执行：Future 完成后 get() 立即返回，不阻塞主线程
        playbackServiceConnection.mediaController.whenReady(
            canceled = { cleared }
        ) { controller ->
            command(controller)
        }
    }

    private fun togglePlayPause() {
        onController { player ->
            if (player.isPlaying) player.pause() else player.play()
        }
    }

    private fun skipNext() {
        onController { player ->
            val voices = state.value.voices
            if (voices.isEmpty()) return@onController

            val currentIndex = _currentVoiceIndex.value
            val nextIndex = if (currentIndex < 0) 0 else (currentIndex + 1) % voices.size

            val currentMode = getPlayModeFromPlayer(player)
            playVoiceAtIndex(nextIndex, currentMode)
        }
    }

    private fun skipPrevious() {
        onController { player ->
            val voices = state.value.voices
            if (voices.isEmpty()) return@onController

            val currentIndex = _currentVoiceIndex.value
            val prevIndex = if (currentIndex <= 0) voices.size - 1 else currentIndex - 1

            val currentMode = getPlayModeFromPlayer(player)
            playVoiceAtIndex(prevIndex, currentMode)
        }
    }

    private fun getPlayModeFromPlayer(player: Player): PlayMode {
        return when {
            player.shuffleModeEnabled -> PlayMode.SHUFFLE
            player.repeatMode == Player.REPEAT_MODE_ONE -> PlayMode.REPEAT_ONE
            player.repeatMode == Player.REPEAT_MODE_ALL -> PlayMode.REPEAT_ALL
            else -> PlayMode.PLAY_ONCE
        }
    }

    private fun playVoiceAtIndex(index: Int, playMode: PlayMode) {
        onController { player ->
            val currentVoices = state.value.voices
            if (index in currentVoices.indices) {
                _currentVoiceIndex.value = index

                when (playMode) {
                    PlayMode.PLAY_ONCE, PlayMode.REPEAT_ONE -> {
                        // 在单次播放或单曲循环模式下，只加载当前项，避免自动跳转到下一首
                        player.setMediaItem(createMediaItem(currentVoices[index]))
                        player.repeatMode = if (playMode == PlayMode.REPEAT_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                        player.shuffleModeEnabled = false
                    }
                    PlayMode.REPEAT_ALL -> {
                        val mediaItems = currentVoices.map { createMediaItem(it) }
                        player.setMediaItems(mediaItems, index, 0)
                        player.repeatMode = Player.REPEAT_MODE_ALL
                        player.shuffleModeEnabled = false
                    }
                    PlayMode.SHUFFLE -> {
                        val mediaItems = currentVoices.map { createMediaItem(it) }
                        player.setMediaItems(mediaItems, index, 0)
                        player.repeatMode = Player.REPEAT_MODE_ALL
                        player.shuffleModeEnabled = true
                    }
                }

                player.prepare()
                player.play()
            }
        }
    }

    private fun playRandomVoice(excludeIndex: Int = -1) {
        onController { player ->
            val voices = state.value.voices
            if (voices.isNotEmpty()) {
                val availableIndices = voices.indices.filter { it != excludeIndex }
                if (availableIndices.isNotEmpty()) {
                    val randomIndex = availableIndices.random()
                    _currentVoiceIndex.value = randomIndex
                    
                    // 默认按单次播放处理，仅加载单曲。手动切歌由 skipNext/Previous 处理。
                    player.setMediaItem(createMediaItem(voices[randomIndex]))

                    player.repeatMode = Player.REPEAT_MODE_OFF
                    player.shuffleModeEnabled = false
                    player.prepare()
                    player.play()
                }
            }
        }
    }

    private fun loadVoices(shipName: String, avatarUrl: String) {
        viewModelScope.launch {
            _shipName.value = shipName
            _avatarUrl.value = avatarUrl
            _isLoading.value = true
            _error.value = null
            _studentLink.value = ""
            _archiveType.value = ArchiveType.DOCK.name
            _entryUrl.value = ""
            // 重置缓存标记：否则切舰娘后会残留上一只的"从缓存加载"提示
            _isCacheHit.value = false
            _emptyResult.value = false
            refreshOathState(shipName)

            // Cancel previous figure sync collector to prevent leak
            figureSyncJob?.cancel()
            figureSyncJob = launch {
                settingsDataStore.getSavedFigure(shipName).collect {
                    _syncedFigureUrl.value = it
                }
            }

            try {
                val data = getVoicesUseCase(shipName)
                val voices = data.voices
                _voices.value = voices
                _emptyResult.value = voices.isEmpty()
                // 网络失败落到 ship_cache 时，UI 显示"从缓存加载"，避免把旧数据当新数据
                _isCacheHit.value = data.fromCache
                _figureUrl.value = data.defaultFigureUrl ?: ""
                // Uri.encode 而非 URLEncoder.encode：后者会把空格编码为 "+"（表单编码），
                // 出现在 URL 路径中会被服务器拒绝；Uri.encode 编码为 "%20" 才是路径编码
                _wikiUrl.value = "https://wiki.biligame.com/blhx/${android.net.Uri.encode(shipName)}"
            } catch (e: Exception) {
                _error.value = e.message ?: "加载语音失败"
            } finally {
                _isLoading.value = false
            }
        }
    }

    /**
     * 读取船坞记录里的誓约（收藏）标记，供头像解析使用。
     *
     * 纯本地 Room 查询（毫秒级）。失败按"未誓约"处理——头像只是决定取哪一张图，
     * 不该因为它打断语音页的主流程。
     */
    private fun refreshOathState(shipName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _isOathed.value = runCatching {
                shipDao.getShipByName(shipName, "DOCK")?.isFavorite == true
            }.getOrDefault(false)
        }
    }

    private fun loadStudentVoices(studentName: String, avatarUrl: String, rawStudentLink: String) {
        viewModelScope.launch {
            // 详情页/分享等入口只带得出名字，拿不到详情页 URL；这里从库里补一次，
            // 否则 WebView 抓取会拿空链接去打网络（历史缺陷：详情页进语音页永远空列表）
            val studentLink = rawStudentLink.ifBlank {
                runCatching { shipDao.getShipByName(studentName, ArchiveType.STUDENT.name)?.link }
                    .getOrNull().orEmpty()
            }
            if (studentLink.isBlank()) {
                _isLoading.value = false
                _error.value = "缺少学生页地址，请从图鉴重新进入"
                return@launch
            }
            _shipName.value = studentName
            _avatarUrl.value = avatarUrl
            // 学生档案没有誓约/婚皮概念，头像永远走 STUDENT 分支
            _isOathed.value = false
            _isLoading.value = true
            _error.value = null
            _studentLink.value = studentLink
            _archiveType.value = ArchiveType.STUDENT.name
            _entryUrl.value = studentLink
            _retryCount.value = 0
            _isRetrying.value = false
            _isCacheHit.value = false
            _emptyResult.value = false

            figureSyncJob?.cancel()
            _syncedFigureUrl.value = null

            // 带重试机制的加载
            loadStudentVoicesWithRetry(studentLink, avatarUrl, isRetry = false)
        }
    }

    /**
     * 带重试机制的学生语音加载
     *
     * 重试策略：
     * - 最多重试 3 次
     * - 指数退避：1s, 2s, 4s
     * - 首次尝试使用缓存，重试时强制刷新
     * - 重试时显示"正在重试"状态提示
     */
    /**
     * 星原档案语音加载（gamekee v3 结构化接口）。
     *
     * 与学生档案的区别：学生语音得靠 WebView 渲染 gamekee 旧站再抓 DOM（6–8 秒），
     * 星原的语音随详情接口一次返回（text/content/audio 三段俱全），因此这里没有
     * 重试指数退避那一套——接口失败时仓库已经回落本地缓存，页面照常显示缓存内容；
     * 真正的"该条目没有语音"（例如奇波）单独给一句明确提示，而不是空列表。
     */
    private fun loadAzurVoices(shipName: String, avatarUrl: String, rawEntryUrl: String) {
        viewModelScope.launch {
            // 同学生档案：入口可能只有名字（详情页跳转），用库里的 link 补齐 codex 地址
            val entryUrl = rawEntryUrl.ifBlank {
                runCatching { shipDao.getShipByName(shipName, ArchiveType.AZUR.name)?.link }
                    .getOrNull().orEmpty()
            }
            if (entryUrl.isBlank()) {
                _isLoading.value = false
                _error.value = "缺少条目地址，请从图鉴重新进入"
                return@launch
            }
            _archiveType.value = ArchiveType.AZUR.name
            _entryUrl.value = entryUrl
            _studentLink.value = ""
            _shipName.value = shipName
            _avatarUrl.value = avatarUrl
            _isOathed.value = false
            _isLoading.value = true
            _error.value = null
            _retryCount.value = 0
            _isRetrying.value = false
            _isCacheHit.value = false
            _emptyResult.value = false

            figureSyncJob?.cancel()
            _syncedFigureUrl.value = null

            try {
                val businessId = entryUrl.substringAfterLast('/').substringBefore('?')
                val data = azurRepository.loadVoices(shipName, businessId)
                _voices.value = data.voices
                _figureUrl.value = data.defaultFigureUrl ?: avatarUrl
                _wikiUrl.value = entryUrl
                _isCacheHit.value = data.fromCache
                // 加载成功但源站没有语音：中性空态，而不是让用户对着"网络错误 + 重试"发呆
                _emptyResult.value = data.voices.isEmpty()
                android.util.Log.d(
                    TAG,
                    "Azur voices loaded: ${data.voices.size} voices, fromCache=${data.fromCache}, entry=$entryUrl"
                )
            } catch (e: Exception) {
                android.util.Log.w(TAG, "loadAzurVoices failed: ${e.message}")
                _error.value = e.message ?: "加载语音失败"
            } finally {
                _isLoading.value = false
            }
        }
    }
    private suspend fun loadStudentVoicesWithRetry(
        studentLink: String,
        avatarUrl: String,
        isRetry: Boolean
    ) {
        try {
            if (isRetry) {
                _isRetrying.value = true
                _retryCount.value = _retryCount.value + 1
                // 指数退避延迟
                val delayMs = RETRY_BASE_DELAY_MS * (1L shl (_retryCount.value - 1))
                android.util.Log.d(TAG, "Retrying student voices (attempt ${_retryCount.value}/$MAX_RETRY_COUNT) after ${delayMs}ms")
                kotlinx.coroutines.delay(delayMs)
            }

            // 首次尝试使用缓存，重试时强制刷新
            val result = repository.fetchStudentVoicesCached(
                studentLink,
                forceRefresh = isRetry
            )

            _voices.value = result.first
            _emptyResult.value = result.first.isEmpty()
            _figureUrl.value = result.second.ifEmpty { avatarUrl }
            _wikiUrl.value = studentLink
            _isLoading.value = false
            _isRetrying.value = false
            _error.value = null
            _isCacheHit.value = !isRetry // 首次成功且来自缓存时标记
            android.util.Log.d(TAG, "Student voices loaded: ${result.first.size} voices, cacheHit=${!isRetry}")
        } catch (e: Exception) {
            android.util.Log.w(TAG, "loadStudentVoices failed (attempt ${_retryCount.value + 1}/$MAX_RETRY_COUNT): ${e.message}")

            if (_retryCount.value < MAX_RETRY_COUNT) {
                // 重试
                loadStudentVoicesWithRetry(studentLink, avatarUrl, isRetry = true)
            } else {
                // 重试次数用尽，显示错误
                _isLoading.value = false
                _isRetrying.value = false
                _error.value = e.message ?: "加载学生语音失败（已重试 $MAX_RETRY_COUNT 次）"
                android.util.Log.e(TAG, "All retry attempts exhausted for student voices", e)
            }
        }
    }

    private fun setVoiceLanguage(language: VoiceLanguage) {
        viewModelScope.launch {
            settingsDataStore.setVoiceLanguage(language)
        }
    }

    fun createMediaItem(voice: VoiceLine): MediaItem {
        val activeUrl = voice.getActiveAudioUrl(_voiceLanguage.value)
        val cleanDialogue = voice.dialogue
            .replace("\n", " ")
            .replace("\r", "")
            .trim()

        val metadata = MediaMetadata.Builder()
            .setTitle(cleanDialogue)
            .setArtist("${_shipName.value} · ${voice.skinName}")
            .setAlbumTitle(voice.scene)
            .setArtworkUri(_avatarUrl.value.toUri())
            .build()

        return MediaItem.Builder()
            .setMediaId(activeUrl)
            .setUri(activeUrl)
            .setMediaMetadata(metadata)
            .build()
    }

    override fun onCleared() {
        // 与 init 中的挂载回调互斥：确保"挂载决策"与"卸载决策"串行化。
        // 若 listener 已挂载则安排移除；若尚未挂载，cleared 标记会让挂载回调直接跳过。
        // 不直接调用 mediaController.get()：Future 未完成时会阻塞主线程。
        synchronized(listenerLock) {
            cleared = true
            if (listenerAttached) {
                playbackServiceConnection.mediaController.addListener({
                    playbackServiceConnection.mediaController.get()?.removeListener(playerListener)
                    synchronized(listenerLock) { listenerAttached = false }
                }, MoreExecutors.directExecutor())
            }
        }
        super.onCleared()
    }
}
