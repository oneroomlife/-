package com.azurlane.blyy.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 4.x 取景基准的选择规则。
 *
 * 数据来自真机实测（`spinepainting/zhaohe_4_res`，Spine 4.3.23）：
 * 作者画布 3608×2114，但 idle 首帧的 `Skeleton.getBounds()` 被拉到 6887×2114
 * （有特效/粒子动到了很远处）。若按包围盒取景，画面会被推到角落并缩小一半。
 */
class Spine4FramingRuleTest {

    @Test
    fun `画布有效时优先用画布`() {
        val framing = Spine4FramingRule.choose(
            canvasWidth = 3608f, canvasHeight = 2114f,
            boundsWidth = 6887f, boundsHeight = 2114f
        )
        assertEquals(3608f, framing.width, 0.01f)
        assertEquals(2114f, framing.height, 0.01f)
    }

    @Test
    fun `画布缺失时退回包围盒`() {
        val framing = Spine4FramingRule.choose(
            canvasWidth = 0f, canvasHeight = 0f,
            boundsWidth = 248.75f, boundsHeight = 514.08f
        )
        assertEquals(248.75f, framing.width, 0.01f)
        assertEquals(514.08f, framing.height, 0.01f)
    }

    @Test
    fun `全都无效时给 1x1 兜底，不会除零`() {
        val framing = Spine4FramingRule.choose(0f, 0f, 0f, 0f)
        assertEquals(1f, framing.width, 0.001f)
        assertEquals(1f, framing.height, 0.001f)
    }

    @Test
    fun `单边画布无效也退回包围盒`() {
        val framing = Spine4FramingRule.choose(
            canvasWidth = 401f, canvasHeight = 0f,
            boundsWidth = 401f, boundsHeight = 356f
        )
        assertEquals(356f, framing.height, 0.01f)
    }
}
