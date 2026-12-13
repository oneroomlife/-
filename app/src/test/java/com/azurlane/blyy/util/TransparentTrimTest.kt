package com.azurlane.blyy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 星原缩略图「透明留白裁剪」的纯计算部分。
 *
 * 实测样本：gamekee v3 的 `image` 字段是 572×708 的 PNG，不透明内容只在
 * `x=62..475 / y=141..649`，也就是四边留白合计约 35%。卡片按 0.75 纵宽比
 * 裁切显示时，那段留白会把人物挤到中间一小块 —— 用户反馈的「图片和卡片不适配」。
 */
class TransparentTrimTest {

    /** 造一张 `width×height` 全透明的图，再把 `rect` 区域涂成不透明 */
    private fun canvas(
        width: Int,
        height: Int,
        rect: IntArray
    ): IntArray {
        val pixels = IntArray(width * height) // ARGB = 0 → alpha 0
        val (left, top, right, bottom) = listOf(rect[0], rect[1], rect[2], rect[3])
        for (y in top until bottom) {
            for (x in left until right) {
                pixels[y * width + x] = 0xFFFF0000.toInt() // 不透明红
            }
        }
        return pixels
    }

    @Test
    fun `包围盒等于不透明内容`() {
        val pixels = canvas(20, 20, intArrayOf(5, 6, 15, 17))
        val bounds = TransparentTrim.bounds(pixels, 20, 20)
        assertEquals(TransparentTrim.Bounds(5, 6, 15, 17), bounds)
        assertEquals(10, bounds!!.width)
        assertEquals(11, bounds.height)
    }

    @Test
    fun `整张全透明返回 null`() {
        assertNull(TransparentTrim.bounds(IntArray(100), 10, 10))
    }

    @Test
    fun `半透明抗锯齿边不算内容`() {
        // alpha=3 的边缘像素低于默认阈值 8，不该把包围盒撑大
        val pixels = canvas(10, 10, intArrayOf(4, 4, 6, 6))
        pixels[3 * 10 + 3] = 0x03FF0000 // alpha=3
        val bounds = TransparentTrim.bounds(pixels, 10, 10)
        assertEquals(TransparentTrim.Bounds(4, 4, 6, 6), bounds)
    }

    @Test
    fun `留白够多才值得裁`() {
        val pixels = canvas(100, 100, intArrayOf(10, 12, 90, 94))
        val bounds = TransparentTrim.bounds(pixels, 100, 100)!!
        assertTrue(TransparentTrim.isWorthCropping(bounds, 100, 100))
    }

    @Test
    fun `几乎满幅的图不做无意义重编码`() {
        val pixels = canvas(100, 100, intArrayOf(0, 1, 100, 100))
        val bounds = TransparentTrim.bounds(pixels, 100, 100)!!
        assertFalse(TransparentTrim.isWorthCropping(bounds, 100, 100))
    }

    @Test
    fun `星原实测样本的留白会被裁掉`() {
        // 572×708 里内容位于 (62,141)-(475,649)
        val width = 572
        val height = 708
        val pixels = canvas(width, height, intArrayOf(62, 141, 475, 649))
        val bounds = TransparentTrim.bounds(pixels, width, height)!!
        assertTrue(TransparentTrim.isWorthCropping(bounds, width, height))
        assertEquals(413, bounds.width)
        assertEquals(508, bounds.height)
    }

    @Test
    fun `越界数组不崩`() {
        assertNull(TransparentTrim.bounds(IntArray(10), 100, 100))
        assertNull(TransparentTrim.bounds(IntArray(100), 0, 10))
    }
}
