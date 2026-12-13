package com.azurlane.blyy.data.gamekee.v3

import com.azurlane.blyy.data.model.ArchiveFacets
import com.azurlane.blyy.data.model.FacetGroup
import com.azurlane.blyy.data.model.FacetValue
import com.azurlane.blyy.data.model.Ship
import com.azurlane.blyy.data.model.ShipDetail
import com.azurlane.blyy.data.model.SkillRow
import com.azurlane.blyy.data.model.StatRow
import com.azurlane.blyy.data.model.StudentGallery
import com.azurlane.blyy.data.model.StudentGalleryImage
import com.azurlane.blyy.data.model.StudentGalleryTab
import com.azurlane.blyy.data.model.VoiceLine
import com.azurlane.blyy.viewmodel.ArchiveType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * gamekee v3 数据 → App 领域模型的纯函数映射层。
 *
 * 为什么单独成文件：映射规则（哪些字段进 [Ship] 的哪个筛选槽位、详情页的
 * 属性/技能/语音怎么拼）是这个适配器的全部业务逻辑，把它与网络、缓存、UI
 * 解耦后，可以直接拿真实的接口 JSON 做单元测试（见 `AzurMapperTest`），
 * 而不需要设备、也不需要网络。
 *
 * **容错是这里的核心要求**，原因有二：
 * 1. 详情接口按图鉴模板返回不同字段（角色 `asoraVoices/skills/azurSections`，
 *    奇波 `sections/media`），字段缺失是常态而非异常；
 * 2. 站点仍在迭代（`schemaVersion` 字段已经出现），新字段会不断加入。
 * 因此所有取值都走「多候选键 + 空安全」读取，任何一段缺失只影响那一段。
 */
object AzurMapper {

    /** 条目详情映射结果：详情页 + 语音 + 图集（三份 UI 数据一次拿到） */
    data class AzurEntry(
        val businessId: String = "",
        val name: String = "",
        val catalogName: String = "",
        val detail: ShipDetail = ShipDetail(),
        val voices: List<VoiceLine> = emptyList(),
        val gallery: StudentGallery = StudentGallery(studentName = "")
    )

    // ── 列表映射 ──

    /**
     * 图鉴条目 → [Ship]。
     *
     * 槽位约定（与碧蓝/学生档案保持同一套语义，图鉴筛选面板才能通用）：
     * - `type`    ← 战斗定位（角色）/ 战斗特色（奇波）
     * - `rarity`  ← 稀有度（“5星”）
     * - `faction` ← 主属性（“风属性”）
     * - `extra`   ← businessId（详情接口主键）
     * - `link`    ← codex 详情页 URL（「去 Wiki」直达）
     * - `filterData` ← 完整维度 JSON（含“图鉴”维度，用来区分角色/奇波）
     */
    fun toShip(
        item: V3Item,
        catalog: V3Catalog,
        domain: String = GamekeeV3Api.AZUR_DOMAIN
    ): Ship {
        val facets = facetsOf(item, catalog)
        val rarity = facets.firstOrNull { it.key == KEY_RARITY }?.values?.firstOrNull()?.text
            ?: item.azurStars.takeIf { it.isNotBlank() }?.let { "${it}星" }
            ?: ""
        val element = facets.firstOrNull { it.key == KEY_ELEMENT }?.values?.firstOrNull()?.text
            ?: item.azurAttributes.firstOrNull()?.name
            ?: ""
        val role = facets.firstOrNull { it.key == KEY_ROLE }?.values?.firstOrNull()?.text
            ?: ""

        return Ship(
            name = item.name.trim(),
            avatarUrl = cleanImageUrl(item.image),
            borderUrl = null,
            link = GamekeeV3Api.BASE_URL + "/" + domain + "/codex/" + item.businessId,
            // 维度缺失时留空而不是塞图鉴名：否则卡片会显示「奇波图鉴 · 奇波图鉴」，
            // 还会把"图鉴名"当成主属性选项污染筛选面板
            type = role,
            rarity = rarity,
            faction = element,
            extra = item.businessId,
            archiveType = ArchiveType.AZUR.name,
            filterData = ArchiveFacets(facets).toJson()
        )
    }

    /**
     * 把一个条目的筛选维度抽出为 [FacetGroup] 列表。
     *
     * 首组固定是「图鉴」（角色图鉴 / 奇波图鉴）：两份图鉴的条目共用一张表，
     * 没有这个维度用户无法只看出角色。
     */
    fun facetsOf(item: V3Item, catalog: V3Catalog): List<FacetGroup> {
        val groups = mutableListOf<FacetGroup>()
        if (catalog.name.isNotBlank()) {
            groups += FacetGroup(
                key = KEY_CATALOG,
                label = "图鉴",
                values = listOf(FacetValue(text = catalog.name, value = catalog.catalogKey))
            )
        }
        item.directoryClassification.forEach { raw ->
            if (raw.key.isBlank()) return@forEach
            val values = raw.values
                .filter { it.text.isNotBlank() }
                .map { FacetValue(text = it.text.trim(), value = it.value.ifBlank { it.text }) }
            if (values.isEmpty()) return@forEach
            // 同一 key 在个别条目上会重复出现（例如“主属性”+“属性”），合并去重
            val existing = groups.indexOfFirst { it.key == raw.key }
            if (existing >= 0) {
                val merged = (groups[existing].values + values).distinctBy { it.text }
                groups[existing] = groups[existing].copy(values = merged)
            } else {
                groups += FacetGroup(
                    key = raw.key,
                    label = raw.label.ifBlank { raw.key },
                    values = values.distinctBy { it.text }
                )
            }
        }
        // 没有 classification 的条目（服务端偶发缺字段）用 azurAttributes 兜底，
        // 否则该条目在所有维度上都是"无数据"，筛选面板里会凭空消失。
        // 注意：这里必须走与上面相同的"按 key 合并"路径——一个条目可能同时有
        // 「主属性 / 副属性」，若各建一组同 key 维度，筛选面板会把两组的取值
        // 并成一份选项，而匹配只看第一组，点第二组的选项永远筛不出东西。
        if (groups.count { it.key != KEY_CATALOG } == 0) {
            item.azurAttributes.forEach { attr ->
                if (attr.name.isBlank()) return@forEach
                val key = when (attr.label) {
                    "副属性" -> "element2"
                    else -> KEY_ELEMENT
                }
                val value = FacetValue(text = attr.name.trim(), value = attr.name.trim())
                val existing = groups.indexOfFirst { it.key == key }
                if (existing >= 0) {
                    groups[existing] = groups[existing].copy(
                        values = (groups[existing].values + value).distinctBy { it.text }
                    )
                } else {
                    groups += FacetGroup(
                        key = key,
                        label = attr.label.ifBlank { "属性" },
                        values = listOf(value)
                    )
                }
            }
        }
        return groups
    }

    // ── 详情映射 ──

    /**
     * 详情接口响应 → [AzurEntry]。
     *
     * @param detailRoot 整个响应体（含 `entry.summary` / `entry.detail` / `entry.catalog`）
     * @param fallbackName 列表里已知的名字，用于详情缺 `name` 时兜底
     */
    fun toEntry(detailRoot: JsonObject, fallbackName: String = ""): AzurEntry {
        val entry = detailRoot.obj("entry")
        val summary = entry?.obj("summary")
        val detail = entry?.obj("detail")
        val catalog = entry?.obj("catalog")

        val businessId = (summary?.str("businessId") ?: "").ifBlank {
            detailRoot.str("targetBusinessId") ?: ""
        }
        val name = (summary?.str("name") ?: "").ifBlank {
            (detail?.str("name") ?: "").ifBlank { fallbackName }
        }
        val kicker = detail?.str("kicker") ?: (catalog?.str("name") ?: "")

        val sections = collectSections(detail)
        val profileSection = sections.firstOrNull { it.id == "profile" }

        val story = firstNonBlank(
            detail?.str("story"),
            profileSection?.text
        )
        val quote = profileSection?.quote ?: (detail?.str("quote") ?: "")

        val profile = buildProfile(detail, profileSection)
        val stats = buildStats(detail, sections)
        val skills = buildSkills(detail)
        val voices = buildVoices(detail)
        val gallery = buildGallery(detail)

        val shipDetail = ShipDetail(
            cv = "",
            illustrator = "",
            stats = stats,
            skills = skills,
            equipment = emptyList(),
            acquire = "",
            profile = profile,
            story = story,
            quote = quote,
            title = kicker,
            profileTitle = profileSection?.title.orEmpty(),
            fetchedAt = System.currentTimeMillis()
        )

        return AzurEntry(
            businessId = businessId,
            name = name,
            catalogName = catalog?.str("name") ?: "",
            detail = shipDetail,
            voices = voices,
            gallery = gallery.copy(studentName = name)
        )
    }

    // ── 详情子结构 ──

    /** 统一的段落结构：角色用 `azurSections`，奇波用 `sections`，两者字段形状一致 */
    private data class Section(
        val id: String,
        val title: String,
        val text: String,
        val quote: String,
        val fields: Map<String, String>,
        val levelStats: JsonObject?,
        val tables: JsonArray?
    )

    private fun collectSections(detail: JsonObject?): List<Section> {
        val array = detail?.arr("azurSections") ?: detail?.arr("sections") ?: return emptyList()
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            Section(
                id = obj.str("id") ?: "",
                title = obj.str("title") ?: "",
                text = obj.str("text") ?: "",
                quote = obj.str("quote") ?: "",
                fields = obj.obj("fields")?.let { flattenFields(it) } ?: emptyMap(),
                levelStats = obj.obj("level_stats"),
                tables = obj.arr("tables")
            )
        }
    }

    /** `fields` 的值可能是字符串、字符串数组、或 `[{name,value}]` 数组 —— 统一压成文本 */
    private fun flattenFields(fields: JsonObject): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fields.forEach { (key, value) ->
            val text = flattenValue(value)
            if (text.isNotBlank()) out[key] = text
        }
        return out
    }

    private fun flattenValue(value: JsonElement): String = when (value) {
        is JsonPrimitive -> value.contentOrNull.orEmpty()
        is JsonArray -> value.joinToString(" / ") { flattenValue(it) }.trim('.', ' ')
        is JsonObject -> {
            val name = value.str("name")
            val v = value.str("value")
            when {
                name != null && v != null -> "$name $v"
                name != null -> name
                v != null -> v
                else -> ""
            }
        }
        else -> ""
    }

    /**
     * 资料栏：优先用 `asoraProfile`（角色，服务端已排好序且带图标），
     * 否则回退 `traits`（主属性/副属性/定位/所属）与 profile 段落 fields（奇波）。
     */
    private fun buildProfile(detail: JsonObject?, profileSection: Section?): List<StatRow> {
        val rows = LinkedHashMap<String, String>()

        fun put(label: String, value: String) {
            val key = label.trim()
            val text = value.trim()
            if (key.isNotEmpty() && text.isNotEmpty() && key !in rows) rows[key] = text
        }

        detail?.arr("traits")?.forEach { element ->
            val obj = element as? JsonObject ?: return@forEach
            put(obj.str("label") ?: "", obj.str("name") ?: "")
        }
        detail?.arr("asoraProfile")?.forEach { element ->
            val obj = element as? JsonObject ?: return@forEach
            put(obj.str("label") ?: "", obj.str("value") ?: "")
        }
        profileSection?.fields?.forEach { (label, value) -> put(label, value) }

        return rows.map { StatRow(label = it.key, value = it.value) }
    }

    /**
     * 属性表：优先 `stats`（角色，Lv.1 面板值），否则从段落里的
     * `level_stats.attributes` 取初始值（奇波）。
     *
     * 单位补齐：`stats` 里的百分比类属性（暴击率/会心率）**不带** `unit` 字段，
     * 单位只出现在 `level_stats.attributes` 上。只按 `stats` 渲染会得到「暴击率 5」，
     * 玩家无法区分 5 与 5%——所以这里用同名属性把单位补回来。
     */
    private fun buildStats(detail: JsonObject?, sections: List<Section>): List<StatRow> {
        val rows = mutableListOf<StatRow>()
        // 同名属性只保留第一条：LazyColumn 的 key 用 label，重复 key 会直接抛
        // "Key was already used" 让详情页崩溃；业务上重复行也没有意义
        val seen = mutableSetOf<String>()
        val units = unitByName(sections)
        detail?.arr("stats")?.forEach { element ->
            val obj = element as? JsonObject ?: return@forEach
            val label = obj.str("label") ?: return@forEach
            if (!seen.add(label)) return@forEach
            val value = obj.str("value") ?: obj.num("value")?.toString() ?: return@forEach
            val unit = obj.str("unit").orEmpty().ifEmpty { units[label].orEmpty() }
            // 值里已经带了单位就不要再拼一次（否则会出现 "5%%"）
            val withUnit = if (unit.isNotBlank() && !value.endsWith(unit)) value + unit else value
            rows += StatRow(label = label, value = withUnit)
        }
        if (rows.isNotEmpty()) return rows

        val attributes = sections.firstOrNull { it.id == "level-stats" }
            ?.levelStats?.arr("attributes") ?: return rows
        attributes.forEach { element ->
            val obj = element as? JsonObject ?: return@forEach
            val label = obj.str("name") ?: return@forEach
            val unit = obj.str("unit").orEmpty()
            val single = obj.str("value") ?: obj.num("value")?.toString()
            val first = single ?: (obj.arr("values")?.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull })
            if (first != null) rows += StatRow(label = label, value = first + unit)
        }
        return rows
    }

    /** 从 `level_stats.attributes` 收集「属性名 → 单位」映射（只收有单位的） */
    private fun unitByName(sections: List<Section>): Map<String, String> {
        val out = mutableMapOf<String, String>()
        sections.forEach { section ->
            section.levelStats?.arr("attributes")?.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val name = obj.str("name") ?: return@forEach
                val unit = obj.str("unit").orEmpty()
                if (unit.isNotBlank()) out[name] = unit
            }
        }
        return out
    }

    private fun buildSkills(detail: JsonObject?): List<SkillRow> {
        val array = detail?.arr("skills") ?: return emptyList()
        val seen = mutableSetOf<String>()
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val name = obj.str("name") ?: return@mapNotNull null
            // 同技能名只留第一条：详情页 LazyColumn 的 key 是技能名
            if (name.isBlank() || !seen.add(name)) return@mapNotNull null
            // ranks 是各等级（1/2/3…）的描述文本，默认展示初始等级即第一档
            val description = obj.arr("ranks")
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.firstOrNull { it.isNotBlank() }
                ?: obj.str("description").orEmpty()
            SkillRow(
                name = name.trim(),
                description = description.trim(),
                iconUrl = cleanImageUrl(obj.str("icon").orEmpty()),
                badge = ""
            )
        }
    }

    private fun buildVoices(detail: JsonObject?): List<VoiceLine> {
        val voices = detail?.arr("asoraVoices") ?: return emptyList()
        return voices.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val audio = cleanAssetUrl(obj.str("audio").orEmpty())
            val content = obj.str("content").orEmpty()
            if (audio.isBlank() && content.isBlank()) return@mapNotNull null
            VoiceLine(
                skinName = "默认",
                scene = obj.str("text").orEmpty().ifBlank { "语音" },
                dialogue = content,
                audioUrlCn = audio,
                audioUrlJp = ""
            )
        }
    }

    /**
     * 图集：角色取 `azurMedia.images` + `portrait`，奇波取 `media` 里所有的 https 图。
     *
     * 分档规则按资源名（`path`）而不是固定下标——服务端加图/换序都不会串档：
     * `hero_l` / `hero_get` / 立绘 → 「立绘」；`hero_s` / `head_big` / `hero_m` → 「头像」。
     */
    private fun buildGallery(detail: JsonObject?): StudentGallery {
        val entries = LinkedHashMap<String, MutableList<StudentGalleryImage>>()

        fun add(tab: String, url: String, desc: String) {
            if (url.isBlank()) return
            entries.getOrPut(tab) { mutableListOf() } += StudentGalleryImage(url = url, description = desc)
        }

        val media = detail?.obj("azurMedia")
        if (media != null) {
            media.obj("portrait")?.let { portrait ->
                add(TAB_ILLUSTRATION, cleanImageUrl(portrait.str("url").orEmpty()), "全身立绘")
            }
            media.arr("images")?.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val url = cleanImageUrl(obj.str("url").orEmpty())
                if (url.isBlank()) return@forEach
                val path = obj.str("path").orEmpty()
                val tab = when {
                    path.contains("hero_l") || path.contains("hero_get") -> TAB_ILLUSTRATION
                    path.contains("hero_s") || path.contains("head_big") ||
                        path.contains("hero_m") -> TAB_AVATAR
                    else -> TAB_OTHER
                }
                add(tab, url, path.substringAfterLast('/'))
            }
        }

        // 奇波模板：media 是 {card:{...}, icons:{...}} 的嵌套对象，递归收 https 图
        detail?.obj("media")?.let { petMedia ->
            collectUrls(petMedia).forEachIndexed { index, url ->
                add(TAB_ILLUSTRATION, url, "奇波图 ${index + 1}")
            }
        }

        // 素材图（材料图标）归到「其他」，同样按模板无关的方式收集
        detail?.obj("azurIcons")?.obj("materials")?.let { materials ->
            var count = 0
            materials.forEach { (_, value) ->
                val url = cleanImageUrl((value as? JsonPrimitive)?.contentOrNull.orEmpty())
                if (url.isNotBlank() && count < MAX_EXTRA_IMAGES) {
                    add(TAB_OTHER, url, "材料 $count")
                    count++
                }
            }
        }

        val tabs = listOf(TAB_ILLUSTRATION, TAB_AVATAR, TAB_OTHER).mapNotNull { tabName ->
            val images = entries[tabName]?.distinctBy { it.url } ?: return@mapNotNull null
            if (images.isEmpty()) null else StudentGalleryTab(name = tabName, images = images)
        }
        return StudentGallery(studentName = "", tabs = tabs)
    }

    /** 递归收集 JSON 里所有以 https 开头、看起来像图片的 url（去重，保持出现顺序） */
    private fun collectUrls(element: JsonElement): List<String> {
        val out = LinkedHashSet<String>()
        fun walk(node: JsonElement) {
            when (node) {
                is JsonObject -> {
                    node.forEach { (key, value) ->
                        if (key == "url" && value is JsonPrimitive) {
                            val url = value.contentOrNull.orEmpty()
                            if (url.startsWith("https://") && isImageUrl(url)) out += url
                        } else {
                            walk(value)
                        }
                    }
                }
                is JsonArray -> node.forEach { walk(it) }
                else -> Unit
            }
        }
        walk(element)
        return out.toList()
    }

    /**
     * 音频直链：只校验 https，**保留** query。
     *
     * 与图片不同，音频地址未来可能带签名参数（`?token=…`），清掉 query 会直接 403。
     */
    fun cleanAssetUrl(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("https://")) trimmed else ""
    }

    private fun isImageUrl(url: String): Boolean {
        val lower = url.lowercase()
        return IMAGE_EXTENSIONS.any { lower.contains(it) }
    }

    // ── 工具 ──

    /**
     * 清掉 CDN 的图片处理参数，并要求必须是 https 直链。
     *
     * `?x-image-process=image/format,webp` 这类参数对 Coil 是纯噪音：既让
     * 磁盘缓存键随参数抖动，也可能让 CDN 返回 webp 而非原图（详情页需要原图尺寸）。
     *
     * 只接受 `https://`：v3 的详情 JSON 里混着开发环境的站内地址
     * （`http://10.22.11.49/g/azur-promilia/...`），它们在任何用户设备上都不可达，
     * 混进图集只会得到一排加载失败的灰块。
     */
    fun cleanImageUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val withoutQuery = trimmed.substringBefore("?")
        return if (withoutQuery.startsWith("https://")) withoutQuery else ""
    }

    private fun firstNonBlank(vararg candidates: String?): String =
        candidates.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

    private val IMAGE_EXTENSIONS = listOf(".png", ".jpg", ".jpeg", ".webp", ".gif")

    const val KEY_CATALOG = "category"
    const val KEY_RARITY = "rarity"
    const val KEY_ELEMENT = "element"
    const val KEY_ROLE = "role"

    const val TAB_ILLUSTRATION = "立绘"
    const val TAB_AVATAR = "头像"
    const val TAB_OTHER = "其他"

    /** 「其他」档最多收多少张材料图：材料图标上百个，全塞进图集只会拖慢滚动 */
    private const val MAX_EXTRA_IMAGES = 24
}

// ── JsonObject 容错读取扩展 ──

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

internal fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun JsonObject.num(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

internal fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
