package com.azurlane.blyy.data.model

import com.azurlane.blyy.viewmodel.ArchiveType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通用筛选维度模型单测。
 *
 * 这是「档案数量超过 2 个」之后新增的抽象：学生档案的 14 维是死字段，
 * 星原档案的维度由服务端下发。测试要守住的几条不变量：
 * 1. JSON 往返不丢维度；
 * 2. 完整度（richness）能正确区分"全量"与"子集"，落库合并依赖它；
 * 3. 面板维度顺序稳定（先出现先排），稀有度按星数降序；
 * 4. 条目在某维度无数据时**不因该维度被筛掉**。
 */
class ArchiveFacetsTest {

    private fun ship(name: String, facets: ArchiveFacets): Ship = Ship(
        name = name,
        avatarUrl = "",
        borderUrl = null,
        link = "",
        type = "",
        rarity = "",
        faction = "",
        extra = "",
        archiveType = ArchiveType.AZUR.name,
        filterData = facets.toJson()
    )

    private val sample = ArchiveFacets(
        groups = listOf(
            FacetGroup("category", "图鉴", listOf(FacetValue("角色图鉴", "character"))),
            FacetGroup("rarity", "稀有度", listOf(FacetValue("5星", "5星"))),
            FacetGroup("element", "主属性", listOf(FacetValue("风属性", "风属性")))
        )
    )

    @Test
    fun `json roundtrip keeps every group`() {
        val restored = ArchiveFacets.fromJson(sample.toJson())
        assertNotNull(restored)
        assertEquals(3, restored!!.groups.size)
        assertEquals("风属性", restored.valueOf("element"))
        assertEquals("角色图鉴", restored.valueOf("category"))
    }

    @Test
    fun `unknown or broken json degrades to null instead of throwing`() {
        assertNull(ArchiveFacets.fromJson(""))
        assertNull(ArchiveFacets.fromJson("不是 JSON"))
        assertNull(ArchiveFacets.fromJson("{\"groups\":\"oops\"}"))
    }

    @Test
    fun `richness counts only non-empty groups`() {
        assertEquals(3, ArchiveFacets.richnessOf(sample.toJson()))
        val sparse = ArchiveFacets(
            groups = listOf(
                FacetGroup("rarity", "稀有度", listOf(FacetValue("4星"))),
                FacetGroup("element", "主属性", emptyList())
            )
        )
        assertEquals(1, ArchiveFacets.richnessOf(sparse.toJson()))
        assertEquals(-1, ArchiveFacets.richnessOf("坏数据"))
        // 学生档案的 14 维 JSON 能解析成 facets 但一个 group 也没有：
        // 完整度 0（"有 JSON、没维度"），与"解析失败"(-1) 区分开
        assertEquals(0, ArchiveFacets.richnessOf("{\"star\":\"3星\",\"school\":\"阿拜多斯\"}"))
    }

    @Test
    fun `matches ignores dimensions the entry has no data for`() {
        assertTrue(sample.matches("element", "风属性"))
        assertFalse(sample.matches("element", "火属性"))
        // 该条目没有 role 维度：不该被"定位=猛攻"筛掉
        assertTrue(sample.matches("role", "猛攻"))
        // 「全部」等价于不筛选
        assertTrue(sample.matches("element", ArchiveFacets.ALL))
        assertTrue(sample.matches("element", ""))
    }

    @Test
    fun `multi value dimension matches when any value hits`() {
        val facets = ArchiveFacets(
            groups = listOf(
                FacetGroup(
                    "role",
                    "战斗特色",
                    listOf(FacetValue("爆发输出"), FacetValue("印记超限"))
                )
            )
        )
        assertTrue(facets.matches("role", "印记超限"))
        assertFalse(facets.matches("role", "辅助"))
    }

    @Test
    fun `categories union keeps first seen order and sorts rarity desc`() {
        val items = listOf(
            ship(
                "A",
                ArchiveFacets(
                    listOf(
                        FacetGroup("category", "图鉴", listOf(FacetValue("角色图鉴"))),
                        FacetGroup("rarity", "稀有度", listOf(FacetValue("4星"))),
                        FacetGroup("element", "主属性", listOf(FacetValue("风属性")))
                    )
                )
            ),
            ship(
                "B",
                ArchiveFacets(
                    listOf(
                        FacetGroup("category", "图鉴", listOf(FacetValue("奇波图鉴"))),
                        FacetGroup("rarity", "稀有度", listOf(FacetValue("5星"))),
                        FacetGroup("element", "主属性", listOf(FacetValue("地属性"))),
                        FacetGroup("role", "战斗特色", listOf(FacetValue("辅助")))
                    )
                )
            )
        )

        val categories = ArchiveFacets.categoriesOf(items)
        assertEquals(listOf("category", "rarity", "element", "role"), categories.map { it.key })
        assertEquals("图鉴", categories[0].label)
        assertEquals(listOf("角色图鉴", "奇波图鉴"), categories[0].options)
        // 稀有度按星数降序排列，面板里 5 星永远在 4 星上方
        assertEquals(listOf("5星", "4星"), categories[1].options)
        assertEquals(listOf("风属性", "地属性"), categories[2].options)
    }

    @Test
    fun `categories of an empty list is empty`() {
        assertTrue(ArchiveFacets.categoriesOf(emptyList()).isEmpty())
    }
}
