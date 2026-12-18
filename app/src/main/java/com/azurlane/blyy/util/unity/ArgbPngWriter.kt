package com.azurlane.blyy.util.unity

import android.graphics.Bitmap
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * **直通（非预乘）alpha** 的 PNG 落盘工具。
 *
 * 为什么不能直接 `Bitmap.compress`：
 * Android 的 `ARGB_8888` 位图默认按**预乘**存储，透明像素的 RGB 在写入时会被
 * 乘成 0；而我们为了消除「纹理边缘的黑边」，恰恰要给透明像素补上邻居颜色
 * （[AlphaBleed]）。用默认位图写盘会把补好的颜色又抹掉，等于白做。
 *
 * 做法：`setPremultiplied(false)` 声明「这份数据是直通的」，再用 `setPixels`
 * 原样写入，`compress(PNG)` 就会保留透明像素的 RGB。
 *
 * 这也是「开启非预乘阿尔法」在落盘侧的落点：管线里所有贴图/合成产物统一
 * 以直通 alpha + 边缘颜色扩散保存，渲染侧再按直通 alpha 混合
 * （`SRC_ALPHA, ONE_MINUS_SRC_ALPHA`），整条链路不存在「乘两次」的环节。
 */
internal object ArgbPngWriter {

    private const val TAG = "ArgbPngWriter"

    /**
     * 超过该像素数就不再为了扩散额外申请整图 int 数组。
     *
     * 17M 像素覆盖 4096²（16.7M）整页图集：直通位图可原地 getPixels → 扩散 → setPixels，
     * 只额外占一份 IntArray（约 64MB），不再像旧阈值 8M 那样把 4K 页直接跳过扩散。
     * 更大的图（>17M）才退化为直接压缩。
     */
    const val MAX_BLEED_PIXELS = 17_000_000

    /**
     * 写直通 alpha PNG（带边缘颜色扩散）。
     *
     * @param pixels ARGB_8888 行优先像素，**直通 alpha**（不会被原地改写语义）
     * @param bleedPasses 0 = 不扩散
     */
    fun write(
        pixels: IntArray,
        width: Int,
        height: Int,
        outFile: File,
        bleedPasses: Int = AlphaBleed.DEFAULT_PASSES,
        straightenIfPma: Boolean = false
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        if (pixels.size < width * height) return false
        if (straightenIfPma) {
            val detection = PremultipliedAlpha.detectArgb(pixels, width, height)
            if (detection.premultiplied) {
                PremultipliedAlpha.unpremultiplyInPlace(pixels, width, height)
                Log.i(
                    TAG,
                    "PMA→straight（直通 PNG）：${outFile.name} samples=${detection.coloredSamples} " +
                        "ok=${"%.3f".format(detection.okFraction)} median=${"%.3f".format(detection.medianRatio)}"
                )
            }
        }
        if (bleedPasses > 0) {
            runCatching { AlphaBleed.bleed(pixels, width, height, bleedPasses) }
                .onFailure { Log.w(TAG, "边缘颜色扩散失败（忽略）：${it.message}") }
        }
        val bitmap = toStraightBitmap(pixels, width, height)
        try {
            outFile.parentFile?.mkdirs()
            outFile.outputStream().buffered().use { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                    throw IOException("PNG 编码失败：${outFile.name}")
                }
            }
            return true
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /**
     * 写位图为直通 alpha PNG：像素数允许时先取像素做扩散，否则直接压缩。
     */
    fun write(
        bitmap: Bitmap,
        outFile: File,
        maxBleedPixels: Int = MAX_BLEED_PIXELS,
        straightenIfPma: Boolean = false
    ): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return false
        val pixelsCount = width.toLong() * height
        if (bitmap.config == Bitmap.Config.HARDWARE) {
            // Hardware Bitmap 无法 getPixels/setPixels；直接交给系统编码。
            outFile.parentFile?.mkdirs()
            outFile.outputStream().buffered().use { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                    throw IOException("PNG 编码失败：${outFile.name}")
                }
            }
            return true
        }
        if (pixelsCount <= maxBleedPixels) {
            val pixels = IntArray(width * height)
            val read = runCatching {
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            }.isSuccess
            if (read) {
                if (straightenIfPma) {
                    val detection = PremultipliedAlpha.detectArgb(pixels, width, height)
                    if (detection.premultiplied) {
                        PremultipliedAlpha.unpremultiplyInPlace(pixels, width, height)
                        Log.i(
                            TAG,
                            "PMA→straight（解码位图）：${outFile.name} " +
                                "samples=${detection.coloredSamples} ok=${"%.3f".format(detection.okFraction)} " +
                                "median=${"%.3f".format(detection.medianRatio)}"
                        )
                    }
                }
                // 解码器返回的直通位图（setPremultiplied(false)）可直接原地写回，
                // 省去再分配一张 64MB 直通位图的峰值内存。
                if (bitmap.isMutable && !bitmap.isPremultiplied && bitmap.config == Bitmap.Config.ARGB_8888) {
                    runCatching { AlphaBleed.bleed(pixels, width, height, AlphaBleed.DEFAULT_PASSES) }
                        .onFailure { Log.w(TAG, "边缘颜色扩散失败（忽略）：${it.message}") }
                    val wrote = runCatching {
                        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
                    }
                    if (wrote.isFailure || bitmap.isPremultiplied) {
                        wrote.exceptionOrNull()?.let {
                            Log.w(TAG, "直通位图回写失败，改为新建直通位图：${it.message}")
                        }
                        return write(pixels, width, height, outFile, bleedPasses = 0, straightenIfPma = false)
                    }
                    return compressBitmap(bitmap, outFile)
                }
                return write(pixels, width, height, outFile, straightenIfPma = false)
            }
        }
        // 超大图或无法读取像素的位图：直通位图直接压缩（alpha=0 的 RGB 已保留）；
        // 预乘位图则先经 getPixels（非预乘颜色）重建直通 PNG，避免把预乘字节误标为直通。
        if (!bitmap.isPremultiplied && !straightenIfPma) return compressBitmap(bitmap, outFile)
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return write(pixels, width, height, outFile, bleedPasses = 0, straightenIfPma = straightenIfPma)
    }

    private fun compressBitmap(bitmap: Bitmap, outFile: File): Boolean {
        outFile.parentFile?.mkdirs()
        outFile.outputStream().buffered().use { stream ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                throw IOException("PNG 编码失败：${outFile.name}")
            }
        }
        return true
    }

    /**
     * 把可能带预乘标记的位图转成直通位图。已经是直通（`!isPremultiplied`）时原样返回。
     * `Bitmap.getPixels` 返回非预乘 ARGB，重建时必须先 `setPremultiplied(false)` 再写像素。
     */
    fun straightCopy(bitmap: Bitmap): Bitmap {
        if (!bitmap.isPremultiplied) return bitmap
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return toStraightBitmap(pixels, w, h)
    }

    /**
     * 从直通 alpha 的像素数组创建位图（不做预乘）。
     *
     * 解码链路统一用它，保证「补过色的透明像素」不会在创建位图时被抹成黑色，
     * 后续 `getPixels`（例如立绘合成的取像素）也能读到扩散后的颜色。
     */
    fun toStraightBitmap(pixels: IntArray, width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.setPremultiplied(false)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return bitmap
    }
}
