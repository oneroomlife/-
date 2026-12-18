package com.azurlane.blyy.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 多骨骼/分包皮肤合成候选解析（纯文件布局，不需要 GL）。 */
class SpineLayerCompositionTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun addSkeleton(dir: File, name: String, atlasName: String = name) {
        File(dir, "$name.skel").writeText("x")
        File(dir, "$atlasName.atlas").writeText("x")
    }

    @Test
    fun `直播间 B T 分包跨目录合并为背景加人物`() {
        val root = temp.newFolder("spinepainting")
        val bDir = File(root, "zhibojianb").apply { mkdirs() }
        val tDir = File(root, "zhibojiant").apply { mkdirs() }
        addSkeleton(bDir, "zhibojianB")
        addSkeleton(tDir, "zhibojianT")

        val fromT = SpineLayerComposer.resolve(tDir.absolutePath, "zhibojianT", listOf(bDir.absolutePath))
        assertEquals(listOf("zhibojianB", "zhibojianT"), fromT.map { it.assetName })
        assertEquals(
            listOf(SpineLayerPolicy.Layer.BACKGROUND, SpineLayerPolicy.Layer.CHARACTER),
            fromT.map { it.layer }
        )
        assertEquals(bDir.absolutePath, fromT[0].dirPath)
        assertEquals(tDir.absolutePath, fromT[1].dirPath)

        // 从背景卡片进入也要把人物层带上
        val fromB = SpineLayerComposer.resolve(bDir.absolutePath, "zhibojianB", listOf(tDir.absolutePath))
        assertEquals(listOf("zhibojianB", "zhibojianT"), fromB.map { it.assetName })
    }

    @Test
    fun `同目录 B M T 叠加且保留选中的换装变体`() {
        val dir = temp.newFolder("yixian_2")
        addSkeleton(dir, "yixian_2B")
        addSkeleton(dir, "yixian_2M")
        addSkeleton(dir, "yixian_2T")
        addSkeleton(dir, "yixian_2T_hx")

        val normal = SpineLayerComposer.resolve(dir.absolutePath, "yixian_2T")
        assertEquals(listOf("yixian_2B", "yixian_2M", "yixian_2T"), normal.map { it.assetName })

        val hx = SpineLayerComposer.resolve(dir.absolutePath, "yixian_2T_hx")
        assertEquals(listOf("yixian_2B", "yixian_2M", "yixian_2T_hx"), hx.map { it.assetName })
    }

    @Test
    fun `同目录换装变体不被误当成两个人物叠加`() {
        val dir = temp.newFolder("zhaohe_4")
        addSkeleton(dir, "zhaohe_4")
        addSkeleton(dir, "zhaohe_4_hx")
        val result = SpineLayerComposer.resolve(dir.absolutePath, "zhaohe_4")
        assertEquals(listOf("zhaohe_4"), result.map { it.assetName })
    }

    @Test
    fun `少一套图层时只作用单骨骼回退`() {
        val dir = temp.newFolder("zhibojiant")
        addSkeleton(dir, "zhibojianT")
        val result = SpineLayerComposer.resolve(dir.absolutePath, "zhibojianT", emptyList())
        assertEquals(listOf("zhibojianT"), result.map { it.assetName })
        assertTrue(result[0].layer == SpineLayerPolicy.Layer.CHARACTER)
    }
}
