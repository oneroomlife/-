package com.azurlane.blyy.data.gamekee.v3

import com.azurlane.blyy.data.model.ArchiveFacets
import com.azurlane.blyy.viewmodel.ArchiveType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * gamekee v3 映射层单测 —— 用**真实接口响应**（裁剪后）做夹具。
 *
 * 之所以不用手写的假 JSON：这类适配器的风险几乎全在"真实字段长什么样"，
 * 自己编的假数据只会验证自己的想象。夹具来自 2026-12 对
 * `v3.gamekee.com/api/games/azur/...` 的实际抓取，裁剪掉大数组、
 * 保留每一类字段至少一条。
 */
class AzurMapperTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun resource(name: String): String =
        checkNotNull(javaClass.classLoader!!.getResourceAsStream("gamekee-v3/$name")) {
            "缺少测试夹具 gamekee-v3/$name"
        }.bufferedReader().use { it.readText() }

    private val characterCatalog = V3Catalog(
        catalogKey = "catalog_0523c133016a46db86ca7911f01baaf7",
        name = "角色图鉴"
    )
    private val petCatalog = V3Catalog(
        catalogKey = "catalog_20423fa6209e470592e7b8f4c3e0b181",
        name = "奇波图鉴"
    )

    // ── 列表映射 ──

    @Test
    fun `catalog item maps to ship with codex link and facets`() {
        val items = json.decodeFromString<V3CatalogItems>(resource("catalog_items.json"))
        assertEquals(3, items.items.size)

        val first = items.items.first()
        val ship = AzurMapper.toShip(first, characterCatalog)

        assertEquals(ArchiveType.AZUR.name, ship.archiveType)
        assertEquals(first.name, ship.name)
        assertEquals(first.businessId, ship.extra)
        assertTrue("link 应为 codex 详情页", ship.link.endsWith("/azur/codex/${first.businessId}"))
        assertTrue("头像应清掉 CDN 参数", !ship.avatarUrl.contains("x-image-process"))
        assertEquals("5星", ship.rarity)
        assertEquals("风属性", ship.faction)
        assertEquals("猛攻", ship.type)

        val facets = ArchiveFacets.fromJson(ship.filterData)
        assertNotNull(facets)
        assertEquals("角色图鉴", facets!!.valueOf(AzurMapper.KEY_CATALOG))
        assertEquals("5星", facets.valueOf(AzurMapper.KEY_RARITY))
    }

    @Test
    fun `facets keep one entry per key and always carry the catalog group`() {
        val items = json.decodeFromString<V3CatalogItems>(resource("catalog_items.json"))
        val groups = AzurMapper.facetsOf(items.items.first(), characterCatalog)

        assertEquals("图鉴", groups.first().label)
        assertEquals(AzurMapper.KEY_CATALOG, groups.first().key)
        // 同一 key 不应重复出现（服务端偶尔下发重复维度）
        val keys = groups.map { it.key }
        assertEquals(keys.size, keys.distinct().size)
    }

    @Test
    fun `facets fall back to azurAttributes when classification is missing`() {
        val bare = V3Item(
            businessId = "abc123",
            name = "无名",
            azurAttributes = listOf(V3Attribute(label = "主属性", name = "火属性"))
        )
        val groups = AzurMapper.facetsOf(bare, characterCatalog)
        assertEquals("火属性", groups.firstOrNull { it.key == AzurMapper.KEY_ELEMENT }?.values?.first()?.text)
    }

    // ── 角色详情 ──

    @Test
    fun `character entry maps stats skills profile story voices and gallery`() {
        val root = json.parseToJsonElement(resource("entry_character.json")).jsonObject
        val entry = AzurMapper.toEntry(root)

        assertEquals("涂山小玉", entry.name)
        assertEquals("角色图鉴", entry.catalogName)

        val detail = entry.detail
        assertFalse("详情不应为空", detail.isEmpty)
        assertEquals(6, detail.stats.size)
        assertEquals("生命", detail.stats.first().label)
        // 属性值带单位时不应丢单位（暴击率 5%）
        assertTrue(detail.stats.any { it.label == "暴击率" && it.value.endsWith("%") })

        assertEquals(2, detail.skills.size)
        assertTrue(detail.skills.first().name.isNotBlank())
        assertTrue("技能描述取自 ranks[0]", detail.skills.first().description.isNotBlank())
        assertTrue("技能图标应可加载", detail.skills.first().iconUrl.startsWith("https://"))

        // 资料栏来自 traits + asoraProfile + profile 段落 fields
        assertTrue(detail.profile.any { it.label == "所属" && it.value == "青华乡" })
        assertTrue(detail.profile.any { it.label == "种族" })
        assertTrue(detail.profile.any { it.label == "生日" })

        assertTrue("故事正文应非空", detail.story.isNotBlank())
        assertTrue("台词应非空", detail.quote.isNotBlank())

        assertEquals(2, entry.voices.size)
        assertTrue(entry.voices.first().audioUrlCn.startsWith("https://"))
        assertTrue(entry.voices.first().dialogue.isNotBlank())

        val tabNames = entry.gallery.tabs.map { it.name }
        assertTrue("应有立绘分档", tabNames.contains(AzurMapper.TAB_ILLUSTRATION))
        assertTrue(
            "图集 URL 必须是可访问的 https 直链",
            entry.gallery.tabs.flatMap { it.images }.all { it.url.startsWith("https://") }
        )
    }

    @Test
    fun `character editor removes duplicate ids and keeps first tab filled`() {
        // gallery 的三个分档都不为空，UI 才能默认落在「立绘」
        val root = json.parseToJsonElement(resource("entry_character.json")).jsonObject
        val entry = AzurMapper.toEntry(root)
        val illustration = entry.gallery.tabs.first { it.name == AzurMapper.TAB_ILLUSTRATION }
        assertTrue(illustration.images.isNotEmpty())
        assertEquals(illustration.images.size, illustration.images.distinctBy { it.url }.size)
    }

    // ── 奇波详情（另一套模板） ──

    @Test
    fun `pet entry maps profile and stats from sections template`() {
        val root = json.parseToJsonElement(resource("entry_pet.json")).jsonObject
        val entry = AzurMapper.toEntry(root)

        assertEquals("奇波图鉴", entry.catalogName)
        assertTrue(entry.name.isNotBlank())

        val detail = entry.detail
        assertFalse("奇波详情也不应为空", detail.isEmpty)
        // 奇波没有 stats 数组，属性来自 level-stats 段落的 attributes 首档
        assertTrue("应从 level_stats 兜底出属性", detail.stats.isNotEmpty())
        assertTrue(detail.stats.first().value.isNotBlank())
        // 资料来自 sections[profile].fields
        assertTrue("应有资料维度", detail.profile.isNotEmpty())
        assertTrue(detail.story.isNotBlank())
        // 奇波没有语音与技能
        assertTrue(entry.voices.isEmpty())
        assertTrue(detail.skills.isEmpty())
        assertTrue("奇波图集应有图片", entry.gallery.tabs.any { it.images.isNotEmpty() })
    }

    @Test
    fun `pet gallery ignores non-https internal asset urls`() {
        val root = json.parseToJsonElement(resource("entry_pet.json")).jsonObject
        val entry = AzurMapper.toEntry(root)
        val urls = entry.gallery.tabs.flatMap { it.images }.map { it.url }
        assertTrue(urls.isNotEmpty())
        assertTrue("站内 http://10.x 素材地址必须被过滤", urls.all { it.startsWith("https://") })
    }

    // ── 工具方法 ──

    @Test
    fun `cleanImageUrl strips cdn process query and rejects non http`() {
        assertEquals(
            "https://cdnimg-v2.gamekee.com/wiki4.0/azur/a.png",
            AzurMapper.cleanImageUrl("https://cdnimg-v2.gamekee.com/wiki4.0/azur/a.png?x-image-process=image/format,webp")
        )
        assertEquals("", AzurMapper.cleanImageUrl("http://10.22.11.49/g/azur/a.png"))
        assertEquals("", AzurMapper.cleanImageUrl(""))
        assertEquals("", AzurMapper.cleanImageUrl("  "))
    }

    @Test
    fun `audio urls keep their query string (signed urls survive)`() {
        assertEquals(
            "https://cdnimg-v2.gamekee.com/audio/a.ogg?token=abc",
            AzurMapper.cleanAssetUrl("https://cdnimg-v2.gamekee.com/audio/a.ogg?token=abc")
        )
        assertEquals("", AzurMapper.cleanAssetUrl("http://cdn/audio.ogg"))
    }

    @Test
    fun `duplicate stats collapse and units are appended once`() {
        // 服务端偶尔下发重复属性行；LazyColumn 的 key 用属性名，重复会直接崩
        val root = json.parseToJsonElement(
            """
            {"entry":{"summary":{"name":"测试","businessId":"abc123"},
              "detail":{"stats":[
                {"label":"暴击率","value":5,"unit":"%"},
                {"label":"暴击率","value":5,"unit":"%"},
                {"label":"生命","value":"254%","unit":"%"}
              ]}}}
            """.trimIndent()
        ).jsonObject

        val entry = AzurMapper.toEntry(root)
        assertEquals(2, entry.detail.stats.size)
        assertEquals("5%", entry.detail.stats.first().value)
        // 值里已经带单位时不再重复拼接（避免 "254%%"）
        assertEquals("254%", entry.detail.stats[1].value)
    }

    @Test
    fun `empty payload maps to an empty entry so the repository can reject it`() {
        // 200 但内容为空壳：映射层不抛异常，由仓库层判定"不可用、不入缓存"
        val entry = AzurMapper.toEntry(json.parseToJsonElement("{}").jsonObject, fallbackName = "回填名")
        assertEquals("回填名", entry.name)
        assertTrue(entry.detail.isEmpty)
        assertTrue(entry.voices.isEmpty())
        assertTrue(entry.gallery.tabs.isEmpty())
    }
}
