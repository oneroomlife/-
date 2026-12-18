package com.azurlane.blyy.util.gameimport

import java.io.File

/**
 * 动态皮肤「人物 / 背景分包」归组。
 *
 * 碧蓝部分 3.8 动态皮肤并不是把全部骨骼塞进一个资源包，而是拆成相邻的两个包：
 * ```
 * spinepainting/zhibojianb_res   →  zhibojianB  ← 背景
 * spinepainting/zhibojiant_res   →  zhibojianT  ← 人物
 * ```
 * 导入后分别落成 `spinepainting/zhibojianb/` 与 `zhibojiant/` 两个目录。只按单目录
 * 加载时，查看器要么只画出人物、要么只画出背景。这里用纯文件名规则把同基名的
 * B / M / T 目录归成一组，查看器拿到组内全部目录后按 B → M → T 合成。
 *
 * 规则与 [com.azurlane.blyy.ui.components.SpineLayerPolicy] 的层标识别一致：
 * 结尾单个字母 `B/M/T`（允许前面带 `_`，也允许是紧贴数字/字母），去掉层标后
 * 基名必须至少含一个字母；因此 `2b`、`zhaohe_4`、`aersasi` 这类舰名/数字结尾不会误配。
 */
object SpineSkinGrouping {

    data class LayerKey(val base: String, val order: Int)

    private val VARIANT_SUFFIXES = listOf("_shophx", "_rw", "_hx", "_doa", "_n")

    private fun stripVariant(name: String): String {
        val lower = name.lowercase()
        for (suffix in VARIANT_SUFFIXES) {
            if (lower.endsWith(suffix) && name.length > suffix.length) {
                return name.dropLast(suffix.length)
            }
        }
        return name
    }

    /** 解析目录 id 的层标与基名；不是 B/M/T 层资源时返回 null。 */
    fun layerKey(id: String): LayerKey? {
        val raw = id.trim()
        if (raw.length < 3) return null
        val core = stripVariant(raw)
        if (core.length < 3) return null
        val order = when (core.last().uppercaseChar()) {
            'B' -> 0
            'M' -> 1
            'T' -> 2
            else -> return null
        }
        val withoutLayer = core.dropLast(1).trimEnd('_', '-')
        if (withoutLayer.length < 2 || withoutLayer.none { it.isLetter() }) return null
        return LayerKey(withoutLayer.lowercase(), order)
    }

    /**
     * 返回 [primaryDir] 所在资源根下与它同基名的全部层目录（含自身），按 B → M → T 排序。
     * 找不到合法层标时返回仅含 [primaryDir] 的列表。目录内有 `.skel` 才算可用。
     */
    fun companionDirs(primaryDir: File, assetId: String): List<File> {
        val key = layerKey(assetId) ?: return listOf(primaryDir)
        val parent = primaryDir.parentFile ?: return listOf(primaryDir)
        val siblings = parent.listFiles { f -> f.isDirectory }.orEmpty()
            .filter { dir ->
                layerKey(dir.name)?.base == key.base &&
                    dir.listFiles { f -> f.isFile && f.name.endsWith(".skel", true) }
                        .orEmpty().isNotEmpty()
            }
            .sortedWith(
                compareBy<File> { layerKey(it.name)?.order ?: 99 }
                    .thenBy { it.name.lowercase() }
            )
        if (siblings.none { it.absolutePath == primaryDir.absolutePath }) return listOf(primaryDir)
        return siblings
    }
}
