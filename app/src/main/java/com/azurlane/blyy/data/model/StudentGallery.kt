package com.azurlane.blyy.data.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/**
 * 角色/学生立绘画廊 — 支持任意数量分类标签。
 *
 * 名字沿用 `StudentGallery`（蔚蓝档案最早接入这份结构），现在同时承载
 * 蓝色星原旅谣（立绘 / 头像 / 其他）的图集，因此是可序列化的通用模型：
 * 图集结果会按 `ship_cache.galleryJson` 落库，断网后仍可翻看。
 */
@Immutable
@Serializable
data class StudentGallery(
    val studentName: String,
    val tabs: List<StudentGalleryTab> = emptyList()
) {
    companion object {
        /** 学生立绘分类标签定义（顺序固定） */
        val TAB_NAMES = listOf(
            "官方介绍",
            "回忆大厅",
            "设定集-日文",
            "设定集-繁中",
            "本家画",
            "官方衍生",
            "表情",
            "视频"
        )

        /** HTML header-container id 与标签名的映射 */
        val TAB_ID_MAP = mapOf(
            "gfjs" to "官方介绍",
            "hydt" to "回忆大厅",
            "sdj-jp" to "设定集-日文",
            "sdj-cn" to "设定集-繁中",
            "yhs" to "本家画",
            "gfys" to "官方衍生",
            "emoji" to "表情",
            "video" to "视频"
        )
    }
}

@Immutable
@Serializable
data class StudentGalleryTab(
    val name: String,
    val images: List<StudentGalleryImage> = emptyList(),
    val videos: List<StudentGalleryVideo> = emptyList()
) {
    val isEmpty: Boolean get() = images.isEmpty() && videos.isEmpty()
    val totalCount: Int get() = images.size + videos.size
}

@Immutable
@Serializable
data class StudentGalleryImage(
    val url: String,
    val description: String = ""
)

@Immutable
@Serializable
data class StudentGalleryVideo(
    val url: String,
    val title: String = "",
    val description: String = "",
    val coverUrl: String = ""
)
