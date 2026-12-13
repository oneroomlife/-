package com.azurlane.blyy.util.gameimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spine 骨骼头部的三种布局。
 *
 * 样本字节全部取自**实机资源包**（2026-12-13 从设备 `/sdcard/Android/data/
 * com.bilibili.azurlane/files/AssetBundles/` 抽出的 `.skel` 头部），
 * 不是构造出来的理想数据：
 *
 * - 3.8：`1c "GD4r7G…" 07 "3.8.99"`（hash 是长度前缀字符串）
 * - 4.3：`e0 51 3c fc b5 1f 4e d6 07 "4.3.23"`（hash 是 8 字节原始值）
 *
 * 旧实现只认 3.8，于是 4.3 的头被读成「长度 10463 的字符串」→ 返回 null →
 * 导入报「文本资源字节可能已损坏」。资源其实是好的，只是版本更新了。
 */
class SpineBinaryHeaderTest {

    private fun hex(text: String): ByteArray {
        val clean = text.replace(" ", "").replace("\n", "")
        require(clean.length % 2 == 0)
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    /** 3.8 头部：实测 `zhaohe_4_res/zhaohe_4.skel` 前 40 字节 */
    private val sample38 = hex(
        "1c 47 44 34 72 37 47 37 61 49 6d 42 68 79 2b 77 6d 78 67 77 35 4d 4b 62 33 73 2f 77 " +
            "07 33 2e 38 2e 39 39 c4 d2 e4 05 c2 98 ff ff 45 61 84 68 45"
    )

    /** 4.3 头部：实测 `zhaohe_4_res/zhaohe_4.skel`（设备新资源）前 24 字节 */
    private val sample43 = hex(
        "e0 51 3c fc b5 1f 4e d6 07 34 2e 33 2e 32 33 c4 d2 e4 04 c2 98 ff ff 45"
    )

    /** 4.3 头部：实测 SD 小人 `char/22` 的 `22.skel` */
    private val sample43Chibi = hex(
        "73 9f 7c 20 c8 9f 88 ab 07 34 2e 33 2e 32 33 c3 05 c3 d0 c3 2b cd 35 43"
    )

    @Test
    fun `3_8 布局读出版本号`() {
        val header = SpineBinaryHeader.read(sample38)
        assertEquals("3.8.99", header?.version)
        assertEquals(SpineBinaryHeader.Format.BINARY_38, header?.format)
        assertTrue(SpineBinaryHeader.isSupportedByRuntime(header))
    }

    @Test
    fun `4_3 布局读出版本号`() {
        val header = SpineBinaryHeader.read(sample43)
        assertEquals("4.3.23", header?.version)
        assertEquals(SpineBinaryHeader.Format.BINARY_40, header?.format)
        assertEquals(4, header?.major)
        // 4.0~4.3 由重定位到 spine4.* 的 4.3.5 运行时接手
        assertEquals(SpineBinaryHeader.Runtime.V43, SpineBinaryHeader.runtimeOf(header))
        assertTrue(SpineBinaryHeader.isSupportedByRuntime(header))
    }

    @Test
    fun `SD 小人的 4_3 骨骼同样能识别`() {
        val header = SpineBinaryHeader.read(sample43Chibi)
        assertEquals("4.3.23", header?.version)
        assertEquals(SpineBinaryHeader.Format.BINARY_40, header?.format)
        assertEquals(SpineBinaryHeader.Runtime.V43, SpineBinaryHeader.runtimeOf(header))
    }

    @Test
    fun `JSON 骨骼读出版本号`() {
        val json = """
            {"skeleton":{"hash":"abcDEF123","spine":"4.3.23","x":-0.5,"y":-0.7},"bones":[{"name":"root"}]}
        """.trimIndent().toByteArray()
        val header = SpineBinaryHeader.read(json)
        assertEquals("4.3.23", header?.version)
        assertEquals(SpineBinaryHeader.Format.JSON, header?.format)
        // JSON 需要 SkeletonJson 加载，当前查看器只有二进制路径 → 同样不支持
        assertFalse(SpineBinaryHeader.isSupportedByRuntime(header))
        assertNull(SpineBinaryHeader.runtimeOf(header))
    }

    @Test
    fun `带 BOM 与空白的 JSON 也能识别`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "\n  {\"skeleton\":{\"spine\":\"3.8.99\"}}".toByteArray()
        assertEquals("3.8.99", SpineBinaryHeader.read(bytes)?.version)
    }

    @Test
    fun `截断或垃圾数据返回 null`() {
        assertNull(SpineBinaryHeader.read(ByteArray(0)))
        assertNull(SpineBinaryHeader.read(hex("1c 47 44")))              // 长度够、内容不够
        assertNull(SpineBinaryHeader.read(hex("00 00 00 00 00 00 00 00"))) // 全零
        assertNull(SpineBinaryHeader.read(hex("ff ff ff ff ff ff ff ff"))) // 全 FF
        assertNull(SpineBinaryHeader.read("moc3".toByteArray()))
    }

    @Test
    fun `版本号形态校验`() {
        // 只有形如 x.y[.z] 的才算版本；"3.8.99 " 带空格的 hash 不该被当成版本
        val notVersion = hex("0a 33 2e 38 2e 39 39 20") // 长度 9 → "3.8.99 "
        assertNull(SpineBinaryHeader.read(notVersion))
    }

    @Test
    fun `旧接口 readVersion 仍然可用`() {
        assertEquals("3.8.99", SpineBinaryHeader.readVersion(sample38))
        assertEquals("4.3.23", SpineBinaryHeader.readVersion(sample43))
        assertNull(SpineBinaryHeader.readVersion(ByteArray(2)))
    }

    @Test
    fun `版本号为 null 时不假装支持`() {
        assertFalse(SpineBinaryHeader.isSupportedByRuntime(null as String?))
        // 两套运行时的支持区间
        assertTrue(SpineBinaryHeader.isSupportedByRuntime("3.7.94"))
        assertTrue(SpineBinaryHeader.isSupportedByRuntime("3.8.99"))
        assertTrue(SpineBinaryHeader.isSupportedByRuntime("4.0.0"))
        assertTrue(SpineBinaryHeader.isSupportedByRuntime("4.3.23"))
        // 区间外
        assertFalse(SpineBinaryHeader.isSupportedByRuntime("3.6.1"))
        assertFalse(SpineBinaryHeader.isSupportedByRuntime("4.4.0"))
        assertFalse(SpineBinaryHeader.isSupportedByRuntime("5.1.0"))
        assertEquals(SpineBinaryHeader.Runtime.V38, SpineBinaryHeader.runtimeOf("3.8.99"))
        assertEquals(SpineBinaryHeader.Runtime.V43, SpineBinaryHeader.runtimeOf("4.2.33"))
    }
}
