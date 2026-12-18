package com.azurlane.blyy.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 取景框采样：多帧 + 面积中位数。
 *
 * 帧数据来自真机实测 `char/2B` 的 `stand` 动画（画布 190×301.7）：
 *
 * ```
 * t=0.00  431×375      t=4.20  454×368
 * t=1.05  463×363      t=5.25  436×310
 * t=2.10  442×372      t=6.30  470×446   ← 开始走位
 * t=3.15  455×364      t=7.35  552×322
 *                      t=8.40  602×350   ← 走得最远
 *                      t=9.45  507×580   ← y 也拉高
 * ```
 *
 * 结论：拿首帧（431×375）当中段走位时会跑出框；拿并集（最大 602×580）会把小人压小。
 * 面积中位数那一帧恰好是常态姿态。
 */
class Spine4FramingSamplerTest {

    private fun box(left: Float, bottom: Float, w: Float, h: Float) =
        Spine4FramingSampler.Box(left, bottom, w, h)

    /** 实测的 12 帧（缺的两帧用相邻值补齐，不影响中位数结论） */
    private val standFrames = listOf(
        box(-224f, -77f, 431f, 375f),
        box(-239f, -56f, 463f, 363f),
        box(-229f, -74f, 442f, 372f),
        box(-235f, -61f, 455f, 364f),
        box(-235f, -70f, 454f, 368f),
        box(-175f, -29f, 436f, 310f),
        box(-30f, -15f, 470f, 446f),
        box(6f, -39f, 552f, 322f),
        box(-46f, -59f, 602f, 350f),
        box(-158f, -69f, 507f, 580f)
    )

    @Test
    fun `中位数帧不会被走位帧带偏`() {
        val rep = Spine4FramingSampler.representative(standFrames, 190f, 301f)!!
        // 常态宽度量级 ~455，走位帧 602 不该主导
        assertTrue("宽 ${rep.width} 不该接近走位帧", rep.width < 560f)
        // 高度也不该被 580 那一帧拉满
        assertTrue("高 ${rep.height} 不该接近 580", rep.height < 520f)
    }

    @Test
    fun `中位数帧加了余量`() {
        val frames = listOf(box(0f, 0f, 100f, 100f), box(0f, 0f, 100f, 100f))
        val rep = Spine4FramingSampler.representative(frames)!!
        // 6% 余量 → 100 * 1.12 = 112
        assertEquals(112f, rep.width, 0.5f)
        assertEquals(112f, rep.height, 0.5f)
    }

    @Test
    fun `画布只用于上限约束`() {
        // 代表帧 1000×1000，画布 300×300 → 收到 300*1.35 = 405
        val frames = listOf(box(0f, 0f, 1000f, 1000f))
        val rep = Spine4FramingSampler.representative(frames, 300f, 300f)!!
        assertEquals(405f, rep.width, 1f)
        assertEquals(405f, rep.height, 1f)
    }

    @Test
    fun `画布缺失时不约束`() {
        val frames = listOf(box(0f, 0f, 1000f, 1000f))
        val rep = Spine4FramingSampler.representative(frames, 0f, 0f)!!
        assertEquals(1120f, rep.width, 1f)
    }

    @Test
    fun `无效帧被忽略`() {
        val frames = listOf(
            box(0f, 0f, 0f, 0f),
            box(0f, 0f, 100f, 100f),
            box(0f, 0f, -5f, 10f)
        )
        val rep = Spine4FramingSampler.representative(frames)!!
        assertEquals(112f, rep.width, 0.5f)
    }

    @Test
    fun `全无有效帧返回 null`() {
        assertNull(Spine4FramingSampler.representative(emptyList()))
        assertNull(Spine4FramingSampler.representative(listOf(box(0f, 0f, 0f, 0f))))
    }

    @Test
    fun `中心点跟随代表帧`() {
        val frames = listOf(box(-50f, -50f, 100f, 100f))
        val rep = Spine4FramingSampler.representative(frames, marginRatio = 0f)!!
        assertEquals(0f, rep.centerX, 0.01f)
        assertEquals(0f, rep.centerY, 0.01f)
    }

    // ── 多图层：取景框必须包住所有层 ──────────────────────────────────────────

    /**
     * 逸仙 `yixian_2` 三层的实测代表帧（各层画布 + idle 中位帧）：
     *
     * ```
     * 2B 背景  bounds (-350,196) 717×588
     * 2M 中景  bounds (-416,76)  819×707
     * 2T 人物  bounds (-200,137) 439×518
     * ```
     *
     * 旧实现只按「面积中位数那一帧」取景（中位数是 2T），背景层左右各被裁掉一截，
     * 用户看到背景边缘出现一块弧形缺口。
     */
    private val yixianLayers = listOf(
        box(-350f, 196f, 717f, 588f),
        box(-416f, 76f, 819f, 707f),
        box(-200f, 137f, 439f, 518f)
    )

    @Test
    fun `多图层取景框包住背景层`() {
        val rep = Spine4FramingSampler.representative(yixianLayers, 819f, 707f)!!
        // 背景层左边界 -350、右边界 367；取景框必须覆盖它
        assertTrue("左边 ${rep.left} 应 <= -350", rep.left <= -350f)
        assertTrue(
            "右边 ${rep.left + rep.width} 应 >= 367",
            rep.left + rep.width >= 367f
        )
        // 下边界 76（中景最低）
        assertTrue("下边 ${rep.bottom} 应 <= 76", rep.bottom <= 76f)
    }

    @Test
    fun `单图层时行为不变`() {
        val single = listOf(box(-50f, -50f, 100f, 100f))
        val rep = Spine4FramingSampler.representative(single, marginRatio = 0f)!!
        // 并集 == 该帧本身，不应因为新逻辑而偏移
        assertEquals(0f, rep.centerX, 0.01f)
        assertEquals(0f, rep.centerY, 0.01f)
        assertEquals(100f, rep.width, 0.01f)
    }

    @Test
    fun `SD 小人分位取景不被走位帧拉大`() {
        // 同一组 char-2B stand 实测帧：并集宽 797，80% 分位帧只有 ~470。
        // 动态皮肤仍用并集包住图层；SD 小人改用分位帧，避免常态被压小。
        val rep = Spine4FramingSampler.representativeForCharacter(standFrames, 190f, 301f)!!
        assertEquals("宽应按 80% 分位帧 + 6% 余量，再受画布 1.35x 上限约束", 256.5f, rep.width, 0.6f)
        assertEquals("高同理", 406.35f, rep.height, 0.8f)
    }

    @Test
    fun `SD 小人分位取景在无画布时直接取 80 分位帧`() {
        val frames = (1..10).map { i -> box(i * 10f, 0f, i * 10f, 100f) }
        // 面积按 i 单调递增；80 分位 = index round(9*0.8)=7 → i=8, 宽 80
        val rep = Spine4FramingSampler.representativeForCharacter(frames, marginRatio = 0f)!!
        assertEquals(80f, rep.width, 0.01f)
        assertEquals(80f, rep.left, 0.01f)
    }
}
