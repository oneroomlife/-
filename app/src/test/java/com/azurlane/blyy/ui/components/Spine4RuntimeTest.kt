package com.azurlane.blyy.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * **双运行时共存**的回归：重定位到 `spine4.*` 的 4.3.5 必须能读真机 4.3 骨骼，
 * 而内置的 3.8.99 读同一份数据必须失败（这正是必须并存的原因）。
 *
 * 这一层不需要 GL：`SkeletonBinary.readSkeletonData(InputStream)` 只做二进制解析，
 * 附件用桩 loader 顶掉（真机上由 [TextureAtlas] 提供）。
 *
 * 数据来自设备实抽的 `.skel`（`resource/` 与 `.work_tmp/` 都不入库，缺失时跳过）：
 * `char/22`（SD 小人，4.3.23）、`zhaohe_4_res`（动态皮肤，4.3.23）。
 */
class Spine4RuntimeTest {

    private fun skeleton(vararg candidates: String): File? =
        candidates.map { File(it) }.firstOrNull { it.isFile }

    private val chibi = skeleton(
        "../.work_tmp/spine4probe/dev43_char22.skel",
        ".work_tmp/spine4probe/dev43_char22.skel",
        "../../.work_tmp/spine4probe/dev43_char22.skel"
    )

    private val dynamicSkin = skeleton(
        "../.work_tmp/spine4probe/dev43.skel",
        ".work_tmp/spine4probe/dev43.skel",
        "../../.work_tmp/spine4probe/dev43.skel"
    )

    /** 4.3.5 的 AttachmentLoader（Region/Mesh 需要 Sequence，不能传 null） */
    private fun spine4Loader(): spine4.com.esotericsoftware.spine.attachments.AttachmentLoader =
        object : spine4.com.esotericsoftware.spine.attachments.AttachmentLoader {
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

    @Test
    fun `重定位后的 4_3 运行时能解析真机 SD 骨骼`() {
        val file = chibi ?: run { assumeTrue("缺少 4.3 夹具，跳过", false); return }
        val data = spine4.com.esotericsoftware.spine.SkeletonBinary(spine4Loader())
            .readSkeletonData(file.inputStream())
        assertNotNull(data)
        assertEquals("4.3.23", data.version)
        assertTrue("应解析出骨骼", data.bones.size > 0)
        assertTrue("应解析出动画", data.animations.size > 0)
    }

    @Test
    fun `重定位后的 4_3 运行时能解析真机动态皮肤骨骼`() {
        val file = dynamicSkin ?: run { assumeTrue("缺少 4.3 夹具，跳过", false); return }
        val data = spine4.com.esotericsoftware.spine.SkeletonBinary(spine4Loader())
            .readSkeletonData(file.inputStream())
        assertEquals("4.3.23", data.version)
        assertTrue(data.bones.size > 0)
        assertTrue(data.animations.size > 0)
        // 动态皮肤的关键数据：皮肤（换装）与插槽
        assertTrue(data.skins.size > 0)
        assertTrue(data.slots.size > 0)
    }

    @Test
    fun `3_8 运行时读 4_3 数据必须失败（并存的前提）`() {
        val file = chibi ?: run { assumeTrue("缺少 4.3 夹具，跳过", false); return }
        val failed = runCatching {
            com.esotericsoftware.spine.SkeletonBinary(
                object : com.esotericsoftware.spine.attachments.AttachmentLoader {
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
            ).readSkeletonData(com.badlogic.gdx.files.FileHandle(file))
        }
        assertTrue("3.8 运行时不该能读 4.3 数据：${failed.getOrNull()}", failed.isFailure)
    }
}
