package com.azurlane.blyy.ui.components

import spine4.com.esotericsoftware.spine.Skeleton
import spine4.com.esotericsoftware.spine.attachments.MeshAttachment
import spine4.com.esotericsoftware.spine.attachments.RegionAttachment

/**
 * Spine 4.x 的「真实可见内容」探测（与 3.8 的 [SpineContentProbe]/[SpineHitTest] 同口径）。
 *
 * Spine 4.3 把附件上的贴图引用移进了渲染器内部，`RegionAttachment` 不再持有
 * `TextureRegion`；因此这里按 `attachment.path ?: name` 去 [SpineAtlasAlpha] 的结果里查
 * 该 region 的不透明占比与收紧范围。其余几何完全复用 3.8 的同一套算法：
 * - RegionAttachment：`getOffsets(slot.pose)` → `computeWorldVertices` 得四角；
 * - MeshAttachment：`computeWorldVertices(skeleton, slot, ...)` 得顶点，命中用 `triangles`。
 *
 * 用于 4.x SD 小人的取景（避免透明占位块/特效把小人压小）与悬浮窗逐部件触摸命中
 * （透明空隙不再吞掉下层点击）。所有调用都包在 runCatching 中，任何异常只导致该部件
 * 被跳过，不会影响渲染主链路。
 */
internal object Spine4ContentProbe {

    private const val ALPHA_EPS = 0.02f
    private const val MIN_OPAQUE_RATIO = 0.012f

    fun frameParts(
        skeleton: Skeleton,
        alphaOf: (name: String?, path: String?) -> RegionAlpha
    ): List<WeightedPart> {
        val parts = ArrayList<WeightedPart>(skeleton.slots.size)
        for (slotIndex in 0 until skeleton.slots.size) {
            val slot = skeleton.slots[slotIndex]
            val pose = runCatching { slot.appliedPose }.getOrNull() ?: continue
            val attachment = pose.attachment ?: continue
            val slotAlpha = pose.color?.a ?: 1f
            if (slotAlpha <= ALPHA_EPS) continue
            when (attachment) {
                is RegionAttachment -> {
                    val attAlpha = attachment.color?.a ?: 1f
                    if (attAlpha <= ALPHA_EPS) continue
                    val info = alphaOf(attachment.path ?: attachment.name, attachment.name)
                    if (info.opacity < MIN_OPAQUE_RATIO) continue
                    val vertices = FloatArray(8)
                    val ok = runCatching {
                        val offsets = attachment.getOffsets(pose)
                        attachment.computeWorldVertices(slot, offsets, vertices, 0, 2)
                    }.isSuccess
                    if (!ok) continue
                    val box = regionContentBox(vertices, info)
                    if (!box.isUsable) continue
                    val weight = box.width * box.height *
                        maxOf(info.opacity, 0.02f) * slotAlpha * attAlpha
                    parts += WeightedPart(box, weight, slotIndex)
                }
                is MeshAttachment -> {
                    val attAlpha = attachment.color?.a ?: 1f
                    if (attAlpha <= ALPHA_EPS) continue
                    val info = alphaOf(attachment.path ?: attachment.name, attachment.name)
                    if (info.opacity < MIN_OPAQUE_RATIO) continue
                    val len = attachment.worldVerticesLength
                    if (len < 4) continue
                    val vertices = FloatArray(len)
                    val ok = runCatching {
                        attachment.computeWorldVertices(skeleton, slot, 0, len, vertices, 0, 2)
                    }.isSuccess
                    if (!ok) continue
                    val box = boxOfVertices(vertices, len)
                    if (!box.isUsable) continue
                    val weight = box.width * box.height *
                        maxOf(info.opacity, 0.02f) * slotAlpha * attAlpha
                    parts += WeightedPart(box, weight, slotIndex)
                }
                else -> Unit
            }
        }
        return parts
    }

    fun hit(
        skeleton: Skeleton,
        x: Float,
        y: Float,
        alphaOf: (name: String?, path: String?) -> RegionAlpha
    ): Boolean {
        for (slotIndex in 0 until skeleton.slots.size) {
            val slot = skeleton.slots[slotIndex]
            val pose = runCatching { slot.appliedPose }.getOrNull() ?: continue
            val attachment = pose.attachment ?: continue
            val slotAlpha = pose.color?.a ?: 1f
            if (slotAlpha <= ALPHA_EPS) continue
            when (attachment) {
                is RegionAttachment -> {
                    val attAlpha = attachment.color?.a ?: 1f
                    if (attAlpha <= ALPHA_EPS) continue
                    val info = alphaOf(attachment.path ?: attachment.name, attachment.name)
                    if (info.opacity < MIN_OPAQUE_RATIO) continue
                    val vertices = FloatArray(8)
                    val ok = runCatching {
                        val offsets = attachment.getOffsets(pose)
                        attachment.computeWorldVertices(slot, offsets, vertices, 0, 2)
                    }.isSuccess
                    if (!ok) continue
                    if (info.hasUsableSubRect) {
                        if (SpineHitTest.pointInSubQuad(vertices, info, x, y)) return true
                    } else if (SpineHitTest.pointInConvexQuad(vertices, x, y)) {
                        return true
                    }
                }
                is MeshAttachment -> {
                    val attAlpha = attachment.color?.a ?: 1f
                    if (attAlpha <= ALPHA_EPS) continue
                    val info = alphaOf(attachment.path ?: attachment.name, attachment.name)
                    if (info.opacity < MIN_OPAQUE_RATIO) continue
                    val len = attachment.worldVerticesLength
                    if (len < 6) continue
                    val vertices = FloatArray(len)
                    val ok = runCatching {
                        attachment.computeWorldVertices(skeleton, slot, 0, len, vertices, 0, 2)
                    }.isSuccess
                    if (!ok) continue
                    val triangles = attachment.triangles
                    if (triangles == null || triangles.isEmpty()) {
                        if (pointInBox(vertices, len, x, y)) return true
                    } else {
                        var i = 0
                        while (i + 2 < triangles.size) {
                            val a = triangles[i].toInt() * 2
                            val b = triangles[i + 1].toInt() * 2
                            val c = triangles[i + 2].toInt() * 2
                            if (a + 1 < len && b + 1 < len && c + 1 < len &&
                                SpineHitTest.pointInTriangle(
                                    x, y,
                                    vertices[a], vertices[a + 1],
                                    vertices[b], vertices[b + 1],
                                    vertices[c], vertices[c + 1]
                                )
                            ) return true
                            i += 3
                        }
                    }
                }
                else -> Unit
            }
        }
        return false
    }

    /** 四边形（BL/UL/UR/BR）+ 不透明子矩形 → 骨骼空间包围盒 */
    private fun regionContentBox(vertices: FloatArray, info: RegionAlpha): ContentBox {
        if (!info.hasUsableSubRect) return boxOfVertices(vertices, 8)
        val u0 = info.u0
        val u1 = info.u1
        val v0 = info.v0
        val v1 = info.v1
        var l = Float.MAX_VALUE
        var b = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var t = -Float.MAX_VALUE
        for (corner in 0 until 4) {
            val u = if (corner == 0 || corner == 2) u0 else u1
            val v = if (corner < 2) v0 else v1
            val f00 = (1f - u) * (1f - v)
            val f10 = u * (1f - v)
            val f01 = (1f - u) * v
            val f11 = u * v
            val x = vertices[0] * f00 + vertices[6] * f10 + vertices[2] * f01 + vertices[4] * f11
            val y = vertices[1] * f00 + vertices[7] * f10 + vertices[3] * f01 + vertices[5] * f11
            if (x < l) l = x
            if (x > r) r = x
            if (y < b) b = y
            if (y > t) t = y
        }
        return ContentBox(l, b, r, t)
    }

    private fun boxOfVertices(vertices: FloatArray, length: Int): ContentBox {
        var l = Float.MAX_VALUE
        var b = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var t = -Float.MAX_VALUE
        var i = 0
        while (i + 1 < length) {
            val x = vertices[i]
            val y = vertices[i + 1]
            if (x.isFinite() && y.isFinite()) {
                if (x < l) l = x
                if (x > r) r = x
                if (y < b) b = y
                if (y > t) t = y
            }
            i += 2
        }
        if (l > r || b > t) return ContentBox(0f, 0f, 0f, 0f)
        return ContentBox(l, b, r, t)
    }

    private fun pointInBox(v: FloatArray, len: Int, x: Float, y: Float): Boolean {
        var l = Float.MAX_VALUE
        var b = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var t = -Float.MAX_VALUE
        var i = 0
        while (i + 1 < len) {
            val px = v[i]
            val py = v[i + 1]
            if (px.isFinite() && py.isFinite()) {
                if (px < l) l = px
                if (px > r) r = px
                if (py < b) b = py
                if (py > t) t = py
            }
            i += 2
        }
        return x in l..r && y in b..t
    }
}
