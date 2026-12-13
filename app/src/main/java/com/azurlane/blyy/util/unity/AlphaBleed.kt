package com.azurlane.blyy.util.unity

/**
 * 边缘颜色扩散（alpha bleed）。
 *
 * **为什么需要**：本项目所有贴图/合成结果都用**直通（非预乘）alpha** 保存
 * —— PNG 里透明像素的 RGB 通常是 `0,0,0`。一旦这张图被双线性采样
 * （GL `GL_LINEAR`、`Canvas.drawBitmap` 缩放、`Bitmap.createScaledBitmap`），
 * GPU/CPU 会**分别**对 RGB 与 A 做插值：边缘处 50% 透明的像素会把邻居的 `RGB=0`
 * 平均进来，于是半透明描边变成灰黑色 —— 这就是用户看到的
 * 「纹理边缘衔接处有黑边、间隙」。
 *
 * 预乘 alpha 之所以没有这个问题，是因为颜色已经乘过 alpha，透明像素的 RGB 本来就是 0，
 * 插值不会「污染」不透明颜色。但图集是游戏原样导出的，改约定会牵连 atlas/UV/混合公式，
 * 所以采用业界通行的另一条路：**把边缘像素的颜色往外扩散，alpha 保持 0**。
 * 这样采样器插值到的永远是「同色 + 更低 alpha」，RGB 不再被黑色污染，
 * 直通 alpha 也能得到干净的边缘 —— 也正是「开启非预乘阿尔法」之后必须补的一步。
 *
 * 纯 Kotlin（不依赖 `android.graphics`），可直接被 JVM 单测覆盖。
 *
 * 【内存】滚动三行快照实现：额外内存只有 `3 × width` 个 int，不整图 copy。
 * 4K 图集（4096²）整图 copy 一次就是 64MB，弱机上必炸。
 */
internal object AlphaBleed {

    /** alpha 低于该值的像素视为「透明」，只补颜色、不改 alpha */
    const val ALPHA_CUTOFF = 8

    /**
     * 贴图落盘时的默认扩散轮数。
     *
     * 2 轮可以盖住 2px 透明带：图集分区之间常有 1~2px 的 padding，
     * 缩图（如 4096 → 2048）后 padding 会被压到 1px 以内。
     */
    const val DEFAULT_PASSES = 2

    /**
     * 对 [pixels]（ARGB_8888，行优先）做 [passes] 轮颜色扩散。
     *
     * 每轮：对每个「还没颜色」的像素，取它上下左右四个邻居里**有颜色**的做平均
     * （不做 alpha 加权 —— 被扩散的颜色不该改变 alpha 语义），写入自己的 RGB。
     * 扩散只沿四邻域，所以 `passes` 轮可填补宽度为 `passes` 的透明带。
     * 每轮都基于「本轮开始前」的快照计算，避免颜色沿直线无限拖尾。
     *
     * 「有颜色」= `alpha >= [ALPHA_CUTOFF]` **或** RGB 已经非黑。后者让上一轮扩散
     * 出来的像素能继续当源，否则 `passes > 1` 完全没用（被补色的像素 alpha 仍是 0）。
     *
     * @return 实际被填充的像素数（0 表示边缘已无透明像素，可提前结束）
     */
    fun bleed(pixels: IntArray, width: Int, height: Int, passes: Int = 1): Int {
        if (width <= 0 || height <= 0 || passes <= 0) return 0
        if (pixels.size < width * height) return 0

        var total = 0
        repeat(passes) {
            val filled = bleedOnce(pixels, width, height)
            total += filled
            if (filled == 0) return total
        }
        return total
    }

    private fun bleedOnce(pixels: IntArray, width: Int, height: Int): Int {
        var filled = 0

        // 三行「本轮开始前」快照：上一行 / 本行 / 下一行。轮转复用，避免每行 new IntArray。
        var previous = IntArray(width)
        var current = IntArray(width)
        var next = IntArray(width)

        for (y in 0 until height) {
            val rowBase = y * width
            System.arraycopy(pixels, rowBase, current, 0, width)
            if (y + 1 < height) {
                System.arraycopy(pixels, rowBase + width, next, 0, width)
            }
            for (x in 0 until width) {
                val pixel = current[x]
                if (hasColor(pixel)) continue

                var r = 0
                var g = 0
                var b = 0
                var count = 0

                if (y > 0) {
                    val n = previous[x]
                    if (hasColor(n)) {
                        r += (n shr 16) and 0xFF; g += (n shr 8) and 0xFF; b += n and 0xFF; count++
                    }
                }
                if (y < height - 1) {
                    val n = next[x]
                    if (hasColor(n)) {
                        r += (n shr 16) and 0xFF; g += (n shr 8) and 0xFF; b += n and 0xFF; count++
                    }
                }
                if (x > 0) {
                    val n = current[x - 1]
                    if (hasColor(n)) {
                        r += (n shr 16) and 0xFF; g += (n shr 8) and 0xFF; b += n and 0xFF; count++
                    }
                }
                if (x < width - 1) {
                    // 右邻居：本行 x+1 尚未被本轮改写，直接读 pixels 就是「本轮开始前」的值
                    val right = pixels[rowBase + x + 1]
                    if (hasColor(right)) {
                        r += (right shr 16) and 0xFF; g += (right shr 8) and 0xFF; b += right and 0xFF; count++
                    }
                }
                if (count == 0) continue

                // alpha 保持原值（0），只把颜色补上
                val alpha = (pixel ushr 24) and 0xFF
                pixels[rowBase + x] = (alpha shl 24) or
                    ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
                filled++
            }
            // 轮转：previous ← current(before y)，current ← next(before y+1)，next 复用最老的缓冲
            val recycled = previous
            previous = current
            current = next
            next = recycled
        }
        return filled
    }

    /**
     * 该像素是否「已经有颜色」。
     *
     * - 半透明/不透明（`alpha >= [ALPHA_CUTOFF]`）→ 有；
     * - 全透明但 RGB 非黑 → 这是上一轮扩散补进去的颜色，也算有（支持多轮扩散）。
     */
    private fun hasColor(pixel: Int): Boolean {
        if (((pixel ushr 24) and 0xFF) >= ALPHA_CUTOFF) return true
        return (pixel and 0x00FFFFFF) != 0
    }
}
