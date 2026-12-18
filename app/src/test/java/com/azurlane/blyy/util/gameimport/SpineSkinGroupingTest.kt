package com.azurlane.blyy.util.gameimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 分包的动态皮肤（如 zhibojianb_res + zhibojiant_res）按 B/M/T 归组。 */
class SpineSkinGroupingTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun dir(name: String): File = temp.newFolder(name).also {
        File(it, "${name}T.skel").writeText("x")
    }

    @Test
    fun `实测直播间分包按 B 到 T 归组`() {
        val b = dir("zhibojianb")
        val t = dir("zhibojiant")
        assertEquals(SpineSkinGrouping.LayerKey("zhibojian", 0), SpineSkinGrouping.layerKey("zhibojianb"))
        assertEquals(SpineSkinGrouping.LayerKey("zhibojian", 2), SpineSkinGrouping.layerKey("zhibojiant"))
        assertEquals(listOf(b, t).map { it.absolutePath }, SpineSkinGrouping.companionDirs(t, "zhibojiant").map { it.absolutePath })
        assertEquals(listOf(b, t).map { it.absolutePath }, SpineSkinGrouping.companionDirs(b, "zhibojianb").map { it.absolutePath })
    }

    @Test
    fun `下划线命名与换装后缀也能配对`() {
        val b = dir("buleisite_b")
        val m = dir("buleisite_m")
        val t = dir("buleisite_t_hx")
        val result = SpineSkinGrouping.companionDirs(t, "buleisite_t_hx").map { it.name }
        assertEquals(listOf("buleisite_b", "buleisite_m", "buleisite_t_hx"), result)
        assertEquals(1, SpineSkinGrouping.layerKey("buleisite_m")?.order)
    }

    @Test
    fun `舰名数字结尾不误判为层`() {
        assertNull(SpineSkinGrouping.layerKey("2b"))
        assertNull(SpineSkinGrouping.layerKey("zhaohe_4"))
        assertNull(SpineSkinGrouping.layerKey("aersasi"))
        assertNull(SpineSkinGrouping.layerKey("2B_2"))
    }

    @Test
    fun `不相关同基名目录或空目录不混入`() {
        val b = dir("foo_b")
        val t = dir("foo_t")
        val alien = temp.newFolder("foo_x")
        val empty = temp.newFolder("foo_m")
        val result = SpineSkinGrouping.companionDirs(t, "foo_t").map { it.name }
        assertEquals(listOf("foo_b", "foo_t"), result)
        assertEquals(false, result.contains(alien.name))
        assertEquals(false, result.contains(empty.name))
        // 非层资源保持单目录
        assertEquals(listOf("aersasi"), SpineSkinGrouping.companionDirs(temp.newFolder("aersasi"), "aersasi").map { it.name })
    }
}
