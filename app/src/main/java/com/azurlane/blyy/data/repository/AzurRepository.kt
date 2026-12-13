package com.azurlane.blyy.data.repository

import android.content.Context
import android.util.Log
import com.azurlane.blyy.data.gamekee.v3.AzurMapper
import com.azurlane.blyy.data.gamekee.v3.AzurWebFallback
import com.azurlane.blyy.data.gamekee.v3.GamekeeV3Api
import com.azurlane.blyy.data.local.ShipCacheDao
import com.azurlane.blyy.data.local.ShipDao
import com.azurlane.blyy.data.model.Ship
import com.azurlane.blyy.data.model.ShipCache
import com.azurlane.blyy.data.model.ShipDetail
import com.azurlane.blyy.data.model.StudentGallery
import com.azurlane.blyy.data.model.VoiceLine
import com.azurlane.blyy.util.CacheManager
import com.azurlane.blyy.util.CacheNamespaces
import com.azurlane.blyy.viewmodel.ArchiveType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 「蓝色星原旅谣」档案仓库（gamekee v3，`v3.gamekee.com/azur`）。
 *
 * 与 [ShipRepository] 的分工：那边管碧蓝航线 wiki 与蔚蓝档案 SPA 抓取；这边只负责
 * v3 站点的结构化数据，三条读路径共用一份「条目快照」缓存：
 *
 * ```
 *                     ┌──────────── CacheManager（30 分钟，进程内）
 * loadDetail/…       ─┤
 *                     └──────────── ship_cache（Room，离线可用）
 *                                  └── 未命中 → GamekeeV3Api → 回写两级缓存
 * ```
 *
 * 为什么详情/语音/图集共用一次接口调用：v3 的 `catalog-entries/{id}?view=detail`
 * 一次就返回属性、技能、资料、语音、立绘全部内容（单个响应几十到二百 KB）。
 * 三个页面各发一次请求既慢又浪费，因此统一在 [loadEntry] 里取一次，页面按需切片。
 */
@Singleton
class AzurRepository @Inject constructor(
    private val api: GamekeeV3Api,
    private val shipDao: ShipDao,
    private val shipCacheDao: ShipCacheDao,
    @ApplicationContext private val context: Context
) {

    private companion object {
        const val TAG = "AzurRepository"
        /** 条目快照的进程内有效期：站点一天内最多改几次，30 分钟足够新鲜 */
        const val ENTRY_TTL_MS = 30 * 60 * 1000L
        /** 单份 JSON 落库上限（防御性：正常条目 4–200 KB） */
        const val MAX_CACHE_JSON_CHARS = 512 * 1024

        /** 连接类失败的报文特征（OkHttp/系统解析器的原文，小写比较） */
        private val CONNECTIVITY_HINTS = listOf(
            "failed to connect",
            "timeout",
            "timed out",
            "unable to resolve host",
            "unknownhost",
            "no address associated",
            "network is unreachable",
            "connection refused",
            "econnrefused",
            "connection reset",
            "connection closed",
            "closed"
        )
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    // ── 列表 ──

    /**
     * 刷新星原档案的角色/奇波列表。
     *
     * 多图鉴合并：v3 的图鉴清单里除了「角色图鉴」还有「奇波图鉴」等，每份都是
     * 独立接口。全部拉取后合并进同一张 `ships` 表（用 filterData 里的「图鉴」维度
     * 区分），用户在图鉴页用筛选面板切换即可，不必再造一套页面。
     *
     * 失败策略：单个图鉴失败只丢那一份（记日志）；全部失败才走 WebView 兜底，
     * 兜底也失败才抛异常——UI 层据此显示"刷新失败，显示缓存数据"。
     */
    suspend fun refreshCharacters(): List<Ship> = withContext(Dispatchers.IO) {
        val startAt = System.currentTimeMillis()
        val catalogsResult = api.fetchCatalogs()

        val catalogs = catalogsResult.getOrElse { error ->
            // 断网时不要进入 WebView 兜底：渲染一个连不上的 SPA 只会让用户干等
            // 20 秒再看到同样的错误。连接类失败直接抛出，UI 立刻显示"显示缓存数据"。
            if (isConnectivityFailure(error)) {
                Log.w(TAG, "网络不可用，跳过网页兜底：${error.message}")
                throw IllegalStateException("网络不可用，显示缓存数据", error)
            }
            Log.w(TAG, "图鉴清单获取失败，改用网页兜底：${error.message}")
            return@withContext refreshFromWebFallback(startAt)
        }
        if (catalogs.isEmpty()) {
            Log.w(TAG, "图鉴清单为空，改用网页兜底")
            return@withContext refreshFromWebFallback(startAt)
        }

        val ships = mutableListOf<Ship>()
        var successCatalogs = 0
        var connectivityFailures = 0
        val failedCatalogs = mutableListOf<String>()
        catalogs.forEach { catalog ->
            val items = api.fetchItems(catalog.catalogKey).getOrElse { error ->
                Log.w(TAG, "图鉴「${catalog.name}」条目获取失败：${error.message}")
                if (isConnectivityFailure(error)) connectivityFailures++
                failedCatalogs += catalog.name
                return@forEach
            }
            successCatalogs++
            ships += items.mapNotNull { item ->
                if (item.name.isBlank()) return@mapNotNull null
                AzurMapper.toShip(item, catalog)
            }
            Log.d(TAG, "图鉴「${catalog.name}」解析出 ${items.size} 条")
        }

        if (successCatalogs == 0 || ships.isEmpty()) {
            if (connectivityFailures > 0 && connectivityFailures == catalogs.size) {
                throw IllegalStateException("网络不可用，显示缓存数据")
            }
            Log.w(TAG, "全部图鉴接口失败/为空，改用网页兜底")
            return@withContext refreshFromWebFallback(startAt)
        }

        // 同名条目（源站确有：奇波图鉴里有同名不同 id 的两只）不能简单丢弃——
        // 那是真实存在的条目，用户会发现"图鉴少了一只"。数据库主键是 (name, archiveType)，
        // 因此给后来者加序号后缀，两个条目都保留、都能点开各自的详情页。
        val seenNames = mutableMapOf<String, Int>()
        val distinct = ships.map { ship ->
            val count = seenNames[ship.name] ?: 0
            seenNames[ship.name] = count + 1
            if (count == 0) {
                ship
            } else {
                val renamed = ship.copy(name = "${ship.name}·${count + 1}")
                Log.w(TAG, "同名条目「${ship.name}」重名，保序改名为「${renamed.name}」")
                renamed
            }
        }
        shipDao.upsertShips(distinct)
        // 只有"全部图鉴都刷新成功"才清理旧条目。
        // 单份图鉴失败时如果照常 deleteStale，另一份图鉴的行会被整批删掉
        // （例如角色图鉴成功、奇波图鉴 500 → 用户所有奇波连收藏一起消失，
        // 之后若一直离线就再也拿不回来）。宁可暂时留着过期条目。
        if (failedCatalogs.isEmpty()) {
            shipDao.deleteStaleShips(ArchiveType.AZUR.name, distinct.map { it.name })
        } else {
            Log.w(TAG, "部分图鉴失败（${failedCatalogs.joinToString()}），本次不清理旧条目")
        }
        Log.d(
            TAG,
            "星原档案刷新完成：${distinct.size} 条（图鉴 ${successCatalogs}/${catalogs.size}），"
                + "耗时 ${System.currentTimeMillis() - startAt}ms"
        )
        distinct
    }

    private suspend fun refreshFromWebFallback(startAt: Long): List<Ship> {
        val ships = AzurWebFallback.fetchCharacters(context)
        shipDao.upsertShips(ships)
        // 兜底只覆盖角色图鉴：这里**不能**清理旧条目，否则奇波图鉴会被整批删掉
        Log.d(
            TAG,
            "星原档案（网页兜底）刷新完成：${ships.size} 条，耗时 ${System.currentTimeMillis() - startAt}ms"
        )
        return ships
    }

    // ── 条目详情 / 语音 / 图集 ──

    /**
     * 详情（属性 / 技能 / 资料 / 故事）。
     *
     * 缓存分两层用，语义不同：
     * - **新鲜缓存**（`ship_cache.updatedAt` 在 [ENTRY_TTL_MS] 内）直接返回，不打网络；
     * - **过期缓存**只在网络失败时兜底 —— 否则站点改了技能描述，用户这边永远看旧文本。
     */
    suspend fun loadDetail(
        shipName: String,
        businessId: String,
        forceRefresh: Boolean = false
    ): ShipDetail = withContext(Dispatchers.IO) {
        val row = cachedRow(shipName)
        val cached = decodeDetail(row)
        if (!forceRefresh && isFresh(row) && cached != null && !cached.isEmpty) {
            return@withContext cached
        }

        val entry = runCatching { loadEntry(businessId, forceRefresh) }.getOrNull()
        if (entry != null && !entry.detail.isEmpty) {
            persistCaches(shipName, entry = entry)
            return@withContext entry.detail
        }
        Log.w(TAG, "详情获取失败，回落缓存（若有）：$shipName")
        cached ?: ShipDetail()
    }

    /**
     * 语音。返回结构与 [ShipRepository.fetchVoices] 的 [VoicesData] 对齐：
     * 语音行 + 默认立绘 + 皮肤立绘表，UI 无需分叉。
     */
    suspend fun loadVoices(
        shipName: String,
        businessId: String,
        forceRefresh: Boolean = false
    ): VoicesData = withContext(Dispatchers.IO) {
        val row = cachedRow(shipName)
        if (!forceRefresh && isFresh(row)) {
            readCachedVoices(shipName)?.let { cached ->
                if (cached.voices.isNotEmpty()) return@withContext cached
            }
        }

        val entry = runCatching { loadEntry(businessId, forceRefresh) }.getOrNull()
        if (entry != null) {
            // 条目本身没有语音（奇波）：如实返回空列表，让 UI 说"暂未收录语音"
            if (entry.voices.isNotEmpty()) persistCaches(shipName, entry = entry)
            val figure = entry.gallery.tabs
                .firstOrNull { it.name == AzurMapper.TAB_ILLUSTRATION }
                ?.images?.firstOrNull()?.url.orEmpty()
            return@withContext VoicesData(
                voices = entry.voices,
                defaultFigureUrl = figure.ifBlank { null },
                skinFigureMap = emptyMap(),
                defaultChibiUrl = null,
                fromCache = false
            )
        }

        // 网络失败：有缓存就用缓存（并如实告知是缓存），没有缓存则抛出，
        // 由 UI 显示"重试"——不能谎报成"该条目暂未收录语音"
        readCachedVoices(shipName)?.let { return@withContext it }
        throw IllegalStateException("语音加载失败，请检查网络后重试")
    }

    /** 图集（立绘 / 头像 / 其他） */
    suspend fun loadGallery(
        shipName: String,
        businessId: String,
        forceRefresh: Boolean = false
    ): StudentGallery = withContext(Dispatchers.IO) {
        val row = cachedRow(shipName)
        if (!forceRefresh && isFresh(row)) {
            readCachedGallery(shipName)?.takeIf { it.tabs.isNotEmpty() }?.let { return@withContext it }
        }

        val entry = runCatching { loadEntry(businessId, forceRefresh) }.getOrNull()
        if (entry != null) {
            if (entry.gallery.tabs.isNotEmpty()) persistCaches(shipName, entry = entry)
            return@withContext entry.gallery.copy(studentName = shipName)
        }
        readCachedGallery(shipName)?.let { return@withContext it }
        // 网络失败且无缓存：交给 UI 报错重试（不要假装"没有图集"）
        throw IllegalStateException("图集加载失败，请检查网络后重试")
    }

    /** 条目快照（详情+语音+图集），带进程内单飞；网络失败抛异常由调用方兜底 */
    private suspend fun loadEntry(businessId: String, forceRefresh: Boolean): AzurMapper.AzurEntry {
        val key = businessId.ifBlank { "unknown" }
        if (forceRefresh) CacheManager.remove(CacheNamespaces.AZUR_V3_ENTRY, key)
        return CacheManager.getOrPutSuspend(
            namespace = CacheNamespaces.AZUR_V3_ENTRY,
            key = key,
            expiresInMs = ENTRY_TTL_MS
        ) {
            val root = api.fetchEntryDetail(key).getOrThrow()
            val entry = AzurMapper.toEntry(root)
            // 200 但内容是空壳（`entry` 缺失/字段全空）：绝对不能进缓存。
            // 一旦缓存成"空条目"，详情会显示"数据暂缺"、语音会显示"暂未收录"，
            // 而重试在 30 分钟 TTL 内只会命中同一份空壳，用户只能杀进程等待。
            val usable = entry.name.isNotBlank() || !entry.detail.isEmpty ||
                entry.voices.isNotEmpty() || entry.gallery.tabs.isNotEmpty()
            if (!usable) throw IllegalStateException("条目数据为空（接口结构可能已变更）")
            entry
        }
    }

    /** 由条目的 link（`/azur/codex/{businessId}`）解析 businessId；数据库里的 extra 优先 */
    fun businessIdOf(ship: Ship?): String {
        if (ship == null) return ""
        if (ship.extra.isNotBlank()) return ship.extra
        return businessIdOfUrl(ship.link)
    }

    /** 从 codex URL 里取 businessId（末段 6 位短 id） */
    fun businessIdOfUrl(url: String): String {
        val last = url.substringAfterLast('/').substringBefore('?')
        return last.takeIf { it.isNotBlank() && !it.contains('.') } ?: ""
    }

    // ── 落库缓存 ──

    /** 取该条目的缓存行（失败一律当没有缓存：缓存只是加速，不该引发异常） */
    private suspend fun cachedRow(shipName: String): ShipCache? =
        runCatching { shipCacheDao.get(shipName, ArchiveType.AZUR.name) }.getOrNull()

    /** 缓存是否在新鲜期内（TTL 之外只用于断网兜底） */
    private fun isFresh(row: ShipCache?): Boolean =
        row != null && System.currentTimeMillis() - row.updatedAt <= ENTRY_TTL_MS

    private fun decodeDetail(row: ShipCache?): ShipDetail? {
        val raw = row?.detailJson
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString(ShipDetail.serializer(), raw) }.getOrNull()
    }

    private suspend fun persistCaches(shipName: String, entry: AzurMapper.AzurEntry) {
        runCatching {
            if (!entry.detail.isEmpty) {
                val detailJson = json.encodeToString(ShipDetail.serializer(), entry.detail)
                if (detailJson.length <= MAX_CACHE_JSON_CHARS) {
                    shipCacheDao.putDetail(shipName, ArchiveType.AZUR.name, detailJson)
                }
            }
            if (entry.voices.isNotEmpty()) {
                val voicesJson = json.encodeToString(voicesSerializer, entry.voices)
                if (voicesJson.length <= MAX_CACHE_JSON_CHARS) {
                    shipCacheDao.putVoices(shipName, ArchiveType.AZUR.name, voicesJson)
                }
            }
            if (entry.gallery.tabs.isNotEmpty()) {
                val galleryJson = json.encodeToString(gallerySerializer, entry.gallery)
                if (galleryJson.length <= MAX_CACHE_JSON_CHARS) {
                    shipCacheDao.putGallery(shipName, ArchiveType.AZUR.name, galleryJson)
                }
            }
        }.onFailure { Log.w(TAG, "落库缓存失败（不影响展示）：${it.message}") }
    }

    private suspend fun readCachedDetail(shipName: String): ShipDetail? = runCatching {
        val raw = shipCacheDao.get(shipName, ArchiveType.AZUR.name)?.detailJson
        if (raw.isNullOrBlank()) null else json.decodeFromString(ShipDetail.serializer(), raw)
    }.getOrNull()

    private suspend fun readCachedVoices(shipName: String): VoicesData? = runCatching {
        val cache = shipCacheDao.get(shipName, ArchiveType.AZUR.name) ?: return@runCatching null
        val raw = cache.voicesJson
        if (raw.isNullOrBlank()) return@runCatching null
        val voices = json.decodeFromString(voicesSerializer, raw)
        if (voices.isEmpty()) return@runCatching null
        val gallery = readCachedGallery(shipName)
        val figure = gallery?.tabs?.firstOrNull { it.name == AzurMapper.TAB_ILLUSTRATION }
            ?.images?.firstOrNull()?.url
        VoicesData(
            voices = voices,
            defaultFigureUrl = figure,
            skinFigureMap = emptyMap(),
            fromCache = true
        )
    }.getOrNull()

    private suspend fun readCachedGallery(shipName: String): StudentGallery? = runCatching {
        val raw = shipCacheDao.get(shipName, ArchiveType.AZUR.name)?.galleryJson
        if (raw.isNullOrBlank()) null else json.decodeFromString(gallerySerializer, raw)
    }.getOrNull()

    /** 供「长按菜单 → 去 Wiki」使用：条目详情页直链 */
    fun wikiUrlOf(ship: Ship): String = api.entryUrl(businessIdOf(ship))

    /** 图鉴页直链（条目缺 id 时兜底） */
    fun catalogUrl(): String = api.catalogUrl()

    /**
     * 预热：切换档案时先在后台把这份档案刷出来（UI 无感）。
     * 失败只记日志 —— 预加载失败不该影响用户正在看的档案。
     */
    suspend fun preload() {
        runCatching { refreshCharacters() }
            .onFailure { Log.w(TAG, "预加载失败（忽略）：${it.message}") }
    }

    private val voicesSerializer = kotlinx.serialization.builtins.ListSerializer(VoiceLine.serializer())
    private val gallerySerializer = StudentGallery.serializer()

    /**
     * 是否是"这台设备压根连不上网"的失败（区别于"服务器返回了 4xx/5xx"）。
     *
     * 两者的处理完全不同：
     * - 连不上 → 直接报错回落缓存，别去渲染网页（省掉 20 秒白等）；
     * - 服务器异常 → 接口可能改版了，这时网页兜底才有价值。
     */
    private fun isConnectivityFailure(error: Throwable?): Boolean {
        if (error !is java.io.IOException) return false
        val message = error.message.orEmpty().lowercase()
        return CONNECTIVITY_HINTS.any { message.contains(it) }
    }
}
