package com.azurlane.blyy.ui.components

import kotlin.math.roundToInt

/**
 * 4.x 骨骼的取景基准：**多帧采样 + 中位数帧**，与 3.8 实现
 * （`SpineSdView.measureContentBox` → `representativeBox`）同一套思路。
 *
 * 为什么不能只看首帧包围盒：实测 `char/2B` 的 `stand` 动画里有一段走位——
 *
 * ```
 * t=0.00  bounds 431×375   →  中位数帧大约在这个量级
 * t=7.35  bounds 552×322
 * t=8.40  bounds 602×350      ← 走了两大步
 * t=9.45  bounds 507×580      ← y 也拉到 512（画布高只有 301）
 * ```
 *
 * 若拿首帧当基准，中段模型会明显跑出取景框；若拿「全部帧并集」当基准，
 * 模型又会被压得很小（并集比典型姿态大 50%+）。取**面积中位数**那一帧，
 * 代表「这个角色常态占多大」，四周再留一点余量，画面就稳定了。
 */
internal object Spine4FramingSampler {

    /** 采样帧数：与 3.8 的默认值一致（多了没有收益，少了容易被极端姿态带偏） */
    const val SAMPLE_COUNT = 12

    /** 取景余量：四周各留 6%（3.8 的 CONTENT_MARGIN_RATIO 同值） */
    const val MARGIN_RATIO = 0.06f

    data class Box(
        val left: Float,
        val bottom: Float,
        val width: Float,
        val height: Float
    ) {
        val centerX: Float get() = left + width / 2f
        val centerY: Float get() = bottom + height / 2f
        val area: Float get() = width * height
        val isValid: Boolean get() = width > 1f && height > 1f
    }

    /**
     * 从逐帧包围盒里挑「代表性」的一帧并加余量。
     *
     * @param frames 各采样时刻的包围盒（调用方按时间顺序传入；无效帧可自行跳过）
     * @param canvasWidth/Height 作者画布，仅用于**上限约束**：
     *   若代表帧比画布大很多（特效离体），按画布裁一下，避免模型被缩得过小。
     * @return null 表示没有任何有效帧
     */
    fun representative(
        frames: List<Box>,
        canvasWidth: Float = 0f,
        canvasHeight: Float = 0f,
        marginRatio: Float = MARGIN_RATIO
    ): Box? {
        val valid = frames.filter { it.isValid }
        if (valid.isEmpty()) return null

        // 【多图层】取景框必须**包住所有图层的代表帧**，否则背景层会被裁掉一块。
        // 单图层时 `union` 就等于那一帧，行为不变。
        val unionLeft = valid.minOf { it.left }
        val unionBottom = valid.minOf { it.bottom }
        val unionRight = valid.maxOf { it.left + it.width }
        val unionTop = valid.maxOf { it.bottom + it.height }

        // 面积中位数那一帧 = 常态姿态（排序后取中间，偶数取偏小的那个，
        // 避免被个别「伸展帧」抬高）
        val sorted = valid.sortedBy { it.area }
        val median = sorted[(sorted.size - 1) / 2]

        // 基准尺寸取「中位数帧」，但位置与范围要覆盖并集：
        // 用并集的外框，避免某层（通常是背景）超出中位数帧被裁掉。
        val baseWidth = maxOf(median.width, unionRight - unionLeft)
        val baseHeight = maxOf(median.height, unionTop - unionBottom)

        // 四周留余量
        val marginX = baseWidth * marginRatio
        val marginY = baseHeight * marginRatio
        val cx = (unionLeft + unionRight) / 2f
        val cy = (unionBottom + unionTop) / 2f
        var left = cx - baseWidth / 2f - marginX
        var bottom = cy - baseHeight / 2f - marginY
        var width = baseWidth + marginX * 2f
        var height = baseHeight + marginY * 2f

        // 上限约束：明显超出画布的，按画布收（画布是作者给的安全区）。
        // 单独按轴夹紧、以代表帧中心为锚点 —— 不要「按比例缩另一轴」，
        // 那会在两轴都超限时互相顶回去（曾经因为 coerceAtLeast(median) 反而没缩）。
        if (canvasWidth > 1f && canvasHeight > 1f) {
            val maxWidth = canvasWidth * 1.35f
            val maxHeight = canvasHeight * 1.35f
            if (width > maxWidth) {
                val cx = left + width / 2f
                width = maxWidth
                left = cx - width / 2f
            }
            if (height > maxHeight) {
                val cy = bottom + height / 2f
                height = maxHeight
                bottom = cy - height / 2f
            }
        }
        return Box(left, bottom, width, height)
    }

    /**
     * SD 小人专用：取「大多数姿态都装得下」的 80% 分位面积帧 + 四周 6% 余量。
     *
     * [representative] 为了动态皮肤的多图层叠加，必须用并集包住背景/人物所有层；
     * 但 SD 小人的单层 `stand` 里常带走位（`char/2B` 从 431×375 走到 602×580），
     * 用并集定框会让小人常态被压小。与 3.8 的 `representativeBox(keep=0.8)` 对齐：
     * 只按分位帧定中心与尺寸，极端走位帧允许略微出框。
     */
    fun representativeForCharacter(
        frames: List<Box>,
        canvasWidth: Float = 0f,
        canvasHeight: Float = 0f,
        marginRatio: Float = MARGIN_RATIO
    ): Box? {
        val valid = frames.filter { it.isValid }
        if (valid.isEmpty()) return null
        val sorted = valid.sortedBy { it.area }
        val index = ((sorted.size - 1) * 0.8f).roundToInt().coerceIn(0, sorted.size - 1)
        val pick = sorted[index]
        val padX = pick.width * marginRatio
        val padY = pick.height * marginRatio
        var left = pick.left - padX
        var bottom = pick.bottom - padY
        var width = pick.width + padX * 2f
        var height = pick.height + padY * 2f
        // 与 representative 相同：作者画布只做 1.35x 上限约束，防止个别特效把框撑爆。
        if (canvasWidth > 1f && canvasHeight > 1f) {
            val maxWidth = canvasWidth * 1.35f
            val maxHeight = canvasHeight * 1.35f
            if (width > maxWidth) {
                val cx = left + width / 2f
                width = maxWidth
                left = cx - width / 2f
            }
            if (height > maxHeight) {
                val cy = bottom + height / 2f
                height = maxHeight
                bottom = cy - height / 2f
            }
        }
        return Box(left, bottom, width, height)
    }
}
