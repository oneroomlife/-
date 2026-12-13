package com.azurlane.blyy.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import coil.size.Size
import coil.transform.Transformation

/**
 * 裁掉图片四周的**透明留白**，让画面真正铺满所在容器。
 *
 * 为什么需要：
 * gamekee v3（蓝色星原旅谣）的图鉴缩略图并非「填满画布的证件照」，而是
 * 一张带大片透明边的作品图（实测 572×708 的 PNG，不透明内容只占
 * x=62..475 / y=141..649，即左右各留 10%~17%、上方留 20%）。这类图直接丢进
 * 0.75 纵宽比的卡片里，会被 `ContentScale.Crop` 放大后「人像占一半、上下透出卡片底色」，
 * 用户看到的就是「角色图片和卡片不适配」。
 *
 * 处理方式：解码后扫一遍 alpha，求出不透明内容的包围盒（[TransparentTrim.bounds]），
 * 只把这一块重新画进一张紧凑的位图。留白太少（< [minPaddingRatio]）时原样返回，
 * 避免对本来就填满的图做一次无意义的重新编码。
 *
 * 关键取舍：
 * - **只按 alpha 判定**，不认"白色"：星原缩略图的留白是 `alpha=0` 的透明区
 *   （RGB 虽然是 255,255,255），按 alpha 裁不会误伤角色身上的白裙子。
 * - **重新绘制而非 `Bitmap.createBitmap(src, x, y, w, h)`**：后者在不可变位图上
 *   会与原图**共享像素缓冲**，Coil 两边的引用一旦分别回收就会出现
 *   "trying to use a recycled bitmap"。这里复制一份，代价只有裁剪后的大小。
 * - 结果参与 Coil 的缓存键（[key]），同一 URL 只计算一次。
 */
class TrimTransparentEdgesTransformation(
    private val alphaThreshold: Int = TransparentTrim.DEFAULT_ALPHA_THRESHOLD,
    private val minPaddingRatio: Float = TransparentTrim.DEFAULT_MIN_PADDING_RATIO
) : Transformation {

    override val cacheKey: String = "trim-transparent-v1-${alphaThreshold}-${minPaddingRatio}"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        // 硬件位图（Bitmap.Config.HARDWARE）读不到像素，也只能原样返回；
        // 需要裁剪的请求方应同时设置 ImageRequest.allowHardware(false)
        if (input.config == Bitmap.Config.HARDWARE) return input
        val width = input.width
        val height = input.height
        if (width < 4 || height < 4) return input

        val pixels = IntArray(width * height)
        val read = runCatching { input.getPixels(pixels, 0, width, 0, 0, width, height) }.isSuccess
        if (!read) return input

        val bounds = TransparentTrim.bounds(pixels, width, height, alphaThreshold) ?: return input
        if (!TransparentTrim.isWorthCropping(bounds, width, height, minPaddingRatio)) return input

        val output = Bitmap.createBitmap(bounds.width, bounds.height, Bitmap.Config.ARGB_8888)
        Canvas(output).drawBitmap(
            input,
            -bounds.left.toFloat(),
            -bounds.top.toFloat(),
            Paint(Paint.FILTER_BITMAP_FLAG)
        )
        return output
    }
}

/**
 * 透明留白裁剪的纯计算部分（不依赖 `Bitmap`，可在 JVM 单元测试里验证）。
 */
object TransparentTrim {

    /** 视为「不透明内容」的 alpha 下限：抗锯齿边缘的 1~7 灰阶不算内容 */
    const val DEFAULT_ALPHA_THRESHOLD = 8

    /**
     * 触发裁剪的留白比例下限（单边平均值）。
     *
     * 0.02 的含义：四边合计留白超过画布约 8% 才裁。星原缩略图实测约 35%，
     * 而正常证件照式缩略图通常 < 5%，不会被误裁。
     */
    const val DEFAULT_MIN_PADDING_RATIO = 0.02f

    /** 不透明内容包围盒（右/下为开区间） */
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    /**
     * 求不透明内容包围盒；整张图都透明时返回 null。
     *
     * @param pixels `ARGB_8888` 行优先像素（`Bitmap.getPixels` 的输出）
     */
    fun bounds(
        pixels: IntArray,
        width: Int,
        height: Int,
        alphaThreshold: Int = DEFAULT_ALPHA_THRESHOLD
    ): Bounds? {
        if (width <= 0 || height <= 0) return null
        if (pixels.size < width * height) return null
        val threshold = alphaThreshold.coerceIn(1, 255)

        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        for (y in 0 until height) {
            val rowBase = y * width
            for (x in 0 until width) {
                val alpha = (pixels[rowBase + x] ushr 24) and 0xFF
                if (alpha < threshold) continue
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (maxX < minX || maxY < minY) return null
        return Bounds(left = minX, top = minY, right = maxX + 1, bottom = maxY + 1)
    }

    /**
     * 留白是否多到值得裁剪。
     *
     * 用「四边留白占画布边长的平均比例」衡量，两侧都算：只裁一边（例如只有顶部留白）
     * 也能被识别出来，这正是星原缩略图的情况。
     */
    fun isWorthCropping(
        bounds: Bounds,
        width: Int,
        height: Int,
        minPaddingRatio: Float = DEFAULT_MIN_PADDING_RATIO
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        if (bounds.width <= 0 || bounds.height <= 0) return false
        if (bounds.width == width && bounds.height == height) return false
        val horizontal = (bounds.left + (width - bounds.right)).toFloat() / width
        val vertical = (bounds.top + (height - bounds.bottom)).toFloat() / height
        val average = (horizontal + vertical) / 2f
        return average > minPaddingRatio
    }
}
