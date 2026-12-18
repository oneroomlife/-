package com.azurlane.blyy.ui.components

import com.badlogic.gdx.files.FileHandle
import java.io.File

/**
 * 在加载图集纹理之前，只解析骨骼文件判断是否含非 `normal` 混合槽。
 *
 * 为什么需要：Spine 的 Screen / Additive / Multiply 混合模式按**预乘 alpha** 语义设计
 * （Screen 直接忽略源 alpha，用 `ONE, ONE_MINUS_SRC_COLOR`）。若图集是直通 alpha 且
 * renderer 也按直通渲染，带 alpha 蒙版的柔光/发光贴图会把蒙版下面的 RGB 整块显示成
 * 亮色矩形（实测 `xinaoerliang_3` 的 `beijing_05` Screen 槽就是典型）。
 *
 * 这里用轻量桩 AttachmentLoader 只读 slot 的 blendMode（不建纹理、不碰 GL），
 * 让 `SpineAtlasLoader` 在上传前把整本图集统一成 PMA；normal 槽也按 PMA 正常混合。
 */
internal object Spine38BlendModeProbe {

    fun requiresPremultipliedAlpha(skelFile: File): Boolean = runCatching {
        val loader = object : com.esotericsoftware.spine.attachments.AttachmentLoader {
            override fun newRegionAttachment(
                skin: com.esotericsoftware.spine.Skin?,
                name: String?,
                path: String?
            ) = com.esotericsoftware.spine.attachments.RegionAttachment(name)

            override fun newMeshAttachment(
                skin: com.esotericsoftware.spine.Skin?,
                name: String?,
                path: String?
            ) = com.esotericsoftware.spine.attachments.MeshAttachment(name)

            override fun newBoundingBoxAttachment(
                skin: com.esotericsoftware.spine.Skin?,
                name: String?
            ) = com.esotericsoftware.spine.attachments.BoundingBoxAttachment(name)

            override fun newPathAttachment(
                skin: com.esotericsoftware.spine.Skin?,
                name: String?
            ) = com.esotericsoftware.spine.attachments.PathAttachment(name)

            override fun newPointAttachment(
                skin: com.esotericsoftware.spine.Skin?,
                name: String?
            ) = com.esotericsoftware.spine.attachments.PointAttachment(name)

            override fun newClippingAttachment(
                skin: com.esotericsoftware.spine.Skin?,
                name: String?
            ) = com.esotericsoftware.spine.attachments.ClippingAttachment(name)
        }
        val data = com.esotericsoftware.spine.SkeletonBinary(loader)
            .readSkeletonData(FileHandle(skelFile))
        data.slots.any {
            it.blendMode != null && it.blendMode != com.esotericsoftware.spine.BlendMode.normal
        }
    }.getOrDefault(false)
}

internal object Spine4BlendModeProbe {

    private val stubLoader = object : spine4.com.esotericsoftware.spine.attachments.AttachmentLoader {
        override fun newRegionAttachment(
            skin: spine4.com.esotericsoftware.spine.Skin?,
            name: String?,
            path: String?,
            color: String?,
            sequence: spine4.com.esotericsoftware.spine.attachments.Sequence?
        ) = spine4.com.esotericsoftware.spine.attachments.RegionAttachment(name, sequence)

        override fun newMeshAttachment(
            skin: spine4.com.esotericsoftware.spine.Skin?,
            name: String?,
            path: String?,
            color: String?,
            sequence: spine4.com.esotericsoftware.spine.attachments.Sequence?
        ) = spine4.com.esotericsoftware.spine.attachments.MeshAttachment(name, sequence)

        override fun newBoundingBoxAttachment(
            skin: spine4.com.esotericsoftware.spine.Skin?,
            name: String?,
            path: String?
        ) = spine4.com.esotericsoftware.spine.attachments.BoundingBoxAttachment(name)

        override fun newClippingAttachment(
            skin: spine4.com.esotericsoftware.spine.Skin?,
            name: String?,
            path: String?
        ) = spine4.com.esotericsoftware.spine.attachments.ClippingAttachment(name)

        override fun newPathAttachment(
            skin: spine4.com.esotericsoftware.spine.Skin?,
            name: String?,
            path: String?
        ) = spine4.com.esotericsoftware.spine.attachments.PathAttachment(name)

        override fun newPointAttachment(
            skin: spine4.com.esotericsoftware.spine.Skin?,
            name: String?,
            path: String?
        ) = spine4.com.esotericsoftware.spine.attachments.PointAttachment(name)
    }

    fun requiresPremultipliedAlpha(skelFile: File): Boolean = runCatching {
        val data = spine4.com.esotericsoftware.spine.SkeletonBinary(stubLoader)
            .readSkeletonData(skelFile.inputStream())
        data.slots.any {
            it.blendMode != null &&
                it.blendMode != spine4.com.esotericsoftware.spine.BlendMode.normal
        }
    }.getOrDefault(false)
}
