package com.azurlane.blyy.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azurlane.blyy.data.local.PlayerSettingsDataStore
import com.azurlane.blyy.data.repository.AssistantRepository
import com.azurlane.blyy.ui.theme.UiStyle
import com.azurlane.blyy.util.AppIconManager
import com.azurlane.blyy.util.AppIconType
import com.azurlane.blyy.util.PinShortcutResult
import com.azurlane.blyy.util.diagnostics.AppLog
import com.azurlane.blyy.util.diagnostics.CrashReporter
import com.azurlane.blyy.util.diagnostics.DiagnosticsExporter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class SettingsState(
    val uiStyle: UiStyle = UiStyle.COMMAND_CENTER,
    val forceDarkTheme: Boolean = false,
    val autoCheckUpdateEnabled: Boolean = true
)

/** 玩家信息验证状态：用于助手配置页判断是否需要显示自定义昵称输入框 */
sealed class PlayerVerifyState {
    /** 初始空闲 */
    object Idle : PlayerVerifyState()
    /** 验证中 */
    object Loading : PlayerVerifyState()
    /** 验证成功，[nickname] 为查询到的玩家昵称 */
    data class Success(val nickname: String) : PlayerVerifyState()
    /** 验证失败，[message] 为失败原因 */
    data class Failed(val message: String) : PlayerVerifyState()
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: PlayerSettingsDataStore,
    private val assistantRepository: AssistantRepository,
    private val appIconManager: AppIconManager,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private companion object {
        private const val TAG = "SettingsViewModel"
    }

    val uiStyle: StateFlow<UiStyle> = settings.uiStyle
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UiStyle.COMMAND_CENTER)

    val forceDarkTheme: StateFlow<Boolean> = settings.forceDarkTheme
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val dynamicColorEnabled: StateFlow<Boolean> = settings.dynamicColorEnabled
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
        )

    /** 沉浸式：是否隐藏状态栏，默认开启 */
    val hideStatusBar: StateFlow<Boolean> = settings.hideStatusBar
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    /**
     * 图鉴顶栏保留的「舰娘/学生/星原」档案切换按钮，默认全部保留。
     * null=尚未从 DataStore 加载完成：下游以 null 为准跳过首组合动画，
     * 避免冷启动先按默认值全部展开、再按持久化子集收拢的动画重播。
     */
    val visibleArchiveTabs: StateFlow<Set<ArchiveType>?> = settings.visibleArchiveTabs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val autoCheckUpdateEnabled: StateFlow<Boolean> = settings.autoCheckUpdateEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    // ── 小助手配置 ──

    /** 小助手默认 UID */
    val assistantDefaultUid: StateFlow<String> = settings.assistantDefaultUid
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    /** 小助手默认服务器 */
    val assistantDefaultServer: StateFlow<String> = settings.assistantDefaultServer
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    /** 排行榜自定义昵称（无法通过 UID/服务器查询到玩家信息时使用） */
    val commanderNickname: StateFlow<String> = settings.commanderNickname
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    /** 玩家信息验证状态 */
    private val _playerVerifyState = MutableStateFlow<PlayerVerifyState>(PlayerVerifyState.Idle)
    val playerVerifyState: StateFlow<PlayerVerifyState> = _playerVerifyState.asStateFlow()

    fun setUiStyle(style: UiStyle) {
        viewModelScope.launch { settings.setUiStyle(style) }
    }

    fun setForceDarkTheme(force: Boolean) {
        viewModelScope.launch { settings.setForceDarkTheme(force) }
    }

    fun setDynamicColorEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setDynamicColorEnabled(enabled) }
    }

    fun setHideStatusBar(hide: Boolean) {
        viewModelScope.launch { settings.setHideStatusBar(hide) }
    }

    /** 勾选/取消勾选单个顶栏档案按钮（DataStore 内原子更新，连续点击不丢状态） */
    fun setArchiveTabVisible(type: ArchiveType, visible: Boolean) {
        viewModelScope.launch { settings.setArchiveTabVisible(type, visible) }
    }

    /** 恢复显示全部档案切换按钮 */
    fun showAllArchiveTabs() {
        viewModelScope.launch { settings.setVisibleArchiveTabs(ArchiveType.switcherOrder) }
    }

    fun setAutoCheckUpdateEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setAutoCheckUpdateEnabled(enabled) }
    }

    fun setAssistantDefaultUid(uid: String) {
        viewModelScope.launch { settings.setAssistantDefaultUid(uid) }
    }

    fun setAssistantDefaultServer(server: String) {
        viewModelScope.launch { settings.setAssistantDefaultServer(server) }
    }

    fun setCommanderNickname(nickname: String) {
        viewModelScope.launch { settings.setCommanderNickname(nickname) }
    }

    /** 重置验证状态（UID/服务器变更时调用） */
    fun resetVerifyState() {
        _playerVerifyState.value = PlayerVerifyState.Idle
    }

    /**
     * 验证当前 UID + 服务器能否查询到玩家信息。
     * - 成功：状态为 [PlayerVerifyState.Success]，配置页隐藏昵称输入框
     * - 失败：状态为 [PlayerVerifyState.Failed]，配置页显示昵称输入框
     */
    fun verifyPlayerInfo() {
        val uid = assistantDefaultUid.value.trim()
        val server = assistantDefaultServer.value.trim()
        if (uid.isBlank() || server.isBlank()) {
            _playerVerifyState.value = PlayerVerifyState.Failed("请先填写 UID 和服务器")
            return
        }
        viewModelScope.launch {
            _playerVerifyState.value = PlayerVerifyState.Loading
            val result = assistantRepository.fetchUserDetail(uid, server)
            result.fold(
                onSuccess = { data ->
                    val nick = data.user_info.nickname
                    if (nick.isNotBlank()) {
                        _playerVerifyState.value = PlayerVerifyState.Success(nick)
                    } else {
                        _playerVerifyState.value = PlayerVerifyState.Failed("查询到的玩家昵称为空")
                    }
                },
                onFailure = { e ->
                    _playerVerifyState.value = PlayerVerifyState.Failed(e.message ?: "无法查询到玩家信息")
                }
            )
        }
    }

    // ── 自定义 app 快捷方式 ──

    /** 当前保存的图标类型（DEFAULT=默认，CUSTOM=已创建自定义快捷方式） */
    val appIconType: StateFlow<String> = settings.appIconType
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppIconType.DEFAULT.id)

    /** 自定义图标的内部存储路径 */
    val appCustomIconPath: StateFlow<String> = settings.appCustomIconPath
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    /** 图标选择时间戳 */
    val appIconSelectedAt: StateFlow<Long> = settings.appIconSelectedAt
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    /** 图标操作状态：Idle=空闲，Switching=处理中，Error=失败，Success=成功，NeedSettings=需去系统设置授权 */
    sealed class IconSwitchState {
        object Idle : IconSwitchState()
        object Switching : IconSwitchState()
        data class Error(val message: String) : IconSwitchState()
        data class Success(val message: String) : IconSwitchState()
        object NeedSettings : IconSwitchState()
    }

    private val _iconSwitching = MutableStateFlow<IconSwitchState>(IconSwitchState.Idle)
    val iconSwitching: StateFlow<IconSwitchState> = _iconSwitching.asStateFlow()

    /** 检查当前设备/启动器是否支持自定义快捷方式 */
    private val _isPinShortcutSupported = MutableStateFlow(false)
    val isPinShortcutSupported: StateFlow<Boolean> = _isPinShortcutSupported.asStateFlow()

    init {
        viewModelScope.launch {
            _isPinShortcutSupported.value = appIconManager.isPinShortcutSupported()
        }
    }

    /**
     * 应用自定义快捷方式 — 从相册图片创建桌面快捷方式
     *
     * 流程：
     * 1. 从用户选择的图片 URI 生成裁剪后的自适应图标（432×432 PNG）
     * 2. 通过 [AppIconManager.pinCustomShortcut] 创建/更新桌面快捷方式
     * 3. 根据 [PinShortcutResult] 提供精确反馈：
     *    - [PinShortcutResult.Updated]：静默更新成功
     *    - [PinShortcutResult.WaitingConfirmation]：系统已弹确认框，等待用户操作
     *    - [PinShortcutResult.NotSupported]：引导用户去系统设置授权
     *    - 其它：错误提示
     * 4. 成功时持久化选择 + 自定义路径到 DataStore
     *
     * @param sourceUri 用户从相册选择的图片 URI
     */
    fun applyCustomIcon(sourceUri: Uri) {
        _iconSwitching.value = IconSwitchState.Switching
        viewModelScope.launch {
            val iconPath = withContext(Dispatchers.IO) {
                appIconManager.generateCustomIcon(sourceUri)
            }
            if (iconPath == null) {
                _iconSwitching.value = IconSwitchState.Error("图片处理失败，请选择其它图片")
                return@launch
            }

            val result = withContext(Dispatchers.IO) {
                appIconManager.pinCustomShortcut(iconPath)
            }

            when (result) {
                is PinShortcutResult.Updated -> {
                    settings.setAppIcon(AppIconType.CUSTOM.id, iconPath)
                    _iconSwitching.value = IconSwitchState.Success("图标已更新，桌面快捷方式即将刷新")
                }
                is PinShortcutResult.NotSupported -> {
                    _iconSwitching.value = IconSwitchState.NeedSettings
                }
                is PinShortcutResult.IconNotFound -> {
                    _iconSwitching.value = IconSwitchState.Error("图标文件丢失，请重新选择图片")
                }
                is PinShortcutResult.Failed -> {
                    _iconSwitching.value = IconSwitchState.Error(result.message)
                }
            }
        }
    }

    /**
     * 应用自定义图标 — 从裁剪参数生成图标并创建桌面快捷方式
     *
     * 用户在 ImageCropperScreen 调整裁剪后调用此方法。
     * 流程：
     * 1. 用裁剪参数从原图截取区域 → 缩放到 432×432 PNG
     * 2. 创建/更新桌面快捷方式
     * 3. 成功后回调 [onApplied]（通常用于返回上一页）
     *
     * @param imageUri 原图 URI
     * @param scale 用户缩放倍数
     * @param offsetX/offsetY 用户偏移（px）
     * @param cropBoxSizePx 裁剪框边长（px）
     * @param onApplied 成功回调
     */
    fun applyCustomIconFromBitmap(
        imageUri: Uri,
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        cropBoxSizePx: Float,
        onApplied: () -> Unit
    ) {
        _iconSwitching.value = IconSwitchState.Switching
        viewModelScope.launch {
            val iconPath = withContext(Dispatchers.IO) {
                appIconManager.generateCustomIconWithCrop(
                    sourceUri = imageUri,
                    scale = scale,
                    offsetX = offsetX,
                    offsetY = offsetY,
                    cropBoxSizePx = cropBoxSizePx
                )
            }
            if (iconPath == null) {
                _iconSwitching.value = IconSwitchState.Error("图片处理失败，请重试")
                return@launch
            }

            val result = withContext(Dispatchers.IO) {
                appIconManager.pinCustomShortcut(iconPath)
            }

            when (result) {
                is PinShortcutResult.Updated -> {
                    settings.setAppIcon(AppIconType.CUSTOM.id, iconPath)
                    _iconSwitching.value = IconSwitchState.Success("图标已创建/更新")
                    onApplied()
                }
                is PinShortcutResult.NotSupported -> {
                    _iconSwitching.value = IconSwitchState.NeedSettings
                }
                is PinShortcutResult.IconNotFound -> {
                    _iconSwitching.value = IconSwitchState.Error("图标文件丢失，请重试")
                }
                is PinShortcutResult.Failed -> {
                    _iconSwitching.value = IconSwitchState.Error(result.message)
                }
            }
        }
    }

    /** 打开系统应用详情页，引导用户开启快捷方式权限 */
    fun openShortcutSettings() {
        appIconManager.openAppShortcutSettings()
    }

    /** 清除图标操作状态（UI 显示成功/错误后调用） */
    fun clearIconSwitchingState() {
        _iconSwitching.value = IconSwitchState.Idle
    }

    // ── 诊断与反馈 ──

    /** 诊断概览：崩溃文件数 / 最近崩溃时间 / 日志体积 */
    private val _diagnosticsInfo = MutableStateFlow(DiagnosticsInfo())
    val diagnosticsInfo: StateFlow<DiagnosticsInfo> = _diagnosticsInfo.asStateFlow()

    private val _exportingDiagnostics = MutableStateFlow(false)
    val exportingDiagnostics: StateFlow<Boolean> = _exportingDiagnostics.asStateFlow()

    /** 导出结果文案（成功/失败），UI 消费后调用 [clearDiagnosticsMessage] */
    private val _diagnosticsMessage = MutableStateFlow<String?>(null)
    val diagnosticsMessage: StateFlow<String?> = _diagnosticsMessage.asStateFlow()

    fun refreshDiagnostics() {
        viewModelScope.launch {
            val info = withContext(Dispatchers.IO) {
                DiagnosticsInfo(
                    crashCount = CrashReporter.crashCount(context),
                    lastCrashAt = CrashReporter.latest(context)?.lastModified() ?: 0L,
                    logBytes = AppLog.totalBytes()
                )
            }
            _diagnosticsInfo.value = info
        }
    }

    /**
     * 生成诊断包并通过 [onReady] 交给 UI 启动系统分享。
     *
     * 快照里的敏感 key 已由 [PlayerSettingsDataStore.diagnosticSnapshot] 打码；
     * 整个过程（收集 + zip）在 IO 线程，完成后主线程回调。
     */
    fun exportDiagnostics(onReady: (android.content.Intent) -> Unit) {
        if (_exportingDiagnostics.value) return
        _exportingDiagnostics.value = true
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val snapshot = settings.diagnosticSnapshot()
                    DiagnosticsExporter.build(context, snapshot)
                }
            }
            _exportingDiagnostics.value = false
            result
                .onSuccess { file ->
                    _diagnosticsMessage.value = "诊断包已生成（${file.length() / 1024} KB）"
                    onReady(DiagnosticsExporter.shareIntent(context, file))
                    refreshDiagnostics()
                }
                .onFailure { e ->
                    AppLog.e(TAG, "exportDiagnostics failed", e)
                    _diagnosticsMessage.value = "导出失败：${e.message ?: "未知错误"}"
                }
        }
    }

    fun clearDiagnostics() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                CrashReporter.clear(context)
                AppLog.clear()
                AppLog.i(TAG, "diagnostics cleared by user")
            }
            _diagnosticsMessage.value = "诊断日志已清空"
            refreshDiagnostics()
        }
    }

    fun clearDiagnosticsMessage() {
        _diagnosticsMessage.value = null
    }
}

/** 诊断概览数据（设置页展示） */
data class DiagnosticsInfo(
    val crashCount: Int = 0,
    val lastCrashAt: Long = 0L,
    val logBytes: Long = 0L
)
