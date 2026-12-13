package com.azurlane.blyy.data.gamekee.v3

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * gamekee v3（`v3.gamekee.com`）Wiki JSON 接口的传输层模型。
 *
 * 与旧版 `www.gamekee.com` 的区别：旧站是服务端渲染 + Vue 局部水合，只能靠
 * WebView 渲染后抓 DOM；v3 站点是纯 SPA，但页面所需的**全部数据都通过
 * `/api/games/{domain}/...` 的 JSON 接口下发**（前端仅负责渲染）。因此这里直接
 * 走接口取结构化数据——不启动 WebView、不解析 HTML，速度快一到两个数量级，
 * 而且字段是稳定的业务字段而不是渲染结果的类名。
 *
 * 容错策略：所有字段都有默认值 + `ignoreUnknownKeys`。站点随时可能加字段，
 * 缺字段时退化为空串/空列表，绝不让一次改版把整个档案打挂。
 */
@Serializable
data class V3GameDisplay(
    val game: V3Game = V3Game()
)

@Serializable
data class V3Game(
    val key: String = "",
    val name: String = "",
    val domain: String = "",
    val icon: String = "",
    @SerialName("coverUrl") val coverUrl: String = "",
    val status: String = ""
)

/** `/api/games/{domain}/catalogs/navigation` 的响应：图鉴清单（角色图鉴/奇波图鉴…） */
@Serializable
data class V3CatalogNavigation(
    val catalogs: List<V3Catalog> = emptyList(),
    val catalogRoutes: List<V3CatalogRoute> = emptyList()
)

@Serializable
data class V3Catalog(
    val catalogKey: String = "",
    val name: String = "",
    val adapterKey: String = "",
    /** 详情页路由前缀：`/azur/t{n}`（为空时走 `/azur/codex/{businessId}`） */
    val detailPrefix: String = "",
    /** `standalone` = 独立详情页；`modal` = 弹层详情（v3 目前两者都走 codex 路由） */
    val displayMode: String = "",
    val iconUrl: String = "",
    val sourceUrl: String = ""
)

@Serializable
data class V3CatalogRoute(
    val businessId: String = "",
    val catalogKey: String = "",
    val catalogType: String = "",
    val routeSlug: String = "",
    val isDefault: Boolean = false,
    val sortOrder: Int = 0
)

/** `/api/games/{domain}/catalogs/{catalogKey}/generic/items` 的响应 */
@Serializable
data class V3CatalogItems(
    val catalogKey: String = "",
    val gameKey: String = "",
    val items: List<V3Item> = emptyList()
)

/**
 * 图鉴条目（列表页粒度）。
 *
 * [businessId] 是条目在 v3 站内的稳定短 id（详情页 `/azur/codex/{businessId}`），
 * 也是详情接口 `catalog-entries/{businessId}` 的主键——比名字更可靠（重名/改名不怕）。
 */
@Serializable
data class V3Item(
    val businessId: String = "",
    val id: String = "",
    val name: String = "",
    /** 列表头像（cdnimg-v2）：角色为立绘缩略图，奇波为宠物图 */
    val image: String = "",
    /** 稀有度星数（角色有，奇波为空） */
    val azurStars: String = "",
    /** 主属性等标签（`{icon,label,name}` 数组），缺 classification 时兜底 */
    val azurAttributes: List<V3Attribute> = emptyList(),
    /** 数据驱动的筛选维度（稀有度/主属性/定位…） */
    val directoryClassification: List<V3FacetGroup> = emptyList(),
    val description: String = "",
    val sourceId: String = "",
    val updatedAt: String = ""
)

@Serializable
data class V3Attribute(
    val icon: String = "",
    val label: String = "",
    val name: String = ""
)

@Serializable
data class V3FacetGroup(
    val key: String = "",
    val label: String = "",
    val values: List<V3FacetValue> = emptyList()
)

@Serializable
data class V3FacetValue(
    val text: String = "",
    val value: String = ""
)
