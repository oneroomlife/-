package com.azurlane.blyy.ui.components

/**
 * 多骨骼资源的**图层叠放**规则。
 *
 * ## 问题
 *
 * 碧蓝的动态皮肤（`spinepainting/`）经常一个包里有**多套骨骼**，它们是游戏里
 * 同一场景的不同图层，各自独立播动画、在同一条时间轴上叠加渲染。实测：
 *
 * ```
 * yixian_2    yixian_2B  canvas 716×587   slots 1     ← 背景（整张远景）
 *             yixian_2M  canvas 819×707   slots 20    ← 中景（屏风/桌案）
 *             yixian_2T  canvas 438×518   slots 75    ← 人物（75 个部件）
 *
 * buleisite   buleisite_B   canvas 2662×1539  slots 121  ← 背景
 *             buleisite_T   canvas 3066×1660  slots 187  ← 人物
 *             buleisite_T_hx canvas 3066×1660 slots 189  ← 人物换装变体
 * ```
 *
 * 三者世界坐标中心都落在 x≈0~27（同一坐标系），所以可以**直接叠着画**：
 * 按 `B → M → T` 的顺序 draw，人物自然出现在场景里。
 *
 * 旧实现只拿 `primary` 一套骨骼渲染，于是 `yixian_2` 选中 `2M` 只画出中景
 * ——用户看到的就是「只显示背景，人物消失」。
 *
 * ## 排序与配对规则
 *
 * - **背景层**：名字以 `_B` 结尾（单字母，不是 `_Back` 之类）；
 * - **中景层**：名字以 `_M` 结尾；
 * - **人物层**：名字以 `_T` 结尾；
 * - 其它名字（`feiteliedadi`、`zhaohe_4`、`2B_2`）不属于这套命名，**不当作图层**，
 *   仍是单骨骼资源 —— 尤其 `2B_2` 里的 `2B` 是舰名，不能按 `_B` 误判。
 *
 * `_hx` 等变体（换装）与它有同一个 base 与同名画布，属于**同一图层的另一套皮肤**，
 * 只保留一套（优先 `primary`，其次不带变体后缀的那套），否则会出现两个人物重叠。
 */
internal object SpineLayerPolicy {

    /** 图层顺序（先画谁） */
    enum class Layer { BACKGROUND, MIDGROUND, CHARACTER, UNKNOWN }

    /** 一套骨骼：名字 + 画布尺寸（用于配对校验） */
    data class Skeleton(val name: String, val width: Float, val height: Float)

    /**
     * 单一骨骼的层级判定。
     *
     * 碧蓝的层标是**紧贴结尾的单个字母** B / M / T，前面可能是数字也可能是下划线：
     *
     * ```
     * yixian_2B   → base `yixian_2`  + B   （数字紧跟层标）
     * buleisite_B → base `buleisite_` + B  （下划线紧跟层标）
     * ```
     *
     * 排除项（都必须判成 [Layer.UNKNOWN]，否则会把舰名/数字后缀当成图层）：
     * - `2B` / `2B_2`：结尾不是层标，或去掉层标后 `base` 里一个字母都没有；
     * - `lafeiII_4` / `zhaohe_4`：结尾是数字；
     * - `feiteliedadi`：结尾是小写 `i`，不在层标集合里。
     */
    fun layerOf(name: String): Layer {
        // 变体后缀（_hx）要先剥掉才能看到真正的层标
        val core = stripVariant(name)
        if (core.length < 3) return Layer.UNKNOWN
        val base = core.dropLast(1)
        // base 必须至少含一个字母：`2B` 这种「纯数字 + 层标」是舰名，不是图层
        if (base.length < 2 || base.none { it.isLetter() }) return Layer.UNKNOWN
        return when (core.last()) {
            'B', 'b' -> Layer.BACKGROUND
            'M', 'm' -> Layer.MIDGROUND
            'T', 't' -> Layer.CHARACTER
            else -> Layer.UNKNOWN
        }
    }

    /** 剥掉 `_hx` / `_doa` / `_n` 这类变体后缀（与 [com.azurlane.blyy.util.gameimport.GameAssetNaming] 同源规则） */
    private fun stripVariant(name: String): String {
        val lower = name.lowercase()
        for (suffix in VARIANT_SUFFIXES) {
            if (lower.endsWith(suffix) && name.length > suffix.length) {
                return name.dropLast(suffix.length)
            }
        }
        return name
    }

    /** 供合成解析器判断「当前候选是否无换装后缀的默认形态」 */
    internal fun stripVariantSuffix(name: String): String = stripVariant(name)

    private val VARIANT_SUFFIXES = listOf("_shophx", "_rw", "_hx", "_doa", "_n")

    /** 图层基准名（去掉层标与变体）：`yixian_2T_hx` → `yixian_2` */
    fun baseOf(name: String): String {
        val core = stripVariant(name)
        if (layerOf(name) == Layer.UNKNOWN) return core
        // 层标是单个字母；`buleisite_T` 去掉后应是 `buleisite`（连带下划线一起删），
        // `yixian_2T` 去掉后是 `yixian_2`（数字不是分隔符，保留）
        val withoutLayer = core.dropLast(1)
        return if (withoutLayer.endsWith("_")) withoutLayer.dropLast(1) else withoutLayer
    }

    /**
     * 把一批骨骼按图层排好 draw 顺序。
     *
     * @param skeletons 目录里所有骨骼（含变体）
     * @param primary   资源主骨骼名（没有图层命名时就是它单独渲染）
     * @return 需要叠放的骨骼名（按绘制顺序）；返回单元素列表表示「不是图层资源」
     */
    fun drawOrder(skeletons: List<Skeleton>, primary: String): List<String> {
        if (skeletons.isEmpty()) return listOf(primary)
        // 只有至少两套能被识别成不同的已知图层时，才按图层叠放。
        // 单图层资源（如只有一个 `xxx_B`）保持原行为，避免把「舰名带 B」误判。
        val layered = skeletons.filter { layerOf(it.name) != Layer.UNKNOWN }
        val distinctLayers = layered.map { layerOf(it.name) }.distinct()
        if (layered.size < 2 || distinctLayers.size < 2) return listOf(primary)

        // 同一图层可能有变体（T 与 T_hx）：只留一套，优先 primary，其次无变体后缀的
        val byLayer = LinkedHashMap<Layer, Skeleton>()
        for (skeleton in skeletons.sortedWith(
            compareBy<Skeleton> { if (it.name.equals(primary, ignoreCase = true)) 0 else 1 }
                .thenBy { if (it.name == stripVariant(it.name)) 0 else 1 }
                .thenBy { it.name }
        )) {
            val layer = layerOf(skeleton.name)
            if (layer == Layer.UNKNOWN) continue
            byLayer.getOrPut(layer) { skeleton }
        }
        val ordered = byLayer.entries
            .sortedBy { it.key.ordinal }
            .map { it.value.name }
        return ordered.ifEmpty { listOf(primary) }
    }
}
