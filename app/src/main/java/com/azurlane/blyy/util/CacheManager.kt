package com.azurlane.blyy.util

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap

object CacheManager {
    private const val TAG = "CacheManager"
    private const val DEFAULT_MAX_SIZE = 100
    private const val DEFAULT_EXPIRE_TIME_MS = 30 * 60 * 1000L
    // Skip caching ByteArray entries larger than 512KB to avoid OOM
    private const val MAX_CACHEABLE_BYTES = 512 * 1024

    // Per-namespace max entry counts. Image bytes are heavy, so cap tightly.
    private val namespaceMaxSizes = mapOf(
        CacheNamespaces.IMAGE_DATA to 20,
        CacheNamespaces.HTML_DOCUMENT to 30,
        CacheNamespaces.WEBVIEW_RENDERED_HTML to 15
    )

    private data class CacheEntry<T>(
        val data: T,
        val timestamp: Long,
        val expiresInMs: Long = DEFAULT_EXPIRE_TIME_MS
    ) {
        fun isExpired(): Boolean = System.currentTimeMillis() - timestamp > expiresInMs
    }

    private class LRUCache<K, V>(
        private val maxSize: Int
    ) : LinkedHashMap<K, V>(maxSize, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean {
            return size > maxSize
        }
    }

    private val caches = mutableMapOf<String, LRUCache<String, CacheEntry<*>>>()
    private val lock = Any()

    // 在途加载注册表：getOrPutSuspend 的 single-flight 支持。
    // 独立作用域承载 loader，leader 协程被取消时加载结果仍可入库（缓存预热）。
    private val inFlightScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val inFlight = ConcurrentHashMap<String, Deferred<*>>()

    private fun maxEntriesFor(namespace: String): Int =
        namespaceMaxSizes[namespace] ?: DEFAULT_MAX_SIZE

    private fun <T> getOrCreateCache(namespace: String): LRUCache<String, CacheEntry<T>> {
        synchronized(lock) {
            @Suppress("UNCHECKED_CAST")
            return caches.getOrPut(namespace) { LRUCache<String, CacheEntry<*>>(maxEntriesFor(namespace)) } as LRUCache<String, CacheEntry<T>>
        }
    }

    fun <T> put(namespace: String, key: String, data: T, expiresInMs: Long = DEFAULT_EXPIRE_TIME_MS) {
        // Avoid caching oversized byte arrays which would risk OOM
        if (data is ByteArray && data.size > MAX_CACHEABLE_BYTES) {
            Log.d(TAG, "Skip caching oversized ByteArray (${data.size} bytes): $namespace/$key")
            return
        }
        synchronized(lock) {
            val cache = getOrCreateCache<T>(namespace)
            cache[key] = CacheEntry(data, System.currentTimeMillis(), expiresInMs)
            Log.d(TAG, "Cache put: $namespace/$key")
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> get(namespace: String, key: String): T? {
        synchronized(lock) {
            val cache = getOrCreateCache<T>(namespace)
            val entry = cache[key]
            if (entry != null) {
                if (!entry.isExpired()) {
                    Log.d(TAG, "Cache hit: $namespace/$key")
                    return entry.data as T
                } else {
                    cache.remove(key)
                    Log.d(TAG, "Cache expired: $namespace/$key")
                }
            }
            return null
        }
    }

    /**
     * 缓存未命中时挂起加载并写入缓存（single-flight：同一 key 的并发加载共享同一次 loader）。
     *
     * 此前无在途去重：进入 Live2D 查看器时，语音加载与皮肤名注册会并发对同一舰娘
     * 各发起一次 wiki 抓取+解析（网络与内存开销翻倍）。现在后来者直接 await 同一 Deferred。
     * loader 抛出的异常会原样传播给所有等待者（与各自独立调用时的失败语义一致）。
     */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T> getOrPutSuspend(namespace: String, key: String, expiresInMs: Long = DEFAULT_EXPIRE_TIME_MS, loader: suspend () -> T): T {
        val cacheKey = "$namespace/$key"
        while (true) {
            get<T>(namespace, key)?.let { return it }

            val existing = inFlight[cacheKey] as? Deferred<T>
            if (existing != null && existing.isActive) return existing.await()

            val mine = inFlightScope.async { loader() }
            val winner = inFlight.putIfAbsent(cacheKey, mine)
            if (winner == null) {
                try {
                    val data = mine.await()
                    put(namespace, key, data, expiresInMs)
                    return data
                } finally {
                    inFlight.remove(cacheKey, mine)
                }
            }
            // 输给了并发者：丢弃自己的加载，等待对方结果
            mine.cancel()
            (winner as? Deferred<T>)?.takeIf { it.isActive }?.let { return it.await() }
        }
    }

    fun remove(namespace: String, key: String) {
        synchronized(lock) {
            val cache = getOrCreateCache<Any>(namespace)
            cache.remove(key)
            Log.d(TAG, "Cache removed: $namespace/$key")
        }
    }
}

object CacheNamespaces {
    const val SHIP_GALLERY = "ship_gallery"
    const val SHIP_VOICES = "ship_voices"
    const val HTML_DOCUMENT = "html_document"
    const val IMAGE_DATA = "image_data"
    const val SHIP_LIST = "ship_list"
    const val WEBVIEW_RENDERED_HTML = "webview_rendered_html"

    /**
     * 舰娘技能表（含图标）——「识技能」玩法的题库缓存。
     *
     * 单条记录是一艘船解析出的 `List<SkillRow>`（通常 1–3 条）；
     * 与 [SHIP_LIST] 里的角色档案分开放，避免"取提示"把技能缓存挤掉。
     */
    const val SHIP_SKILLS = "ship_skills"

    /**
     * 蓝色星原旅谣（gamekee v3）条目快照——详情/语音/图集共用一份。
     *
     * 单条记录是一次 `catalog-entries/{id}?view=detail` 的映射结果（属性、技能、
     * 资料、语音、图集全在里面）。三处页面各取一次会重复请求几十到二百 KB，
     * 因此按 businessId 缓存整份快照，30 分钟过期。
     */
    const val AZUR_V3_ENTRY = "azur_v3_entry"
}
