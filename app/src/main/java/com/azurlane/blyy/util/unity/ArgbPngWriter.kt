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
     * 8M 像素 ≈ 32MB 的临时数组。4K 图集（4096² = 16.7M）本来就已经贴着内存上限，
     * 再要一份整图数组在弱机上会直接把进程顶掉 —— 这类图退化为「直接压缩」，
     * 只是没有边缘扩散，不会有别的问题。
     */
    const val MAX_BLEED_PIXELS = 8_000_000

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
        bleedPasses: Int = AlphaBleed.DEFAULT_PASSES
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        if (pixels.size < width * height) return false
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
        maxBleedPixels: Int = MAX_BLEED_PIXELS
    ): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return false
        if (width.toLong() * height <= maxBleedPixels && bitmap.config != Bitmap.Config.HARDWARE) {
            val pixels = IntArray(width * height)
            val read = runCatching {
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            }.isSuccess
            if (read) return write(pixels, width, height, outFile)
        }
        outFile.parentFile?.mkdirs()
        outFile.outputStream().buffered().use { stream ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                throw IOException("PNG 编码失败：${outFile.name}")
            }
        }
        return true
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
