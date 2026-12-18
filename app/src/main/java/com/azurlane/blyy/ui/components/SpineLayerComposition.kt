package com.azurlane.blyy.ui.components

import java.io.File

/**
 * 一次渲染实际要加载的一套骨骼：所在目录 + 骨骼主名 + 所属图层。
 *
 * [dirPath] 之所以必须跟随每个候选：分包动态皮肤的 B / T 骨骼分别位于两个目录
 * （`zhibojianb/`、`zhibojiant/`），同名规则之外还要从各自目录读 `.skel/.atlas/.png`。
 */
internal data class SpineLayerCandidate(
    val dirPath: String,
    val assetName: String,
    val layer: SpineLayerPolicy.Layer
)

/**
 * 多骨骼 / 多目录动态皮肤的图层解析器（3.8 与 4.x 共用）。
 *
 * 输入：主目录 + 主骨骼名 + 同组兄弟目录（由
 * [com.azurlane.blyy.util.gameimport.SpineSkinGrouping.companionDirs] 按资源 id 的
 * B/M/T 尾标配对，例如 `zhibojianb` + `zhibojiant`）。
 *
 * 输出：
 * - 能从全部目录里识别出至少两种不同图层（B/M/T）→ 按 B → M → T 各保留一套
 *   （优先主骨骼，其次无变体后缀的默认形态），得到可叠加合成的候选列表；
 * - 否则退回单套主骨骼（`zhaohe_4` + `_hx`、`aersasi` + `_hx` 这类换装变体不会叠成重影）。
 */
internal object SpineLayerComposer {

    fun resolve(
        primaryDirPath: String,
        primaryAssetName: String,
        extraDirPaths: List<String> = emptyList()
    ): List<SpineLayerCandidate> {
        val single = SpineLayerCandidate(
            primaryDirPath,
            primaryAssetName,
            SpineLayerPolicy.layerOf(primaryAssetName).takeIf {
                it != SpineLayerPolicy.Layer.UNKNOWN
            } ?: SpineLayerPolicy.layerOf(File(primaryDirPath).name)
        )
        val candidates = LinkedHashMap<String, SpineLayerCandidate>()

        fun scanDir(dirPath: String) {
            val dir = File(dirPath)
            val skelFiles = dir.listFiles { f ->
                f.isFile && f.name.endsWith(".skel", ignoreCase = true)
            }?.sortedBy { it.name.lowercase() }.orEmpty()
            for (f in skelFiles) {
                val name = f.nameWithoutExtension
                if (resolveAtlasFile(dirPath, name) == null) continue
                val bySkeleton = SpineLayerPolicy.layerOf(name)
                val layer = if (bySkeleton != SpineLayerPolicy.Layer.UNKNOWN) {
                    bySkeleton
                } else {
                    // 个别资源骨骼名不遵循 B/M/T，但目录名遵循（如 xxx_t/ 里放 main.skel）
                    SpineLayerPolicy.layerOf(dir.name)
                }
                candidates["${dirPath.lowercase()}|${name.lowercase()}"] =
                    SpineLayerCandidate(dirPath, name, layer)
            }
        }

        scanDir(primaryDirPath)
        extraDirPaths.distinct()
            .filter { it != primaryDirPath }
            .forEach(::scanDir)

        val distinctLayers = candidates.values
            .map { it.layer }
            .filter { it != SpineLayerPolicy.Layer.UNKNOWN }
            .distinct()
        if (distinctLayers.size < 2) return listOf(single)

        val ordered = candidates.values.sortedWith(
            compareBy<SpineLayerCandidate> {
                if (it.dirPath == primaryDirPath && it.assetName.equals(primaryAssetName, true)) 0 else 1
            }.thenBy {
                if (it.assetName == SpineLayerPolicy.stripVariantSuffix(it.assetName)) 0 else 1
            }.thenBy {
                if (it.dirPath == primaryDirPath) 0 else 1
            }.thenBy { it.assetName.lowercase() }
        )
        val byLayer = LinkedHashMap<SpineLayerPolicy.Layer, SpineLayerCandidate>()
        for (candidate in ordered) {
            if (candidate.layer == SpineLayerPolicy.Layer.UNKNOWN) continue
            byLayer.putIfAbsent(candidate.layer, candidate)
        }
        val result = byLayer.entries.sortedBy { it.key.ordinal }.map { it.value }
        return result.ifEmpty { listOf(single) }
    }

    /** 与查看器/3.8 渲染器一致的 atlas 定位：优先 `<asset>.atlas`，退回目录同名 atlas。 */
    private fun resolveAtlasFile(dirPath: String, assetName: String): File? {
        val primary = File(dirPath, "$assetName.atlas")
        if (primary.isFile) return primary
        val fallback = File(dirPath, "${File(dirPath).name}.atlas")
        return fallback.takeIf { it.isFile }
    }
}
