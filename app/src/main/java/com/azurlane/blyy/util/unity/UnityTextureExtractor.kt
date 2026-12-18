package com.azurlane.blyy.util.unity

import android.graphics.Bitmap
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * Unity `Texture2D` 的统一描述。
 *
 * 碧蓝航线的贴图全部走 `m_StreamData`（数据在资源包的 `.resS` 节点里），
 * 只有少数老包把像素直接内联在对象里（[streamSize] = 0）。
 */
internal data class UnityTexture(
    val name: String,
    val width: Int,
    val height: Int,
    /** Unity `TextureFormat`，见 [CompressedTextureDecoder.glFormatOf] */
    val format: Int,
    val streamOffset: Long,
    val streamSize: Long,
    /** 对象 pathID：立绘合成时用 `Sprite.m_RD.texture` 的指针反查贴图 */
    val pathId: Long = 0L
) {
    val pixels: Long get() = width.toLong() * height
    val sizeLabel: String get() = "${width}x$height"
    val isStreamed: Boolean get() = streamSize > 0
    val maxSide: Int get() = maxOf(width, height)
}

/**
 * Texture2D 列表读取 + 解码落盘。
 *
 * 与 [AlLive2dExtractor] 内部实现合并而来，解决三处历史问题：
 * 1. `TextureFormat=50`（ASTC 6x6，`char` SD 包在用）此前没有映射 → 解码必然失败；
 * 2. RGBA32 路径直接 `copyPixelsFromBuffer` 少了一次上下翻转 → 贴图镜像；
 * 3. 解码出的 Bitmap 未及时 recycle（大图连续解码时峰值内存翻倍）。
 *
 * 【行序约定】Unity 的贴图数据是自下而上（OpenGL 约定）存放，本模块输出的 PNG
 * 一律**自上而下**（图片标准方向），与 `.atlas` 的 `xy`（距页面顶部）直接对齐。
 * 逐区域旋转补偿**不在这里做**：Spine 的 `rotate` 语义由 atlas + 运行时
 * `updateUVs` / `updateOffset` 负责，在像素上再翻一次会双倍旋转并串味相邻区域。
 */
internal fun interface TextureStream {
    fun read(offset: Long, size: Long): java.nio.ByteBuffer
}

internal object UnityTextureExtractor {

    private const val TAG = "UnityTexture"

    fun list(sf: SerializedFile): List<UnityTexture> = sf.objectsOfClass(SerializedFile.CLASS_TEXTURE2D)
        .mapNotNull { def ->
            runCatching { read(sf, def) }
                .onFailure { Log.w(TAG, "读取贴图描述失败: def=${def.pathID}", it) }
                .getOrNull()
        }

    private fun read(sf: SerializedFile, def: SerializedFile.ObjectDef): UnityTexture? {
        val values = sf.readValues(def)
        val name = values["m_Name"] as? String ?: ""
        val width = UnityValues.int(values["m_Width"]) ?: 0
        val height = UnityValues.int(values["m_Height"]) ?: 0
        val format = UnityValues.int(values["m_TextureFormat"]) ?: -1
        val stream = values["m_StreamData"] as? Map<*, *>
        val offset = (stream?.get("offset") as? Number)?.toLong() ?: 0L
        val size = (stream?.get("size") as? Number)?.toLong() ?: 0L
        if (width <= 0 || height <= 0) return null
        return UnityTexture(name, width, height, format, offset, size, def.pathID)
    }

    /**
     * 解码一张贴图并写成 PNG。
     *
     * @param maxSide 最长边上限：0 = 保持原尺寸；超过时等比降采样。
     *   Spine 图集必须传 0（图集坐标是绝对像素，缩放会让 UV 错位），
     *   Live2D / 静态立绘可传 2048 控制内存。
     * @return 实际写出的像素尺寸
     */
    fun extract(
        stream: TextureStream,
        texture: UnityTexture,
        outFile: File,
        maxSide: Int
    ): Pair<Int, Int> {
        if (!texture.isStreamed) {
            throw IOException("贴图 ${texture.name} 未流式存放（内联像素），暂不支持")
        }
        val limit = if (maxSide <= 0) 0 else maxSide
        val bitmap = decode(stream, texture, limit)
        try {
            // 直通 alpha 落盘 + 边缘颜色扩散：图集分区之间的透明像素若保留 RGB=0，
            // 渲染时被双线性采样就会把黑色插进轮廓（用户看到的「接缝黑边」）。
            // 解包即输出非预乘（直通）alpha：部分旧动态皮肤/道具贴图没有 pma 声明，
            // 但原始像素的 RGB 已被 alpha 乘过；写盘前检测并还原，避免查看器再乘一次 alpha。
            ArgbPngWriter.write(bitmap, outFile, straightenIfPma = true)
            return bitmap.width to bitmap.height
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    fun decode(
        stream: TextureStream,
        texture: UnityTexture,
        maxSide: Int
    ): Bitmap {
        val buffer = stream.read(texture.streamOffset, texture.streamSize)
        if (texture.format == 4) {
            return decodeRgba32(buffer, texture, maxSide)
        }
        val glFormat = CompressedTextureDecoder.glFormatOf(texture.format)
            ?: throw IOException(
                "贴图 ${texture.name} 使用了不支持的格式（Unity TextureFormat=${texture.format}）"
            )
        return CompressedTextureDecoder.decode(
            data = buffer,
            width = texture.width,
            height = texture.height,
            internalFormat = glFormat,
            maxSize = maxSide
        )
    }

    /**
     * RGBA32 贴图解码：Unity 数据自下而上（OpenGL 约定），必须翻转行序，
     * 否则与压缩纹理路径表现相反（整张图上下镜像）。
     */
    private fun decodeRgba32(
        buffer: java.nio.ByteBuffer,
        texture: UnityTexture,
        maxSide: Int
    ): Bitmap {
        val expected = texture.width * texture.height * 4
        if (buffer.remaining() < expected) {
            throw IOException("贴图 ${texture.name} 数据不足（${buffer.remaining()} < $expected）")
        }
        val raw = ByteArray(expected)
        buffer.get(raw, 0, expected)
        val argb = IntArray(texture.width * texture.height)
        for (row in 0 until texture.height) {
            val src = row * texture.width * 4
            val dst = (texture.height - 1 - row) * texture.width
            for (col in 0 until texture.width) {
                val p = src + col * 4
                val r = raw[p].toInt() and 0xFF
                val g = raw[p + 1].toInt() and 0xFF
                val b = raw[p + 2].toInt() and 0xFF
                val a = raw[p + 3].toInt() and 0xFF
                argb[dst + col] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        // 超过上限时按比例降采样（RGBA32 多为老资源，保持与压缩路径一致的语义）
        val limit = if (maxSide <= 0) 0 else maxSide
        var bitmap = ArgbPngWriter.toStraightBitmap(argb, texture.width, texture.height)
        val longest = maxOf(bitmap.width, bitmap.height)
        if (limit in 1 until longest) {
            val scale = limit.toFloat() / longest
            val scaled = Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true
            )
            if (scaled !== bitmap) bitmap.recycle()
            val straight = ArgbPngWriter.straightCopy(scaled)
            if (straight !== scaled) scaled.recycle()
            bitmap = straight
        }
        return bitmap
    }


}
