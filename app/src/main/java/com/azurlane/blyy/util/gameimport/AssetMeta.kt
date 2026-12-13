package com.azurlane.blyy.util.gameimport

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** 资源目录内的约定文件名 */
object AssetFiles {
    /** Spine 侧车元信息（骨骼名 / 版本 / 页列表） */
    const val SPINE_META = "spine.json"

    /** 静态立绘侧车元信息 */
    const val PAINTING_META = "painting.json"

    /** 静态立绘图片文件名 */
    const val PAINTING_IMAGE = "painting.png"

    /** Live2D 侧车（由 AlLive2dExtractor 写出） */
    const val LIVE2D_SOURCE = "_blyy_source.json"
}

@Serializable
data class SpineSkeletonMeta(
    /** 骨骼主名（`<name>.skel` / `<name>.atlas`） */
    val name: String,
    /** Spine 二进制版本，如 `3.8.99`；null = 未识别 */
    val version: String? = null,
    /** 该骨骼引用的图集页文件名 */
    val pages: List<String> = emptyList()
)

@Serializable
data class SpineAssetMeta(
    /** [GameAssetKind.key] */
    val kind: String = GameAssetKind.SD_CHAR.key,
    /** 默认骨骼主名 */
    val primary: String = "",
    val skeletons: List<SpineSkeletonMeta> = emptyList(),
    /** 全部页的尺寸汇总（如 `2048x512`） */
    val textureSize: String? = null,
    /** 来源资源包名 */
    val source: String? = null,
    val createdAt: Long = 0L
)

@Serializable
data class PaintingAssetMeta(
    val file: String = AssetFiles.PAINTING_IMAGE,
    val width: Int = 0,
    val height: Int = 0,
    /** Unity TextureFormat（排查解码问题用） */
    val unityFormat: Int = 0,
    /**
     * 还原方式（[PaintingComposer.Mode.key]）：
     * - `layout`：按 prefab 的 MeshImage 图层布局多层合成（与游戏内一致）
     * - `mesh`：按 `_tex` 包内的 Mesh 单层还原（经典立绘）
     * - `raw`：贴图本身就是成品，原样导出
     */
    val mode: String = "raw",
    /** 实际参与合成的图层数（layout 模式多为 2~4，mesh/raw 恒为 1） */
    val layers: Int = 1,
    /** prefab 里声明了、但因缺包/缺图而跳过的图层数 */
    val skippedLayers: Int = 0,
    /** 主图集尺寸，如 `2048x1132`；null = 未记录（历史产物） */
    val atlas: String? = null,
    /**
     * 还原完整性提示；null = 正常。
     *
     * 典型值：`顶部约 23% 没有图层覆盖（该立绘可能还有未下载的图层包）` —— 说明 prefab
     * 声明的画布比实际能拿到的网格高，通常意味着游戏内资源没下全，或该皮肤是分层资源。
     */
    val warning: String? = null,
    val source: String? = null,
    val createdAt: Long = 0L
) {
    /** 是否经过网格/布局还原（false = 贴图本身就是成品） */
    val composed: Boolean get() = mode != "raw"
}

/** 侧车元信息读写（容错优先：读失败当作「无侧车」，由调用方按目录内容推断） */
object AssetMetaStore {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** 缓存条目：文件指纹（mtime + 长度）+ 解析结果 */
    private data class CachedMeta(val modified: Long, val length: Long, val value: Any?)

    /**
     * 侧车解析结果缓存（LRU）。
     *
     * 真实库规模下 [GameAssetLibrary.scanAll] 要过 6000+ 个资产目录，每个目录至少一次
     * 文件读 + JSON 反序列化；而侧车只在导入时写一次，属于「读极多、写极少」。
     * 按 (路径, mtime, 长度) 做键后，导入/删除/重命名触发的重复刷新退化成一次 stat + 命中。
     *
     * 文件被重写（重新导入）时 mtime/长度变化 → 自然失效；[writeSpine]/[writePainting]
     * 另外主动剔除，避免文件系统 mtime 精度不足导致读到旧值。
     */
    private val metaCache = object : LinkedHashMap<String, CachedMeta>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedMeta>?): Boolean =
            size > MetaCacheCapacity
    }

    /** 命中缓存则直接返回；否则读取 + 解析并写回缓存 */
    private fun <T> cached(file: File, decode: (File) -> T?): T? {
        if (!file.isFile) return null
        val modified = file.lastModified()
        val length = file.length()
        synchronized(metaCache) {
            metaCache[file.path]?.let { hit ->
                if (hit.modified == modified && hit.length == length) {
                    @Suppress("UNCHECKED_CAST")
                    return hit.value as T?
                }
            }
        }
        val value = decode(file)
        synchronized(metaCache) { metaCache[file.path] = CachedMeta(modified, length, value) }
        return value
    }

    fun readSpine(dir: File): SpineAssetMeta? =
        cached(File(dir, AssetFiles.SPINE_META)) { file ->
            runCatching { json.decodeFromString<SpineAssetMeta>(file.readText()) }.getOrNull()
        }

    fun writeSpine(dir: File, meta: SpineAssetMeta) {
        val file = File(dir, AssetFiles.SPINE_META)
        runCatching {
            file.writeText(json.encodeToString(SpineAssetMeta.serializer(), meta))
        }
        synchronized(metaCache) { metaCache.remove(file.path) }
    }

    fun readPainting(dir: File): PaintingAssetMeta? =
        cached(File(dir, AssetFiles.PAINTING_META)) { file ->
            runCatching { json.decodeFromString<PaintingAssetMeta>(file.readText()) }.getOrNull()
        }

    fun writePainting(dir: File, meta: PaintingAssetMeta) {
        val file = File(dir, AssetFiles.PAINTING_META)
        runCatching {
            file.writeText(json.encodeToString(PaintingAssetMeta.serializer(), meta))
        }
        synchronized(metaCache) { metaCache.remove(file.path) }
    }

    /** [metaCache] 容量上限（资产目录数量级的上界，覆盖常见库规模） */
    private const val MetaCacheCapacity = 8192
}

/**
 * Spine 骨骼文件头解析（**三种布局**）。
 *
 * 只读头部，不解析骨骼内容 —— 导入时用它确认「这是什么版本」，版本不被运行时支持时
 * 给出可执行的提示，而不是让运行时抛一个空指针式的黑屏。
 *
 * 实测到的三种布局（碧蓝航线 2026-12 客户端）：
 *
 * ```
 * 3.7 / 3.8  [varint len][hash 文本][varint len][version 文本] …
 *            1c "GD4r7G7aImBhy+wmxgw5MKb3s/w" 07 "3.8.99" …
 *
 * 4.0+       [8 字节原始 hash][varint len][version 文本] …
 *            e0 51 3c fc b5 1f 4e d6 07 "4.3.23" …
 *
 * JSON       { "skeleton": { "hash": "…", "spine": "4.3.23" }, … }
 * ```
 *
 * 4.x 把 hash 从「长度前缀 + base64 文本」改成了 **8 字节原始值**，所以旧实现按
 * 「长度前缀」读到的长度是 224/10463 这类荒谬值，直接返回 null —— 用户看到的就是
 * 「头部解析失败（文本资源字节可能已损坏）」，而资源其实完好无损，只是版本更高。
 *
 * Spine 运行时不跨大版本兼容：3.8 运行时读不了 4.x 数据，4.x 运行时也读不了 3.8
 * 数据（实测 spine-libgdx 4.3.5 读 3.8 文件会在动画段崩掉）。因此这里必须把版本
 * 判准，才能在「不支持」时给出准确结论。
 */
object SpineBinaryHeader {

    /** 头部布局 */
    enum class Format {
        /** 3.7 / 3.8：hash 是长度前缀字符串 */
        BINARY_38,

        /** 4.0+：hash 是 8 字节原始值 */
        BINARY_40,

        /** JSON 导出（`*.json` 或后缀写成 `.skel` 的文本资源） */
        JSON,

        /** 二进制但布局无法归类（后续版本可能再加字段） */
        BINARY_UNKNOWN
    }

    data class Header(val version: String?, val format: Format) {
        /** 版本号所在的大版本（`4.3.23` → 4） */
        val major: Int? get() = version?.substringBefore('.')?.toIntOrNull()
    }

    /**
     * 当前 App 内置的两套 Spine 运行时（见 `app/libs/spine4-libgdx-4.3.5.jar` 与
     * `libs.spine.libgdx = 3.8.99.1`）。
     *
     * Spine 不跨大版本兼容：3.8 读不了 4.x，4.3 也读不了 3.8（实测动画段崩），
     * 因此导入时就要把资源分派到能读它的那一套。
     */
    enum class Runtime {
        /** spine-libgdx 3.8.99.1：3.7 / 3.8 资源 */
        V38,

        /** spine-libgdx 4.3.5（重定位到 `spine4.*`）：4.0 ~ 4.3 资源 */
        V43
    }

    /** 版本号形态：`3.8` / `3.8.99` / `4.3.23` / `4.3-beta` */
    private val VERSION_PATTERN = Regex("""^\d{1,3}\.\d{1,3}(?:\.\d{1,6})?(?:[-+][0-9A-Za-z.\-]*)?$""")

    /** hash 文本（3.8）只可能是 base64 / 十六进制这类 ASCII */
    private val HASH_PATTERN = Regex("""^[0-9A-Za-z+/=_\-]{1,128}$""")

    private const val MAX_VERSION_CHARS = 24

    /**
     * 解析头部；完全认不出来时返回 null（调用方按「非 Spine 数据」处理）。
     */
    fun read(bytes: ByteArray): Header? {
        if (bytes.size < 4) return null
        jsonHeader(bytes)?.let { return it }
        // 3.8：偏移 0 是 hash 的长度前缀
        binaryAt(bytes, 0, Format.BINARY_38)?.let { return it }
        // 4.x：前 8 字节是原始 hash
        binaryAt(bytes, 8, Format.BINARY_40)?.let { return it }
        // 兜底：在前 40 字节里找「长度前缀 + 版本号」，兼容再往后加字段的新版本。
        // 宁可识别出版本号（然后明确告知不支持），也不要误报「文件已损坏」。
        val limit = minOf(40, bytes.size - 4)
        for (offset in 1..limit) {
            val header = binaryAt(bytes, offset, Format.BINARY_UNKNOWN) ?: continue
            if (header.version != null) return header
        }
        return null
    }

    /** 兼容旧调用：只要版本号 */
    fun readVersion(bytes: ByteArray): String? = read(bytes)?.version

    /** 文件版本（读取失败返回 null） */
    fun readVersion(file: File): String? = runCatching {
        if (!file.isFile || file.length() < 16L) return null
        val head = file.inputStream().use { input ->
            val buffer = ByteArray(minOf(file.length(), 128L).toInt())
            var read = 0
            while (read < buffer.size) {
                val n = input.read(buffer, read, buffer.size - read)
                if (n <= 0) break
                read += n
            }
            buffer
        }
        readVersion(head)
    }.getOrNull()

    /**
     * 这套数据该交给哪个运行时；null = 没有能读它的运行时。
     *
     * 区间刻意写死到次版本：4.3.5 运行时能读 4.0~4.3 的数据（同大版本内向后兼容），
     * 但未来游戏升到 4.4+ 时必须再引入新运行时，不能假装能读。
     */
    fun runtimeOf(header: Header?): Runtime? {
        if (header == null) return null
        if (header.format == Format.JSON) return null // 查看器只有二进制加载路径
        return runtimeOfVersion(header.version)
    }

    fun runtimeOf(version: String?): Runtime? = runtimeOfVersion(version)

    private fun runtimeOfVersion(version: String?): Runtime? {
        if (version.isNullOrBlank()) return null
        return when {
            version.startsWith("3.7") || version.startsWith("3.8") -> Runtime.V38
            version.startsWith("4.0") || version.startsWith("4.1") ||
                version.startsWith("4.2") || version.startsWith("4.3") -> Runtime.V43
            else -> null
        }
    }

    /** 是否有一套内置运行时能读它（3.7/3.8 → 3.8 运行时；4.0~4.3 → 4.3 运行时） */
    fun isSupportedByRuntime(version: String?): Boolean = runtimeOf(version) != null

    fun isSupportedByRuntime(header: Header?): Boolean = runtimeOf(header) != null

    // ------------------------------------------------------------------ 内部

    private fun jsonHeader(bytes: ByteArray): Header? {
        var start = 0
        // UTF-8 BOM
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            start = 3
        }
        while (start < bytes.size && bytes[start].toInt().toChar().isWhitespace()) start++
        if (start >= bytes.size || bytes[start] != '{'.code.toByte()) return null
        val head = String(bytes, start, minOf(bytes.size - start, 4096), Charsets.UTF_8)
        val match = Regex(""""spine"\s*:\s*"([^"]{1,32})"""").find(head) ?: return null
        val version = match.groupValues[1].takeIf { VERSION_PATTERN.matches(it) }
        return Header(version, Format.JSON)
    }

    /**
     * 在 [offset] 处按 [format] 读版本号。
     *
     * @return null 表示这个偏移/布局对不上（不是异常，只是不匹配）
     */
    private fun binaryAt(bytes: ByteArray, offset: Int, format: Format): Header? {
        if (offset < 0 || offset >= bytes.size) return null
        var cursor = offset
        if (format == Format.BINARY_38) {
            val hash = readString(bytes, cursor) ?: return null
            if (!HASH_PATTERN.matches(hash.text)) return null
            cursor = hash.next
        }
        val version = readString(bytes, cursor) ?: return null
        if (!VERSION_PATTERN.matches(version.text)) return null
        return Header(version.text, format)
    }

    private class DecodedString(val text: String, val next: Int)

    /**
     * Spine 的字符串编码是「长度 + 1」：`0` = null、`1` = 空串、`n` = 长度 `n-1` 的 UTF-8。
     *
     * 少了这个 -1 就会把版本号读成乱码（`07` 其实是 "3.8.99" 的 6+1）。
     */
    private fun readString(bytes: ByteArray, start: Int): DecodedString? {
        var cursor = start
        var shift = 0
        var encoded = 0
        while (true) {
            if (cursor >= bytes.size || shift > 28) return null
            val b = bytes[cursor++].toInt() and 0xFF
            encoded = encoded or ((b and 0x7F) shl shift)
            if (b and 0x80 == 0) break
            shift += 7
        }
        if (encoded <= 0) return null
        val length = encoded - 1
        if (length > MAX_VERSION_CHARS * 6) return null
        if (length == 0) return DecodedString("", cursor)
        if (cursor + length > bytes.size) return null
        val text = String(bytes, cursor, length, Charsets.UTF_8)
        // 版本/hash 都是 ASCII；含控制字符说明偏移读错了（4.x 的原始 hash 就是这样被挡掉的）
        if (text.any { it.code < 0x20 || it.code > 0x7E }) return null
        return DecodedString(text, cursor + length)
    }
}
