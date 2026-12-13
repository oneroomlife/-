package com.azurlane.blyy.util.unity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 碎片拼接的接缝回归。
 *
 * 立绘的 `_tex` 图集把人物切成几十块，靠 Mesh 拼回去。相邻碎片在网格里
 * 常常**不是严格共用一条边**（不同碎片的顶点由不同象限算出，彼此差零点几像素），
 * 如果光栅化只按「像素中心严格落在三角形内」判定，交界处就会漏掉一列/一行像素，
 * 合成到画布上就是一条透明的暗缝 —— 用户看到的「纹理边缘衔接处有间隙」。
 *
 * 现在按**像素空间**向外放宽半个像素，两片碎片的覆盖范围必然重叠，缝隙消失。
 */
class MeshRasterizerSeamTest {

    private fun alpha(pixel: Int) = (pixel ushr 24) and 0xFF

    /** 20×20 全不透明贴图 */
    private fun solidTexture(size: Int = 20): IntArray =
        IntArray(size * size) { 0xFF336699.toInt() }

    @Test
    fun `留白零点七像素的两片碎片之间不留缝`() {
        // 碎片 A：(0,0)-(10,10)；碎片 B：(10.7,0)-(20,10)
        // 中间 0.7px 的间隙就是真实网格里碎片不共边的情况
        val positions = floatArrayOf(
            0f, 0f, 10f, 0f, 10f, 10f, 0f, 10f,      // A
            10.7f, 0f, 20f, 0f, 20f, 10f, 10.7f, 10f // B
        )
        val uvs = floatArrayOf(
            0f, 0f, 0.5f, 0f, 0.5f, 1f, 0f, 1f,
            0.5f, 0f, 1f, 0f, 1f, 1f, 0.5f, 1f
        )
        val indices = intArrayOf(0, 1, 2, 0, 2, 3, 4, 5, 6, 4, 6, 7)
        val mesh = UnityMesh(
            name = "seam",
            positions = positions,
            uvs = uvs,
            indices = indices,
            minX = 0f,
            minY = 0f,
            maxX = 20f,
            maxY = 10f
        )
        assertTrue(mesh.usable)

        val output = MeshRasterizer.rasterize(mesh, solidTexture(), 20, 20)
        assertNotNull(output)
        val out = output!!

        // 逐列统计：任何一列出现「半透明/全透明」像素都说明接缝没合上
        val transparentColumns = mutableListOf<Int>()
        for (x in 0 until out.width) {
            var gapPixels = 0
            for (y in 0 until out.height) {
                if (alpha(out.pixels[y * out.width + x]) < 250) gapPixels++
            }
            if (gapPixels > 0) transparentColumns += x
        }
        assertTrue(
            "接缝处出现了半透明列：$transparentColumns（宽度 ${out.width}）",
            transparentColumns.isEmpty()
        )
    }

    @Test
    fun `单个四边形内部完整不透明`() {
        val positions = floatArrayOf(0f, 0f, 30f, 0f, 30f, 30f, 0f, 30f)
        val uvs = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
        val indices = intArrayOf(0, 1, 2, 0, 2, 3)
        val mesh = UnityMesh("quad", positions, uvs, indices, 0f, 0f, 30f, 30f)

        val out = MeshRasterizer.rasterize(mesh, solidTexture(30), 30, 30)!!
        assertEquals(30, out.width)
        assertEquals(30, out.height)
        var transparent = 0
        for (pixel in out.pixels) if (alpha(pixel) < 250) transparent++
        assertEquals("四边形内部不该有透明像素", 0, transparent)
    }

    @Test
    fun `输出保留直通 alpha 且透明区已做边缘颜色扩散`() {
        // 只有一半有几何体：另一半是透明区，扩散后应带上几何体的颜色
        val positions = floatArrayOf(0f, 0f, 10f, 0f, 10f, 20f, 0f, 20f)
        val uvs = floatArrayOf(0f, 0f, 0.5f, 0f, 0.5f, 1f, 0f, 1f)
        val indices = intArrayOf(0, 1, 2, 0, 2, 3)
        val mesh = UnityMesh("half", positions, uvs, indices, 0f, 0f, 20f, 20f)

        val out = MeshRasterizer.rasterize(mesh, solidTexture(), 20, 20)!!
        // 几何体只覆盖 x < 10
        var opaque = 0
        for (y in 0 until out.height) {
            for (x in 0 until out.width) {
                if (alpha(out.pixels[y * out.width + x]) > 0) opaque++
            }
        }
        assertTrue("几何体覆盖区应有像素", opaque > 0)
        // 紧贴几何体右侧的透明列：alpha 仍为 0，但 RGB 已被扩散成贴图颜色
        val edgeIndex = 10 * out.width + 10
        if (edgeIndex < out.pixels.size) {
            val pixel = out.pixels[edgeIndex]
            assertEquals("扩散不改 alpha", 0, alpha(pixel))
            assertTrue(
                "透明像素应带上邻居颜色（而不是纯黑）",
                ((pixel shr 16) and 0xFF) > 0 || ((pixel shr 8) and 0xFF) > 0
            )
        }
    }
}
