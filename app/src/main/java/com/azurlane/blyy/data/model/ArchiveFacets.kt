package com.azurlane.blyy.data.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 通用「筛选维度」模型 —— 面向**任意数量维度**的档案筛选。
 *
 * 与 [StudentFilterData] 的区别：学生档案的 14 个维度是 Wiki 固定的死字段，
 * 写死成 data class 最省事；而 gamekee v3（蓝色星原旅谣）的图鉴维度是**数据驱动**的
 * ——服务端每张卡带一个 `directoryClassification` 数组（稀有度 / 主属性 / 定位 /
 * 图鉴类别 …），不同图鉴（角色图鉴、奇波图鉴）的维度集合并不相同。
 * 硬编码成字段必然漏维度，故此处用「组列表」表达：每组一个 key/label/可选值集合，
 * 序列化进 `ships.filterData` 复用既有的落库与保留合并机制。
 *
 * JSON 形如：
 * ```json
 * {"groups":[
 *   {"key":"category","label":"图鉴","values":[{"text":"角色图鉴","value":"角色图鉴"}]},
 *   {"key":"rarity","label":"稀有度","values":[{"text":"5星","value":"5星"}]},
 *   {"key":"element","label":"主属性","values":[{"text":"风属性","value":"风属性"}]}
 * ]}
 * ```
 */
@Immutable
@Serializable
data class ArchiveFacets(
    val groups: List<FacetGroup> = emptyList()
) {
    /** 维度数量（含多值维度）——用于判定一份筛选数据的完整度 */
    val size: Int get() = groups.size

    val isEmpty: Boolean get() = groups.all { it.values.isEmpty() }

    /** 取某维度的首个取值；无该维度或值为空返回空串 */
    fun valueOf(key: String): String =
        groups.firstOrNull { it.key == key }?.values?.firstOrNull()?.text.orEmpty()

    /** 判断本条目是否命中某维度的选中值（多值维度任一命中即算命中） */
    fun matches(key: String, selected: String): Boolean {
        if (selected.isEmpty() || selected == ALL) return true
        val group = groups.firstOrNull { it.key == key } ?: return true
        // 该条目在此维度上没有数据：不作为排除条件（避免数据缺失导致整列表被筛空）
        if (group.values.isEmpty()) return true
        return group.values.any { it.text == selected }
    }

    fun toJson(): String = try {
        json.encodeToString(this)
    } catch (e: Exception) {
        ""
    }

    companion object {
        /** 「全部」占位值：UI 用它表示该维度不筛选 */
        const val ALL = "全部"

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun fromJson(raw: String?): ArchiveFacets? {
            if (raw.isNullOrBlank()) return null
            return try {
                json.decodeFromString<ArchiveFacets>(raw)
            } catch (e: Exception) {
                null
            }
        }

        /**
         * 筛选数据完整度 —— 非空维度数量。
         *
         * 与 [StudentFilterData.richnessOf] 同样的语义，供 `ShipDao.upsertShips`
         * 在「列表刷新」与「详情补齐」两条写入路径之间保留更完整的一份。
         * 解析失败返回 -1（视为最弱，让位给另一份）。
         */
        fun richnessOf(raw: String?): Int {
            val facets = fromJson(raw) ?: return -1
            return facets.groups.count { it.values.isNotEmpty() }
        }

        /**
         * 由一批条目的 facets 汇总出筛选面板的维度定义。
         *
         * 顺序策略：**先出现先排**（图鉴类别 → 稀有度 → 主属性 → 定位，与服务端
         * 字段顺序一致），让面板布局稳定；稀有度的取值按「星数从高到低」排序，
         * 其余维度按出现顺序。仅在维度内出现过的值才进入选项，因此奇波图鉴
         * 不会把「5星」这种只有角色才有的选项塞进自己的面板。
         */
        fun categoriesOf(items: List<Ship>): List<FilterCategory> {
            val order = mutableListOf<String>()
            val labels = mutableMapOf<String, String>()
            val values = mutableMapOf<String, LinkedHashSet<String>>()

            items.forEach { ship ->
                fromJson(ship.filterData)?.groups?.forEach { group ->
                    if (group.key.isBlank() || group.values.isEmpty()) return@forEach
                    if (group.key !in labels) {
                        order.add(group.key)
                        labels[group.key] = group.label.ifBlank { group.key }
                        values[group.key] = LinkedHashSet()
                    }
                    group.values.forEach { value ->
                        if (value.text.isNotBlank()) values.getValue(group.key).add(value.text)
                    }
                }
            }

            return order.map { key ->
                val options = values[key].orEmpty().toList().let { list ->
                    if (key == "rarity") list.sortedByDescending { leadingNumber(it) } else list
                }
                FilterCategory(key = key, label = labels[key].orEmpty(), options = options)
            }
        }

        private fun leadingNumber(text: String): Int =
            Regex("""\d+""").find(text)?.value?.toIntOrNull() ?: 0
    }
}

/** 一个筛选维度：key 稳定标识、label 展示名、values 该条目在此维度上的取值 */
@Immutable
@Serializable
data class FacetGroup(
    val key: String,
    val label: String = "",
    val values: List<FacetValue> = emptyList()
)

/** 筛选取值：text 为展示文案（同时作为筛选比较值），value 保留服务端原始值 */
@Immutable
@Serializable
data class FacetValue(
    val text: String,
    @SerialName("value") val value: String = ""
)
