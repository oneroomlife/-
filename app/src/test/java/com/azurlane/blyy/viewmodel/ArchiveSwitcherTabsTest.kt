package com.azurlane.blyy.viewmodel

import com.azurlane.blyy.ui.screens.archiveSwitcherSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 顶栏档案切换按钮选择逻辑测试。
 *
 * 覆盖：默认全集、子集归一化与顺序、DataStore 名称解析的容错，
 * 以及旧版整组开关到新版逐项选择的无损迁移。
 */
class ArchiveSwitcherTabsTest {

    @Test
    fun `默认保留全部按钮并保持顶栏顺序`() {
        assertEquals(
            listOf(ArchiveType.DOCK, ArchiveType.STUDENT, ArchiveType.AZUR),
            ArchiveType.defaultSwitcherTabs.toList()
        )
    }

    @Test
    fun `归一化去重并固定为顶栏顺序`() {
        val normalized = ArchiveType.normalizeSwitcherTabs(
            listOf(ArchiveType.AZUR, ArchiveType.DOCK, ArchiveType.AZUR)
        )

        assertEquals(listOf(ArchiveType.DOCK, ArchiveType.AZUR), normalized.toList())
    }

    @Test
    fun `旧版关闭开关迁移为全部隐藏`() {
        val resolved = ArchiveType.resolveSwitcherTabs(
            storedNames = null,
            legacySwitcherEnabled = false
        )

        assertTrue(resolved.isEmpty())
    }

    @Test
    fun `旧版开启或未设置开关迁移为全部保留`() {
        assertEquals(
            ArchiveType.defaultSwitcherTabs,
            ArchiveType.resolveSwitcherTabs(storedNames = null, legacySwitcherEnabled = true)
        )
        assertEquals(
            ArchiveType.defaultSwitcherTabs,
            ArchiveType.resolveSwitcherTabs(storedNames = null, legacySwitcherEnabled = null)
        )
    }

    @Test
    fun `新键为空集合表示全部隐藏而不回退默认值`() {
        val resolved = ArchiveType.resolveSwitcherTabs(
            storedNames = emptySet(),
            legacySwitcherEnabled = null
        )

        assertTrue(resolved.isEmpty())
    }

    @Test
    fun `新键优先于旧开关且忽略未知枚举名`() {
        val resolved = ArchiveType.resolveSwitcherTabs(
            storedNames = setOf("AZUR", "DOCK", "FUTURE_ARCHIVE", ""),
            legacySwitcherEnabled = false
        )

        assertEquals(listOf(ArchiveType.DOCK, ArchiveType.AZUR), resolved.toList())
    }

    @Test
    fun `设置页摘要按顺序列出保留按钮`() {
        assertEquals("保留：舰娘、学生、星原", archiveSwitcherSummary(ArchiveType.defaultSwitcherTabs))
        assertEquals("保留：舰娘、星原", archiveSwitcherSummary(setOf(ArchiveType.AZUR, ArchiveType.DOCK)))
        assertEquals("全部隐藏，点击选择", archiveSwitcherSummary(emptySet()))
    }
}
