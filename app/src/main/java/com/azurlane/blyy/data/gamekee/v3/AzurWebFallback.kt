package com.azurlane.blyy.data.gamekee.v3

import android.content.Context
import android.util.Log
import com.azurlane.blyy.data.model.ArchiveFacets
import com.azurlane.blyy.data.model.FacetGroup
import com.azurlane.blyy.data.model.FacetValue
import com.azurlane.blyy.data.model.Ship
import com.azurlane.blyy.util.WebViewHtmlFetcher
import com.azurlane.blyy.viewmodel.ArchiveType
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * 网页渲染兜底：API 不可用时，用 WebView 渲染 `v3.gamekee.com/azur/database`
 * 再从 DOM 里捞角色列表。
 *
 * 为什么还需要这条老路：
 * - 主路径是 [GamekeeV3Api]（结构化 JSON，快且稳），但接口一旦改版/临时 4xx，
 *   App 不应该整个档案变空；
 * - 渲染后的列表页里，角色卡片带 `href=/azur/codex/{id}`、`data-stars`、
 *   主属性图标 `alt`、名字 `<h2>` —— 足以还原一份**降级但可用**的列表。
 *
 * 已知局限（刻意接受，不在这里绕）：
 * - 只覆盖**角色图鉴**：奇波图鉴的卡片是 `<button>`（详情走弹层，没有 href），
 *   DOM 里拿不到 id，无法还原条目；API 恢复后奇波会自动回来。
 * - 星级/主属性只有一个维度，不像接口那样带完整 classification。
 *
 * 解析逻辑做成纯函数 [parseCharacters]，可以用离线 HTML 夹具做单元测试。
 */
object AzurWebFallback {

    private const val TAG = "AzurWebFallback"

    /** 图鉴页（角色图鉴默认页）；`?catalog=` 之类参数不影响默认渲染 */
    const val CATALOG_URL = "https://v3.gamekee.com/azur/database"

    private const val CONTENT_SELECTOR = "a.azur-list-card"

    suspend fun fetchCharacters(context: Context): List<Ship> {
        Log.d(TAG, "API 不可用，改用 WebView 渲染兜底：$CATALOG_URL")
        val html = WebViewHtmlFetcher.fetchRenderedHtmlWithCache(
            context = context,
            url = CATALOG_URL,
            waitMs = 20000L,
            contentSelector = CONTENT_SELECTOR
        )
        val ships = parseCharacters(html)
        if (ships.isEmpty()) {
            // 缓存里可能是一份渲染未完成的 HTML —— 清掉，避免下次继续命中空壳
            WebViewHtmlFetcher.invalidateCache(CATALOG_URL)
            error("网页兜底解析未拿到任何角色（页面结构可能已变更）")
        }
        Log.d(TAG, "网页兜底解析成功：${ships.size} 个角色")
        return ships
    }

    /**
     * 从渲染后的图鉴页 HTML 解析角色列表。
     *
     * 卡片结构（2026-12 实测）：
     * ```html
     * <a href="/azur/codex/{id}" class="catalog-card catalog-generic-card azur-list-card"
     *    data-stars="4">
     *   <div class="catalog-art azur-list-avatar">
     *     <div class="azur-list-avatar-clip"><div class="azur-list-artwork">
     *       <img src="https://cdnimg-v2.gamekee.com/...png?x-image-process=..." alt="枫糖">
     *     </div></div>
     *     <span class="azur-list-attributes">
     *       <img alt="光属性" title="主属性：光属性" src="...">
     *     </span>
     *   </div>
     *   <div class="catalog-card-info"><h2>枫糖</h2></div>
     * </a>
     * ```
     */
    fun parseCharacters(html: String, catalogName: String = "角色图鉴"): List<Ship> {
        if (html.isBlank()) return emptyList()
        val doc: Document = Jsoup.parse(html)
        return doc.select("a.azur-list-card").mapNotNull { card ->
            val href = card.attr("href")
            if (!href.contains("/codex/")) return@mapNotNull null
            val businessId = href.substringAfterLast('/').substringBefore('?')
            if (businessId.isBlank()) return@mapNotNull null

            val name = card.selectFirst("div.catalog-card-info h2")?.text()?.trim()
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                ?: return@mapNotNull null
            if (name.isBlank()) return@mapNotNull null

            val avatar = AzurMapper.cleanImageUrl(
                card.selectFirst("div.azur-list-artwork img")?.attr("src")
                    ?: card.selectFirst("img")?.attr("src")
                    ?: ""
            )
            val stars = card.attr("data-stars").trim()
            // 主属性：优先 alt（"光属性"），缺失时退 title（"主属性：光属性"）并去掉前缀。
            // jsoup 的 attr() 永不返回 null，直接把 title 当取值会把 "主属性：光属性"
            // 写进筛选维度，导致面板里出现一个永远筛不出东西的选项。
            val attrImg = card.selectFirst("span.azur-list-attributes img")
            val element = attrImg?.attr("alt")?.trim().orEmpty().ifBlank {
                attrImg?.attr("title")?.trim().orEmpty()
                    .substringAfterLast('：')
                    .substringAfterLast(':')
                    .trim()
            }

            val groups = buildList {
                add(
                    FacetGroup(
                        key = AzurMapper.KEY_CATALOG,
                        label = "图鉴",
                        values = listOf(FacetValue(text = catalogName, value = "character"))
                    )
                )
                if (stars.isNotBlank() && stars != "0") {
                    add(
                        FacetGroup(
                            key = AzurMapper.KEY_RARITY,
                            label = "稀有度",
                            values = listOf(FacetValue(text = "${stars}星", value = "${stars}星"))
                        )
                    )
                }
                if (element.isNotBlank()) {
                    add(
                        FacetGroup(
                            key = AzurMapper.KEY_ELEMENT,
                            label = "主属性",
                            values = listOf(FacetValue(text = element, value = element))
                        )
                    )
                }
            }

            Ship(
                name = name,
                avatarUrl = avatar,
                borderUrl = null,
                link = GamekeeV3Api.BASE_URL + "/azur/codex/" + businessId,
                type = catalogName,
                rarity = if (stars.isBlank() || stars == "0") "" else "${stars}星",
                faction = element.ifEmpty { catalogName },
                extra = businessId,
                archiveType = ArchiveType.AZUR.name,
                filterData = ArchiveFacets(groups).toJson()
            )
        }.distinctBy { it.name }
    }
}
