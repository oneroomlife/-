package com.azurlane.blyy.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多骨骼资源的分层规则。
 *
 * 名称与画布尺寸全部来自真机导入的目录（`spinepainting/yixian_2`、
 * `spinepainting/buleisite`、`spinepainting/zhaohe_4`、`char` 下的 SD 小人），
 * 不是构造的理想数据。
 */
class SpineLayerPolicyTest {

    private fun sk(name: String, w: Float = 1f, h: Float = 1f) =
        SpineLayerPolicy.Skeleton(name, w, h)

    // ── 层级判定 ──────────────────────────────────────────────────────────────

    @Test
    fun `逸仙三层骨骼各自识别`() {
        assertEquals(SpineLayerPolicy.Layer.BACKGROUND, SpineLayerPolicy.layerOf("yixian_2B"))
        assertEquals(SpineLayerPolicy.Layer.MIDGROUND, SpineLayerPolicy.layerOf("yixian_2M"))
        assertEquals(SpineLayerPolicy.Layer.CHARACTER, SpineLayerPolicy.layerOf("yixian_2T"))
    }

    @Test
    fun `布莱斯特的两层与换装变体`() {
        assertEquals(SpineLayerPolicy.Layer.BACKGROUND, SpineLayerPolicy.layerOf("buleisite_B"))
        assertEquals(SpineLayerPolicy.Layer.CHARACTER, SpineLayerPolicy.layerOf("buleisite_T"))
        assertEquals(SpineLayerPolicy.Layer.CHARACTER, SpineLayerPolicy.layerOf("buleisite_T_hx"))
    }

    @Test
    fun `舰名里的字母不会被当成层标`() {
        // 2B_2 的 2B 不在结尾；lafeiII_4 结尾是数字；feiteliedadi 结尾是字母但前一字符不是下划线
        assertEquals(SpineLayerPolicy.Layer.UNKNOWN, SpineLayerPolicy.layerOf("2B_2"))
        assertEquals(SpineLayerPolicy.Layer.UNKNOWN, SpineLayerPolicy.layerOf("lafeiII_4"))
        assertEquals(SpineLayerPolicy.Layer.UNKNOWN, SpineLayerPolicy.layerOf("feiteliedadi"))
        assertEquals(SpineLayerPolicy.Layer.UNKNOWN, SpineLayerPolicy.layerOf("zhaohe_4"))
        assertEquals(SpineLayerPolicy.Layer.UNKNOWN, SpineLayerPolicy.layerOf("zhaohe_4_hx"))
        assertEquals(SpineLayerPolicy.Layer.UNKNOWN, SpineLayerPolicy.layerOf("2B"))
    }

    @Test
    fun `基准名去掉层标与变体`() {
        assertEquals("yixian_2", SpineLayerPolicy.baseOf("yixian_2T"))
        assertEquals("yixian_2", SpineLayerPolicy.baseOf("yixian_2T_hx"))
        assertEquals("buleisite", SpineLayerPolicy.baseOf("buleisite_T_hx"))
        assertEquals("buleisite", SpineLayerPolicy.baseOf("buleisite_T"))
    }

    // ── 绘制顺序 ──────────────────────────────────────────────────────────────

    @Test
    fun `逸仙按背景中景人物顺序绘制`() {
        val order = SpineLayerPolicy.drawOrder(
            listOf(sk("yixian_2T"), sk("yixian_2B"), sk("yixian_2M")),
            primary = "yixian_2M"
        )
        assertEquals(listOf("yixian_2B", "yixian_2M", "yixian_2T"), order)
    }

    @Test
    fun `人物换装变体不会重复叠加`() {
        val order = SpineLayerPolicy.drawOrder(
            listOf(sk("buleisite_B"), sk("buleisite_T"), sk("buleisite_T_hx")),
            primary = "buleisite_T"
        )
        // 只有背景 + 人物两层，且人物取 primary（T 而不是 T_hx）
        assertEquals(listOf("buleisite_B", "buleisite_T"), order)
    }

    @Test
    fun `单骨骼资源保持原样`() {
        assertEquals(
            listOf("feiteliedadi"),
            SpineLayerPolicy.drawOrder(listOf(sk("feiteliedadi")), "feiteliedadi")
        )
        assertEquals(
            listOf("zhaohe_4"),
            SpineLayerPolicy.drawOrder(listOf(sk("zhaohe_4"), sk("zhaohe_4_hx")), "zhaohe_4")
        )
    }

    @Test
    fun `只有一个图层时不叠放`() {
        // 例如只有 xxx_B 一套（另一套丢了）：不该把它当成「图层资源」只画背景
        val order = SpineLayerPolicy.drawOrder(listOf(sk("foo_B")), "foo_B")
        assertEquals(listOf("foo_B"), order)
    }

    @Test
    fun `空列表也能安全工作`() {
        assertEquals(listOf("x"), SpineLayerPolicy.drawOrder(emptyList(), "x"))
    }

    @Test
    fun `人物层缺失时仍按可用图层绘制`() {
        val order = SpineLayerPolicy.drawOrder(
            listOf(sk("foo_B"), sk("foo_M")),
            primary = "foo_M"
        )
        assertEquals(listOf("foo_B", "foo_M"), order)
        assertTrue(order.none { it.endsWith("_T") })
    }
}
