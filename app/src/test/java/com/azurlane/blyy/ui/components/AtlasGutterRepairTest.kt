package com.azurlane.blyy.ui.components

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

/**
 * 运行时图集 RGBA 分区外扩回归。
 *
 * 重点不是「RGB 有没有补色」，而是 **alpha 也被复制到分区外**：
 * 只做 RGB 扩散、alpha 保持 0 时，双线性采样跨越分区边界会把 alpha 拉到 0，
 * 形成一条透明接缝（本次用户反馈的「透明接缝」）。
 */
class AtlasGutterRepairTest {

    private fun put(buf: ByteBuffer, w: Int, x: Int, y: Int, r: Int, g: Int, b: Int, a: Int) {
        val i = (y * w + x) * 4
        buf.put(i, r.toByte()); buf.put(i + 1, g.toByte()); buf.put(i + 2, b.toByte()); buf.put(i + 3, a.toByte())
    }

    private fun pixel(buf: ByteBuffer, w: Int, x: Int, y: Int): IntArray {
        val i = (y * w + x) * 4
        return intArrayOf(
            buf.get(i).toInt() and 0xFF,
            buf.get(i + 1).toInt() and 0xFF,
            buf.get(i + 2).toInt() and 0xFF,
            buf.get(i + 3).toInt() and 0xFF
        )
    }

    @Test
    fun `RGBA 整体外扩两纹素且不改分区内部`() {
        val w = 9; val h = 9
        val buf = ByteBuffer.allocate(w * h * 4)
        // 3x3 分区，四边不同颜色/alpha，便于确认每条边都复制自己的 RGBA
        for (y in 3..5) for (x in 3..5) {
            val rgba = when {
                y == 3 -> intArrayOf(255, 0, 0, 255)       // 上边：不透明红
                y == 5 -> intArrayOf(0, 255, 0, 128)       // 下边：半透明绿（alpha 必须原样复制）
                x == 3 -> intArrayOf(0, 0, 255, 200)       // 左边：半透明蓝
                x == 5 -> intArrayOf(9, 8, 7, 64)          // 右边：低 alpha
                else -> intArrayOf(1, 2, 3, 4)
            }
            put(buf, w, x, y, rgba[0], rgba[1], rgba[2], rgba[3])
        }
        val before = ByteArray(buf.capacity()); buf.duplicate().get(before)

        val stats = AtlasGutterRepair.extrude(buf, w, h, listOf(AtlasGutterRepair.Rect(3, 3, 3, 3)), margin = 2)
        assertEquals(1, stats.regions)

        // 上边向外两行（含左上角 clamp 到分区左上角）
        assertArrayEquals(intArrayOf(255, 0, 0, 255), pixel(buf, w, 4, 2))
        assertArrayEquals(intArrayOf(255, 0, 0, 255), pixel(buf, w, 4, 1))
        assertArrayEquals(intArrayOf(255, 0, 0, 255), pixel(buf, w, 2, 2))
        assertArrayEquals(intArrayOf(255, 0, 0, 255), pixel(buf, w, 1, 1))
        // 下边：alpha=128 必须被复制，而不是被改成 0 / 255
        assertArrayEquals(intArrayOf(0, 255, 0, 128), pixel(buf, w, 4, 6))
        assertArrayEquals(intArrayOf(0, 255, 0, 128), pixel(buf, w, 4, 7))
        // 左边（非角）：alpha=200
        assertArrayEquals(intArrayOf(0, 0, 255, 200), pixel(buf, w, 2, 4))
        assertArrayEquals(intArrayOf(0, 0, 255, 200), pixel(buf, w, 1, 4))
        // 右边：alpha=64
        assertArrayEquals(intArrayOf(9, 8, 7, 64), pixel(buf, w, 6, 4))
        assertArrayEquals(intArrayOf(9, 8, 7, 64), pixel(buf, w, 7, 4))

        // 分区内部的每个字节都不能变
        for (y in 3..5) for (x in 3..5) {
            val i = (y * w + x) * 4
            for (c in 0 until 4) assertEquals(before[i + c], buf.get(i + c))
        }
    }

    @Test
    fun `双线性采样跨分区边界时 alpha 不再跌到零`() {
        val w = 7; val h = 5
        val buf = ByteBuffer.allocate(w * h * 4)
        for (y in 1..3) for (x in 1..3) put(buf, w, x, y, 200, 150, 100, 255)
        // 修复前：边界最后一列(x=3)与外侧(x=4)做 50/50 采样 → alpha=127.5，出现半透明细缝
        fun midAlpha(x0: Int, x1: Int, y: Int): Float =
            (pixel(buf, w, x0, y)[3] + pixel(buf, w, x1, y)[3]) / 2f
        assertEquals(127.5f, midAlpha(3, 4, 2), 0.01f)

        AtlasGutterRepair.extrude(buf, w, h, listOf(AtlasGutterRepair.Rect(1, 1, 3, 3)), margin = 2)

        assertEquals("跨分区右边界的线性采样必须保持全不透明", 255f, midAlpha(3, 4, 2), 0.01f)
        assertEquals("跨下边界同样", 255f, midAlpha(3, 4, 3), 0.01f)
        assertArrayEquals("复制的是真实像素颜色", intArrayOf(200, 150, 100, 255), pixel(buf, w, 4, 2))
    }

    @Test
    fun `相邻分区不被外扩覆盖且重叠 gutter 只写一次`() {
        val w = 8; val h = 4
        val buf = ByteBuffer.allocate(w * h * 4)
        // A: x=0..2 红，B: x=4..6 蓝，gutter 只有 x=3 一列
        for (y in 0 until h) {
            for (x in 0..2) put(buf, w, x, y, 255, 0, 0, 255)
            for (x in 4..6) put(buf, w, x, y, 0, 0, 255, 255)
        }
        val stats = AtlasGutterRepair.extrude(
            buf, w, h,
            listOf(AtlasGutterRepair.Rect(0, 0, 3, h), AtlasGutterRepair.Rect(4, 0, 3, h)),
            margin = 2
        )
        // B 的左边界仍是蓝色（外扩不能反向覆盖分区内部）
        assertArrayEquals(intArrayOf(0, 0, 255, 255), pixel(buf, w, 4, 1))
        // 唯一 gutter 像素由先处理的 A 写入，且 alpha 非 0
        assertArrayEquals(intArrayOf(255, 0, 0, 255), pixel(buf, w, 3, 1))
        // B 右侧 x=7 也被写入蓝色
        assertArrayEquals(intArrayOf(0, 0, 255, 255), pixel(buf, w, 7, 1))
        assertEquals(4 + 4, stats.extrudedPixels)
    }

    @Test
    fun `越界或空的矩形安全跳过`() {
        val w = 4; val h = 4
        val buf = ByteBuffer.allocate(w * h * 4)
        val stats = AtlasGutterRepair.extrude(
            buf, w, h,
            listOf(
                AtlasGutterRepair.Rect(-5, -5, 2, 2),
                AtlasGutterRepair.Rect(10, 10, 3, 3),
                AtlasGutterRepair.Rect(1, 1, 0, 0)
            ),
            margin = 2
        )
        assertEquals(0, stats.extrudedPixels)
    }
}
