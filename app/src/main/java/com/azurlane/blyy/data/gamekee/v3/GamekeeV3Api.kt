package com.azurlane.blyy.data.gamekee.v3

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * gamekee v3 Wiki 的 JSON 接口客户端。
 *
 * 站点域名固定为 `https://v3.gamekee.com`，游戏用 domain 区分（本 App 只接
 * `azur` = 蓝色星原旅谣）。四个接口：
 *
 * | 用途 | 端点 |
 * | --- | --- |
 * | 游戏元信息 | `/api/games/{domain}/display` |
 * | 图鉴清单 | `/api/games/{domain}/catalogs/navigation` |
 * | 图鉴列表 | `/api/games/{domain}/catalogs/{catalogKey}/generic/items` |
 * | 条目详情 | `/api/games/{domain}/catalog-entries/{businessId}?view=detail` |
 *
 * 设计要点：
 * - **直接走 JSON，而不是 WebView 渲染**：v3 是纯 SPA，但数据全在接口里；
 *   取结构化字段比抓 DOM 稳定（改版不会因为类名改动而失效），也没有 WebView
 *   冷启动那 3–8 秒的渲染等待。
 * - 详情接口的响应体随图鉴模板变化（角色模板用 `asora…` / `azur…` 字段，
 *   奇波模板用 `sections` / `media`），因此详情**不做过早的类型化**，交给
 *   [AzurMapper] 用容错的 JsonObject 读取，模板升级不会直接抛反序列化异常。
 * - 失败重试带指数退避；同一时刻全局最多 1 个请求（礼貌限速），避免图鉴
 *   刷新时对站点突发并发。
 */
@Singleton
class GamekeeV3Api @Inject constructor(
    private val client: OkHttpClient
) {

    companion object {
        private const val TAG = "GamekeeV3Api"
        const val BASE_URL = "https://v3.gamekee.com"
        /** 本 App 接入的游戏 domain（蓝色星原旅谣） */
        const val AZUR_DOMAIN = "azur"

        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        /** 相邻两次请求的最小间隔（毫秒）：整份图鉴 2 个接口 + 详情单点，足够礼貌 */
        private const val MIN_REQUEST_INTERVAL_MS = 150L
        private const val MAX_RETRIES = 3
        private const val ERROR_BODY_LIMIT = 256
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    private val rateLimitMutex = Mutex()
    private val lastRequestAt = AtomicLong(0L)

    /** 游戏元信息（名称/图标），图鉴页标题缺省时兜底 */
    suspend fun fetchGame(domain: String = AZUR_DOMAIN): Result<V3Game> =
        getJson("$BASE_URL/api/games/$domain/display").mapCatching { body ->
            json.decodeFromString<V3GameDisplay>(body).game
        }

    /** 图鉴清单（角色图鉴、奇波图鉴…） */
    suspend fun fetchCatalogs(domain: String = AZUR_DOMAIN): Result<List<V3Catalog>> =
        getJson("$BASE_URL/api/games/$domain/catalogs/navigation").mapCatching { body ->
            json.decodeFromString<V3CatalogNavigation>(body).catalogs.filter { it.catalogKey.isNotBlank() }
        }

    /** 某个图鉴下的全部条目（接口目前一次性返回全量，无分页参数） */
    suspend fun fetchItems(catalogKey: String, domain: String = AZUR_DOMAIN): Result<List<V3Item>> =
        getJson("$BASE_URL/api/games/$domain/catalogs/$catalogKey/generic/items").mapCatching { body ->
            json.decodeFromString<V3CatalogItems>(body).items.filter { it.businessId.isNotBlank() }
        }

    /** 条目详情（原始 JSON，字段随图鉴模板变化） */
    suspend fun fetchEntryDetail(
        businessId: String,
        domain: String = AZUR_DOMAIN
    ): Result<JsonObject> = getJson(
        "$BASE_URL/api/games/$domain/catalog-entries/$businessId?view=detail"
    ).mapCatching { body ->
        json.parseToJsonElement(body) as JsonObject
    }

    /** 条目详情页的规范 URL（分享/「去 Wiki」用） */
    fun entryUrl(businessId: String): String = "$BASE_URL/$AZUR_DOMAIN/codex/$businessId"

    /** 图鉴列表页 URL（「去 Wiki」兜底） */
    fun catalogUrl(): String = "$BASE_URL/$AZUR_DOMAIN/database"

    // ── 内部实现 ──

    private suspend fun getJson(url: String): Result<String> = withContext(Dispatchers.IO) {
        var lastError: Exception? = null
        repeat(MAX_RETRIES) { attempt ->
            try {
                throttle()
                val request = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", DESKTOP_UA)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    // 站点对无 Referer 的请求偶发 403：带上站内来源更接近真实浏览器
                    .header("Referer", "$BASE_URL/$AZUR_DOMAIN")
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val snippet = body.take(ERROR_BODY_LIMIT).replace('\n', ' ')
                        throw IOException("HTTP ${response.code} for $url ($snippet)")
                    }
                    if (body.isBlank()) throw IOException("空响应体: $url")
                    return@withContext Result.success(body)
                }
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "请求失败(第 ${attempt + 1}/$MAX_RETRIES 次): $url -> ${e.message}")
                if (attempt < MAX_RETRIES - 1) delay(600L * (attempt + 1))
            }
        }
        Result.failure(lastError ?: IOException("未知错误: $url"))
    }

    private suspend fun throttle() {
        rateLimitMutex.withLock {
            val now = System.currentTimeMillis()
            val gap = now - lastRequestAt.get()
            if (gap in 0 until MIN_REQUEST_INTERVAL_MS) {
                delay(MIN_REQUEST_INTERVAL_MS - gap)
            }
            lastRequestAt.set(System.currentTimeMillis())
        }
    }
}
