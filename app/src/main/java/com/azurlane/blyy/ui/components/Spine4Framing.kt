package com.azurlane.blyy.ui.components

/**
 * 4.x 骨骼的取景基准选择（纯函数，可单测）。
 *
 * 为什么不能直接用 `Skeleton.getBounds()`：
 * 实测 `zhaohe_4`（Spine 4.3.23 动态皮肤）的**作者画布**是 `3608×2114`，但把 idle
 * 首帧应用上去后包围盒被拉到 `6887×2114` —— 某条动画把特效/粒子挪到了很远的位置。
 * 按包围盒取景的结果是：画面被推到右下角、还缩成原来的一半（用户看到的「取景怪」
 * 与「看着像在抖」都由此而来）。作者画布是 Spine 编辑器里定死的取景框，逐帧稳定。
 *
 * 规则：
 * 1. 画布有效（宽高都 > 1）→ 用画布；
 * 2. 画布缺失（部分程序化导出的骨骼没有画布）→ 退回包围盒；
 * 3. 包围盒也无效 → 1×1，调用方再做兜底（至少不会除零）。
 */
internal object Spine4FramingRule {

    data class Framing(val width: Float, val height: Float)

    fun choose(canvasWidth: Float, canvasHeight: Float, boundsWidth: Float, boundsHeight: Float): Framing {
        if (canvasWidth > 1f && canvasHeight > 1f) return Framing(canvasWidth, canvasHeight)
        if (boundsWidth > 1f && boundsHeight > 1f) return Framing(boundsWidth, boundsHeight)
        return Framing(1f, 1f)
    }
}
