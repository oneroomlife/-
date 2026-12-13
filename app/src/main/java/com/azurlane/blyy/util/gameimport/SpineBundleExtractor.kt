package com.azurlane.blyy.util.gameimport

import android.content.Context
import android.util.Log
import com.azurlane.blyy.util.unity.SerializedFile
import com.azurlane.blyy.util.unity.TextureStream
import com.azurlane.blyy.util.unity.UnityBundleSession
import com.azurlane.blyy.util.unity.UnityTextAssetReader
import com.azurlane.blyy.util.unity.UnityTexture
import com.azurlane.blyy.util.unity.UnityTextureExtractor
import com.azurlane.blyy.util.unity.UnityValues
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * Spine 资源包提取器：`char`（SD 小人）与 `spinepainting`（动态皮肤）共用。
 *
 * 包内结构（碧蓝 2022.3 构建）：
 * ```
 * CAB-xxxx
 *  ├─ TextAsset "<name>.atlas"   # 图集描述（可能多页）
 *  ├─ TextAsset "<name>.skel"    # Spine 3.8 二进制骨骼
 *  └─ Texture2D "<pageName>"     # 每页一张 ASTC 贴图（数据在 .resS）
 * ```
 * 输出为 libgdx Spine 运行时可直接加载的目录：
 * ```
 * <out>/<name>.skel
 * <out>/<name>.atlas
 * <out>/<page>.png ...            # 文件名严格等于图集页名
 * <out>/spine.json                # 侧车元信息（版本/页/骨骼）
 * ```
 *
 * 两个坑点（都属于「提取成功但渲染黑屏」的根因）：
 * 1. 贴图必须按**图集页名**命名，否则 `TextureAtlas` 找不到图片；
 * 2. 贴图降采样时必须同步改写图集坐标，否则区域错位、模型撕裂。
 */
@Singleton
class SpineBundleExtractor @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "SpineBundleExtractor"

        /** 图集页最长边上限：0 = 按设备内存自适应（见 [recommendedMaxPageSide]） */
        const val DEFAULT_MAX_PAGE_SIDE = 0

        /**
         * 按 Java 堆大小挑选图集页上限。
         *
         * 缩放图集会同时改写页尺寸与每个区域坐标，而图集区域之间只有很窄的
         * padding：降采样后线性过滤会把相邻区域的像素带进来，表现为「部件边缘
         * 发白、出现重影/撕裂」。因此**默认绝不缩放**，只在极端小堆设备上兜底：
         * - ≥128MB → 4096（原分辨率，与游戏内一致）
         * - 其余 → 2048
         * 4096² 的 ARGB 位图约 64MB，配合 manifest 的 `largeHeap` 在 192MB 堆设备上
         * 也能安全解码。
         */
        fun recommendedMaxPageSide(memoryClassMb: Int): Int = when {
            memoryClassMb >= 128 -> 4096
            else -> 2048
        }
    }

    data class Report(
        /** 默认骨骼主名（查看器加载用） */
        val primary: String,
        val skeletons: List<SpineSkeletonMeta>,
        val spineVersion: String?,
        /** 写出的页文件（相对目录） */
        val pages: List<String>,
        /** 页尺寸汇总（如 4096x4096） */
        val textureSize: String?,
        val elapsedMs: Long
    ) {
        val skeletonNames: List<String> get() = skeletons.map { it.name }
    }

    /**
     * 提取 [bundleFile] 到 [outputDir]（目录会被清空重建）。
     *
     * @param id 目标资源 id（用于挑选默认骨骼：与 id 同名者优先）
     * @param maxPageSide 图集页最长边上限（0 = 不限制；超过时按比例缩图并改写图集）
     */
    suspend fun extract(
        bundleFile: File,
        outputDir: File,
        id: String,
        kind: GameAssetKind = GameAssetKind.SD_CHAR,
        maxPageSide: Int = DEFAULT_MAX_PAGE_SIDE,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Report = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val pageSideLimit = if (maxPageSide > 0) maxPageSide else memoryAwarePageSide()
        val session = UnityBundleSession.open(context, bundleFile) { fraction, message ->
            onProgress(fraction * 0.35f, message)
        }
        try {
            val sf = session.serialized
            onProgress(0.38f, "读取骨骼与图集")
            val texts = readTextAssets(sf)
            val skeletons = texts.filter { it.name.endsWith(".skel", ignoreCase = true) }
            if (skeletons.isEmpty()) {
                throw IOException("资源包内没有 .skel 骨骼文件（可能选到了预制体包，请改选同名 _res 包）")
            }
            val atlases = texts.filter { it.name.endsWith(".atlas", ignoreCase = true) }
            if (atlases.isEmpty()) throw IOException("资源包内没有 .atlas 图集文件")

            val textures = UnityTextureExtractor.list(sf)
            if (textures.isEmpty()) throw IOException("资源包内没有可用的贴图")

            outputDir.deleteRecursively()
            if (!outputDir.exists() && !outputDir.mkdirs()) throw IOException("无法创建目录：${outputDir.name}")

            val skeletonMetas = mutableListOf<SpineSkeletonMeta>()
            val allPages = mutableListOf<String>()
            /** 已写出页的骨骼主名；非空时后续骨骼的页名要加前缀，避免覆盖 */
            val writtenSkeletons = mutableListOf<String>()
            var maxW = 0
            var maxH = 0
            var primaryVersion: String? = null
            /**
             * 运行时读不了的骨骼（版本过新 / 头部无法识别）。
             *
             * 单独收集而不是立刻抛：多骨骼包（如 `zhaohe_4_res` 里同时有
             * `zhaohe_4.skel` 与 `zhaohe_4_hx.skel`）只要有一套能用就该导入成功，
             * 把另一套跳过去即可；只有**一套都用不了**才整体失败。
             */
            val unsupported = mutableListOf<String>()

            skeletons.forEachIndexed { index, skelAsset ->
                val base = skelAsset.name.substringBeforeLast('.')
                val atlasAsset = atlases.firstOrNull { it.name.substringBeforeLast('.') == base }
                    ?: atlases.singleOrNull()
                    ?: throw IOException("骨骼 $base 找不到同名 .atlas 图集")
                val fractionBase = if (skeletons.size <= 1) 0.45f else 0.45f + 0.45f * index / skeletons.size
                onProgress(fractionBase, "导出骨骼 $base")

                val originalAtlas = String(atlasAsset.bytes, Charsets.UTF_8)
                // 【重要】图集原样保留 `rotate` / `size` / `orig` / `offset` 的原始语义：
                // libgdx 1.13.5 的 TextureAtlasData 会把 true/90/180/270 全部解析成
                // 正确的 degrees，spine 3.8 的 MeshAttachment.updateUVs() 对
                // 0/90/180/270 都有完整分支（碧蓝的 180/270 区域全是 mesh）。
                // 早期版本把 270→true、180→false 并翻转页像素，会让 updateUVs 走 90°
                // 分支、采样矩形整体错位（实测偏移达 434/613 px），
                // 表现为「部件乱飞 / 拼接错位 / 同色块贴错位置」。
                val rotation = SpineRotationAudit.inspect(originalAtlas)
                if (rotation.changedRegions > 0) {
                    Log.i(
                        TAG,
                        "图集 ${atlasAsset.name} 含 ${rotation.changedRegions} 个非 0° 旋转区域" +
                            "（90=${rotation.counts[90] ?: 0} 180=${rotation.counts[180] ?: 0} " +
                            "270=${rotation.counts[270] ?: 0}），保持原样交由 Spine 运行时处理"
                    )
                }
                var pages = SpineAtlasParser.pages(originalAtlas)
                if (pages.isEmpty()) throw IOException("图集 ${atlasAsset.name} 中没有页定义")

                // 页过大时按同一比例缩图 + 改写图集坐标
                val widest = pages.maxOf { max(it.width, it.height) }
                var atlasText = originalAtlas
                if (pageSideLimit > 0 && widest > pageSideLimit) {
                    val factor = pageSideLimit.toFloat() / widest
                    atlasText = SpineAtlasParser.scale(atlasText, factor)
                    pages = SpineAtlasParser.pages(atlasText)
                    Log.i(
                        TAG,
                        "图集页过大（${widest}px），按 ${String.format(java.util.Locale.US, "%.2f", factor)} 缩放并改写坐标"
                    )
                }

                // 版本必须判准：碧蓝 2026-12 客户端已把新资源升级到 Spine 4.3.x，
                // 内置的 3.8 运行时既读不了它，也不该把原因说成「文件已损坏」。
                val header = SpineBinaryHeader.read(skelAsset.bytes)
                if (header == null) {
                    unsupported += "$base（无法识别的骨骼格式）"
                    Log.w(TAG, "骨骼 $base 头部无法识别，跳过（size=${skelAsset.bytes.size}）")
                    return@forEachIndexed
                }
                val version = header.version
                if (!SpineBinaryHeader.isSupportedByRuntime(header)) {
                    unsupported += "$base（Spine ${version ?: "未知版本"}）"
                    Log.w(
                        TAG,
                        "骨骼 $base 版本 ${version ?: "未知"}（${header.format}）超出运行时支持范围，跳过"
                    )
                    return@forEachIndexed
                }
                if (primaryVersion == null) primaryVersion = version

                File(outputDir, "$base.skel").writeBytes(skelAsset.bytes)
                File(outputDir, "$base.atlas").writeText(atlasText, Charsets.UTF_8)

                // 图集页在 libgdx 里按「atlas 文件同级目录 + 页名」解析，而查看器 /
                // 资源库只扫描扁平目录（`dir.listFiles { .skel }` / `.png`），
                // 因此这里**不能**把多骨骼的页放进子目录。
                //
                // 多骨骼包（如 zhaohe_4 + zhaohe_4_hx 共用 zhaohe_4_res）里两套图集
                // 常声明同名页。若都写同名文件，后一套会覆盖前一套 → 前一套骨骼采到
                // 别人的像素（整块部件串味）。解决办法：第二个及以后骨骼的页名
                // 加骨骼前缀改写，同时改写它的 atlas 里的页名，保证自洽且扁平。
                val pagePrefix = if (writtenSkeletons.isEmpty()) "" else "$base-"
                val pageNames = mutableListOf<String>()
                pages.forEach { page ->
                    val outName = pagePrefix + page.name
                    val pageFile = resolvePageFile(outputDir, outName)
                    val texture = matchTexture(textures, page.name)
                        ?: throw IOException(
                            "图集页 ${page.name} 找不到对应贴图（包内贴图：${
                                textures.joinToString { it.name }.take(160)
                            }）"
                        )
                    val targetSide = if (pageSideLimit > 0 && widest > pageSideLimit) {
                        // 图集坐标已缩放，贴图按缩放后的页尺寸解码（保持 UV 一致）
                        max(page.width, page.height)
                    } else {
                        0
                    }
                    // 贴图逐像素原样落盘：不做任何区域旋转补偿。
                    // 旋转语义由 atlas 的 rotate + 运行时 updateUVs/updateOffset 负责，
                    // 在像素上再翻一次必然导致双倍旋转与相邻区域串味。
                    val (w, h) = UnityTextureExtractor.extract(
                        stream = TextureStream { offset, size -> session.readResource(offset, size) },
                        texture = texture,
                        outFile = pageFile,
                        maxSide = targetSide
                    )
                    maxW = maxOf(maxW, w)
                    maxH = maxOf(maxH, h)
                    pageNames += pageFile.name
                    allPages += pageFile.name
                }
                if (pageNames.isEmpty()) throw IOException("骨骼 $base 没有可导出的图集页")
                // 页名被加前缀时，图集里的页声明必须同步改写，否则 TextureAtlas 找不到图
                if (pagePrefix.isNotEmpty()) {
                    atlasText = SpineAtlasParser.rewritePageNames(
                        atlasText,
                        pages.mapIndexed { i, page -> page.name to pageNames[i] }
                    )
                    File(outputDir, "$base.atlas").writeText(atlasText, Charsets.UTF_8)
                }
                writtenSkeletons += base
                skeletonMetas += SpineSkeletonMeta(name = base, version = version, pages = pageNames)
            }

            if (writtenSkeletons.isEmpty()) {
                // 全部骨骼都用不了：这里必须说清「为什么」。
                // 游戏客户端升级到 Spine 4.x 之后，重新下载的资源包就会变成 4.x，
                // 用户重试多少次都一样 —— 提示要把「不是资源损坏、不用重下」讲明白，
                // 否则用户只会反复重新下载。
                throw IOException(
                    SpineImportMessages.unsupportedBones(
                        unsupported = unsupported,
                        versions = skeletons.mapNotNull { SpineBinaryHeader.readVersion(it.bytes) }
                    )
                )
            }

            val primary = pickPrimary(id, skeletonMetas.map { it.name })
            val textureSize = if (maxW > 0) "${maxW}x${maxH}" else null
            AssetMetaStore.writeSpine(
                outputDir,
                SpineAssetMeta(
                    kind = kind.key,
                    primary = primary,
                    skeletons = skeletonMetas,
                    textureSize = textureSize,
                    source = bundleFile.name,
                    createdAt = System.currentTimeMillis()
                )
            )
            onProgress(0.98f, "整理元信息")
            Report(
                primary = primary,
                skeletons = skeletonMetas,
                spineVersion = primaryVersion,
                pages = allPages.distinct(),
                textureSize = textureSize,
                elapsedMs = System.currentTimeMillis() - started
            )
        } finally {
            runCatching { session.close() }
        }
    }

    // ------------------------------------------------------------------ 内部

    /** 设备可用堆（MB）→ 图集页上限（带日志，便于排查缩放相关画质问题） */
    private fun memoryAwarePageSide(): Int {
        val manager = context.getSystemService(android.content.Context.ACTIVITY_SERVICE)
            as? android.app.ActivityManager
        val memoryClass = manager?.memoryClass ?: 192
        val limit = recommendedMaxPageSide(memoryClass)
        Log.i(TAG, "图集页上限=$limit（memoryClass=${memoryClass}MB）")
        return limit
    }

    private data class TextAsset(val name: String, val bytes: ByteArray)


    private fun readTextAssets(sf: SerializedFile): List<TextAsset> =
        sf.objectsOfClass(SerializedFile.CLASS_TEXT_ASSET).mapNotNull { def ->
            if (def.byteSize <= 0) return@mapNotNull null
            // 必须读原始字节：.skel 是二进制，按 string 解码会整体损坏
            val asset = UnityTextAssetReader.read(sf, def) ?: return@mapNotNull null
            TextAsset(asset.name, asset.bytes)
        }

    /** 页名 → 输出文件（保持图集里的相对路径，禁止越界） */
    private fun resolvePageFile(outputDir: File, pageName: String): File {
        val relative = pageName.replace('\\', '/').trim().trimStart('/')
        if (relative.isEmpty()) throw IOException("图集页名为空")
        if (!relative.substringAfterLast('/').contains('.')) {
            throw IOException("图集页 $pageName 缺少扩展名，无法确定图片格式")
        }
        val out = File(outputDir, relative)
        val base = outputDir.canonicalPath + File.separator
        if (!out.canonicalPath.startsWith(base)) throw IOException("图集页路径越界：$pageName")
        out.parentFile?.mkdirs()
        return out
    }

    /** 贴图与页按名字匹配（忽略扩展名与大小写）；单页单图时允许兜底 */
    private fun matchTexture(textures: List<UnityTexture>, pageName: String): UnityTexture? {
        val pageBase = pageName.substringAfterLast('/').substringBeforeLast('.').lowercase()
        textures.firstOrNull { it.name.lowercase() == pageBase }?.let { return it }
        textures.firstOrNull { it.name.substringBeforeLast('.').lowercase() == pageBase }?.let { return it }
        return null
    }

    /** 默认骨骼：与资源 id 同名 > 最短名（去掉变体后缀） > 首个 */
    private fun pickPrimary(id: String, names: List<String>): String {
        if (names.isEmpty()) return id
        names.firstOrNull { it.equals(id, ignoreCase = true) }?.let { return it }
        val variantBase = GameAssetNaming.variantOf(id)?.first
        if (variantBase != null) {
            names.firstOrNull { it.equals(variantBase, ignoreCase = true) }?.let { return it }
        }
        return names.minByOrNull { it.length } ?: names.first()
    }
}

/**
 * 图集旋转区域审计（只统计，**不改写**）。
 *
 * 存在的意义是日志与自检：一旦某个包出现大量非 0° 区域，
 * 排查渲染问题时能直接从日志确认「旋转区域数量」，
 * 避免再把「部件错位」误判成贴图或骨骼问题。
 */
internal object SpineRotationAudit {

    data class Report(
        /** 非 0° 区域总数 */
        val changedRegions: Int,
        /** 每个角度 → 区域数（键为 90/180/270） */
        val counts: Map<Int, Int>
    )

    fun inspect(atlasText: String): Report {
        val counts = mutableMapOf<Int, Int>()
        var total = 0
        atlasText.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (!line.startsWith("rotate:", ignoreCase = true)) return@forEach
            val degrees = RotationMode.degreesOf(line.substringAfter(':'))
            if (degrees == 0) return@forEach
            counts[degrees] = (counts[degrees] ?: 0) + 1
            total++
        }
        return Report(total, counts.toSortedMap())
    }
}

/**
 * 面向用户的骨骼版本提示（纯函数，便于单测）。
 *
 * 2026-12 起，碧蓝航线的新客户端把**新下载/更新**的 SD 小人与动态皮肤换成了
 * Spine 4.3.23 骨骼（实测 `char/22`、`char/2B`、`spinepainting/zhaohe_4_res`）。
 * App 现已内置两套运行时（3.8.99 与重定位到 `spine4.*` 的 4.3.5），4.0~4.3 可导入；
 * 这条提示只在**两套都读不了**时出现（更老的 3.6、未来的 4.4+、以及 JSON 骨骼）。
 *
 * 旧文案写的是「文本资源字节可能已损坏」，把用户引向「重新下载资源」这条
 * 永远走不通的路。这里改成第一句给结论、第二句给处置建议，并按 UI 的
 * `maxLines = 2` 组织顺序。
 */
internal object SpineImportMessages {

    fun unsupportedBones(unsupported: List<String>, versions: List<String>): String {
        val highest = versions.maxByOrNull { majorOf(it) }
        val versionHint = highest?.let { "Spine $it" } ?: "Spine 4.x"
        val detail = unsupported.joinToString("、").ifEmpty { "（无可用骨骼）" }
        // 读不出版本号时不能断言「资源完好」——也可能是真的损坏了，
        // 这时给「确认完整性 / 重新下载」的中性建议
        val suffix = when {
            highest == null -> "；请确认资源完整性或重新下载"
            isNewerThanRuntime(highest) -> "；资源完好，无需重新下载"
            else -> "；请重新下载该资源"
        }
        return "$versionHint 超出内置运行时支持范围（3.7/3.8、4.0~4.3）$suffix · $detail"
    }

    private fun majorOf(version: String?): Int =
        version?.substringBefore('.')?.toIntOrNull() ?: 4

    /** 版本比内置运行时更新（4.4+ / 5.x / 3.9+）→ 重下也没用 */
    private fun isNewerThanRuntime(version: String): Boolean {
        val major = version.substringBefore('.').toIntOrNull() ?: return false
        val minor = version.substringAfter('.', "").substringBefore('.').toIntOrNull() ?: 0
        return major > 4 || (major == 4 && minor > 3) || (major == 3 && minor > 8)
    }
}
