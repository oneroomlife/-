package com.azurlane.blyy.util.unity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 边缘颜色扩散。
 *
 * 线上样本（`banerwei_4` 图集页）实测：全透明 gutter 的 RGB **全是 0**。
 * 直通 alpha 一旦被线性过滤，就会把这层黑插值进部件轮廓 —— 也就是
 * 「纹理边缘衔接处的黑边」。扩散后的 gutter 存的是邻居颜色，插值不再发黑。
 */
class AlphaBleedTest {

    private fun alpha(pixel: Int) = (pixel ushr 24) and 0xFF
    private fun red(pixel: Int) = (pixel shr 16) and 0xFF

    @Test
    fun `透明像素被染成邻居颜色且 alpha 不变`() {
        // 3×3，左半边不透明红，右半边全透明
        val width = 3
        val height = 3
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            pixels[y * width] = 0xFFFF0000.toInt()
            pixels[y * width + 1] = 0xFFFF0000.toInt()
        }
        val filled = AlphaBleed.bleed(pixels, width, height, passes = 1)
        assertEquals("第 3 列三行都应该被填充", 3, filled)
        // 最右列：alpha 仍为 0，RGB 变成邻居的红色
        for (y in 0 until height) {
            val pixel = pixels[y * width + 2]
            assertEquals(0, alpha(pixel))
            assertEquals(255, red(pixel))
        }
    }

    @Test
    fun `不透明像素不会被改写`() {
        val pixels = IntArray(9) { 0x8000FF00.toInt() } // 半透明绿
        AlphaBleed.bleed(pixels, 3, 3, passes = 2)
        pixels.forEach { assertEquals(0x8000FF00.toInt(), it) }
    }

    @Test
    fun `多轮扩散能填满更宽的透明带`() {
        val width = 6
        val height = 1
        val pixels = IntArray(width * height)
        pixels[0] = 0xFF3366CC.toInt()
        // 1 轮只能补到 x=1；2 轮补到 x=2
        AlphaBleed.bleed(pixels, width, height, passes = 1)
        assertEquals(0, alpha(pixels[2]))
        assertEquals(0, red(pixels[2]))

        AlphaBleed.bleed(pixels, width, height, passes = 1)
        assertEquals(0x33, red(pixels[2]))
    }

    @Test
    fun `整图不透明时一轮都不做`() {
        val pixels = IntArray(16) { 0xFFAABBCC.toInt() }
        assertEquals(0, AlphaBleed.bleed(pixels, 4, 4, passes = 3))
        pixels.forEach { assertEquals(0xFFAABBCC.toInt(), it) }
    }

    @Test
    fun `滚动行实现不会沿直线无限拖尾`() {
        // 5×1：只有最左一个是实色，其余全透明。单轮之后只有 x=1 被填充，
        // x=2..4 必须保持黑色 —— 否则说明快照被同轮的写入污染了（无限拖尾）。
        val width = 5
        val pixels = IntArray(width)
        pixels[0] = 0xFFFFFFFF.toInt()
        AlphaBleed.bleed(pixels, width, 1, passes = 1)
        assertEquals(255, red(pixels[1]))
        for (x in 2 until width) {
            assertEquals("x=$x 不该被填充", 0, red(pixels[x]))
        }
    }

    @Test
    fun `越界参数直接返回 0`() {
        assertEquals(0, AlphaBleed.bleed(IntArray(4), 0, 4, passes = 1))
        assertEquals(0, AlphaBleed.bleed(IntArray(4), 4, 4, passes = 0))
        assertEquals(0, AlphaBleed.bleed(IntArray(2), 4, 4, passes = 1))
        assertTrue(true)
    }
}
