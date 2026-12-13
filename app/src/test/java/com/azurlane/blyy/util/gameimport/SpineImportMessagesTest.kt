package com.azurlane.blyy.util.gameimport

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「骨骼版本超出运行时支持」时的用户提示。
 *
 * 这条文案有实际后果：旧文案「文本资源字节可能已损坏」会让用户反复重新下载同一个
 * 资源包（下载下来还是 4.3，永远失败）。所以文案必须同时讲清
 * ① 是版本问题、② 资源本身没坏、③ 内置运行时支持到哪。
 */
class SpineImportMessagesTest {

    @Test
    fun `未来版本提示版本而不是损坏`() {
        val message = SpineImportMessages.unsupportedBones(
            unsupported = listOf("zhaohe_4（Spine 4.4.1）", "zhaohe_4_hx（Spine 4.4.1）"),
            versions = listOf("4.4.1", "4.4.1")
        )
        assertTrue(message, message.contains("Spine 4.4.1"))
        assertTrue(message, message.contains("4.0~4.3"))
        assertTrue(message, message.contains("无需重新下载"))
        assertTrue(message, message.contains("zhaohe_4"))
        assertTrue("不该再出现「损坏」字样：$message", !message.contains("损坏"))
    }

    @Test
    fun `多版本时取最高版本作为结论`() {
        val message = SpineImportMessages.unsupportedBones(
            unsupported = listOf("a（Spine 3.6.1）", "b（Spine 4.3.23）"),
            versions = listOf("3.6.1", "5.0.1")
        )
        assertTrue(message, message.contains("Spine 5.0.1"))
    }

    @Test
    fun `读不出版本号时给兜底文案`() {
        val message = SpineImportMessages.unsupportedBones(
            unsupported = listOf("broken（无法识别的骨骼格式）"),
            versions = emptyList()
        )
        assertTrue(message, message.contains("Spine 4.x"))
        assertTrue(message, message.contains("broken"))
        // 版本都读不出来时不能断言「资源完好」，给中性的排查建议
        assertTrue(message, message.contains("确认资源完整性"))
    }

    @Test
    fun `低于支持区间时提示重新下载`() {
        val message = SpineImportMessages.unsupportedBones(
            unsupported = listOf("old（Spine 3.6.1）"),
            versions = listOf("3.6.1")
        )
        assertTrue(message, message.contains("重新下载该资源"))
    }
}
