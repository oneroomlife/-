package com.azurlane.blyy.data.gamekee.v3

import com.azurlane.blyy.data.model.ArchiveFacets
import com.azurlane.blyy.viewmodel.ArchiveType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网页渲染兜底解析单测。
 *
 * 夹具是 v3 图鉴页**真实渲染结果**的裁剪版（保留卡片结构与三个关键属性：
 * href 里的 businessId、`data-stars`、主属性图标 alt）。这条路径存在的意义是
 * "接口挂了也能看列表"，因此用例重点在于：卡片少字段时不崩、不产生脏条目。
 */
class AzurWebFallbackParseTest {

    private fun resource(name: String): String =
        checkNotNull(javaClass.classLoader!!.getResourceAsStream("gamekee-v3/$name")) {
            "缺少测试夹具 gamekee-v3/$name"
        }.bufferedReader().use { it.readText() }

    @Test
    fun `rendered catalog dom parses into ships`() {
        val ships = AzurWebFallback.parseCharacters(resource("database_dom.html"))

        assertEquals(3, ships.size)
        val first = ships.first()
        assertEquals("枫糖", first.name)
        assertEquals(ArchiveType.AZUR.name, first.archiveType)
        assertEquals("i8du5v", first.extra)
        assertEquals("https://v3.gamekee.com/azur/codex/i8du5v", first.link)
        assertEquals("4星", first.rarity)
        assertEquals("光属性", first.faction)
        assertTrue("头像应清掉 CDN 参数", !first.avatarUrl.contains("x-image-process"))
    }

    @Test
    fun `fallback ships carry facets so filters keep working offline`() {
        val ships = AzurWebFallback.parseCharacters(resource("database_dom.html"))
        val facets = ArchiveFacets.fromJson(ships.first().filterData)
        assertEquals("角色图鉴", facets?.valueOf(AzurMapper.KEY_CATALOG))
        assertEquals("4星", facets?.valueOf(AzurMapper.KEY_RARITY))
        assertEquals("光属性", facets?.valueOf(AzurMapper.KEY_ELEMENT))
    }

    @Test
    fun `cards without codex href are skipped`() {
        val html = """
            <div class="catalog-layout">
              <a class="azur-list-card" href="#" data-stars="5">
                <div class="catalog-card-info"><h2>没有 id 的卡片</h2></div>
              </a>
              <a class="azur-list-card" href="/azur/codex/abc123" data-stars="5">
                <div class="catalog-card-info"><h2>正常卡片</h2></div>
              </a>
            </div>
        """.trimIndent()
        val ships = AzurWebFallback.parseCharacters(html)
        assertEquals(1, ships.size)
        assertEquals("正常卡片", ships.first().name)
    }

    @Test
    fun `empty or unrelated html yields empty list instead of throwing`() {
        assertTrue(AzurWebFallback.parseCharacters("").isEmpty())
        assertTrue(AzurWebFallback.parseCharacters("<html><body>502 Bad Gateway</body></html>").isEmpty())
    }
}
