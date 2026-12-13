package com.azurlane.blyy.util.gameimport

import com.azurlane.blyy.util.unity.AstcDecoder
import com.azurlane.blyy.util.unity.MeshRasterizer
import com.azurlane.blyy.util.unity.SerializedFile
import com.azurlane.blyy.util.unity.UnityMesh
import com.azurlane.blyy.util.unity.UnityTextureExtractor
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * 真实资源包上的「接缝 / 黑边」验证（JVM，不需要设备）。
 *
 * 链路与线上一致：`SerializedFile → UnityMesh + ASTC 图集（AstcDecoder 纯 Kotlin
 * 软件解码，等价于 GL 读回） → MeshRasterizer`，只是把 Bitmap 换成 `BufferedImage`
 * 落盘，方便人眼复核。
 *
 * 守住的点：
 * 1. 结果覆盖率达到预期（网格确实拼回了整图，而不是又输出图集）；
 * 2. **边缘颜色扩散生效**：紧贴不透明轮廓的全透明像素，RGB 不再是纯黑 ——
 *    这正是「直通 alpha 被线性过滤后出现黑边」的根因；
 * 3. 关掉扩散时同一批像素确实是纯黑（对照组，证明断言测的是新行为）。
 */
class PaintingMeshAlphaRealDataTest {

    /** Unity TextureFormat → ASTC 块边长（48..53 为 ASTC RGB/RGBA 变体） */
    private fun astcBlockSide(unityFormat: Int): Int? = when (unityFormat) {
        48, 54 -> 4
        49, 55 -> 5
        50, 56 -> 6
        51, 57 -> 8
        52, 58 -> 10
        53, 59 -> 12
        else -> null
    }

    private fun alpha(pixel: Int) = (pixel ushr 24) and 0xFF

    private fun rgb(pixel: Int) = pixel and 0x00FFFFFF

    /** 统计「紧贴不透明轮廓、且 RGB 非黑」的全透明像素数 */
    private fun bledEdgePixels(pixels: IntArray, width: Int, height: Int): Int {
        var count = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = y * width + x
                if (alpha(pixels[index]) != 0) continue
                var hasOpaqueNeighbor = false
                if (x > 0 && alpha(pixels[index - 1]) >= 250) hasOpaqueNeighbor = true
                if (!hasOpaqueNeighbor && x < width - 1 && alpha(pixels[index + 1]) >= 250) hasOpaqueNeighbor = true
                if (!hasOpaqueNeighbor && y > 0 && alpha(pixels[index - width]) >= 250) hasOpaqueNeighbor = true
                if (!hasOpaqueNeighbor && y < height - 1 && alpha(pixels[index + width]) >= 250) hasOpaqueNeighbor = true
                if (hasOpaqueNeighbor && rgb(pixels[index]) != 0) count++
            }
        }
        return count
    }

    @Test
    fun `真实立绘的边缘透明像素带邻居颜色`() {
        val bundles = listOf(
            "painting/dashan_3_rw_tex",
            "painting/changshehao_n_tex"
        )
        var executed = 0
        for (path in bundles) {
            val bundleFile = PaintingTestSupport.bundle(path) ?: continue
            PaintingTestSupport.open(bundleFile).use { opened ->
                val textures = UnityTextureExtractor.list(opened.serialized)
                    .filter { it.isStreamed && it.width > 0 && it.height > 0 }
                val texture = textures.maxByOrNull { it.pixels } ?: return@use
                val block = astcBlockSide(texture.format) ?: return@use
                val resNode = opened.image.nodeBySuffix(".resS")
                    ?: opened.image.nodeBySuffix(".resource") ?: return@use
                val bytes = opened.image.read(
                    resNode, texture.streamOffset, texture.streamSize.toInt()
                )
                val atlas = runCatching {
                    AstcDecoder.decode(
                        data = bytes,
                        width = texture.width,
                        height = texture.height,
                        bw = block,
                        bh = block,
                        flipVertical = true
                    )
                }.getOrNull() ?: return@use

                val meshDef = opened.serialized.objectsOfClass(SerializedFile.CLASS_MESH).firstOrNull()
                    ?: return@use
                val mesh: UnityMesh = UnityMesh.parse(opened.serialized, meshDef) ?: return@use
                if (!mesh.usable) return@use
                executed++

                val bledOutput = MeshRasterizer.rasterize(
                    mesh, atlas, texture.width, texture.height, alphaBleed = true
                ) ?: return@use
                val rawOutput = MeshRasterizer.rasterize(
                    mesh, atlas, texture.width, texture.height, alphaBleed = false
                ) ?: return@use

                val coverage = bledOutput.pixels.count { alpha(it) > 0 } /
                    bledOutput.pixels.size.toDouble()
                assertTrue("$path 覆盖率过低：$coverage", coverage > 0.10)

                val rawBled = bledEdgePixels(rawOutput.pixels, rawOutput.width, rawOutput.height)
                val afterBled = bledEdgePixels(bledOutput.pixels, bledOutput.width, bledOutput.height)
                assertTrue(
                    "$path 关闭扩散时边缘透明像素不该带颜色（实测 $rawBled）",
                    rawBled == 0
                )
                assertTrue(
                    "$path 扩散后应有一批边缘透明像素带上邻居颜色（实测 $afterBled）",
                    afterBled > 0
                )

                savePng(bledOutput.pixels, bledOutput.width, bledOutput.height, path.substringAfterLast('/'))
            }
        }
        assumeTrue("缺少真实资源包，跳过", executed > 0)
    }

    private fun savePng(pixels: IntArray, width: Int, height: Int, name: String) {
        runCatching {
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
            image.setRGB(0, 0, width, height, pixels, 0, width)
            ImageIO.write(image, "png", File(PaintingTestSupport.outputRoot, "realdata_$name.png"))
        }
    }
}
