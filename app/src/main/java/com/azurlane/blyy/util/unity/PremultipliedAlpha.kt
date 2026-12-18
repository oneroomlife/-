package com.azurlane.blyy.util.unity

import java.nio.ByteBuffer
import kotlin.math.max

/**
 * 旧贴图的**隐式预乘 alpha（PMA）检测与还原为直通 alpha**。
 *
 * 实测旧版动态皮肤图集页（`aerbien_4` / `adaerbote_4` / `aersasi`）的 PNG 没有
 * `pma: true` 声明，但半透明边缘的 RGB 已被 alpha 乘过（亮色边的 `max(RGB)/A`
 * 中位数只有 0.2~0.5）。按直通 alpha 渲染时这些像素会被再乘一次 alpha：
 * 轮廓发黑、半透明过渡变透明，用户看到的就是「透明接缝」。
 *
 * 注意不能按整体 `RGB<=A` 的比例判断：黑色线稿天然 RGB≈0，哪怕直通图也会
 * 大部分满足 `RGB<=A`。这里只看**有颜色的半透明像素**（`maxRGB >= 24`）：
 * - 预乘图：`maxRGB` 基本不会超过 `A`（留 3 级舍入误差），且 `maxRGB/A` 中位数 <= 0.95；
 * - 直通图：亮的抗锯齿边大量 `RGB > A`，`okFraction` 明显低于 0.98 或中位数接近 1。
 *
 * 判定成功后按 `RGB' = clamp(RGB * 255 / A)` 还原为直通色，alpha 保持不变。
 * 纯 Kotlin，可直接单测；像素缓冲为 RGBA8888 字节（与 `Pixmap.getPixels()` 一致）。
 */
internal object PremultipliedAlpha {

    private const val MIN_ALPHA = 16
    private const val MAX_ALPHA = 235
    private const val COLORED_THRESHOLD = 24
    private const val ROUNDING_TOLERANCE = 3
    private const val MIN_SAMPLES = 32
    private const val OK_FRACTION = 0.98f
    private const val MAX_MEDIAN_RATIO = 0.95f
    private const val SAMPLE_GRID = 512

    data class Detection(
        val premultiplied: Boolean,
        val coloredSamples: Int,
        val okFraction: Float,
        val medianRatio: Float
    )

    /** RGBA8888 字节缓冲（每像素 R,G,B,A）。不改变 position/limit。 */
    fun detectRgba(rgba: ByteBuffer, width: Int, height: Int): Detection {
        if (width <= 0 || height <= 0) return Detection(false, 0, 1f, 0f)
        val buffer = rgba.duplicate()
        return detect(width, height) { x, y ->
            val i = (y * width + x) * 4
            val r = buffer.get(i).toInt() and 0xFF
            val g = buffer.get(i + 1).toInt() and 0xFF
            val b = buffer.get(i + 2).toInt() and 0xFF
            val a = buffer.get(i + 3).toInt() and 0xFF
            val rgb = max(r, max(g, b))
            rgb to a
        }
    }

    /** ARGB 像素数组（Alpha 在最高字节）。 */
    fun detectArgb(pixels: IntArray, width: Int, height: Int): Detection {
        if (width <= 0 || height <= 0) return Detection(false, 0, 1f, 0f)
        return detect(width, height) { x, y ->
            val p = pixels[y * width + x]
            val rgb = max((p ushr 16) and 0xFF, max((p ushr 8) and 0xFF, p and 0xFF))
            rgb to ((p ushr 24) and 0xFF)
        }
    }

    private inline fun detect(
        width: Int,
        height: Int,
        pixel: (x: Int, y: Int) -> Pair<Int, Int>
    ): Detection {
        val step = max(1, max(width, height) / SAMPLE_GRID)
        val ratios = ArrayList<Float>(4096)
        var ok = 0
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val (rgb, a) = pixel(x, y)
                if (a in MIN_ALPHA..MAX_ALPHA && rgb >= COLORED_THRESHOLD) {
                    if (rgb <= a + ROUNDING_TOLERANCE) ok++
                    ratios += rgb.toFloat() / a.toFloat()
                }
                x += step
            }
            y += step
        }
        val n = ratios.size
        if (n < MIN_SAMPLES) return Detection(false, n, 1f, 0f)
        ratios.sort()
        val median = ratios[n / 2]
        val fraction = ok.toFloat() / n.toFloat()
        return Detection(
            premultiplied = fraction >= OK_FRACTION && median <= MAX_MEDIAN_RATIO,
            coloredSamples = n,
            okFraction = fraction,
            medianRatio = median
        )
    }

    fun looksPremultiplied(rgba: ByteBuffer, width: Int, height: Int): Boolean =
        detectRgba(rgba, width, height).premultiplied

    fun looksPremultiplied(pixels: IntArray, width: Int, height: Int): Boolean =
        detectArgb(pixels, width, height).premultiplied

    /** RGBA8888 字节缓冲原地非预乘（alpha 不变；A=0 的像素保持全透明）。 */
    fun unpremultiplyInPlace(rgba: ByteBuffer, width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 0
        val buffer = rgba.duplicate()
        val total = width.toLong() * height.toLong()
        val capacity = buffer.capacity().toLong()
        if (total * 4L > capacity) throw IllegalArgumentException("RGBA buffer too small")
        var changed = 0
        for (p in 0 until (width * height)) {
            val i = p * 4
            val a = buffer.get(i + 3).toInt() and 0xFF
            if (a == 0 || a == 255) continue
            for (c in 0 until 3) {
                val v = buffer.get(i + c).toInt() and 0xFF
                val straight = ((v.toInt() * 255 + a / 2) / a).coerceIn(0, 255)
                buffer.put(i + c, straight.toByte())
            }
            changed++
        }
        return changed
    }

    /**
     * RGBA8888 字节缓冲原地预乘（alpha 不变）。用于含 screen/additive 等非 normal
     * 混合模式槽的直通图集：Spine 的这些混合模式按 PMA 语义设计，不做预乘会把
     * alpha 蒙版下的 RGB（如柔光贴图）整块显示出来。
     */
    fun premultiplyInPlace(rgba: ByteBuffer, width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 0
        val buffer = rgba.duplicate()
        val total = width.toLong() * height.toLong()
        if (total * 4L > buffer.capacity().toLong()) throw IllegalArgumentException("RGBA buffer too small")
        var changed = 0
        for (p in 0 until (width * height)) {
            val i = p * 4
            val a = buffer.get(i + 3).toInt() and 0xFF
            if (a == 255) continue
            if (a == 0) {
                if (buffer.get(i).toInt() != 0 || buffer.get(i + 1).toInt() != 0 ||
                    buffer.get(i + 2).toInt() != 0
                ) {
                    buffer.put(i, 0); buffer.put(i + 1, 0); buffer.put(i + 2, 0)
                    changed++
                }
                continue
            }
            for (c in 0 until 3) {
                val v = buffer.get(i + c).toInt() and 0xFF
                val premultiplied = ((v * a + 127) / 255).coerceIn(0, 255)
                buffer.put(i + c, premultiplied.toByte())
            }
            changed++
        }
        return changed
    }

    /** ARGB 数组原地非预乘（alpha 不变；A=0 的像素清为全透明）。 */
    fun unpremultiplyInPlace(pixels: IntArray, width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 0
        val count = (width * height).coerceAtMost(pixels.size)
        var changed = 0
        for (i in 0 until count) {
            val p = pixels[i]
            val a = (p ushr 24) and 0xFF
            if (a == 0) {
                if (p != 0) {
                    pixels[i] = 0
                    changed++
                }
                continue
            }
            if (a == 255) continue
            val r = ((((p ushr 16) and 0xFF) * 255 + a / 2) / a).coerceIn(0, 255)
            val g = ((((p ushr 8) and 0xFF) * 255 + a / 2) / a).coerceIn(0, 255)
            val b = (((p and 0xFF) * 255 + a / 2) / a).coerceIn(0, 255)
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            changed++
        }
        return changed
    }
}
