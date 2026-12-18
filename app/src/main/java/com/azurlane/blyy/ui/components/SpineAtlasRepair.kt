package com.azurlane.blyy.ui.components

import android.util.Log
import com.azurlane.blyy.util.unity.PremultipliedAlpha
import com.badlogic.gdx.files.FileHandle
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.TextureAtlas
import java.nio.ByteBuffer
import java.util.BitSet

/**
 * 图集 gutter 的 **RGBA 外扩**（运行时兜底修复）。
 *
 * 为什么只做 RGB 颜色扩散仍然会看到「透明接缝」：
 * 旧管线（以及现在的直通 alpha 管线）写出的图集页，在分区矩形四周是一圈
 * `A=0` 的透明 gutter。之前的 AlphaBleed 只补 RGB、刻意保持 A=0，所以相邻
 * 分区/网格片在双线性采样跨越分区边界时，采样器会把边缘像素的 alpha 和
 * gutter 的 alpha=0 做插值，结果是 **alpha 被拉低成一条半透明/全透明的细缝**。
 *
 * 正确做法与 Spine 编辑器导出时的「Bleed」一致：把每个分区**边界上的 RGBA
 * 整体（含 alpha）**向外复制 1~2 个纹素。这样线性过滤跨过分区边界时采到的是
 * 同色同 alpha 的复制像素：
 * - 不会出现透明接缝（alpha 不再被 0 拉低）；
 * - 不会改变分区内部的像素，也不会把角色轮廓整体变胖（外扩像素落在分区外，
 *   正常 UV 不会直接画到它们）；
 * - 只改写分区外、且尚未被其它分区占用的 gutter 像素，不会覆盖相邻分区。
 *
 * 纯 JVM 实现（直接操作 RGBA8888 字节），单测不需要 GL / Android。
 */
internal object AtlasGutterRepair {

    /** 分区在页面上的 packed 包围盒（已考虑 rotate 90/270 的宽高交换） */
    data class Rect(val left: Int, val top: Int, val width: Int, val height: Int) {
        val right: Int get() = left + width
        val bottom: Int get() = top + height
    }

    data class Stats(
        val regions: Int,
        val extrudedPixels: Int
    )

    /**
     * 把每个分区外沿的 RGBA 复制到分区外的透明 gutter。
     *
     * @param rgba RGBA8888 像素字节（R,G,B,A 各 1 字节），容量至少 width*height*4。
     *   不改变 position/limit（内部使用 duplicate）。
     * @param margin 外扩纹素数；GL_LINEAR 只采到边界外 1 纹素，默认 2 用于容错。
     */
    fun extrude(
        rgba: ByteBuffer,
        width: Int,
        height: Int,
        regions: List<Rect>,
        margin: Int = 2
    ): Stats {
        if (width <= 0 || height <= 0 || margin <= 0 || regions.isEmpty()) return Stats(regions.size, 0)
        val buffer = rgba.duplicate()
        val required = width.toLong() * height.toLong() * 4L
        if (buffer.capacity().toLong() < required) {
            throw IllegalArgumentException("RGBA buffer too small: ${buffer.capacity()} < $required")
        }

        val valid = regions.mapNotNull { r ->
            val left = r.left.coerceIn(0, width)
            val top = r.top.coerceIn(0, height)
            val right = r.right.coerceIn(left, width)
            val bottom = r.bottom.coerceIn(top, height)
            if (right <= left || bottom <= top) null else Rect(left, top, right - left, bottom - top)
        }
        if (valid.isEmpty()) return Stats(0, 0)

        // 分区内部永远不能被外扩覆盖；之后写过的 gutter 也登记进 owned，
        // 让先处理的分区优先占据重叠 gutter（alpha 至少不会重新变回 0）。
        val owned = BitSet(width * height)
        for (r in valid) {
            for (y in r.top until r.bottom) {
                owned.set(y * width + r.left, y * width + r.right)
            }
        }

        var extruded = 0
        for (r in valid) {
            for (d in 1..margin) {
                // 上、下两条：包含四角（使用 clamp 源坐标）
                val topY = r.top - d
                if (topY >= 0) {
                    extruded += copyRow(
                        buffer, width, owned, r, topY,
                        fromX = r.left - d, toX = r.right - 1 + d,
                        srcRow = r.top
                    )
                }
                val bottomY = r.bottom - 1 + d
                if (bottomY < height) {
                    extruded += copyRow(
                        buffer, width, owned, r, bottomY,
                        fromX = r.left - d, toX = r.right - 1 + d,
                        srcRow = r.bottom - 1
                    )
                }
                // 左、右两条：去掉已由上下两条处理的四角
                val leftX = r.left - d
                val rightX = r.right - 1 + d
                for (y in (r.top - d + 1)..(r.bottom - 1 + d - 1)) {
                    if (y < 0 || y >= height) continue
                    val srcY = y.coerceIn(r.top, r.bottom - 1)
                    if (leftX >= 0) extruded += copyPixel(buffer, width, owned, leftX, y, r.left, srcY)
                    if (rightX < width) extruded += copyPixel(buffer, width, owned, rightX, y, r.right - 1, srcY)
                }
            }
        }
        return Stats(valid.size, extruded)
    }

    private fun copyRow(
        buffer: ByteBuffer,
        pageWidth: Int,
        owned: BitSet,
        region: Rect,
        dstY: Int,
        fromX: Int,
        toX: Int,
        srcRow: Int
    ): Int {
        var copied = 0
        for (x in fromX..toX) {
            if (x < 0 || x >= pageWidth) continue
            val sx = x.coerceIn(region.left, region.right - 1)
            copied += copyPixel(buffer, pageWidth, owned, x, dstY, sx, srcRow)
        }
        return copied
    }

    private fun copyPixel(
        buffer: ByteBuffer,
        pageWidth: Int,
        owned: BitSet,
        x: Int,
        y: Int,
        srcX: Int,
        srcY: Int
    ): Int {
        val pixelIndex = y * pageWidth + x
        if (owned.get(pixelIndex)) return 0
        val src = (srcY * pageWidth + srcX) * 4
        val dst = pixelIndex * 4
        for (i in 0 until 4) buffer.put(dst + i, buffer.get(src + i))
        owned.set(pixelIndex)
        return 1
    }
}

/**
 * Spine 图集加载器：**唯一**负责把 `.atlas` + 页 PNG 变成可渲染 `TextureAtlas` 的入口。
 *
 * 两套运行时（3.8 / 4.x）共用，保证：
 * 1. alpha 口径统一：显式 `pma:true` 或骨骼含 screen/additive/multiply 槽时按 PMA
 *    上传/渲染；其余情况把隐式 PMA 旧页转直通，普通直通页保持直通；
 * 2. 每页纹理上传前做分区 RGBA 外扩（[AtlasGutterRepair]），旧版管线产物
 *    无须重新导入也能立即消除透明接缝；
 * 3. 页 PNG 只解码一次（旧代码的预乘采样会额外整页解码一遍，现在连采样一起删掉）。
 */
internal object SpineAtlasLoader {

    data class Loaded(
        val atlas: TextureAtlas,
        val premultipliedAlpha: Boolean,
        val pageCount: Int,
        val regionCount: Int,
        val extrudedPixels: Int,
        /** 纹理 → 页 PNG 的映射。纹理由修复后的 Pixmap 上传，不再持有 FileTextureData，
         *  但内容度量 / 命中测试仍需要从盘上的原 PNG 扫描每个 region 的不透明范围。 */
        val pageFiles: Map<Texture, FileHandle>
    )

    /**
     * @param forcePremultipliedAlpha 骨骼存在非 normal 混合槽（Screen/Additive/Multiply）。
     *   Spine 这些混合模式按 PMA 语义设计；直通图集整本转 PMA 并让 renderer 走
     *   `setPremultipliedAlpha(true)`，否则 Screen 会忽略 alpha 蒙版、把 RGB 原图整块显示。
     */
    fun load(
        atlasFile: FileHandle,
        tag: String,
        forcePremultipliedAlpha: Boolean = false
    ): Loaded {
        val data = TextureAtlas.TextureAtlasData(atlasFile, atlasFile.parent(), false)
        val pages = data.pages
        if (pages.size == 0) throw IllegalStateException("图集没有任何页：${atlasFile.name()}")
        // 图集显式声明 pma:true 或骨骼要求 PMA 时，整本按预乘上传/渲染；
        // 否则对隐式 PMA 旧页做转直通，保证同一骨骼的混合公式一致。
        val explicitPma = pages.any { it.pma }
        val targetPremultiplied = explicitPma || forcePremultipliedAlpha
        val created = ArrayList<Texture>(pages.size)
        val pageFiles = LinkedHashMap<Texture, FileHandle>(pages.size)
        var regionCount = 0
        var extrudedTotal = 0
        try {
            for (page in pages) {
                val file = page.textureFile ?: throw IllegalStateException("图集页缺少文件：${page.name}")
                if (!file.exists()) throw IllegalStateException("图集页不存在：${file.name()}")
                // TextureAtlas 默认用 GL_LINEAR 采页图；Pixmap 的 RGBA8888 字节与 GPU 上传一致。
                val pixmap = Pixmap(file)
                try {
                    // 旧资源常见「没有 pma:true 声明、像素其实是预乘」的情况（动态皮肤整页
                    // 半透明边缘 RGB 被 A 乘过）。这里在 GPU 上传前转回直通 alpha，渲染统一
                    // 用 SRC_ALPHA/ONE_MINUS_SRC_ALPHA，避免二次乘 alpha 造成暗边/透明接缝。
                    var implicitPma = false
                    var convertedToStraight = false
                    var premultipliedInPlace = false
                    if (!explicitPma) {
                        val detection = PremultipliedAlpha.detectRgba(
                            pixmap.pixels, pixmap.width, pixmap.height
                        )
                        if (detection.premultiplied) {
                            implicitPma = true
                            if (!targetPremultiplied) {
                                // 普通混合：旧页隐式预乘转直通，避免二次乘 alpha 的暗边/透明缝
                                PremultipliedAlpha.unpremultiplyInPlace(
                                    pixmap.pixels, pixmap.width, pixmap.height
                                )
                                convertedToStraight = true
                                Log.i(
                                    tag,
                                    "AtlasAlphaMode page=${page.name} implicit PMA→straight " +
                                        "samples=${detection.coloredSamples} ok=${"%.3f".format(detection.okFraction)} " +
                                        "median(maxRGB/A)=${"%.3f".format(detection.medianRatio)}"
                                )
                            } else {
                                // 已按 PMA 渲染：原始页就是预乘字节，原样保留
                                Log.i(tag, "AtlasAlphaMode page=${page.name} implicit PMA kept (PMA render)")
                            }
                        } else if (forcePremultipliedAlpha) {
                            // 直通页遇到 Screen/Additive/Multiply：整页原地预乘，配合 PMA 渲染
                            PremultipliedAlpha.premultiplyInPlace(
                                pixmap.pixels, pixmap.width, pixmap.height
                            )
                            premultipliedInPlace = true
                            Log.i(tag, "AtlasAlphaMode page=${page.name} straight→PMA (non-normal blend slots)")
                        }
                    }
                    val rects = data.regions
                        .filter { it.page === page }
                        .map { r ->
                            // 90/270° 旋转后，图集里占用的矩形宽高互换（与 TextureAtlas.load 一致）
                            val packedW = if (r.rotate) r.height else r.width
                            val packedH = if (r.rotate) r.width else r.height
                            AtlasGutterRepair.Rect(r.left, r.top, packedW, packedH)
                        }
                    regionCount += rects.size
                    val stats = AtlasGutterRepair.extrude(
                        rgba = pixmap.pixels,
                        width = pixmap.width,
                        height = pixmap.height,
                        regions = rects,
                        margin = 2
                    )
                    extrudedTotal += stats.extrudedPixels
                    // 上传到 GPU 后即可释放 CPU 侧 Pixmap；Texture 不保留像素副本。
                    val texture = Texture(pixmap, false)
                    created += texture
                    page.texture = texture
                    pageFiles[texture] = file
                    Log.i(
                        tag,
                        "AtlasGutterRepair page=${page.name} ${pixmap.width}x${pixmap.height} " +
                            "regions=${rects.size} extruded=${stats.extrudedPixels} pma=${page.pma} " +
                            "implicitPma=$implicitPma straightConverted=$convertedToStraight " +
                            "premultiplied=$premultipliedInPlace"
                    )
                } finally {
                    pixmap.dispose()
                }
            }
            val atlas = TextureAtlas(data)
            val pma = targetPremultiplied
            Log.i(
                tag,
                "Atlas loaded: ${atlasFile.name()} pages=${pages.size} regions=$regionCount " +
                    "rgbaExtruded=$extrudedTotal pma=$pma"
            )
            return Loaded(atlas, pma, pages.size, regionCount, extrudedTotal, pageFiles)
        } catch (t: Throwable) {
            created.forEach { runCatching { it.dispose() } }
            throw t
        }
    }
}
