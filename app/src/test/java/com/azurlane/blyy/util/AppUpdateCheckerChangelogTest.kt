package com.azurlane.blyy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Release 更新日志格式化测试。
 *
 * 守住两条行为：
 * 1. 数据层不再按 500 字截断，超长日志必须原样保留给可滚动的展示端；
 * 2. Markdown 标题标记继续清理，换行统一为 LF，纯文本展示不夹杂 # 号。
 */
class AppUpdateCheckerChangelogTest {

    @Test
    fun `超长更新日志完整保留且不再截断`() {
        val body = (1..120).joinToString("\n") { index ->
            "第${index}条更新内容：修复若干问题并优化使用体验"
        }
        assertTrue("测试样本应超过旧版 500 字上限", body.length > 500)

        val formatted = formatChangelog(body)

        assertEquals(body, formatted)
        assertTrue(formatted.contains("第120条更新内容"))
    }

    @Test
    fun `移除各级标题标记并统一换行`() {
        val body = "# v3.2.0\r\n\r\n## 新功能\r\n- 新增 A\r\n### 修复\r\n- 修复 B\r\n"
        val expected = "v3.2.0\n\n新功能\n- 新增 A\n修复\n- 修复 B"

        assertEquals(expected, formatChangelog(body))
    }

    @Test
    fun `空白正文返回空字符串`() {
        assertEquals("", formatChangelog(""))
        assertEquals("", formatChangelog(" \r\n\t "))
    }
}
