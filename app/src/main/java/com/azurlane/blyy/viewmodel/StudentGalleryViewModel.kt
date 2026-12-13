package com.azurlane.blyy.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azurlane.blyy.data.local.ShipDao
import com.azurlane.blyy.data.model.StudentGallery
import com.azurlane.blyy.data.repository.AzurRepository
import com.azurlane.blyy.data.repository.ShipRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class StudentGalleryState(
    val isLoading: Boolean = false,
    val gallery: StudentGallery? = null,
    val error: String? = null,
    val selectedTabIndex: Int = 0
)

/**
 * 立绘图集页 ViewModel。
 *
 * 同时服务两份 gamekee 档案：
 * - [loadGallery]：蔚蓝档案学生（旧站 SPA + WebView 渲染抓 DOM）；
 * - [loadAzurGallery]：蓝色星原旅谣（v3 结构化接口，秒开）。
 *
 * 两边输出的都是同一份 [StudentGallery] 结构，页面无需分叉。
 *
 * 链接缺失自愈：从详情页跳进来时只带得出名字，旧的调用方会传空链接，
 * 结果 WebView/接口拿着空串去打网络（历史缺陷：详情页 → 图集永远是空页）。
 * 这里在为空时用 [ShipDao] 回查库里存的详情页地址，从任何入口进来都能自愈。
 */
@HiltViewModel
class StudentGalleryViewModel @Inject constructor(
    private val shipRepository: ShipRepository,
    private val azurRepository: AzurRepository,
    private val shipDao: ShipDao
) : ViewModel() {

    private val _state = MutableStateFlow(StudentGalleryState())
    val state: StateFlow<StudentGalleryState> = _state.asStateFlow()

    /** 最近一次请求的条目名：用于在只给了名字（没给链接）时回查数据库 */
    private var currentShipName: String = ""

    fun loadGallery(studentName: String, rawStudentLink: String) {
        currentShipName = studentName
        viewModelScope.launch {
            _state.value = StudentGalleryState(isLoading = true)
            try {
                val studentLink = rawStudentLink.ifBlank {
                    runCatching {
                        shipDao.getShipByName(studentName, ArchiveType.STUDENT.name)?.link
                    }.getOrNull().orEmpty()
                }
                if (studentLink.isBlank()) {
                    _state.value = StudentGalleryState(
                        isLoading = false,
                        error = "缺少学生页地址，请从图鉴重新进入"
                    )
                    return@launch
                }
                val gallery = shipRepository.fetchStudentGallery(studentLink)
                // 自动选择第一个有内容的 tab
                val firstNonEmptyIndex = gallery.tabs.indexOfFirst { !it.isEmpty }
                _state.value = StudentGalleryState(
                    isLoading = false,
                    gallery = gallery,
                    selectedTabIndex = if (firstNonEmptyIndex >= 0) firstNonEmptyIndex else 0
                )
            } catch (e: Exception) {
                _state.value = StudentGalleryState(
                    isLoading = false,
                    error = e.message ?: "加载学生立绘失败"
                )
            }
        }
    }

    /**
     * 星原档案图集（立绘 / 头像 / 其他）。
     *
     * @param rawEntryUrl codex 详情页 URL，末段即 businessId；为空时按名字回查数据库
     */
    fun loadAzurGallery(shipName: String, rawEntryUrl: String) {
        currentShipName = shipName
        viewModelScope.launch {
            _state.value = StudentGalleryState(isLoading = true)
            try {
                val entryUrl = rawEntryUrl.ifBlank {
                    runCatching { shipDao.getShipByName(shipName, ArchiveType.AZUR.name)?.link }
                        .getOrNull().orEmpty()
                }
                if (entryUrl.isBlank()) {
                    _state.value = StudentGalleryState(
                        isLoading = false,
                        error = "缺少条目地址，请从图鉴重新进入"
                    )
                    return@launch
                }
                val businessId = azurRepository.businessIdOfUrl(entryUrl)
                val gallery = azurRepository.loadGallery(shipName, businessId)
                val firstNonEmptyIndex = gallery.tabs.indexOfFirst { !it.isEmpty }
                _state.value = StudentGalleryState(
                    isLoading = false,
                    gallery = gallery.copy(studentName = gallery.studentName.ifBlank { shipName }),
                    selectedTabIndex = if (firstNonEmptyIndex >= 0) firstNonEmptyIndex else 0,
                    error = if (gallery.tabs.isEmpty()) "该条目暂无图集资源" else null
                )
            } catch (e: Exception) {
                _state.value = StudentGalleryState(
                    isLoading = false,
                    error = e.message ?: "加载图集失败"
                )
            }
        }
    }

    fun selectTab(index: Int) {
        _state.value = _state.value.copy(selectedTabIndex = index)
    }
}
