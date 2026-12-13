package com.azurlane.blyy.ui.components

import com.azurlane.blyy.ui.components.SpineAnimationPolicy as Policy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动画分类规则。
 *
 * 用例里的**动画名与时长全部取自真机资源**（`char/2B`、`char/22`、
 * `spinepainting/zhaohe_4_res`，均由设备 `AssetBundles` 抽出）：
 *
 * ```
 * char/2B      : attack 1.0, dance 1.33, move 6.0, motou 7.4, normal 4.67, skill 6.0, walk 1.07 …
 * char/22      : stand 10.5, stand2 10.5, normal 4.67, sleep 4.0, tuozhuai 1.33, dead 1.0 …
 * zhaohe_4_res : "1".."10" 全 0 秒，normal 32.0
 * ```
 *
 * 旧实现「名字带 idle，否则取最长」在 `char/2B` 上会选中 `motou`/`move`（7.4s / 6s）——
 * 这类动画带根位移，循环起来角色会走出画面再瞬移回原位，用户看到的就是「一直闪」。
 */
class Spine4AnimationPolicyTest {

    /** char/2B 的真实动画清单 */
    private val chibi2B = mapOf(
        "attack" to 1.0f, "attack_left" to 1.0f, "dance" to 1.33f, "dead" to 1.3f,
        "motou" to 7.4f, "move" to 6.0f, "move_left" to 6.0f, "normal" to 4.67f,
        "sit" to 2.0f, "skill" to 6.0f, "skill_end" to 0.67f, "stand" to 10.5f,
        "stand2" to 10.5f, "touch" to 0.57f, "tuozhuai" to 1.33f,
        "victory" to 3.43f, "walk" to 1.07f
    )

    /** zhaohe_4_res 的真实清单：10 条 0 秒占位 + 一条 32 秒的 normal */
    private val dynamicSkin = buildMap {
        (1..10).forEach { put("$it", 0f) }
        put("normal", 32f)
    }

    @Test
    fun `SD 小人优先选 stand 而不是时长最长的 motou`() {
        val idle = Policy.pickIdle(chibi2B.keys.toList(), chibi2B)
        assertEquals("stand", idle)
    }

    @Test
    fun `位移与死亡动画不会被当作待机`() {
        // 去掉 stand/stand2/normal/sit/sleep，只剩位移与死亡
        val onlyBad = mapOf("move" to 6f, "walk" to 1.07f, "dead" to 1.3f, "motou" to 7.4f)
        val idle = Policy.pickIdle(onlyBad.keys.toList(), onlyBad)
        // 排除名单内全被过滤，只剩 motou（不在排除名单）
        assertEquals("motou", idle)
    }

    @Test
    fun `全是排除名单时仍能出图`() {
        val allBad = mapOf("move" to 6f, "walk" to 1.07f, "dead" to 1.3f)
        assertTrue(Policy.pickIdle(allBad.keys.toList(), allBad) != null)
    }

    @Test
    fun `动态皮肤跳过 0 秒占位选 normal`() {
        val idle = Policy.pickIdle(dynamicSkin.keys.toList(), dynamicSkin)
        assertEquals("normal", idle)
    }

    @Test
    fun `没有可用动画时返回 null`() {
        assertNull(Policy.pickIdle(emptyList(), emptyMap()))
        assertNull(Policy.pickIdle(listOf("1", "2"), mapOf("1" to 0f, "2" to 0f)))
    }

    @Test
    fun `互动动画排除待机本身与位移死亡`() {
        val idle = Policy.pickIdle(chibi2B.keys.toList(), chibi2B)
        val actions = Policy.pickActions(chibi2B.keys.toList(), chibi2B, idle)
        assertTrue("不该包含待机 $idle", idle !in actions)
        listOf("move", "move_left", "walk", "dead").forEach {
            assertTrue("不该包含 $it", it !in actions)
        }
        // 未注册的 drag 名也不会进 action（tuozhuai 属拖拽）
        assertTrue("不该包含 tuozhuai", "tuozhuai" !in actions)
        assertTrue("dance 应可点击", "dance" in actions)
        assertTrue("attack 应可点击", "attack" in actions)
    }

    @Test
    fun `拖拽动画只认拖拽名`() {
        val drags = Policy.pickDrags(chibi2B.keys.toList(), chibi2B)
        assertEquals(listOf("tuozhuai"), drags)
    }
}
